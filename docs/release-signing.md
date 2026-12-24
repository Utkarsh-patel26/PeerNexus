# PeerNexus release signing and verification

**Real signing is pending.** This is a proposed operator procedure for desktop installers, updater packages and downloadable release assets. No production key, certificate, notarization or signed distribution has been validated here. A green packaging job alone does not establish a signed release.

## Choose the build lane first

| Lane | Inputs and outputs | Allowed use |
| --- | --- | --- |
| Unsigned development | Disposable checkout, no signing credentials, updater artifact generation disabled, no release manifest. Label the output directory and artifact record `UNSIGNED-DEVELOPMENT`. | Internal testing in isolated profiles. Stop if OS trust checks block launch. |
| Signed candidate | Reviewed commit, approved version, isolated native builders, restricted signing services. Keep all outputs in private staging. | Verification only until every required check below passes. |
| Verified release | The exact staged bytes with platform verification records, updater evidence and authenticated checksums. | Eligible for separate release approval. Never rebuild between verification and distribution. |

The [installer recipe](../.github/workflows/installers.yml) uses Tauri 2, GraalVM Community 21, Node 22, Python 3.12 and Rust. The [dry run](../.github/workflows/installers-dry-run.yml) supplies a development version. Use the build steps as a reference. Exclude any smoke step that clears quarantine or overrides OS policy. Do not run the [publishing workflow](../.github/workflows/release.yml) to test signing.

