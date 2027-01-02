> **Archived:** Active Rudra Radio & Music development has moved to **[rohitdev963/rudra-radio-expo](https://github.com/rohitdev963/rudra-radio-expo)** (React Native / Expo SDK 58, Liquid Glass UI, vinyl sleeve & cassette stages, live ICY metadata, Liquid Glass vinyl-radio icon). Existing code, releases & APKs remain preserved below as read-only history.

<p align="center">
  <img src="res/drawable-nodpi/detox_tv_banner.png" alt="Rudra Radio & Hi-Fi Banner" width="600" />
</p>

<h1 align="center">Rudra Radio &amp; Hi-Fi</h1>

<p align="center">
  Ultra-lightweight (~930 KB) standalone live world radio &amp; local Hi-Fi music player for Android TV (Leanback) and Android phones/tablets.
</p>

<p align="center">
  <img alt="Platform" src="https://img.shields.io/badge/Android-API%2021--34-48F0C8?style=flat-square&labelColor=06121A" />
  <img alt="APK Size" src="https://img.shields.io/badge/APK%20Size-~930%20KB-F59E0B?style=flat-square&labelColor=06121A" />
  <img alt="Version" src="https://img.shields.io/badge/Version-1.0.0-38BDF8?style=flat-square&labelColor=06121A" />
  <img alt="License" src="https://img.shields.io/badge/License-MIT-48F0C8?style=flat-square&labelColor=06121A" />
</p>

## Highlights
- **Pure Java, Zero Bloat:** Under 1 MB signed APK — zero native `.so` libraries, zero ads, zero analytics, zero bundled copyrighted audio.
- **Live World Radio + Local Music Toggle:** Switch smoothly between live internet radio streams and local device music (`READ_MEDIA_AUDIO` / `READ_EXTERNAL_STORAGE`).
- **Hi-Fi Controls &amp; Timeshift:** Equalizer, queue drawer, waveform seek, live radio timeshift buffer, and stream watchdog diagnostics (`MusicRadioWatchdog`).
- **Screen Off Audio Mode:** Full-black OLED/TV saver overlay while audio keeps playing — press any key to wake.
- **Low-RAM Friendly:** Automatic calm motion gating on low-RAM Android TVs with crisp OFL typography (`JetBrains Mono`, `Plus Jakarta Sans`, `Outfit`).
- **Side-by-Side Safe:** Uses package `com.rudra.radio`, so it installs cleanly alongside other TV launchers.

## Install Release APK
1. Download `Rudra-Radio-1.0.0-release.apk` and `Rudra-Radio-1.0.0-release.apk.sha256` from the [Releases](../../releases) page.
2. Verify checksum and install via ADB:

```bash
sha256sum -c Rudra-Radio-1.0.0-release.apk.sha256
adb install -r Rudra-Radio-1.0.0-release.apk
```

## Build From Source
Requires **JDK 17** and **Android SDK Platform 34** + Build-Tools `34.0.0`.

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk

# Build signed APK (generates a local debug keystore in ./signing/)
python tools/build_radio.py

# Or build unsigned without any keystore
python tools/build_radio.py --unsigned
```

Use `KEYSTORE_PATH`, `KEYSTORE_ALIAS`, and `KEYSTORE_PASS` environment variables to sign with your own release key. Never commit keystores.

## Architecture
- `src/com/rudra/radio/RadioMainActivity.java` — Leanback/phone entry screen + Screen Off audio mode
- `src/com/rudra/radio/HomeMusicPlayerPanel.java` — Full TV/touch Hi-Fi player deck, queue, EQ, and radio toggle
- `src/com/rudra/radio/GamingMusicPlayer.java` &amp; `GamingMusicLibrary.java` — Playback engine &amp; local media scanner
- `src/com/rudra/radio/RadioDirectory.java`, `RadioTimeshiftBuffer.java` &amp; `MusicRadioWatchdog.java` — Radio discovery, rewind buffer, and reconnect diagnostics

## Licenses
- Original app code: [MIT License](LICENSE).
- Fonts &amp; 3D artwork notices: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- Security disclosures: [SECURITY.md](SECURITY.md).
