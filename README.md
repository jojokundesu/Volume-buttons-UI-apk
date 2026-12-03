# volume buttons UI

Ultra-lightweight native Android edge volume / brightness overlay.
Pure Kotlin + custom Canvas views. No Jetpack Compose, no Flutter,
no analytics, no `INTERNET` permission.

## Download

Latest signed release APK:

**https://github.com/jojokundesu/Volume-buttons-UI-apk/releases/download/v1.0.0/volume-buttons-UI.apk**

Release page: https://github.com/jojokundesu/Volume-buttons-UI-apk/releases/tag/v1.0.0

## Features

- Permanent slim edge handle (left by default, 4 dp thick, 135 dp long,
  85% opacity) that stays pinned in portrait and both landscape rotations.
- Swipe inward to open a pure `TYPE_ACCESSIBILITY_OVERLAY` quick panel -
  the underlying app never loses focus (no YouTube minimize / PiP bug).
- Brightness pill with OEM-safe brightness range detection
  (Realme/OPPO/Qualcomm), perceptual gamma curve, AUTO mode chip and
  live-preview fade-away while dragging.
- Volume pill with smart in-call stream selection, smooth step-based
  dragging, speaker icon levels and an expandable 4-stream mixer
  (Media / Ring / Alarm / Call).
- Ring / Vibrate / Silent tile with crash-proof Do Not Disturb handling.
- Zero-photobomb screenshot tile and optional long-press screenshot.
- Full settings screen: permission checklist, live edge customization
  (side, length, thickness, position, opacity, color) and gesture toggles.

## Build

- AGP 8.5.2, Kotlin 1.9.24, Gradle 8.7, JDK 17
- `minSdk 28`, `compileSdk 34`, `targetSdk 34`
- Release builds are R8-shrunk, resource-shrunk and signed with the debug
  key so they install immediately.

Push to `main` or run the **Android Build** workflow manually. The APK is
uploaded as the `volume-buttons-UI` artifact and attached to the `v1.0.0`
GitHub Release.