#!/usr/bin/env bash
set -euo pipefail
apk=${1:?Pass the release APK}
version=${2:?Pass the expected version}
tools="$ANDROID_HOME/build-tools/36.0.0"
metadata=$(mktemp)
trap 'rm -f "$metadata"' EXIT
"$tools/aapt" dump badging "$apk" > "$metadata"
code=$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+)$/\1/p' apps/android/app/build.gradle.kts)
[[ "$code" =~ ^[1-9][0-9]*$ ]]
grep -F "package: name='io.github.nuvoraclient.nuvora'" "$metadata" | grep -F "versionName='$version'" | grep -F "versionCode='$code'"
grep -F "sdkVersion:'24'" "$metadata"
grep -E "^application: .*icon='res/[^']+'" "$metadata" | grep -E "banner='res/[^']+'"
grep -E "^launchable-activity: name='[^']+'" "$metadata"
grep -E "^leanback-launchable-activity: .*banner='res/[^']+'" "$metadata"
grep -F "android.permission.REQUEST_INSTALL_PACKAGES" "$metadata"
if [[ -n "${NUVORA_CATALOG_PUBLIC_KEY:-}" ]]; then
  # Check the APK itself, including after signing and workflow artifact transfer.
  unzip -p "$apk" 'classes*.dex' | LC_ALL=C grep -aF -- "$NUVORA_CATALOG_PUBLIC_KEY" >/dev/null
fi
"$tools/aapt" dump xmltree "$apk" AndroidManifest.xml > "$metadata"
if grep -Eq 'E: instrumentation|android:(debuggable|testOnly|networkSecurityConfig)\(' "$metadata"; then exit 1; fi
"$tools/aapt" list "$apk" > "$metadata"
if grep -Ei 'fixture\.|\.jks$|\.keystore$|\.pem$' "$metadata"; then exit 1; fi
unzip -p "$apk" assets/licenses/Nuvora-MIT.txt | cmp LICENSE -
"$tools/zipalign" -c 4 "$apk"
