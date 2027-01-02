<p align="center">
  <img src="docs/gleo-logo.png" width="96" alt="Gleo logo" />
</p>

# Gleo

Fast, lightweight, native YouTube Music client for Android built with Kotlin, Jetpack Compose, and Media3 — inspired by [grapedjuice/ytm-rs](https://github.com/grapedjuice/ytm-rs).

Enjoy the **same official YouTube audio quality** you expect — with **zero ads**, background playback, HD cover art, synced Karaoke lyrics, SponsorBlock, offline downloads, and **Gleo HFR-X** audio enhancement — all inside a **5.61 MB** APK tested on **Android 16 & Android 17**.

**[Download Gleo v1.0.22 APK (5.61 MB)](https://github.com/truongsonphan187-cmd/gleo/releases/download/v1.0.22/Gleo-1.0.22.apk)** · [All Releases](https://github.com/truongsonphan187-cmd/gleo/releases) · Android 9–17 (`minSdk 28`, `targetSdk 37`) · [Build from source](#build) · [GPL-3.0](LICENSE)

> **SHA-256 (`Gleo-1.0.22.apk`):** `434012BD0A760FF2342083D878CB20F91B2078496DDFF6DFBBD9B97669848EE6`

<p align="center">
  <img src="docs/home-dark-android16.png" width="240" alt="Gleo Home Dark Mode" />
  <img src="docs/lyrics-android16.png" width="240" alt="Gleo Synced Karaoke Lyrics" />
</p>

---

## Why Gleo Has Zero Ads (Without Compromising Audio Quality)

Unlike free tiers of YouTube Music or Spotify — which interrupt your music with unskippable audio/video ads, shuffle limits, and upgrade popups — Gleo gives you **clean, uninterrupted playback** while streaming the **exact same official audio quality** directly from YouTube's servers:

- **Genuine YouTube Audio, Never Re-encoded:** Gleo streams the original highest-available stereo audio track directly from YouTube's CDN (`Opus 48 kHz` / `AAC`, selecting the original audio track to avoid AI dubs) and decodes it through an end-to-end **32-bit float** pipeline — zero third-party rips, zero extra compression, and full background playback even with the screen off.
- **Native Player, Not a Web Wrapper:** Gleo only fetches song metadata as JSON and plays audio through Android's native Media3 (ExoPlayer) engine. Because it never loads YouTube's web player, there are no ad scripts, no banner overlays, and no Premium nag popups.
- **Direct Audio Streams Only:** When resolving a track, Gleo extracts only the raw audio stream URL from `streamingData` and ignores all ad-insertion payloads (`adPlacements` / `playerAds`). Result: **zero pre-roll, mid-roll, or post-roll ads**.
- **Skips In-Video Sponsors Too:** Gleo prefers official studio audio over Music Videos (*Songs, not music videos*) and uses **SponsorBlock** to automatically skip non-music intros, talking segments, and embedded sponsors.
- **No Root, No microG, No VPN Tricks:** Everything works out of the box in a tiny ~5.6 MB app — light on RAM and battery, with native lockscreen and Bluetooth controls.

---

## Features

- **Personal Feed & 1-Time Google Sign-In:** Sign in once (cookies are encrypted on-device with Android Keystore AES-GCM) for your personalized **Home** feed, **Library** (Liked songs, Playlists, Saved albums, Artists, History), Brand Channel switcher, playlist management, and optional history sync — or listen right away in **Guest mode**.
- **Taste-Aware Explore & Full Search:** Infers your preferred music markets and genres from your Google account (History, Likes, Subscribed Artists, Home) and local playback, pairing YouTube Music's own similar-artist & Radio recommendations with your region's charts — with instant **All · Country · Global** scope filters, New Releases, Moods & Genres, search history, and full Artist / Album pages.
- **32-bit Float Engine & Gleo HFR-X:** Transparent 32-bit float mastering pipeline (disables hidden Android 15–17 AAC loudness compression, adds `-0.20 dBFS` Bluetooth true-peak protection, and integrates cleanly with Samsung One UI audio effects), paired with optional **Gleo HFR-X** (*High-Frequency Reconstruction eXtended*) — real-time adaptive upper-harmonic restoration for Bluetooth & headphones with instant tap-to-A/B comparison and automatic speaker bypass.
- **Synced Karaoke Lyrics:** Multi-source word-by-word and line-by-line synced lyrics (tap to seek), romanization, translation, timing offset, and artwork-tinted backdrop.
- **Effortless Queue & Smart Controls:** Drag-and-drop queue reordering, swipe-to-remove with Undo, Gapless & Crossfade (0–12 s), Sleep Timer, and a lightweight **1-hour inactivity auto-pause** (*Still listening?*) so music doesn't play all night if you fall asleep.
- **Offline Downloads & Audio Cache:** Save tracks, albums, or playlists privately inside the app (audio + cover art + lyrics, zero storage permissions needed) with an LRU disk cache and Wi-Fi-only option.
- **Clean Adaptive UI & Zero-Server Updates:** Material 3 (System / Dark / Light) with dynamic cover-art colors, smooth touch & swipe gestures, built-in **English / Tiếng Việt** UI toggle, and automatic GitHub Releases update checks with SHA-256 verification.

---

## Quick Start

1. Download and install the latest APK on Android 9+.
2. Tap **Sign in with Google** (or **Settings → Account**) for your personal feed and playlists — or tap **Continue as guest** to listen immediately.
3. Play any song ad-free in the background, swipe on the Mini Player or artwork to control playback, and open the full player for **Lyrics**, **HFR-X**, **Queue**, or **Sleep Timer**.

> **Privacy & Architecture:** Gleo is 100% client-side with **no backend server and no developer API keys**. Session cookies are encrypted locally with Android Keystore and sent only to Google / YouTube endpoints. Signing out wipes them completely.

---

## Build

Requires **JDK 17**, **Android SDK Platform 37.0**, and **Build Tools 36.0.0** (`JAVA_HOME` and `ANDROID_HOME` configured). No API keys or Google Cloud setup required.

```powershell
# Debug + Release (R8 minified) + Unit tests + Lint
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
```

On Linux / macOS use `./gradlew` instead of `.\gradlew.bat`.

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK (R8 shrunk, ~5.6 MB): `app/build/outputs/apk/release/app-release.apk`
- Optional custom release signing: create a local `signing.properties` (git-ignored) with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`.
- Live network test suite: set `LIVE_MUSIC_TEST=1` and run `:app:testDebugUnitTest --rerun-tasks`.
- Instrumentation ExoPlayer tests: install debug + `:app:assembleDebugAndroidTest`, then run:
  ```sh
  adb shell am instrument -w -e class dev.son.gleo.PlaybackEngineDeviceTest dev.son.gleo.test/androidx.test.runner.AndroidJUnitRunner
  ```

## License

Released under **GPL-3.0-only**. Adapted InnerTube, lyrics, and SponsorBlock protocols from [grapedjuice/ytm-rs](https://github.com/grapedjuice/ytm-rs/tree/6a6d49b). Independent community project, not affiliated with Google or YouTube.
