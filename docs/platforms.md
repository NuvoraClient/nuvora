# Playback compatibility

| Surface | Evidence | Still required |
| --- | --- | --- |
| Browser | Chrome on Linux decoded synthetic WebM and segmented H.264 HLS, with 375 and 1280 pixel views | Safari, Firefox, real live streams, mobile devices, advanced codec and subtitle matrix |
| Desktop | Linux CLI played generated WebM headlessly via mpv | Windowed UX, installers, Windows and macOS |
| Android | Debug APK compilation and lint on Linux | Phone, Android TV, Google TV and Fire TV playback, D-pad focus and lifecycle |
| Apple | SwiftUI and AVPlayer sources plus XcodeGen targets | Xcode builds, signing, iPhone, iPad and Apple TV tests |
| Server | Linux x86_64 API tests on PGlite and PostgreSQL 18.7 | ARM64, power-loss recovery and representative NAS load |

## Android

Install JDK 17, Android SDK 36 and Build Tools 36.0.0. Set `ANDROID_HOME`. In `apps/android` run `./gradlew :app:assembleDebug :app:lintDebug`. Override the development identifier with `-PnuvoraId=org.example.nuvora`. Install `app/build/outputs/apk/debug/app-debug.apk` on a test device. Enter an authorized HTTPS URL and press Play. Check player controls, pause and return from background, invalid addresses and playback failure messaging.

## Apple

On macOS install Xcode with iOS and tvOS simulator runtimes and XcodeGen. In `apps/apple` run `xcodegen generate` and open `Nuvora.xcodeproj`. Select Nuvora or NuvoraTV. Set `NUVORA_BUNDLE_PREFIX` and a signing team for device builds. Test HTTPS playback and unavailable media. The workflow includes unsigned simulator builds.

Both native players currently accept direct addresses. They have no account connection or offline library yet. Use short-lived URLs without embedded credentials. Never submit playlist secrets in screenshots or diagnostics.
