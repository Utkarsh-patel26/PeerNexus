# Installers and opening peernexus:// links

A release tag (`v*`) builds, on each system, an installer that carries its own Java runtime:

| System | File | Link and file registration |
|---|---|---|
| Linux | `.deb`, `.rpm` | the desktop entry names `peernexus://`, `magnet:` links and `.torrent` files (`linux/jpackage.desktop`); the CI job installs the `.deb` in a clean Ubuntu container and checks `--version` and that the system's desktop database maps `peernexus://` to the entry (`verify-deb.sh`) |
| Windows | `.msi` (per user, no admin rights) | the application writes the keys under `HKEY_CURRENT_USER\Software\Classes\peernexus` each time it starts (`UriSchemeRegistrar`; no administrator rights), so a link works after the first start; `windows/peernexus-uri-scheme.reg` does the same by hand |
| macOS (Apple silicon: `-arm64.dmg`, Intel: `-x86_64.dmg`; each bundles an mpv of its architecture) | `.dmg` (unsigned) | the app bundle's `Info.plist` names the scheme (`CFBundleURLTypes`, from `macos/Info.plist` through jpackage's resource dir), and the running application takes the link from the system's open-URL event |

`packaging/build-installer.sh <version>` builds the installer for the system it runs on from `target/peernexus.jar`
(the installer carries the built interface in a `ui` folder next to the program). The installers are **not code-signed**: Windows SmartScreen and
macOS Gatekeeper will warn on first start until you sign them with your own certificates.

## One running application

Opening a link while PeerNexus is already running does not start a second copy: the new start finds the running one
through `instance.lock` in the state folder (a loopback port and a random token only the current user can read) and
hands it the link, which then opens in the existing window. With nothing running the link is downloaded by the command
line (`peernexus get <link>`).

## Registering the link scheme by hand

| System | File | Install |
|---|---|---|
| Windows | `windows/peernexus-uri-scheme.reg` | Edit the path to `PeerNexus.exe`, then `reg import peernexus-uri-scheme.reg` (current user, no admin rights) |
| Linux (jar only, no installer) | `linux/peernexus.desktop` | Copy to `~/.local/share/applications/`, then `update-desktop-database ~/.local/share/applications` |
| macOS | `macos/Info.plist` | Already in the `.dmg`'s app. For another build, put this file in jpackage's `--resource-dir`; its `DEPLOY_` words are filled in by jpackage |

A link can always be pasted into the application (Open Link) or given to `peernexus get`.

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
