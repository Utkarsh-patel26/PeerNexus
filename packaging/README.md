# Installers and opening peernexus:// links

A release tag (`v*`) builds, on each system, an installer that carries its own Java runtime:

| System | File | Link and file registration |
|---|---|---|
| Linux | `.deb`, `.rpm` | the desktop entry names `peernexus://`, `magnet:` links and `.torrent` files (`linux/jpackage.desktop`); the CI job installs the `.deb` in a clean Ubuntu container and checks `--version` and that the system's desktop database maps `peernexus://` to the entry (`verify-deb.sh`) |
| Windows | `.msi` (per user, no admin rights) | **the link scheme is not registered by the installer**; import `windows/peernexus-uri-scheme.reg` after editing the path (see below) |
| macOS | `.dmg` (unsigned) | **the link scheme is not registered by the installer**; add `macos/Info.plist.url-types.xml` to the app bundle's `Info.plist` |

`packaging/build-installer.sh <version>` builds the installer for the system it runs on from `target/jtorrent-gui.jar`
(the jar holds JavaFX for the system it was built on). The installers are **not code-signed**: Windows SmartScreen and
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
| macOS | `macos/Info.plist.url-types.xml` | Add the keys to the app bundle's `Info.plist`; with `jpackage` put a copy of the plist with these keys in `--resource-dir` |

A link can always be pasted into the application (Open Link) or given to `peernexus get`.