**Current automation gaps.** The installer recipe conditionally requests updater artifacts. Its reusable workflow declares no signing secrets and the release caller passes none. The release job tolerates a failed manifest generator and produces an unsigned checksum file. A draft omits `latest.json`. The procedure below requires a separate protected build and verification path until those gaps are addressed. See [GitHub reusable workflow secrets](https://docs.github.com/en/actions/how-tos/reuse-automations/reuse-workflows).

## Prepare a candidate

1. Start from a clean disposable checkout of the approved commit on each platform. Record `git rev-parse HEAD`, the release version, tag, runner image, architecture, exact tool versions, lockfile hashes, dependency digests, relay configuration identifier and UTC time. Use the same stable numeric version (for example `1.2.3`) throughout. Keep prereleases off the stable update endpoint.
2. Use the same reviewed inputs on all builders. Resolve and pin the Tauri CLI 2 patch version in advance. Run the normal release tests. Follow the installer recipe through UI build, Maven compilation, release configuration, native engines and pinned mpv/FFmpeg staging. Include both engine variants on x86-64 and the fast engine on Apple silicon. Verify third-party tool digests before bundling. Preserve vendor signatures.
3. Start with fresh output folders. For development, remove all signing variables from the job, disable access to signing services and use `bundle.createUpdaterArtifacts: false`. Reject unexpected updater signatures or manifests. An ad hoc local macOS signature does not identify a release publisher.
4. For a signed candidate, grant only the approved job access to each identity. Use separate platform, updater and release-manifest keys. Prefer non-exportable keys or a managed signing service. Inject secrets only into the step that needs them, after dependency installation. Use a temporary keychain or owner-only secret mount outside the checkout. Disable command tracing and environment dumps. Never include private keys, passwords, recovery material or tokens in CLI arguments, source, logs, caches or artifacts. Do not expose signing credentials to pull-request code. Keep an access-controlled recovery copy and test recovery separately.
5. Save a non-secret Tauri config overlay outside the checkout. Use the recipe's numeric version and `bundle.externalBin` list, add the platform settings below and enable `bundle.createUpdaterArtifacts` for signed updater builds. Run the pinned CLI from the repository root, using the correct bundle set for the native runner.

```sh
# POSIX shell, including Git Bash on Windows. Use reviewed absolute paths.
set -eu
: "${TAURI_CLI:?}" "${CANDIDATE_CONFIG:?}" "${BUNDLES:?}"
"$TAURI_CLI" build --config "$CANDIDATE_CONFIG" --bundles "$BUNDLES"
```

Use `nsis,msi` on Windows x64, `dmg` on each Mac architecture and `deb,rpm,appimage` on Linux x64. Collect from `src-tauri/target/release/bundle`. Use the installer's architecture suffixes for both Mac archives and matching sidecars. Do not let one architecture overwrite another.

## Verify platform identity before accepting updater bytes

### Windows x64

Use a trusted Authenticode code-signing certificate. Configure [Tauri Windows signing](https://v2.tauri.app/distribute/sign/windows/) through `bundle.windows.signCommand` with an approved hardware-backed provider or a protected signing wrapper. The wrapper receives the file path as `%1`. For a certificate available via the current user's Windows certificate provider, the following PowerShell shows the wrapper operations. Supply the reviewed certificate thumbprint and provider-approved RFC 3161 endpoint through non-secret job settings.

```powershell
param([Parameter(Mandatory)][string]$Path)
$ErrorActionPreference = 'Stop'
if (!$env:SIGNER_THUMBPRINT -or !$env:TIMESTAMP_URL) { throw 'Missing signing identity or timestamp service' }
signtool.exe sign /sha1 $env:SIGNER_THUMBPRINT /fd SHA256 /tr $env:TIMESTAMP_URL /td SHA256 $Path
if ($LASTEXITCODE -ne 0) { throw 'Signing or timestamp failed' }
```

Sign the PeerNexus engines before embedding them and the desktop executable before bundling. Ensure both final NSIS and MSI outputs are signed and timestamped. On a clean verification host, run the following for every first-party binary and installer. Inspect the publisher, chain, timestamps and expected certificate fingerprint against the independently approved identity. The `/sha1` argument selects the certificate by thumbprint. The file and timestamp digests use SHA-256. See [Microsoft SignTool](https://learn.microsoft.com/en-us/windows/win32/seccrypto/signtool).

```powershell
signtool.exe verify /pa /all /v /tw $Path
if ($LASTEXITCODE -ne 0) { throw 'Signature verification failed' }
$sig = Get-AuthenticodeSignature -LiteralPath $Path
if (!$env:SIGNER_THUMBPRINT -or $sig.Status -ne 'Valid' -or
    $sig.SignerCertificate.Thumbprint -ne $env:SIGNER_THUMBPRINT -or
    !$sig.TimeStamperCertificate) { throw 'Unexpected signer or missing timestamp' }
```

### macOS arm64 and x86-64

On each matching Mac runner, provide a Developer ID Application identity in a temporary keychain via `APPLE_SIGNING_IDENTITY`. Configure the protected notarization job with `APPLE_API_ISSUER`, `APPLE_API_KEY` and the mounted `APPLE_API_KEY_PATH`. Follow [Tauri macOS signing](https://v2.tauri.app/distribute/sign/macos/) and [Apple notarization](https://developer.apple.com/documentation/security/customizing-the-notarization-workflow). Sign nested tools and libraries from the inside out, then the outer app with hardened runtime, secure timestamp and reviewed entitlements. Require notarization acceptance and a stapled app before making the updater archive. Sign the DMG, submit the final DMG for notarization and staple it. If the bundler has already completed a step, verify its evidence before proceeding.

```sh
set -eu
: "${APP:?}" "${DMG:?}" "${APPLE_SIGNING_IDENTITY:?}" "${NOTARY_PROFILE:?}"
codesign --verify --deep --strict --verbose=2 "$APP"
codesign -dv --verbose=4 "$APP"
xcrun stapler validate "$APP"
spctl --assess --type execute --verbose=4 "$APP"
# For a newly built DMG awaiting its own signature and ticket
codesign --timestamp --sign "$APPLE_SIGNING_IDENTITY" "$DMG"
xcrun notarytool submit "$DMG" --keychain-profile "$NOTARY_PROFILE" --wait
```

Stop unless the submission reports **Accepted**. Record its ID. Use a pre-provisioned ephemeral Keychain profile for `NOTARY_PROFILE`. Run `xcrun stapler staple "$DMG"`, `xcrun stapler validate "$DMG"`, `codesign --verify --verbose=2 "$DMG"` and `spctl --assess --type open --context context:primary-signature --verbose=4 "$DMG"`. Verify the extracted app from each archive and the mounted image on a clean host. Compare Team ID, Developer ID, identifier `dev.peernexus.app`, architecture and version to the release record. Keep quarantine and Gatekeeper enabled. Never use recursive signing to hide a nested signature failure.

### Linux and portable assets

Cover the DEB, RPM, AppImage, JAR, SBOMs and every other downloadable file with the signed checksum list below. The AppImage also needs the updater signature. Describe the JAR and packages as covered by a signed manifest unless they have separate verified native signatures. For a package repository, require its usual repository metadata and package signing checks as well. Run install and upgrade tests only on disposable systems with normal trust checks enabled.

## Verify all four updater targets

Use the public key pinned by the **previous trusted release** in [tauri.conf.json](../src-tauri/tauri.conf.json). Check that the candidate uses the approved key. Supply `TAURI_SIGNING_PRIVATE_KEY` to the protected Tauri build as a mounted key path and `TAURI_SIGNING_PRIVATE_KEY_PASSWORD` from a secret manager when applicable. Never generate a replacement on an ordinary build. See [Tauri updater signing](https://v2.tauri.app/plugin/updater/) and the [project updater notes](updater.md).

Stage each final package with its exact `.sig` neighbor. Recreate signatures after any change to package bytes. Keep one package per platform in a fresh flat staging directory.

| Manifest key | Final package |
| --- | --- |
| `windows-x86_64` | Authenticode-signed `*-setup.exe` |
| `linux-x86_64` | `*.AppImage` |
| `darwin-aarch64` | `*_aarch64-apple-darwin.app.tar.gz` |
| `darwin-x86_64` | `*_x86_64-apple-darwin.app.tar.gz` |

From the repository root export `STAGE` as the absolute staging path and `VERSION` to the approved numeric version. Run these commands in a shell that stops on failure.

```sh
set -eu
: "${STAGE:?}" "${VERSION:?}"
test ! -e "$STAGE/latest.json"
python scripts/updater/test_make_manifest.py
python scripts/updater/make-manifest.py "$STAGE" "$VERSION" "v$VERSION"
test -s "$STAGE/latest.json"
```

The generator can succeed with missing targets. Check its output independently. The following Python 3 check validates the mapping and exact signature text. It does **not** authenticate the signatures.

```python
import json, os, re
from pathlib import Path

stage, version = Path(os.environ["STAGE"]), os.environ["VERSION"]
if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version):
    raise SystemExit("Expected stable version")
manifest = json.loads((stage / "latest.json").read_text(encoding="utf-8"))
targets = {
    "windows-x86_64": "*-setup.exe",
    "linux-x86_64": "*.AppImage",
    "darwin-aarch64": "*_aarch64-apple-darwin.app.tar.gz",
    "darwin-x86_64": "*_x86_64-apple-darwin.app.tar.gz",
}
if manifest["version"] != version or set(manifest["platforms"]) != set(targets):
    raise SystemExit("Unexpected version or platforms")
base = f"https://github.com/Utkarsh-patel26/PeerNexus/releases/download/v{version}/"
for key, pattern in targets.items():
    package, = stage.glob(pattern)
    if package.is_symlink() or not package.is_file() or not package.stat().st_size:
        raise SystemExit(f"Invalid package for {key}")
    sig = (stage / (package.name + ".sig")).read_text(encoding="utf-8").strip()
    entry = manifest["platforms"][key]
    if not sig or entry["signature"] != sig or entry["url"] != base + package.name:
        raise SystemExit(f"Incorrect manifest entry for {key}")
print("All four entries match staging")
```

On an isolated host for each target, use the previous trusted app with a private test copy of the manifest, identical signature fields and HTTPS staging URLs. Set `PEERNEXUS_UPDATE_URL` for that process only and enable update checks in the disposable profile. Confirm a modified package and a mismatched signature are refused without replacing the installed version. Then confirm the exact candidate installs, restarts and reports the expected version. Record each result. Never distribute the test manifest. If the current signing key may be compromised, halt automatic updates and use an independently authenticated recovery channel.

## Authenticate the complete asset set

Put only final approved regular files into a clean, flat staging folder. Include the verified production manifest, updater signatures, installers, JAR and SBOMs. Reject links, subdirectories, extra files, missing assets and unsafe names. On a trusted GNU/Linux signer use a dedicated release key through a protected GnuPG agent. `RELEASE_FPR` is the approved full fingerprint. Keep the public verification keyring separate from the download.

```sh
set -eu
cd "${STAGE:?}"
test ! -e SHA256SUMS
test ! -e SHA256SUMS.asc
export LC_ALL=C
sha256sum -- * > SHA256SUMS
gpg --batch --local-user "${RELEASE_FPR:?}" --armor --detach-sign --output SHA256SUMS.asc SHA256SUMS
```

On an independent clean verifier, use an absolute path to a keyring containing only the independently authenticated, current release key. Check its full fingerprint and revocation status before use. Verify the signature before reading paths from the list. Compare the file inventory to the approved list including both checksum files. See [GnuPG detached signatures](https://www.gnupg.org/documentation/manuals/gnupg/Operational-GPG-Commands.html) and [gpgv verification](https://www.gnupg.org/documentation/manuals/gnupg/gpgv.html).

```sh
set -eu
cd "${STAGE:?}"
gpgv --keyring "${RELEASE_KEYRING:?}" SHA256SUMS.asc SHA256SUMS
sha256sum --check --strict SHA256SUMS
```

Record the commit, tag, artifact digests, platform identities, signing timestamps, notarization IDs, test logs, reviewer and decision in the release record. Remove temporary credentials and destroy disposable runners. If any check fails, isolate the candidate and keep the last verified release available. For suspected exposure, suspend signing, revoke affected credentials, investigate and document recovery before rebuilding. Do not silently switch updater keys. Existing clients need a verified transition path. No publication or trust-store modification is part of this procedure.
