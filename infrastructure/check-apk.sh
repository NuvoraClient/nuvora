#!/usr/bin/env bash
set -euo pipefail
apk=${1:?Pass the release APK}
version=${2:?Pass the expected version}
tools="$ANDROID_HOME/build-tools/36.0.0"
metadata=$(mktemp)
trap 'rm -f "$metadata"' EXIT
"$tools/aapt" dump badging "$apk" > "$metadata"
grep -F "package: name='io.github.nuvoraclient.nuvora'" "$metadata" | grep -F "versionName='$version'"
grep -F "sdkVersion:'24'" "$metadata"
grep -F "leanback-launchable-activity:" "$metadata"
"$tools/aapt" dump xmltree "$apk" AndroidManifest.xml > "$metadata"
if grep -Eq 'E: instrumentation|android:(debuggable|testOnly|networkSecurityConfig)\(' "$metadata"; then exit 1; fi
"$tools/aapt" list "$apk" > "$metadata"
if grep -Ei 'fixture\.|\.jks$|\.keystore$|\.pem$' "$metadata"; then exit 1; fi
unzip -p "$apk" assets/licenses/Nuvora-MIT.txt | cmp LICENSE -
"$tools/zipalign" -c 4 "$apk"
