# SyncPulse

Offline multi-phone outdoor audio sync app built with **Kotlin + Jetpack Compose + Material 3 (OLED Dark Black & Dark Purple Disco)**.

No internet, mobile data, or Google Play Services required.

## Architecture & Packages

- `com.syncpulse.app.ui.theme` — Exact OLED palette (`#07060A`, `#140B24`, `#1F1138`, `#9B2CFF`, `#FF2E93`, `#00F0FF`, `#F5F0FF`, `#A392C2`, `#FF9F1C`), glass-dark cards, beat-reactive radial orb, and orbiting client ring.
- `com.syncpulse.app.ui.screens` — Four Compose screens:
  1. `HomeScreen` — Host/Join action cards, editable phone name, live permission status chips.
  2. `HostRoomScreen` — Beat-reactive orb + orbiting client nodes, QR Share Bottom Sheet, `Local Hotspot` vs `Local Wi-Fi` toggle, `Live Device Audio` vs `Local Song Queue` toggle, DRM silence banner, live client telemetry list.
  3. `JoinRoomScreen` — Offline CameraX + ZXing QR scanner and manual Room Code / IP entry.
  4. `ClientPlayerScreen` — Sync badge (`Locked • 7 ms` / `Synced • 18 ms` / `Call Muted`), visualizer orb, volume control, manual latency offset slider (`-200 ms` to `+200 ms`), and Leave Room button.
- `com.syncpulse.app.audio.capture` — `MediaAudioCaptureEngine` using `MediaProjectionManager` + `AudioPlaybackCaptureConfiguration` (`USAGE_MEDIA` and `USAGE_GAME` only) with sustained-silence DRM detection.
- `com.syncpulse.app.audio.player` — `LocalQueuePlayer` (Media3 ExoPlayer with `TeeAudioProcessor` tapped through `DefaultAudioSink` so the host stays time-locked with all clients) and `SyncedPcmPlayer` (jitter buffer, `targetPlayAtHostUs` scheduling, gentle drift correction via `PlaybackParams` or crossfaded micro frame trim/pad fallback, `-200..+200 ms` offset).
- `com.syncpulse.app.network.sync` — Binary `SyncProtocol`, `NtpClockSync` (4-timestamp microsecond offset estimator with min-RTT window), pure-Kotlin 4:1 `ImaAdpcmCodec` (zero NDK/CMake needed), `LocalHotspotManager`, `RoomHostServer` (UDP + TCP control + subnet discovery), `RoomClientEngine`, and offline ZXing `QrCodeUtils`.
- `com.syncpulse.app.callguard` — `CallGuardMonitor` combining `TelephonyCallback` / `PhoneStateListener`, `AudioManager.OnModeChangedListener` + polling fallback, and client `AudioFocusRequest`.
- `com.syncpulse.app.service` — `SyncPulseHostService` (`mediaProjection|mediaPlayback`, Android 14+ compliant promotion) and `SyncPulseClientService` (`mediaPlayback`).

## Protocol Ports (Local Offline Only)

- **UDP `47820`** — Room join, NTP ping/pong, IMA-ADPCM audio chunks (`967 B` / `20 ms` @ 48 kHz stereo), status updates.
- **TCP `47821`** — Reliable control fallback (`JOIN`, `LEAVE`, instant `CALL_MUTED` updates).
- **UDP `47822`** — Local subnet broadcast discovery for short room codes (e.g. `A7K-9M2`).

## GitHub Releases (Auto-Build APK)

This project includes [`.github/workflows/android-release.yml`](.github/workflows/android-release.yml), which runs unit tests, builds an installable signed APK (`SyncPulse-v<version>.apk`) plus a `.sha256` checksum, and publishes it directly to the repository's **Releases** section.

- **Current version:** edit `appVersionName` and `appVersionCode` in `gradle.properties` (currently `1.0.0` / `1`).
- **Triggers:**
  - Pushing to `main` or `master` (automatically publishes/updates release `v1.0.0`).
  - Pushing a tag like `v1.0.1` (automatically builds & publishes `SyncPulse-v1.0.1.apk`).
  - Clicking **Actions → Build & Release SyncPulse APK → Run workflow** (with optional version override).
- **Important upload tip:** If you upload via the GitHub website instead of `git push`, make sure the hidden `.github/workflows/android-release.yml` file is included (some drag-and-drop uploaders skip dotfiles—you can paste it via **Add file → Create new file** in GitHub if needed), and check **Settings → Actions → General → Workflow permissions** is set to **Read and write permissions**.
- **Optional custom signing:** Add `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` in **Settings → Secrets and variables → Actions**. Without them, the workflow falls back to debug signing so the released APK installs immediately on Android devices.

## Opening & Building in Android Studio

1. Open `SyncPulse` in **Android Studio (Meerkat or newer)** with **JDK 17** and **Android SDK Platform 35**.
2. Let Gradle sync (Gradle `8.11.1`, AGP `8.9.1`, Kotlin `2.1.0`, Compose BOM `2025.02.00`, Media3 `1.5.1`, CameraX `1.4.1`, ZXing core `3.5.4`).
3. Run unit tests: `./gradlew testDebugUnitTest` (or run the tests in `app/src/test` directly from Android Studio).
4. Install on two or more physical Android 8.0+ devices (Android 10+ required for `Live Device Audio`; `Local Song Queue` works on Android 8.0+).

## Outdoor Offline Quick Start

1. On the **Host** phone, tap **Host a Room**, optionally tap **Local Hotspot** (or enable Android Personal Hotspot / connect all phones to the same local Wi-Fi router).
2. Tap the **QR icon** to display the room QR code, short room code, and hotspot SSID/password.
3. Choose **Local Song Queue** (works with any local MP3/WAV/FLAC/M4A file) or **Live Device Audio** (captures non-DRM media apps; DRM-protected apps trigger a clear notice).
4. On each **Client** phone, connect to the host's Hotspot/Wi-Fi, tap **Join a Room**, and scan the QR code (or type the room code / host IP).
5. If a client pairs a **Bluetooth speaker**, slide **Latency Offset** negative (e.g., `-80 ms` to `-140 ms`) until the beat aligns.
