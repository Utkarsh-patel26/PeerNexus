import { newIdentity } from './identity';
import { parseRoomLink, type RoomLink } from './link';
import { GuestRoom, type Member } from './room';
import { GuestCall, type Tile } from './call';
import { mountStyles } from './style';
import { el, clear } from './dom';

const root = document.getElementById('guest')!;
mountStyles();

const EMOJI = ['👍', '😂', '😮', '❤️', '👏', '🔥'];

function show(message: string, kind: 'error' | 'info' = 'info') {
  clear(root);
  root.append(el('main', { class: 'card' }, el('h1', {}, 'PeerNexus'), el('p', { class: kind, 'data-testid': 'guest-message' }, message)));
}

let link: RoomLink;
try { link = parseRoomLink(location.href); } catch (e) { show((e as Error).message, 'error'); throw e; }

join();

function join() {
  clear(root);
  const name = el('input', { type: 'text', maxlength: '40', placeholder: 'Your name', 'data-testid': 'guest-name', autocomplete: 'nickname' }) as HTMLInputElement;
  const button = el('button', { type: 'submit', class: 'primary', 'data-testid': 'guest-join' }, 'Join the room');
  const status = el('p', { class: 'info', 'aria-live': 'polite', 'data-testid': 'guest-status' }, '');
  const form = el('form', { class: 'card' },
    el('h1', {}, 'PeerNexus'),
    el('p', {}, link.name ? `You are invited to “${link.name}”.` : 'You are invited to a room.'),
    el('p', { class: 'small' }, 'You join as a guest in your browser: chat, reactions, the call and what the host shares. Nothing is downloaded to your computer.'),
    el('label', {}, 'Your name', name), button, status);
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const chosen = name.value.trim() || 'Guest';
    button.setAttribute('disabled', '');
    status.textContent = 'Connecting…';
    void enter(chosen).catch((e: Error) => { status.textContent = e.message; status.className = 'error'; button.removeAttribute('disabled'); });
  });
  root.append(form);
  name.focus();
}

async function enter(name: string) {
  const me = newIdentity();
  const view = buildRoom(name);
  const room = new GuestRoom(link, me, view.events);
  view.attach(room);
  await room.join(name);
  view.start();
  void view.startCall(room, name);
}

