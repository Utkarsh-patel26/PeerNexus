import { app } from '../store.svelte';
import { calls } from './calls.svelte';
import { cueAt, parseVtt, type Cue } from './cues';

interface Shared { name: string; url: string; mp4: string; ffmpeg: boolean }

/** The host's side of a shared movie: a video element plays it, and what it plays is sent to the others through the call server. */
class HostMovie {
  sharing = $state(false);
  busy = $state(false);
  title = $state('');
  transcoded = $state(false);
  /** What is sent is a screen or a window, not a file. */
  screen = $state(false);
  error = $state<string | null>(null);
  /** The line on screen now (shown over the host's own video, and sent to the room) */
  cue = $state<string | null>(null);
  private cues: Cue[] = [];
  private cueTimer: ReturnType<typeof setInterval> | null = null;
  /** Where the played file starts in the film: not 0 after a jump in a made stream */
  private offset = 0;
  video: HTMLVideoElement | null = null;
  private info: Shared | null = null;
  private roomId = '';
  private captured: MediaStream | null = null;
  /** Counts what was started and stopped: work that belongs to an older number must not go on. */
  private run = 0;

  private still(run: number) { if (run !== this.run) throw new Error('Sharing was stopped'); }

  /** Make (or get) the element; the panel puts it on the page. */
  element(): HTMLVideoElement {
    if (!this.video) {
      const el = document.createElement('video');
      el.controls = true; el.playsInline = true; el.preload = 'auto'; el.dataset.testid = 'host-movie';
      el.style.width = '100%'; el.style.maxHeight = '360px'; el.style.background = '#000';
      this.video = el;
    }
    return this.video;
  }

  async share(roomId: string, path: string) {
    const run = ++this.run;
    this.error = null; this.busy = true; this.roomId = roomId; this.title = 'Preparing…';
    try {
      const reply = await app.client.post<{ movie: Shared }>(`/api/rooms/${roomId}/movie`, { path });
      if (run !== this.run) {
        // it was stopped before the engine answered: the link the engine just made must not stay open
        if (!this.busy && !this.sharing) await app.client.del(`/api/rooms/${roomId}/movie`).catch(() => {});
        return;
      }
      this.info = reply.movie;
      this.title = reply.movie.name;
      calls.announceMovie(reply.movie.name);
      this.transcoded = false;
      await this.play(reply.movie.url, 0, run);
      this.still(run);
      this.sharing = true; this.busy = false;
    } catch (e) {
      if (run !== this.run) return; // stopped on purpose: nothing to report, and stop() cleaned up
      this.error = (e as Error).message;
      await this.stop();
    }
  }

  /**
   * Send a screen, a window or a browser tab to the room, with the sound of it where the system gives that (Chrome and Edge:
   * the sound of a tab, or of the whole system on Windows and ChromeOS; Firefox and Safari send the picture only).
   * It goes through the call server like a movie, so the others watch it the same way.
   */
  async shareScreen(roomId: string) {
    const run = ++this.run;
    this.error = null; this.busy = true; this.roomId = roomId; this.title = 'Screen share';
    try {
      if (!navigator.mediaDevices?.getDisplayMedia) throw new Error('this browser cannot share a screen; use a recent Chrome, Edge or Firefox');
      calls.announceMovie('Screen share');
      const stream = await navigator.mediaDevices.getDisplayMedia({ video: { frameRate: 30 }, audio: true });
      if (run !== this.run) { stream.getTracks().forEach((t) => t.stop()); return; }
      this.captured = stream;
      this.title = 'Screen share';
      this.screen = true;
      const el = this.element();
      el.srcObject = stream; el.muted = true; // muted here: the sound of the screen would play into itself
      await el.play().catch(() => {});
      // the browser's own "stop sharing" button ends the track
      stream.getVideoTracks()[0]?.addEventListener('ended', () => { void this.stop(); });
      await this.publish(stream);
      this.still(run);
      this.sharing = true; this.busy = false;
    } catch (e) {
      if (run !== this.run) return;
      this.error = (e as DOMException).name === 'NotAllowedError' ? 'Sharing was not allowed. Choose a screen or window in the browser\'s box.' : (e as Error).message;
      await this.stop();
    }
  }

  /** Play from a link; when the browser cannot play the file, ask the engine's FFmpeg for a version it can. */
  private async play(url: string, fallbackStart: number, run: number): Promise<void> {
    const el = this.element();
    const failed = new Promise<never>((_, reject) => {
      const onError = () => reject(new Error(el.error?.message || 'the browser cannot play this file'));
      el.addEventListener('error', onError, { once: true });
    });
    el.src = url;
    try {
      await Promise.race([el.play(), failed]);
      // a browser may play the sound of a file whose picture it cannot decode: that is no good for a movie
      for (let i = 0; i < 50 && el.readyState < 1; i++) await new Promise((r) => setTimeout(r, 100));
      if (!el.videoWidth) throw new Error('the browser cannot show the picture of this file');
    } catch (e) {
      this.still(run);
      if (!this.transcoded && this.info?.ffmpeg) {
        this.transcoded = true;
        return this.play(`${this.info.mp4}?start=${fallbackStart}`, fallbackStart, run);
      }
      if (!this.info?.ffmpeg) throw new Error('This video cannot be played by the browser and FFmpeg is not installed. Install FFmpeg, or choose an MP4 or WebM file.');
      throw e;
    }
    this.still(run);
    await this.send(run);
  }

