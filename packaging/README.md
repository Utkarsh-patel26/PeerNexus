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
  system's `mpv` instead (no pinned build for Linux);
* FFmpeg: where one is pinned in `ffmpeg-sources.txt` (Windows, Linux, macOS Intel). **Apple silicon has none bundled yet**:
  the app then finds an FFmpeg on the PATH (Homebrew) or in `PEERNEXUS_FFMPEG`; it is only needed to share a film that the
  browser cannot play itself;
* one running copy: starting the app again (or clicking a link) hands the link to the open one and brings its window forward;
* a tray icon: closing the window leaves the app running (downloads and seeding go on), the tray menu has Open and Quit.

`packaging/fetch-tools.sh src-tauri/tools` fetches mpv and FFmpeg for the system it runs on; `extract_member.py` takes the
program out of the archive. mpv and FFmpeg stay separate programs in their own folders (GPL): PeerNexus never links them.
The installers are **not code-signed** (a decision for this personal project, see below). Windows SmartScreen and macOS
Gatekeeper warn on first start.

## Installing the unsigned builds

* **Windows** (`.exe` NSIS or `.msi`): SmartScreen shows "Windows protected your PC". Click **More info**, then **Run anyway**.
* **macOS** (`.dmg`): drag PeerNexus to Applications. The first time, **right-click the app > Open > Open** (a double click
  only offers "Move to Bin"). If macOS says the app is damaged, remove the download quarantine mark and open it again:
  `xattr -dr com.apple.quarantine /Applications/PeerNexus.app`
* **Linux**: `sudo apt install ./peernexus_*.deb` (or `sudo dnf install ./peernexus-*.rpm`), or `chmod +x PeerNexus*.AppImage`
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
