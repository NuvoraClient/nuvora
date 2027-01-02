# Release Nuvora

Qualify [Server beta 6](releases/server.md) with its Dashboard and [Android beta 5](releases/android.md) build 6 independently. Check the [qualification results](release-audit.md) before selecting a target. Preserve published files, the signing identity, the `updates` branch and the catalog key pair. Branch verification runs without signing or publishing. A successful run on the eventual `main` commit is required separately.

## Publish a beta

Complete [maintainer setup](#maintainer-setup), including the [Android catalog](#4-bootstrap-the-android-catalog) before shipping an updater APK. Merge reviewed changes to `main`. Open **Actions → [Release](https://github.com/NuvoraClient/nuvora/actions/workflows/release.yml) → Run workflow** on `main` and select a target.

| Target | Output | Promotion |
| --- | --- | --- |
| `server` | `server-v<version>`, Linux amd64 and arm64 images, Compose and env examples, licenses, notices, inventories and checksums | After anonymous pulls and release download checks, advance the GHCR `beta` or `stable` alias. Operators [deploy a pinned version](deployment.md#backups-and-upgrades) themselves. |
| `android` | `android-v<version>`, one signed APK for phone, tablet and TV, certificate details, licenses and checksums | Verify public bytes, append the release to the signed catalog and update the `updates` branch with the expected file SHA. Compatible devices discover it without a server change. |
| `combined` | Both components from the same commit, each with its own version and tag | Publish the server first, then Android. Each promotion stands independently. |

1. **Verify Nuvora** must have a successful push run for the exact dispatched commit. Release waits up to 30 minutes for pending verification. Preflight rejects existing component tags. Android additionally verifies the existing catalog, build number and protocol.
2. Review the versions and commit. Both native server jobs exercise setup, beta 4 and beta 5 upgrades, rollback and re-upgrade, proxy playback, revocation, dump restore, private providers, scheduled retry and signed SMB. Grype checks the image and Cargo inventory separately, blocking High and Critical findings. Review both reports on each architecture. Android runs release lint and packaging when selected. The checkout-free `beta-signing` job receives the unsigned APK and produces `beta-apk`. Anyone with access to workflow artifacts may be able to download the signed build.
3. [Check the signed upgrade](#check-the-signed-upgrade) when publishing Android. Approve **beta-publication** once to publish the selected artifacts or reject to stop before publication. Publication rechecks the selected artifacts and commit.
4. Verify the run, tags, checksums, public downloads and applicable promotions. Check the signed list from an earlier updater installation. Follow [recovery](#recovery) for partial failures.

### Check the signed upgrade

For build 6, start with signed beta 4 (build 5) and a sample library. Check the trusted signing fingerprint and use `adb install -r Nuvora-0.2.0-beta.5.apk`. Verify profiles, preferences and resume positions survive. Beta 3 and older require a manual upgrade. Confirm **Settings → System → Updates** opens. After catalog promotion exercise the in-app flow on a TV and touch device, including Later, a Dashboard reminder, denial and retry of install permission, Android cancellation, successful confirmation and the new build report after relaunch. Also test an incompatible server, unavailable GitHub and Offline mode. Debug APKs have a separate identity.

## During development

- For Server, update the workspace version in `Cargo.toml` and regenerate `Cargo.lock`. Also update `package.json`, both version entries in `package-lock.json`, `core/releases.ts`, `.env.example` and [server notes](releases/server.md). Run `bash infrastructure/check-version.sh check server`. Server, Dashboard and web always ship together.
- For Android, update Gradle `versionName`, increment `versionCode` beyond every distributed build, and edit [Android notes](releases/android.md). The first paragraph after the heading appears on devices (maximum 2,048 characters). Run `bash infrastructure/check-version.sh check android`. Keep the application ID and signing identity stable. Use a plain semantic version for stable releases or append `-beta.N` for betas.
- Keep the Connect protocol unchanged for compatible fixes. For a breaking change assign a distinct protocol, test supported pairs and update the server rules before offering the client. The device filters the signed catalog by protocol, build floor, minimum Android API and channel. Keep older compatible releases in the catalog.
- Review credentials, MIT license, dependency notices, [security](../SECURITY.md), setup and backups. Run the [development checks](../README.md#local-development), [performance checks](performance.md) and [SHIELD suites](platforms.md#android-tv-hardware-test) relevant to the change. Record results and limitations. Use generated fixtures for screenshots.
- For deployment changes, check a clean Compose install and playback over the intended LAN origin. Use `bash infrastructure/check-image.sh IMAGE` with FFmpeg, OpenSSL and Docker or set `CONTAINER_ENGINE=podman`. Set `PREVIOUS_IMAGE` to a trusted image for a populated upgrade and rollback rehearsal. Use disposable storage.

### Verify the Rust image

The shared `.github/actions/server-image` action builds the production Dockerfile on native Linux amd64 and arm64. It rejects Node, Java, SQLite and an unexpected runtime user. The upgrade fixture uses the published beta 4 and beta 5 manifest digests. The test client runs in its own disposable container. Compare both the SPDX runtime inventory and the CycloneDX target package inventory. The latter can include Rust build dependencies. Publication compares the Cargo inventory and license file with the copies inside each approved image.

For a local rehearsal, follow the [migration guide](rust-migration.md). Review changes to the release base image, locked crates, Dashboard assets and required notices. Keep the previous release accessible and preserve the same PostgreSQL database, private media key and backup volume for rollback. Returning from schemas 52–65 to a schema 51 image requires the [offline catalog rollback](rust-migration.md#rollout-and-rollback) first.

## Maintainer setup

Use the GitHub website for the following settings. The hosted runner uses its own workflow token. No personal access token or local GitHub CLI login is required.

### 1. Configure main and the approval

If you used the previous tag-based setup, keep both environments and their existing credentials. No key rotation is needed.

1. Protect `main` against untrusted changes. Require the **Verify Nuvora** jobs on pull requests and review workflow changes carefully. Code merged to `main` can request access to the signing environment.
2. In [Settings → Environments](https://github.com/NuvoraClient/nuvora/settings/environments), configure `beta-signing` and `beta-publication`. In **both**, choose **Selected branches and tags**, add a **Branch** rule for exactly `main` and remove every other pattern, including the old tag rule. Keep administrator bypass disabled.
3. Once the branch restrictions are saved, turn off **Required reviewers** for `beta-signing`. Keep **Required reviewers** on `beta-publication` and add `NuvoraClient`. Leave **Prevent self-review** unchecked for the sole maintainer. The workflow checks both environments before building.
4. Under **Settings → Rules → Rulesets**, protect `android-v*` and `server-v*` and keep the original `v*-beta.*` protections against tag updates and deletions. The release job must be able to create a new tag with its workflow token. If the old **Restrict creations** rule permits only administrators, allow the release workflow to create these tags or disable that creation rule for this pattern. A tag push no longer starts Release. Never move a published tag.

See GitHub's [environment settings](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments) and [ruleset controls](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets). If the signing credentials and fingerprint are already configured, continue to [catalog setup](#4-bootstrap-the-android-catalog).

### 2. Generate the Android key yourself

Only do this once, on a private Linux computer with JDK 17. If you already have the release key for `io.github.nuvoraclient.nuvora`, keep using it. Future updates depend on the same signing identity. See [Android app signing](https://developer.android.com/studio/publish/app-signing).

The commands below refuse to reuse an existing directory. Run them in your own terminal. Enter two different strong passwords when prompted and save both in a password manager. Neither belongs in a command, chat or Git.

```bash
(
  set -euo pipefail
  umask 077
  mkdir -p "$HOME/.local/share/nuvora"
  mkdir "$HOME/.local/share/nuvora/signing"
  cd "$HOME/.local/share/nuvora/signing"
  keytool -genkeypair -storetype JKS -keystore release.jks -alias nuvora \
    -keyalg RSA -keysize 4096 -validity 14610 -dname "CN=Nuvora, O=NuvoraClient"
  keytool -exportcert -keystore release.jks -alias nuvora -file certificate.der
  sha256sum certificate.der | cut -d ' ' -f 1 > certificate.sha256
  base64 -w 0 release.jks > release.jks.b64
)
```

The final `keytool` prompt asks for the **store** password again. Keep an encrypted offline backup of `~/.local/share/nuvora/signing/release.jks`, the alias, both passwords and the public fingerprint. Verify you can restore the backup before the first release. If a command fails after creating the keystore, inspect the existing files before proceeding.

### 3. Enter credentials manually

In **Settings → Environments → beta-signing**, use **Add environment secret** for the four entries below. Keep these out of repository secrets, organization secrets and `beta-publication`.

| Signing environment secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Entire single line from `release.jks.b64` |
| `ANDROID_KEY_ALIAS` | `nuvora` |
| `ANDROID_STORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_PASSWORD` | Private key password |

Use **Add environment variable** in **both** environments to set `ANDROID_CERT_SHA256` to the same 64 lowercase hex characters from `certificate.sha256`. This public fingerprint allows publication to check the APK independently. Share the trusted fingerprint separately with testers.

Treat the Base64 file as a copy of the keystore. Use a private local editor to copy the value. Clear clipboard history and discard the temporary Base64 copy after entry. Keep the original keystore and backup.

### 4. Bootstrap the Android catalog

Do this once in a private Linux terminal at the reviewed checkout with OpenSSL and Node 24. Use a separate P-256 key. The example refuses to reuse a directory and writes outside the repository. Keep an encrypted offline backup of the private key. Never paste private material into chat, logs or Git.

```bash
(
  set -euo pipefail
  umask 077
  dir="$HOME/.local/share/nuvora/catalog"
  mkdir -p "$HOME/.local/share/nuvora"
  mkdir "$dir"
  openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$dir/private.pem"
  openssl pkcs8 -topk8 -nocrypt -in "$dir/private.pem" -outform DER | base64 -w0 > "$dir/private.b64"
  openssl pkey -pubout -in "$dir/private.pem" -outform DER | base64 -w0 > "$dir/public.b64"
  export NUVORA_CATALOG_PUBLIC_KEY="$(cat "$dir/public.b64")"
  export CATALOG_PRIVATE_KEY="$(cat "$dir/private.b64")"
  node infrastructure/update-catalog.ts init > "$dir/android.json"
)
```

1. In GitHub **Settings → Secrets and variables → Actions → Variables** set repository variable `NUVORA_CATALOG_PUBLIC_KEY` to the single line from `public.b64`. This is the public SPKI key embedded in release APKs.
2. In the protected **beta-publication** environment set secret `CATALOG_PRIVATE_KEY` to the single line from `private.b64` (PKCS#8). Treat this file as a private key. Clear the temporary copy and clipboard after securely backing up the key.
3. Create a public `updates` branch in `NuvoraClient/nuvora` with only the signed `android.json` at its root. Use an orphan branch in a clean scratch checkout. Protect against deletion and force pushes. Allow the approved workflow token to update that file. Verify anonymous access to [the catalog](https://raw.githubusercontent.com/NuvoraClient/nuvora/updates/android.json). Never reinitialize a live catalog.

The envelope contains Base64 payload bytes and a Base64 DER ECDSA signature over those bytes using SHA-256. Revision 1 is empty. The publisher appends to the verified list, increments the revision and signs the result. Public clients reject lower revisions. The Android keystore stays in the separate signing environment. Nuvora Server needs none of these credentials.

## Recovery

After a workflow fix, start a new **Release** run on `main` once the updated commit passes CI. Rerunning the previous attempt uses its original commit.

- **Build or scan failed** — Inspect the failed job and the `grype-amd64` and `grype-arm64` reports. Both architecture jobs finish independently. Fix the issue on `main` and start Release again after CI passes.
- **Registry reports `unknown blob`** — The workflow retries the affected upload after 5, 10 and 20 seconds. If an architecture upload still fails before the Git tag and versioned image exist, choose **Re-run failed jobs** to reuse the signed APK and image archives. If a tag or version exists, inspect the partial release before taking further action.
- **Package is private** — When first publishing, GitHub may create a private package. Make the reviewed server package public, then rerun the failed job if no release tag or versioned image was created.
- **Tag or version already exists** — Stop and inspect the tag, registry and GitHub release. The workflow rejects existing versions. Use a new version and Android versionCode for a replacement. Restore an earlier deployment using the [rollback guide](deployment.md).
- **Download check failed** — The prerelease may already be visible. Check anonymous access to the package and release assets and compare `SHA256SUMS`. Investigate before promoting the version. A failed download check leaves the previous `beta` alias in place.

- **Combined run partially published** — Inspect both components. If the server succeeded, dispatch Android alone after fixing the problem. Use fresh versions for any tags already reserved.
- **Catalog promotion failed** — Check the public APK, signing key configuration and branch permissions. Never overwrite a concurrent edit or reinitialize the list. If the new entry is absent, use a new Android version and higher build for a replacement. A failed promotion may leave the APK publicly downloadable without an in-app offer. Correct a bad release with a higher compatible build. The updater refuses downgrades.