  /** Capture what the element plays and publish it; again when the element's picture changes tracks (after a jump). */
  private async send(run: number) {
    const el = this.element();
    const capture = (el as HTMLVideoElement & { captureStream?: () => MediaStream }).captureStream;
    if (!capture) throw new Error('this browser cannot send a playing video; use a recent Chrome or Edge');
    // a made stream needs a moment before there is a first picture
    for (let i = 0; i < 300 && (el.readyState < 2 || !el.videoWidth); i++) await new Promise((r) => setTimeout(r, 100));
    this.still(run);
    const stream = capture.call(el);
    this.captured = stream;
    for (let i = 0; i < 100 && stream.getVideoTracks().length === 0; i++) await new Promise((r) => setTimeout(r, 100));
    if (!stream.getVideoTracks().length) throw new Error('the browser gave no picture to send');
    // the track's size must be the picture's size before the sizes to send are chosen
    for (let i = 0; i < 100; i++) {
      const settings = stream.getVideoTracks()[0].getSettings();
      if (settings.height === el.videoHeight && settings.width === el.videoWidth) break;
      await new Promise((r) => setTimeout(r, 100));
    }
    this.still(run);
    await this.publish(stream);
  }

  /** Where what is shown now was published; when the call connects to the server anew, it is published again there. */
  private published: unknown = null;
  private unwatch: (() => void) | null = null;

  /** Use the configured media server when available, or the existing direct call links. */
  private async publish(stream: MediaStream) {
    const sfu = await calls.whenServer() ?? calls.directPublisher;
    if (this.captured !== stream) return;
    if (!sfu) throw new Error('Join a call to share the movie.');
    await sfu.publishMovie(stream);
    if (this.captured !== stream) { await sfu.unpublishMovie(); return; } // stopped while it was being sent
    this.published = sfu;
    if (sfu === calls.directPublisher) {
      stream.addEventListener('addtrack', e => {
        if (this.captured === stream && this.published === sfu) void sfu.addMovieTrack(e.track);
      });
      return;
    }
    stream.addEventListener('addtrack', (e) => { void (this.published as { addMovieTrack(t: MediaStreamTrack): Promise<void> } | null)?.addMovieTrack((e as MediaStreamTrackEvent).track); });
    this.unwatch?.();
    this.unwatch = calls.onServer((next) => {
      // the server the movie went through was let go and another one came: the picture and the sound go there as well
      if (this.captured !== stream || this.published === next) return;
      this.published = next;
      void this.sendAgain();
    });
  }

  /** The call moved to another server and what is shared did not get there: the others see nothing until it is sent again. */
  unsent = $state(false);

  /** Send what is shared to the server the call is on now: a few tries, then the host is told and can ask for it again. */
  async sendAgain() {
    const stream = this.captured;
    const to = this.published as { publishMovie(s: MediaStream): Promise<void>; unpublishMovie(): Promise<void> } | null;
    const wanted = () => this.captured === stream && this.published === to;
    if (!stream || !to) return;
    this.unsent = false; this.error = null;
    for (let tries = 1; wanted(); tries++) {
      try {
        await to.publishMovie(stream);
        if (this.captured !== stream) await to.unpublishMovie(); // stopped while it was being sent
        return;
      } catch (e) {
        if (!wanted()) return;
        if (tries === 3) {
          this.unsent = true;
          this.error = `The others cannot see what you share: it could not be sent again after the call moved (${(e as Error).message}).`;
          return;
        }
        await new Promise((r) => setTimeout(r, tries * 1000));
      }
    }
  }

  /** Jump to a place: a file the browser plays itself seeks; a made stream starts again from there. */
  /** Choose subtitles from a file on this computer: the engine makes WebVTT, which goes to the room packed. */
  async setSubtitles(path: string) {
    this.error = null;
    try {
      const reply = await app.client.post<{ url: string }>(`/api/rooms/${this.roomId}/movie/subtitles`, { path });
      this.cues = parseVtt(await (await fetch(reply.url)).text());
      if (!this.cues.length) throw new Error('No subtitle lines were found in that file');
      this.cueTimer ??= setInterval(() => this.tick(), 150);
      this.tick();
    } catch (e) { this.error = (e as Error).message; }
  }

  private tick() {
    const el = this.video;
    if (!el || !this.cues.length) return;
    const line = el.paused && el.currentTime === 0 ? null : cueAt(this.cues, el.currentTime + this.offset);
    if (line !== this.cue) { this.cue = line; calls.announceCue(line); }
  }

  async jump(seconds: number) {
    const el = this.element();
    if (!this.transcoded) { el.currentTime = seconds; return; }
    this.offset = Math.max(0, seconds);
    if (this.info) { el.src = `${this.info.mp4}?start=${Math.max(0, seconds)}`; await el.play().catch(() => {}); }
  }

  async stop() {
    this.run++;
    this.unwatch?.(); this.unwatch = null;
    try { await (this.published as { unpublishMovie(): Promise<void> } | null ?? calls.server)?.unpublishMovie(); } catch { /* the server may be gone already */ }
    this.published = null;
    this.captured?.getTracks().forEach((t) => t.stop());
    if (this.video) { this.video.pause(); this.video.srcObject = null; this.video.muted = false; this.video.removeAttribute('src'); this.video.load(); }
    this.captured = null;
    calls.announceMovie(null);
    if (this.roomId) await app.client.del(`/api/rooms/${this.roomId}/movie`).catch(() => {});
    if (this.cueTimer) { clearInterval(this.cueTimer); this.cueTimer = null; }
    this.cues = []; this.cue = null; this.offset = 0;
    this.unsent = false; this.sharing = false; this.busy = false; this.screen = false; this.title = ''; this.transcoded = false; this.info = null;
  }
}

export const hostMovie = new HostMovie();
