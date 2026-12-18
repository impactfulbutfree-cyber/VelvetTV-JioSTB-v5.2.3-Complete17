# VelvetTV Launcher v5.2.3 — Dedicated Jio STB Edition

A pure-Kotlin, zero-Play-Services Android TV Home Launcher engineered exclusively for **Jio Set-Top Boxes (Jio STB)** on **1920×1080 @ 50Hz televisions** and 2 GB RAM hardware (Android 9–14).

## Play Protect Safe + Jio STB Dual-Flavor Architecture (v5.2.3)
- **Play Protect Safe Build (`standard` → `VelvetTV-v5.2.3-PlayProtectSafe.apk`)**: Recommended for direct sideloading via file managers / LocalSend. Declares **zero** Google Play Protect Enhanced Fraud Protection trigger permissions (`BIND_ACCESSIBILITY_SERVICE`, `BIND_NOTIFICATION_LISTENER_SERVICE`, `READ_SMS`, `RECEIVE_SMS`), so Google Play Protect will not block installation.
- **Jio STB Home Override Build (`stbOverride` → `VelvetTV-v5.2.3-JioSTB-HomeOverride.apk`)**: Includes `AuraHomeAccessibilityService` to intercept all 7 stock Reliance/Jio STB launcher packages (`com.jio.stb.launcher`, `com.jio.media.stb.launcher`, `com.jio.media.stblauncher`, `com.iwedia.ui.rjio.launcher.reliance`, `com.jio.stb.home`, `com.jio.media.stb.home`, `com.reliance.jio.stb.launcher`) plus Amlogic/AOSP fallbacks, while passing Jio remote Voice/Mic, Search, Volume, and Media keys straight through to Jio Voice Assistant / MicBridge. Install via `adb install` (or with Play Protect temporarily paused).
- **Zero Smart-TV Dead Weight**: Removed Smart TV passthrough HDMI/AV input polling (`TvInputManager` / `TvInputsDialog`) and non-Jio ISP/OEM launcher lists.
- **Pure Wallpaper + Floating Dock Home Screen**: Zero Watch Next, zero Home Shelf, zero recommendations—unobstructed wallpaper with top status capsule and bottom floating dock.
- **Multi-Profile Household Switcher & Kids-Safe Mode (`ProfileSwitcherDialog`)**: Up to 3 profiles with independent themes, pinned apps, hidden apps, and dock capacity, plus PBKDF2-HMAC-SHA256 4-digit Parental PIN lock (`ParentalPinDialog`).
- **App Folders (`FolderOverlayDialog`)**: Group apps into folders directly above the All Apps grid with Kids-Safe/locked-app isolation.
- **Frame-0 Cold-Start Dock Snapshot & 2 GB RAM Hardening**: Hydrates the dock immediately on cold start, reuses `StackBlur` buffers without per-frame allocations, and uses `ThermalGuard` 25s downgrade hysteresis.
- **Power Tools Suite (Glass Lab → Power Tools)**: Wi-Fi Drop LAN portal with QR + 6-digit PIN pairing, Weather City override, Programmable Remote Color Keys, and SHA-256-verified GitHub Releases OTA updater (automatically matches your installed flavor).
- **Ambient Cinema Screensaver (`AuraDreamService`) & CrashSafeGuard**: RAM-safe Ken Burns screensaver with burn-in orbit + automatic Safe Mode recovery on repeated startup crashes.

## Building
```bash
# Run all unit tests across both flavors
./gradlew testStandardDebugUnitTest testStbOverrideDebugUnitTest

# Run Android Lint across both flavors
./gradlew lintStandardDebug lintStbOverrideDebug

# Build signed Play Protect Safe release APK (recommended for sideloading)
./gradlew assembleStandardRelease

# Build signed Jio STB Home Override release APK (install via ADB)
./gradlew assembleStbOverrideRelease
```

Copy `local.properties.example` to `local.properties` to configure your permanent release keystore (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) and GitHub OTA repo (`UPDATE_REPO_OWNER`, `UPDATE_REPO_NAME`).

## Jio STB One-Time ADB Setup (Recommended)
1. **Lock VelvetTV as default Home activity** (works on **both** `PlayProtectSafe` and `JioSTB-HomeOverride` builds):
   ```bash
   adb shell cmd package set-home-activity com.auratv.launcher/.MainActivity
   ```
2. **Allow in-app OTA APK updates** (when JioOS blocks *Install Unknown Apps* settings):
   ```bash
   adb shell appops set com.auratv.launcher REQUEST_INSTALL_PACKAGES allow
   ```
3. **Optional — Unlock Accessibility Service on Android 13/14 Jio STBs** (`JioSTB-HomeOverride` build only, if grayed out as *Restricted setting*):
   ```bash
   adb shell appops set com.auratv.launcher ACCESS_RESTRICTED_SETTINGS allow
   ```
   Then enable **VelvetTV Jio STB Home Override** in Android Accessibility Settings and toggle **Jio STB Home Override** ON in Glass Lab → System.

## On-Device Jio STB QA Benchmark
```bash
chmod +x scripts/stb_qa_benchmark.sh
./scripts/stb_qa_benchmark.sh VelvetTV-v5.2.3-PlayProtectSafe.apk
```
