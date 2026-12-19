# AeroSpeed v0.3.0 — Offline In-Flight GPS Telemetry (Android)

**AeroSpeed** is a native Kotlin / Jetpack Compose Android app built for airline passengers to track real-time ground speed, altitude, vertical speed, heading, route progress, ETA, and GNSS status while in **Airplane Mode** with no Wi-Fi or cellular connection.

---

## Features

* **Background 1 Hz GPS Foreground Service:** Keeps logging flight telemetry when the screen is locked, with safe Android 14+/15 foreground service promotion and `START_NOT_STICKY` lifecycle handling.
* **Aviation Glass Cockpit:** Ground speed in **KTS**, **KM/H**, **MPH**, or **Mach** with a visual speed tape; altitude in **FT**, **M**, or **FL**; vertical speed indicator (VSI) in ft/min; ISA outside air temperature (OAT) estimate; and dynamic ground-track compass rose.
* **Native MSL Altitude & Geoid Fallback:** Prefers Android 14+ native MSL altitude (`hasMslAltitude()`) and falls back to the bundled EGM96 15° geoid undulation grid offline.
* **Cabin Multipath Filtering & GPS Restart:** Rejects degraded fixes and physically impossible horizontal/vertical teleport spikes using independent monotonic timestamps and tight-accuracy multi-fix resync guards, plus tap-to-restart GPS from the top bar and Satellites screen.
* **Raw GNSS & Hardware Sensors:** Live satellite constellation and C/N0 signal view (`GnssStatus.Callback`), phone cabin barometric pressure altitude (`Sensor.TYPE_PRESSURE`), and smoothed accelerometer G-force tracking (`Sensor.TYPE_ACCELEROMETER`).
* **Flight-Phase Detection:** Elevation-aware phase classification with VSI hysteresis and multi-fix dwell debouncing to prevent ground/airborne and climb/cruise/descent flicker.
* **Offline Web Mercator Moving Map:** Ships with a lightweight bundled 110m vector world map, 197 airports, Great Circle route arc, solar terminator, and flight trail — plus optional Wi-Fi downloads for HD 50m vector packs and route-corridor tile packs (Carto Dark / Esri Satellite).
* **OLED Window HUD:** Pure-black fullscreen display with vertical flip, horizontal mirror, and color modes for window reflection at night.
* **Crash-Safe SQLite v2 Flight Logbook & GPX Export:** Auto-starts recording when airborne (> 75 kts), auto-resumes interrupted flights safely, serializes batch flushes, and exports GPX 1.1 files with `<h_acc>`, `<v_acc>`, `<sats>`, `<phase>`, `<alt_src>`, and `<cabin_hpa>` extensions. Sharing uses `*/*` with `ClipData` so messaging apps preserve the `.gpx` filename.
* **Rolling In-App Diagnostics & Crash Logger:** Caps local `diagnostics.log` at ~200 KB (newline-trimmed, excluding coordinates and personal identifiers), captures uncaught crash stack traces synchronously, and provides a one-tap **Share Debug Log (.txt)** export on the Flights screen.
* **Built-In Jet Demo Simulator:** Test instruments, map tracking, and GPX export from the ground without affecting real recorded flights.

---

## Repository Layout

* `app/` — Native Android application module (`com.aerospeed.flight`, minSdk 26, compileSdk/targetSdk 35, Kotlin + Jetpack Compose).
* `.github/workflows/android-build.yml` — GitHub Actions CI running unit tests and building release APK artifacts.

---

## Build & Test

From the repository root:

```powershell
# Windows (PowerShell)
.\gradlew.bat testDebugUnitTest compileDebugKotlin --no-daemon
.\gradlew.bat assembleRelease --no-daemon
```

```bash
# Linux / macOS
./gradlew testDebugUnitTest compileDebugKotlin --no-daemon
./gradlew assembleRelease --no-daemon
```

On pushes to `main` touching Android/Gradle files or `.github/workflows/android-build.yml`, GitHub Actions runs `testDebugUnitTest`, builds the release APK, and uploads `AeroSpeed-Android-APK` as a workflow artifact.

---

## In-Flight GPS Tips

1. **Sit near a window:** Commercial aircraft fuselages attenuate satellite signals heavily; keep the phone close to the window for best C/N0 reception.
2. **Airplane Mode is safe:** GPS is a receive-only radio and stays active in Airplane Mode on modern Android devices.
3. **Allow "All the time" location:** Granting background location lets tracking continue reliably when switching apps or locking the screen.
4. **Expect a longer cold start:** Without A-GPS over cellular/Wi-Fi, initial ephemeris acquisition can take 1–3 minutes before settling into 1 Hz updates.
