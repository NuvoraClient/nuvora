# Release Nuvora

The current target is `v0.2.0-beta.3` with Android version code `4`. Preserve the published tags and Android signing identity. See [current progress](../PROGRESS.md#resume-here) and the [release notes and upgrade guide](beta.md).

## Publish a beta

Complete the [one-time setup](#maintainer-setup) before the first run. Each release takes one manual start and one publication approval.

1. Merge the reviewed changes into `main`. **Verify Nuvora** runs on pushes and pull requests. The release uses the push result for the exact commit selected when you start the workflow.
2. Open **Actions → [Release](https://github.com/NuvoraClient/nuvora/actions/workflows/release.yml) → Run workflow** and select `main`. The workflow reads the version from the repository. It waits up to 30 minutes for pending CI and rejects missing, failed or mismatched runs. Fix failed CI or rerun it before trying again.
3. Review the version, commit, image scans and signed `beta-apk` in the run. For beta 3, [check the signed upgrade](#check-the-signed-upgrade) before approval. Approve **beta-publication** once to create the tag, publish the GitHub prerelease and publish both server architectures. Reject the deployment to stop here. Signing has already happened and the signed APK is available to people who can download workflow artifacts.
4. Check the final job result. It pulls the versioned images anonymously, downloads the public release files, verifies their checksums and then updates the `beta` alias. Follow the [recovery notes](#recovery) if it fails.

The workflow builds the release APK and runs release lint. Both native Linux builds test startup, proxy playback, revocation, restart and restore. Grype blocks High and Critical findings. The run retains separate scan reports, SPDX inventories, notices and image archives. The signing job receives only the unsigned APK and has no repository checkout. Publication rechecks the certificate, APK, deployment package, image architectures and commit before publishing.

### Check the signed upgrade

Use a test device with the published beta 2 app and a sample library. Verify the APK from the signing job against the trusted certificate fingerprint, then run `adb install -r Nuvora-0.2.0-beta.3.apk`. Check that profiles, settings and resume positions survive. The debug app uses a separate package and cannot verify this upgrade.

## During development

- Review changes for credentials and private data. Check the MIT license, dependency notices, [security boundaries](../SECURITY.md), setup and backup handling. Keep logs, credentials and signing files outside Git.
- Keep package.json, package-lock.json, OpenAPI, Android versionName, the Android user agent, release notes and packaged image examples in step. Increment versionCode for each replacement. Run `bash infrastructure/check-version.sh` and confirm the version code in the release APK. Keep the application ID and signing identity stable.
- Run the applicable checks before merging. See [development](../README.md#local-development), [performance](performance.md) and [SHIELD suites](platforms.md#android-tv-hardware-test). Exercise TV focus and navigation for interface changes, upgrade for persistence changes, family for access changes, and extended playback for stability risks. Record device, software version, results and limitations. Use generated fixtures for screenshots. Hardware regression and the two-hour soak are development tools. Dispatching a release does not require repeating them.
- For deployment changes, check a clean Compose install and playback over the intended LAN origin. Use `bash infrastructure/check-image.sh IMAGE` with FFmpeg, OpenSSL and Docker or set `CONTAINER_ENGINE=podman`. Set `PREVIOUS_IMAGE` to a trusted image for a populated upgrade and rollback rehearsal. Use disposable storage. Check [limitations](beta.md#limitations-and-recovery) for hardware and service coverage.

### Server SQLite package

Alpine 3.24 links Node.js 24 to SQLite, even when Nuvora Server uses PostgreSQL. The release image temporarily builds `sqlite-libs` from a [pinned 3.55 maintenance snapshot](https://github.com/sqlite/sqlite/commit/aed5a1e0714c5042478f2a52674362bc219bb75f) with FTS5 disabled. The two High findings affect FTS5 ([CVE-2026-154739](https://access.redhat.com/security/cve/cve-2026-154739), [CVE-2026-154740](https://access.redhat.com/security/cve/cve-2026-154740)). The build verifies the source archive checksum. Only the local package install accepts an unsigned package, with networking disabled. Repository downloads retain signature verification.

Before each release, check Alpine’s [SQLite package](https://pkgs.alpinelinux.org/package/v3.24/main/aarch64/sqlite-libs) and [security database](https://secdb.alpinelinux.org/v3.24/main.json) for updates. The pinned library needs separate maintenance. When both architectures have a patched distribution package, remove the custom stage and local install, replace the FTS5 absence test with a check for the patched version and verify both native images. Keep the High cutoff and review the SPDX inventories.

## Maintainer setup

Use the GitHub website for the following settings. The hosted runner uses its own workflow token. No personal access token or local GitHub CLI login is required.

### 1. Configure main and the approval

If you used the previous tag-based setup, keep both environments and their existing credentials. No key rotation is needed.

1. Protect `main` against untrusted changes. Require the **Verify Nuvora** jobs on pull requests and review workflow changes carefully. Code merged to `main` can request access to the signing environment.
2. In [Settings → Environments](https://github.com/NuvoraClient/nuvora/settings/environments), configure `beta-signing` and `beta-publication`. In **both**, choose **Selected branches and tags**, add a **Branch** rule for exactly `main` and remove every other pattern, including the old tag rule. Keep administrator bypass disabled.
3. Once the branch restrictions are saved, turn off **Required reviewers** for `beta-signing`. Keep **Required reviewers** on `beta-publication` and add `NuvoraClient`. Leave **Prevent self-review** unchecked for the sole maintainer. The workflow checks both environments before building.
4. Under **Settings → Rules → Rulesets**, keep the `v*-beta.*` protections against tag updates and deletions. The release job must be able to create a new tag with its workflow token. If the old **Restrict creations** rule permits only administrators, allow the release workflow to create these tags or disable that creation rule for this pattern. A tag push no longer starts Release. Never move a published tag.

See GitHub's [environment settings](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments) and [ruleset controls](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets). If the signing credentials and fingerprint are already configured, continue to [Publish a beta](#publish-a-beta).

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

## Recovery

After a workflow fix, start a new **Release** run on `main` once the updated commit passes CI. Rerunning the previous attempt uses its original commit.

- **Build or scan failed** — Inspect the failed job and the `grype-amd64` and `grype-arm64` reports. Both architecture jobs finish independently. Fix the issue on `main` and start Release again after CI passes.
- **Registry reports `unknown blob`** — The workflow retries the affected upload after 5, 10 and 20 seconds. If an architecture upload still fails before the Git tag and versioned image exist, choose **Re-run failed jobs** to reuse the signed APK and image archives. If a tag or version exists, inspect the partial release before taking further action.
- **Package is private** — When first publishing, GitHub may create a private package. Make the reviewed server package public, then rerun the failed job if no release tag or versioned image was created.
- **Tag or version already exists** — Stop and inspect the tag, registry and GitHub release. The workflow rejects existing versions. Use a new version and Android versionCode for a replacement. Restore an earlier deployment using the [rollback guide](deployment.md).
- **Download check failed** — The prerelease may already be visible. Check anonymous access to the package and release assets and compare `SHA256SUMS`. Investigate before promoting the version. A failed download check leaves the previous `beta` alias in place.