function buildRoom(myName: string) {
  const members = el('ul', { class: 'members', 'data-testid': 'members' });
  const log = el('ol', { class: 'log', 'data-testid': 'chat-log', 'aria-live': 'polite' });
  const input = el('input', { type: 'text', maxlength: '500', placeholder: 'Say something', 'data-testid': 'chat-input' }) as HTMLInputElement;
  const send = el('button', { type: 'submit', 'data-testid': 'chat-send' }, 'Send');
  const title = el('h1', { 'data-testid': 'room-title' }, 'Room');
  const notice = el('p', { class: 'notice', role: 'status', 'data-testid': 'notice' }, '');
  const reactions = el('div', { class: 'reactions', 'data-testid': 'reactions' });
  const floating = el('div', { class: 'floating', 'aria-hidden': 'true' });
  const stage = el('section', { class: 'stage', 'data-testid': 'stage', hidden: '' });
  const stageTitle = el('div', { class: 'title', 'data-testid': 'movie-title' }, '');
  const cue = el('div', { class: 'cue', 'data-testid': 'movie-cue', 'aria-live': 'polite' }, '');
  const callStatus = el('p', { class: 'small', 'data-testid': 'call-status', role: 'status' }, '');
  const tiles = el('div', { class: 'tiles', 'data-testid': 'call-tiles' });
  const joinCall = el('button', { type: 'button', class: 'primary', 'data-testid': 'join-call', hidden: '' }, 'Join the call');
  const mic = el('button', { type: 'button', 'data-testid': 'toggle-mic', hidden: '' }, 'Mute');
  const cam = el('button', { type: 'button', 'data-testid': 'toggle-camera', hidden: '' }, 'Camera off');
  const leaveCall = el('button', { type: 'button', 'data-testid': 'leave-call', hidden: '' }, 'Leave the call');
  const tileEls = new Map<string, { box: HTMLElement; video: HTMLVideoElement; label: HTMLElement }>();
  let call: GuestCall | null = null;
  let micOff = false, camOff = false;
  const leave = el('button', { type: 'button', 'data-testid': 'guest-leave' }, 'Leave');
  const form = el('form', { class: 'chat-form' }, input, send);
  const sendError = el('p', { class: 'error', role: 'alert' });
  let room: GuestRoom | null = null;

  const line = (who: string, text: string, own = false) => {
    const row = el('li', { class: own ? 'own' : '' }, el('b', {}, who + ': '), el('span', {}, text));
    log.append(row);
    log.scrollTop = log.scrollHeight;
  };
  const fly = (emoji: string) => {
    const e = el('span', { class: 'fly' }, emoji);
    e.style.left = `${10 + Math.random() * 80}%`;
    floating.append(e);
    setTimeout(() => e.remove(), 2400);
  };
  const nameOf = (m: Member | null) => (m ? m.name : 'Someone');

  for (const emoji of EMOJI) {
    const b = el('button', { type: 'button', class: 'emoji', 'data-testid': 'react', 'aria-label': `React ${emoji}` }, emoji);
    b.addEventListener('click', () => { room?.sendReaction(emoji); fly(emoji); });
    reactions.append(b);
  }
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const text = input.value.trim();
    if (!text || !room) return;
    try {
      room.sendChat(text);
    } catch (error) {
      sendError.textContent = (error as Error).message;
      send.textContent = 'Retry';
      return;
    }
    sendError.textContent = '';
    send.textContent = 'Send';
    line(myName, text, true);
    input.value = '';
  });
  leave.addEventListener('click', () => { call?.stop(); room?.leave(); });

  const showTiles = (list: Tile[]) => {
    const keep = new Set(list.map((t) => t.id));
    for (const [id, t] of tileEls) if (!keep.has(id)) { t.box.remove(); tileEls.delete(id); }
    for (const t of list) {
      const e = tileFor(t.id);
      e.label.textContent = `${t.name}${t.local ? ' (you)' : ''}${t.muted ? ' · muted' : ''}${t.cameraOff ? ' · camera off' : ''}`;
      e.box.setAttribute('data-name', t.name);
      e.box.toggleAttribute('data-muted', t.muted); e.box.toggleAttribute('data-camera-off', t.cameraOff);
      if (!tiles.contains(e.box)) tiles.append(e.box);
    }
    leaveCall.toggleAttribute('hidden', !list.some((t) => t.local)); mic.toggleAttribute('hidden', !list.some((t) => t.local)); cam.toggleAttribute('hidden', !list.some((t) => t.local));
    joinCall.toggleAttribute('hidden', !call || list.some((t) => t.local));
  };
  const tileFor = (id: string) => {
    let t = tileEls.get(id);
    if (!t) {
      const video = el('video', { autoplay: '', playsinline: '', muted: '' }) as HTMLVideoElement;
      video.muted = true; // the sound of other people comes through their audio elements, not through the faces
      const label = el('div', { class: 'who' }, '');
      const box = el('div', { class: 'tile', 'data-testid': 'call-tile' }, video, label);
      t = { box, video, label };
      tileEls.set(id, t);
    }
    return t;
  };
  const callEvents = {
    tiles: showTiles,
    movie(shared: { title: string } | null) {
      stage.toggleAttribute('hidden', !shared);
      stageTitle.textContent = shared ? shared.title : '';
      if (!shared) cue.textContent = '';
    },
    cue(text: string | null) { cue.textContent = text ?? ''; },
    status(text: string) { callStatus.textContent = text; },
    attach(id: string) { return tileFor(id).video; }
  };
  joinCall.addEventListener('click', () => { joinCall.setAttribute('disabled', ''); void call?.join().finally(() => joinCall.removeAttribute('disabled')); });
  leaveCall.addEventListener('click', () => { void call?.leaveCall(); });
  mic.addEventListener('click', () => { micOff = !micOff; mic.textContent = micOff ? 'Unmute' : 'Mute'; void call?.setMuted(micOff); });
  cam.addEventListener('click', () => { camOff = !camOff; cam.textContent = camOff ? 'Camera on' : 'Camera off'; void call?.setCameraOff(camOff); });
  window.addEventListener('pagehide', () => call?.stop());

  const events = {
    members(list: Member[], roomName: string) {
      title.textContent = roomName || 'Room';
      clear(members);
      for (const m of list) {
        members.append(el('li', { class: m.present ? '' : 'away', 'data-testid': 'member' },
          m.name, m.host ? el('span', { class: 'tag' }, 'host') : '', m.id === room?.myId ? el('span', { class: 'tag' }, 'you') : '', m.present ? '' : el('span', { class: 'tag' }, 'away')));
      }
      members.setAttribute('data-count', String(list.filter((m) => m.present).length));
    },
    chat(from: Member | null, text: string) { line(nameOf(from), text); },
    react(from: Member | null, emoji: string) { fly(emoji); notice.textContent = ''; void from; },
    callMoved() { void call?.follow(); },
    message(from: Member | null, type: number, body: Uint8Array) { call?.onRoomMessage(from, type, body); },
    notice(text: string) { notice.textContent = text; },
    closed(reason: string) {
      call?.stop(); // removed, or the party is over: the camera and the microphone must not stay on
      show(reason === 'left' ? 'You left the room. You can close this page.' : `The room is closed for you: ${reason}`, reason === 'left' ? 'info' : 'error');
      if (input.value && reason !== 'left') {
        input.readOnly = true;
        input.setAttribute('aria-label', 'Unsent message');
        root.querySelector('main')?.append(el('p', {}, 'Copy your unsent message before rejoining.'), input);
      }
    }
  };

  return {
    events,
    attach(r: GuestRoom) { room = r; },
    /** Connect to the room's call server, if the relay has one; the page works without. */
    async startCall(r: GuestRoom, myName: string) {
      const c = new GuestCall(r, myName, callEvents, stage);
      call = c;
      try {
        if (!(await c.start())) { call = null; return; }
      } catch (e) { callStatus.textContent = `The call server could not be reached (${(e as Error).message}).`; call = null; return; }
      joinCall.removeAttribute('hidden');
    },
    start() {
      clear(root);
      stage.append(stageTitle, cue);
      root.append(el('div', { class: 'room' },
        el('header', {}, title, leave),
        notice, stage,
        el('section', { class: 'call' }, callStatus, el('div', { class: 'row' }, joinCall, mic, cam, leaveCall), tiles),
        el('div', { class: 'cols' },
          el('aside', {}, el('h2', {}, 'In the room'), members),
          el('section', { class: 'chat' }, el('h2', {}, 'Chat'), log, form, sendError, reactions)),
        floating));
    }
  };
}
