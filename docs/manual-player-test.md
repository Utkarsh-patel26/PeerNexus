# Trying the player by hand on a real movie-sized file

What the automated tests cannot do: look at a picture, hear sound, and use a real movie. This takes about 30 minutes.
Write down what you see in the right-hand column of each table; a "no" is a bug report.

## What you need

- A computer with a screen (Windows, macOS or Linux).
- **mpv** (the main player): `winget install mpv` (Windows), `brew install mpv` (macOS), `sudo apt install mpv` (Linux).
  An installer made by the release workflow already carries mpv on Windows and on Apple-silicon Macs.
- A **movie-sized file** (1 GB or more is best) and a second computer, or a second copy of PeerNexus on the same one
  with another state folder, to be the sender. Good test files: one MKV with several audio tracks and subtitles, and
  one MP4 whose index is at the end (make one with `ffmpeg -i in.mkv -c copy -movflags -faststart out.mp4`).
- The jar: `mvn -B clean package -DskipTests`, then `java -jar target/jtorrent-gui.jar` (or an installed PeerNexus).

## 1. The sender

On the computer that has the movie:

```
java -jar target/jtorrent-gui.jar share --config sender.json "D:\movies\Movie.mkv"
```

It prints a `peernexus://s/...` link. Leave it running. (Give the sender its own `--config` and state folder if the
receiver runs on the same computer: the two must not share one `state/` folder.)

For a slow sender, limit its upload so that streaming is visible: add `"maxUploadKBps": 2000` to `sender.json`.

## 2. Command line: play while it downloads

On the receiving computer:

```
java -jar target/jtorrent-gui.jar play "<the link>"
```

| Step | What to check | Seen |
|---|---|---|
| 1 | "Fetching the file list..." then "The download ... goes on while it plays" and "Playing Movie.mkv with mpv". mpv's window opens after a few seconds, not after the whole download | |
| 2 | The picture and the sound start while `Downloaded` (see step 5) is still far below 100% | |
| 3 | Click far ahead in mpv's bar (about 70% of the movie). The console prints `Buffering N%`, the picture waits, then goes on from there; "Playing again" appears | |
| 4 | Back to the start: it plays at once (those pieces are already on disk) | |
| 5 | In another terminal: `curl -s localhost:8080/api/player` while `serve` runs, or watch the Files tab in the GUI: the pieces around the new position fill first | |
| 6 | Press Ctrl+C: PeerNexus stops, mpv closes, and the download state stays in `state/` | |

Then the same with the MP4 whose index is at the end: it must start within a few seconds even though the end of the
file is needed first (`Buffering` may show once at the start). If it hangs for minutes, that is bug number one to report.

Other forms: `play <40-hex hash>` for a download you already have, `play movie.torrent`, `play "D:\movies\Movie.mkv"`
(a local file), and `play "<link>" --file 2` for the second file of a multi-file share.

## 3. The desktop window

The JavaFX window is being replaced by a new interface, so it is not part of this test. The player itself (what you
check in steps 2, 4 and 5) is the same program under any interface.

## 4. Without mpv (the fallback)

Make mpv invisible to PeerNexus: rename it, or start PeerNexus from a terminal where it is not on the PATH, and make sure
`PEERNEXUS_MPV` is not set.

| File | Expected | Seen |
|---|---|---|
| an MP4 (H.264/AAC) or an MP3 | plays with the JavaFX player; the command prints "mpv was not found, so the built-in player is used" | |
| the MKV | **does not play** and says which format it is and how to install mpv (`apt install mpv`, `brew install mpv`, `winget install mpv`) | |
| `POST /api/player/audio` or `/subtitle` in the fallback | refused with "install mpv": JavaFX cannot choose tracks | |

## 5. Over REST (for a script)

With `serve` running (password in `config.json`):

```
curl -s -X POST localhost:8080/api/player/play -d '{"hash":"<hash>","file":0}'
curl -s localhost:8080/api/player          # state, positionMs, durationMs, buffering, downloaded, tracks
curl -s -X POST localhost:8080/api/player/seek -d '{"positionMs":3600000,"play":true}'
curl -s -X POST localhost:8080/api/player/pause
```

Check that `downloaded` grows and that after the seek `state` goes through `playing` with `buffering` true until the
data is there.

## What to look for in particular

- A seek far ahead when the sender is slow: the wait should be short (seconds, not the time to download everything in
  between).
- Audio and picture staying in step after a seek and at 2x.
- A movie with 5.1 sound: mpv decides how it is mixed; PeerNexus does not touch it.
