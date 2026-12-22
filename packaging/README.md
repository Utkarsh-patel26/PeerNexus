# Installers and opening links

A release tag (`v*`) builds, on each system, an installer made with Tauri: a window (the system's web view) around the
interface, with the native engine (`peernexus`, GraalVM) beside it as a sidecar. No Java is installed or needed.

| System | Files | What they register |
|---|---|---|
| Windows | `PeerNexus_<version>_x64-setup.exe` (NSIS, per user, no admin rights) and `.msi` | `peernexus://` and `magnet:` links and `.torrent` files |
| macOS (Apple silicon and Intel, one `.dmg` each) | `.dmg` (unsigned) | the same, in the app's `Info.plist` (`CFBundleURLTypes`, document types) |
| Linux | `.deb`, `.rpm`, `.AppImage` | the same, in the desktop entry (`x-scheme-handler/peernexus`, `x-scheme-handler/magnet`, `application/x-bittorrent`) |

What each carries (and what the build checks, `.github/workflows/installers.yml`):

* the engine (sidecar) and the interface (`ui` folder);
* mpv: Windows and macOS (pinned in `mpv-sources.txt`, checked against its sha256); the Linux packages depend on the
  system's `mpv` instead (no pinned build for Linux). The AppImage does not bundle one either: when mpv is missing the
  app shows the install message of `PlayerFactory` (apt install mpv ... or `PEERNEXUS_MPV`); why, and the sizes, are in
  `docs/native/installers.md`;
* FFmpeg: **built from source in CI, not downloaded**: `build-ffmpeg.sh` makes a minimal LGPL-2.1 program for each system
  (Windows x64, Linux x64, macOS Apple silicon and Intel) from the sources pinned, with their sha256, in
  `ffmpeg-build-sources.txt`, and `check-ffmpeg.sh` verifies it (no GPL or non-free part, and it turns the sample movie into
  a playable MP4). It has only what the watch party uses: the common demuxers and decoders, scaling, the MP4 muxer, AAC, the
  hardware H.264 encoders of the system (NVENC, Quick Sync, AMF, VideoToolbox) and OpenH264 as the software fallback. The
  build is cached by the hash of the script and the source list (`.github/actions/ffmpeg`), so a release does not rebuild
  it. Where the app has none it finds an FFmpeg on the PATH or in `PEERNEXUS_FFMPEG`; it is only needed to share a film that
  the browser cannot play itself;
* one running copy: starting the app again (or clicking a link) hands the link to the open one and brings its window forward;
* a tray icon: closing the window leaves the app running (downloads and seeding go on), the tray menu has Open and Quit.

Windows NSIS and MSI builds require both media programs. Build FFmpeg with
`bash packaging/build-ffmpeg.sh ffmpeg-out` in MSYS2 or restore the matching Windows
FFmpeg workflow artifact. Run `bash packaging/check-ffmpeg.sh ffmpeg-out/ffmpeg.exe`,
then `FFMPEG_DIR=ffmpeg-out bash packaging/fetch-tools.sh src-tauri/tools` from the repository root.
Keep the entire tools directory, including licenses and build information, in any staging copy.
The Windows Tauri beforeBundleCommand runs `node src-tauri/verify-media.mjs` even for
standalone bundling. It checks the required files and starts both executables to verify their versions.
The shell launches mpv and FFmpeg as separate processes. Quit PeerNexus from the tray
before restarting after an update so the engine picks up the new tool paths.
The installers are **not code-signed** (a decision for this personal project, see below). Windows SmartScreen and macOS
Gatekeeper warn on first start.

## Installing the unsigned builds

* **Windows** (`.exe` NSIS or `.msi`): SmartScreen shows "Windows protected your PC". Click **More info**, then **Run anyway**.
* **macOS** (`.dmg`): drag PeerNexus to Applications. The first time, **right-click the app > Open > Open** (a double click
  only offers "Move to Bin"). If macOS says the app is damaged, remove the download quarantine mark and open it again:
  `xattr -dr com.apple.quarantine /Applications/PeerNexus.app`
* **Linux**: `sudo apt install ./peernexus_*.deb` (or `sudo dnf install ./peernexus-*.rpm`), or `chmod +x PeerNexus*.AppImage`
  * The `.deb` pulls in `mpv` and `ffmpeg` (the player and the converter). Fedora's own repositories have neither, so the `.rpm` does not require them: downloading and sharing work without; to play while downloading enable [RPM Fusion](https://rpmfusion.org/Configuration) and run `sudo dnf install mpv ffmpeg`. (Found by the installer smoke test in a clean Fedora: a hard dependency made the package uninstallable there.)
  and run it. Nothing is signed there and nothing warns.

### Signing later (off now)

Nothing in CI signs today. When a certificate exists, add these repository secrets and the build signs by itself, as the
Tauri bundler reads them from the environment: Windows `TAURI_SIGNING_PRIVATE_KEY` (updater) or a certificate thumbprint in
`tauri.conf.json` under `bundle.windows.certificateThumbprint`; macOS `APPLE_CERTIFICATE`, `APPLE_CERTIFICATE_PASSWORD`,
`APPLE_SIGNING_IDENTITY`, `APPLE_ID`, `APPLE_PASSWORD`, `APPLE_TEAM_ID` (signing and notarisation). With none of them set the
bundler skips signing, which is what the dry run does.

## One running application

Opening a link while PeerNexus is already running does not start a second copy: the new start finds the running one
(the shell's single-instance check, and the engine's `instance.lock` in the state folder: a loopback port and a random
token only the current user can read) and hands it the link, which then shows in the open window. With nothing running
the link is downloaded by the command line (`peernexus get <link>`).

## Registering the link scheme by hand (a jar, or a build folder)

| System | File | Install |
|---|---|---|
| Windows | `windows/peernexus-uri-scheme.reg` | Edit the path to `PeerNexus.exe`, then `reg import peernexus-uri-scheme.reg` (current user, no admin rights) |
| Linux (no installer) | `linux/peernexus.desktop` | Copy to `~/.local/share/applications/`, then `update-desktop-database ~/.local/share/applications` |
| macOS | | Drag the app from the `.dmg`; Launch Services reads the schemes from the bundle |

A link can always be pasted into the application (Open Link) or given to `peernexus get`. (The Tauri bundles are the way to
install; the by-hand files are for running the jar.)

## Checking by hand that a click opens PeerNexus

**Windows** (after installing the `.msi` and starting PeerNexus once):

1. `reg query HKCU\Software\Classes\peernexus\shell\open\command /ve` prints `"...\PeerNexus.exe" get "%1"`.
2. Press Win+R, enter `peernexus://x` and Enter: PeerNexus opens (and says the link is not valid, which is right).
3. In a browser, open a page with a `peernexus://...` link and click it; the browser asks whether to open PeerNexus.

**macOS** (after dragging the app from the `.dmg` to Applications):

1. `plutil -p /Applications/PeerNexus.app/Contents/Info.plist | grep -A6 CFBundleURLTypes` lists `peernexus`.
2. `open "peernexus://x"` in Terminal: PeerNexus opens or comes to the front.
3. If macOS does not know the scheme yet, start the app once (Launch Services reads the bundle then) or run
   `/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f /Applications/PeerNexus.app`.
4. The app is unsigned: on first start open it with right-click > Open.

**Linux**: `xdg-open "peernexus://x"`, and `xdg-mime query default x-scheme-handler/peernexus` names the PeerNexus entry.
