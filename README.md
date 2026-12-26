<p align="center">
  <img src="docs/gleo-logo.png" width="96" alt="Gleo logo" />
</p>

# Gleo

Fast, lightweight, native YouTube Music client for Android written in Kotlin, Jetpack Compose, and Media3 — inspired by [grapedjuice/ytm-rs](https://github.com/grapedjuice/ytm-rs).

Ad-free audio playback, one-time Google sign-in for your personal YouTube Music feed and Radio, HD cover art, synced Karaoke lyrics, SponsorBlock, offline downloads, and full bilingual **English / Tiếng Việt** UI — packaged in a **4.92 MB** Release APK verified on **Android 16 & Android 17**.

**[Download Gleo v1.0.4 APK (4.92 MB)](https://github.com/truongsonphan187-cmd/ytm-rs-android/releases/download/v1.0.4/Gleo-1.0.4.apk)** · [All Releases](https://github.com/truongsonphan187-cmd/ytm-rs-android/releases) · Android 9–17 (`minSdk 28`, `targetSdk 37`) · [Build from source](#build) · [GPL-3.0](LICENSE)

> **SHA-256 (`Gleo-1.0.4.apk`):** `07D1E14F3DC646D005124AF4B2EAC91A4862F459E0DC1604565937C32E0D05EC`

<p align="center">
  <img src="docs/home-dark-android16.png" width="240" alt="Gleo Home Dark Mode" />
  <img src="docs/lyrics-android16.png" width="240" alt="Gleo Synced Karaoke Lyrics" />
</p>

---

## Features / Tính năng nổi bật

- **Native InnerTube & 1-time Google Sign-In:** Sign in once with Google (stored encrypted on-device via Android Keystore AES-GCM) to unlock your personalized **Home** feed (Quick picks, Listen again, Mixes, Mood chips), **Library** (Liked songs, Playlists, Saved albums, Subscribed artists, Listening history), **Brand Channel switcher**, playlist creation/editing/reordering, and optional **listening history sync**. Also works without signing in (**Guest mode**).
- **Explore & Full Search:** New releases, Top Charts, Moods & Genres, and search across Songs, Albums, Artists, and Playlists with Album & Artist detail pages.
- **Ad-Free Resilient Playback:** Direct `VISIONOS` Opus/AAC streams with `StreamInfo` caching (instant seeks), original audio track selection (`acont=original` to avoid AI dubs), automatic **HLS (`itag 234`)** fallback against HTTP 403 cutoffs, **Made-for-Kids** (`IOS_PRODUCER`) fallback, background playback with lockscreen & Bluetooth controls, and persistent queue across app restarts.
- **Smart Listening & Transparent Audio DSP:** Prefer studio album Audio over Music Videos (*Songs, not music videos*), **SponsorBlock** auto-skip for non-music segments, **Volume normalization** (`loudnessDb`), 2-preset hardware **Audio Clarity / Air Restore** (`DynamicsProcessing` DSEE-style upper-air & anti-clipping restoration keeping 20 Hz–6 kHz strictly 0 dB flat), **Gapless & Crossfade** (0–12 s), **Shuffle & Smart Shuffle**, Repeat, full Queue management, and **Sleep Timer**.
- **Synced Karaoke Lyrics:** Multi-source word-by-word and line-by-line synced lyrics (Better Lyrics proxy, Unison, LRCLib, YouTube Music), tap-to-seek, romanization (CJK/Korean/Cyrillic/Thai…), lyric translation, per-track timing offset, and a lightweight ambient backdrop tinted from album artwork.
- **Offline Downloads & Audio Cache:** Download single tracks, albums, or auto-synced playlists cleanly inside the app's private storage (audio + cover art + synced lyrics, zero storage permissions required), plus an LRU disk audio cache and Wi-Fi-only download toggle to save 4G/5G data.
- **Clean Adaptive UI, Bilingual i18n & In-App Updates:** Lightweight Material 3 interface (System / Dark / Light) dynamically accented from the playing cover art, built-in **English** and **Tiếng Việt** switching, and zero-server automatic GitHub Releases update checker with SHA-256 verification and one-tap APK install.

---

## Quick Start / Hướng dẫn nhanh

1. Install the APK on your Android 9+ device.
2. On first launch, tap **Sign in with Google** (or open **Settings → Account**) to connect your YouTube Music account and choose your YouTube channel — or tap **Continue as guest** to listen right away.
3. Tap any song to play ad-free in the background with automatic infinite Radio, open the full player for **Lyrics** / **Sleep timer** / **Queue**, or use the track menu (`⋮`) to **Play next**, **Add to playlist**, or **Download for offline**.

> **Privacy note:** Session cookies are encrypted locally with Android Keystore and sent only to Google / YouTube endpoints. Signing out wipes the encrypted session and WebView cookies completely.

---

## Build

Requires **JDK 17**, **Android SDK Platform 37.0**, and **Build Tools 36.0.0** (`JAVA_HOME` and `ANDROID_HOME` configured). No API keys or Google Cloud setup required.

```powershell
# Debug + Release (R8 minified) + Unit tests + Lint
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
```

On Linux / macOS use `./gradlew` instead of `.\gradlew.bat`.

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK (R8 shrunk, ~4.6 MB): `app/build/outputs/apk/release/app-release.apk`
- Optional custom release signing: create a local `signing.properties` (git-ignored) containing `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`.
- Live network test suite: set `LIVE_MUSIC_TEST=1` and run `:app:testDebugUnitTest --rerun-tasks`.
- Instrumentation ExoPlayer tests: install debug + `:app:assembleDebugAndroidTest`, then run:
  ```sh
  adb shell am instrument -w -e class dev.son.ytmmobile.PlaybackEngineDeviceTest dev.son.ytmmobile.test/androidx.test.runner.AndroidJUnitRunner
  ```

## License

Released under **GPL-3.0-only**. Adapted InnerTube, lyrics, and SponsorBlock protocols from [grapedjuice/ytm-rs](https://github.com/grapedjuice/ytm-rs/tree/6a6d49b). Independent community project, not affiliated with Google or YouTube.
