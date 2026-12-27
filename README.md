<p align="center">
  <img src="app/src/main/res/drawable-nodpi/detox_tv_banner.png" alt="Rudra Radio & Music Banner" width="600" />
</p>

<h1 align="center">Rudra Radio &amp; Music (v2.0.0)</h1>

<p align="center">
  Modern <strong>Kotlin + Jetpack Compose for TV + Media3</strong> edition — Obsidian Apple Music / TV Hi-Fi UI in just <strong>3.50 MB</strong> (R8 minified).
</p>

<p align="center">
  <img alt="Stack" src="https://img.shields.io/badge/Kotlin-2.0.21-8B5CF6?style=flat-square&labelColor=06121A" />
  <img alt="Compose" src="https://img.shields.io/badge/Compose%20for%20TV-1.0.0-48F0C8?style=flat-square&labelColor=06121A" />
  <img alt="Media3" src="https://img.shields.io/badge/Media3-1.4.1-38BDF8?style=flat-square&labelColor=06121A" />
  <img alt="APK Size" src="https://img.shields.io/badge/APK%20Size-3.50%20MB-F59E0B?style=flat-square&labelColor=06121A" />
</p>

> The ultra-lightweight pure-Java `v1.0.0` (~934 KB) remains preserved on the [`main`](https://github.com/rohitdev963/rudra-radio/tree/main) branch and [`v1.0.0`](https://github.com/rohitdev963/rudra-radio/releases/tag/v1.0.0) release for 1 GB TV boxes. Both share package `com.rudra.radio`, so `v2.0.0` (`versionCode=2`) upgrades seamlessly.

## Highlights
- **Obsidian Apple Music / TV Hi-Fi UI:** Crossfading blurred artwork backdrop (API 31+ high-RAM only; zero-cost gradient on low-RAM TVs), frosted glass hero stage, tight-tracked OFL typography (`Outfit`, `Plus Jakarta Sans`, `JetBrains Mono` with `tnum`), composite-only animated 5-bar micro-EQ, and crisp `● RADIO & MUSIC` TV banner.
- **Media3 Background Audio (`PlaybackService`):** `ExoPlayer` + HLS + live ICY `StreamTitle` metadata + `MediaSessionService` hardware remote controls + thread-safe 5-band `Equalizer` presets.
- **Live World Radio + Local Music:** Radio-Browser DNS mirror discovery (`.radio-browser.info`, strict HTTPS redirect validation, SSRF IP guards, `Mutex`-protected atomic JSON favorites/recents), `MediaStore` auto-scan (14 formats), and SAF `OpenDocumentTree` folder picker properly wired via Compose `rememberLauncherForActivityResult`.
- **TV-First UX:** Slide-in Queue Drawer, live search overlay, tap-to-seek local progress bar, Sleep Timer (`Off / 15m / 30m / 45m / 60m`), pure-black `Screen Off Audio` mode (passes Volume/Mute keys straight through), and `BackHandler` overlay navigation.

## Install Release APK
```bash
sha256sum -c Rudra-Radio-Music-2.0.0-release.apk.sha256
adb install -r Rudra-Radio-Music-2.0.0-release.apk
```

## Build From Source
Requires **JDK 17**, **Android SDK Platform 34** (`build-tools 34.0.0`), and **Gradle 8.9** (or Android Studio Ladybug+).
1. Set `sdk.dir=/path/to/android-sdk` in a local (gitignored) `local.properties`.
2. Run:
   ```bash
   gradle assembleRelease
   ```
3. Zipalign and sign `app/build/outputs/apk/release/app-release-unsigned.apk` with your own keystore via `apksigner`.

## Licenses
- App code: [MIT License](LICENSE).
- OFL fonts & CC0 3D artwork: `app/src/main/assets/licenses/`.
