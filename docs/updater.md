# The updater

The desktop app can look for a newer version of itself. It is **off by default**: nothing is asked of GitHub until the person turns on
*Settings → Updates → Check for updates* (the config key `checkForUpdates`). With it on, the app asks, at start, for
`https://github.com/Utkarsh-patel26/PeerNexus/releases/latest/download/latest.json`, and when a newer version is listed it downloads the
package, **checks its signature against the public key built into the app** (`plugins.updater.pubkey` in `src-tauri/tauri.conf.json`), installs
it and restarts. A package whose signature does not match is refused; a failure is written to `engine.log` in the app's data folder and nothing else happens.

## The key

The key pair was made with `tauri signer generate` and has no password. The **public** key is in `tauri.conf.json`. The **private** key is not in
the repository and never was; it lives on the maintainer's computer and in the repository's secrets.

### What you add (once)

In the repository on GitHub: **Settings → Secrets and variables → Actions → New repository secret**

| Name | Value |
|---|---|
| `TAURI_SIGNING_PRIVATE_KEY` | the whole content of the file `updater.key` (kept in `C:\Users\<you>\.peernexus-keys\`, two lines of text) |
| `TAURI_SIGNING_PRIVATE_KEY_PASSWORD` | leave it out: the key has no password |

Without the secret the release still builds; it only has no update packages and no `latest.json`, and an installed app that asks for updates is told
"nothing newer". With it, `release.yml` attaches the signed packages (`*-setup.exe`, `*.AppImage`, `*.app.tar.gz` with their `.sig`) and `latest.json`.

A draft release (a manual run) never attaches `latest.json`, so no installed app can be offered a draft.

## The test

* `scripts/updater/test_make_manifest.py` — the manifest lists every platform with its signature and its URL, and nothing when there is no signature.
* `SettingsPresenterTest`, `ConfigTest` — the key `checkForUpdates` is read, saved, defaults to off.
* `PEERNEXUS_UPDATE_URL` points a start of the app at another manifest, for trying a release candidate against the next one; the signature is still checked.
