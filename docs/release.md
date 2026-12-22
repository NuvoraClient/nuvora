# Goal 14 release checklist

The first target is `v0.2.0-beta.1`. [Install instructions](beta.md) describe the published package. Check [Progress](../PROGRESS.md#resume-here) for the actual qualification state. A green local run does not publish anything.

## Before creating a tag

1. Review the source and Git history for private material. Confirm the MIT grant, dependency notices and APK branding. Review the [security boundaries](../SECURITY.md), setup, PINs, account recovery, device revocation, provider exposure and backup key handling. Keep logs, credentials and signing files outside Git. Resolve high severity dependency or image findings before publishing.
2. Keep package.json, package-lock.json, OpenAPI version, Android client version, release notes and packaged image examples in step. Increment Android versionCode for each replacement. Keep the release ID and signing key stable.
3. Run `npm ci`, `npm run check`, `npm audit`, `npm run e2e`, `npm run test:android` and the Android Gradle debug tests, release assembly and both lint tasks. Run the server suite against disposable PostgreSQL 18. Check [performance](performance.md) and [SHIELD](platforms.md#android-tv-hardware-test). Record the candidate commit, device, OS, suite results, number of cycles, PSS range, failures and remaining limitations without private data.
4. Require the physical SHIELD checks before publication. Test the temporary APK with `npm run test:tv -- all`, `family`, `upgrade` and `soak` on an authorized TV. Inspect Home, search, guide scrolling, menu responsiveness and audio sync. Check TV focus, large text, light, dark and OLED themes, reduced motion and keyboard navigation. Capture release screenshots with fixture accounts only. Label phone and tablet results as simulated until hardware is verified.
5. On each supported server CPU, check clean startup, generated playback through the proxy, release of access, restart and restore. Run `bash infrastructure/check-image.sh IMAGE` with FFmpeg, OpenSSL and Docker. Set `CONTAINER_ENGINE=podman` for Podman. Set `PREVIOUS_IMAGE` to an existing trusted image for the populated upgrade and rollback rehearsal. The script creates a separate network and empty PostgreSQL instance and removes them on exit. Never use an operator database.
6. Rehearse a new installation with the packaged Compose file, playback through the LAN origin and any independently managed network path you claim to support. Review [known limitations](beta.md#limitations-and-recovery) including hardware and service coverage. Two-factor authentication, parental controls and other playback clients have separate milestones.

**Beta 1 exception.** For `v0.2.0-beta.1` at `687bcf6` only, the maintainer accepted the earlier two-hour SHIELD run together with the candidate regression, family and upgrade results. See the [candidate report](../PROGRESS.md#2026-12-22--beta-1-candidate-report) for the fixes since the soak, retries and remaining checks. Any other candidate requires its own soak.

## Maintainer setup

Use Git for source and tags. Use the GitHub website for approvals and manual secret entry. No GitHub CLI login is needed on your computer. The hosted runner uses its own workflow token to publish releases and packages.

### 1. Protect release tags and approvals

Do this before adding credentials to [NuvoraClient/nuvora](https://github.com/NuvoraClient/nuvora).

1. In **Settings → Rules → Rulesets**, create two active [tag rulesets](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/creating-rulesets-for-a-repository) targeting `v*-beta.*`. Restrict creation in the first ruleset and give the repository administrator role bypass permission for that rule only. Restrict updates and deletions in the second ruleset, with no bypass. Check that the release tag pattern is protected before pushing it.
2. Open [Settings → Environments](https://github.com/NuvoraClient/nuvora/settings/environments). Create `beta-signing` and `beta-publication`. In each, enable **Required reviewers** and add `NuvoraClient`. Leave **Prevent self-review** unchecked so the sole maintainer can approve each step. Disable **Allow administrators to bypass configured protection rules**. Save the rules.
3. For each environment choose **Selected branches and tags**. Add a **Tag** rule for `v*-beta.*` only. Remove any branch patterns. Review [GitHub's environment protections](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments) before entering any credentials. Stop if the repository cannot enforce these controls.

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

## Rehearse without publishing

**Verify Nuvora** runs the Android, server, Dashboard and PostgreSQL checks on branch pushes and pull requests. Push the candidate branch so GitHub records verification of the commit you want to build.

Once the reviewed workflow is on the default branch, open **Actions → Prepare public beta → Run workflow** and choose the candidate branch. [Manual runs](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow) never enter either protected environment. They need no signing credentials or release tag.

**Prepare public beta** checks the latest Verify Nuvora push run for the selected branch and exact commit. If verification is in progress, it waits up to 30 minutes. A missing run, unsuccessful result or API failure stops the build. A green pull request check alone does not qualify. If verification was canceled, rerun Verify Nuvora on the same commit, then retry the rehearsal. If you push a fix, start a new rehearsal for the new commit.

After verification succeeds, the workflow checks version consistency and the packaged Compose file, builds the unsigned Android APK and tests native Linux amd64 and arm64 server images. Each image gets playback, revocation, restart, restore, vulnerability scanning and SPDX inventory checks. Inspect the `unsigned`, `deployment`, `image-amd64` and `image-arm64` artifacts. The unsigned APK is for inspection only.

Both architecture jobs run to completion independently. In **Scan server image**, Grype prints the affected packages, versions and available fixes. The run also saves `grype-amd64` and `grype-arm64` reports when the scanner produces output, including on a failed severity check. A High or Critical finding on either architecture blocks release. Resolve the finding and run a new rehearsal on the updated commit. For local comparison, scan the final image with `grype IMAGE --fail-on high -o table` and check the scanner version and database date against CI.

## Request a release

Only after completing the [candidate checklist](#before-creating-a-tag), review the workflow at the exact tested commit and record the hardware evidence. The tag message is a maintainer attestation. The workflow compares the SHA and cannot independently observe the TV tests.

On the clean, tested checkout, substitute the full SHA from the SHIELD report. If the report was committed afterward, check out the tested commit before running these commands. **Pushing this tag requests a real release.** Never use it to rehearse.

```bash
(
  set -euo pipefail
  tested='PASTE_FULL_TESTED_SHA_HERE'
  test -z "$(git status --porcelain)"
  test "$(git rev-parse HEAD)" = "$tested"
  tag="v$(bash infrastructure/check-version.sh)"
  git tag -a "$tag" "$tested" -m "SHIELD-Commit: $tested"
  git push origin "refs/tags/$tag"
)
```

1. **Release** rejects an unprotected, lightweight, wrong-version or mismatched tag. It runs Verify Nuvora once on the tagged commit, then calls the same unsigned build jobs used for rehearsal. Once CI and both native images pass, review the run and approve **beta-signing**. The signing job receives only the unsigned APK and has no repository checkout.
2. Download `beta-apk`, verify the certificate and version against your backup and check the signed build on an authorized SHIELD. Review both native image reports. Approve **beta-publication** only when ready to publish. The job verifies the signed APK, packaged deployment files and image revisions before writing to GitHub.
3. Publication pushes commit-specific images to `ghcr.io/nuvoraclient/nuvora-server`, checks anonymous visibility of both architectures, creates the version manifest, uploads a GitHub prerelease and advances the `beta` alias. For a new private package, review visibility and enable public access before retrying the failed job. If the version already exists, stop and inspect the registry and release assets. Never overwrite a version or move a release tag.
4. Verify clean downloads, SHA256SUMS, certificate.txt and both architectures in images.txt. Use a new version and increment the Android version code for changed artifacts.
