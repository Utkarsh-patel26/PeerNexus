# Opening peernexus:// links

A share link such as `peernexus://s/...` opens PeerNexus when the desktop knows which program handles the
`peernexus` scheme. Each file here is that registration for one system; the program receives the whole link as one
argument and runs `peernexus get <link>`.

| System | File | Install |
|---|---|---|
| Windows | `windows/peernexus-uri-scheme.reg` | Edit the path to `PeerNexus.exe`, then `reg import peernexus-uri-scheme.reg` (current user, no admin rights) |
| Linux | `linux/peernexus.desktop` | Copy to `~/.local/share/applications/`, then `update-desktop-database ~/.local/share/applications` |
| macOS | `macos/Info.plist.url-types.xml` | Add the keys to the app bundle's `Info.plist`; with `jpackage` put a copy of the plist with these keys in `--resource-dir` |

These are the registration pieces only. There is no installer pipeline in this repository yet; when one is built with
`jpackage`, it should install these files. Until then a link can always be pasted into the application, or given to
`peernexus get`.
