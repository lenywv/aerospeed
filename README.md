# AeroSpeed

**AeroSpeed** is an offline-first Android flight telemetry app built for air travel and window-seat passengers. It turns your phone into a live flight dashboard with real-time ground speed, altitude, route progress, an offline moving map, a satellite constellation monitor, a flight logbook, and a pure-black night window HUD — all working in **Airplane Mode** with no Wi-Fi or cellular signal.

---

## Smart Battery & Background Behavior

AeroSpeed is designed to respect your battery on long travel days and between flights:

* **15-second idle auto-stop:** When you leave the app and no flight log or demo simulation is active, background tracking stops automatically after **15 seconds**.
* **Motion sensors pause in the background:** G-force sampling stops automatically whenever you switch away from AeroSpeed or lock the screen, and resumes when you return to the app.
* **Instant Stop Tracking control:** Tap **Stop Tracking** right in the persistent notification — or **Stop Background Tracking** on the **Flights** tab — to shut tracking down immediately and keep it stopped until you explicitly start tracking again (by restarting GPS, starting a log, or launching the demo simulator).
* **Background recording only when needed:** Tracking stays active in the background only while a flight is actively recording or a demo simulation is running. Swiping the app away while idle stops it cleanly.
* **Long-haul display helpers:** Optional **Keep Screen Awake** and **OLED Dimmed Battery Saver** toggles live on the **Flights** tab for comfortable window-seat viewing.

---

## App Tour

AeroSpeed is organized into four tabs plus a fullscreen window HUD. Two display themes are included: **Cockpit** (dark cyan instrumentation) and **Night Red** (pure-black red lighting for dark cabins, toggled via the moon button in the top bar or in **Flights**).

### Cockpit
* **Ground Speed & Units:** Large live readout selectable between **KTS**, **KM/H**, **MPH**, and **GS MACH**, paired with a horizontal speed bar plus **MAX**, **AVG**, and companion Mach/knots metrics.
* **Altitude & Vertical Speed:** Choose **FT**, **M**, or **FL** with a toggle between sea-level-adjusted altitude and raw satellite height, vertical speed indicator (**FT / MIN**), **MAX ALT**, and estimated standard-atmosphere outside air temperature (**ISA OAT**).
* **Compass, Barometer & G-Force:** Live ground-track compass rose showing bearing to your destination when a route is set, cabin barometer pressure and equivalent cabin altitude on supported phones, live G-force readout with tap-to-reset min/max peaks, and session distance/duration.
* **Route & Local ETA:** Search **197 airports** by IATA code, city, country, or alias (with a **CLEAR** button inside the picker and a quick swap button between **FROM** and **TO**). Shows great-circle progress, remaining nautical miles, time left, and destination **LOCAL ETA** adjusted for daylight saving time.
* **Nearest Place & Profile Chart:** Displays the closest city or airport (tap to copy coordinates to the clipboard) and a live altitude/speed flight profile chart.
* **Quick Actions:** One-tap **Record / Pause**, **Window HUD**, and **Demo Sim** buttons, plus a tap-to-restart GPS pill in the top bar.

### Map
* **Offline Moving Map:** Full-screen world map supporting three layers (**VECTOR**, **DARK MAP**, and **SATELLITE**), pinch-to-zoom and pan (`Z1.2`–`Z11.0`), zoom and recenter/follow-plane buttons, and a live **Day/Night Solar Terminator** toggle.
* **Route & Trail Overlays:** Draws your dashed great-circle route arc, flown flight trail, rotating aircraft marker, airports, and (when installed) world city labels.
* **Optional Offline Map Packs:** Tap **GET MAPS** (changes to **HD OK** once installed) on Wi-Fi before boarding to download:
  * **HD 50m World Vector Map** (~1.8 MB): sharper coastlines, country borders, lakes, and 1,200+ world cities.
  * **Route Corridor Tile Packs (`Z3–Z7`):** cached **Dark** or **Satellite** imagery along your selected route (up to 650 tiles per download) that scales smoothly if you zoom past `Z7`. Any area without downloaded tiles automatically falls back to the offline vector map.

### Satellites
* **Polar Sky Plot:** Live positions of satellites across **GPS**, **Galileo**, **GLONASS**, **BeiDou**, and **NavIC** (plus **QZSS** and **SBAS** when reported by your phone). Filled circles indicate satellites actively used in your position fix; outlined circles are tracked in view.
* **Signal Quality (`C/N0`):** Summary strip (**IN FIX**, **IN VIEW**, **ACCURACY**, **SYSTEMS**) and color-coded signal strength bars in **dB-Hz**.
* **Cold-Start Guide & Reset:** While waiting for an in-flight lock, displays elapsed search time and placement tips alongside a **Restart GPS** button.

### Flights
* **Flight Recorder:** Start or pause recording manually, start a **New Flight** (without losing saved history), or tap **Stop Background Tracking**. Real flights also auto-start recording once airborne above **75 kts** unless you pause manually.
* **Preferences:** Toggles for **Keep Screen Awake**, **Night-Vision Red Cockpit**, and **OLED Dimmed Battery Saver**.
* **Saved Flight Logbook:** Stores completed and in-progress flights on-device with route title (or flight number), date, distance, max speed, max altitude, duration, and a `SIM` tag for simulated runs. Share any recorded flight as a standard **GPX 1.1** file (including speed, heading, altitude, accuracy, satellite count, flight phase, and cabin pressure where available), or delete entries with confirmation.
* **Optional Diagnostics Export:** Includes a **Share Debug Log (.txt)** button for troubleshooting a rolling local log (capped at 200 KB) of lifecycle, permission, GPS restart, and crash events — no coordinates or personal identifiers are recorded.

### Window HUD
* **Night Window Reflection:** Pure-black high-contrast fullscreen display built to sit on a window ledge or reflect off aircraft glass at night.
* **Customizable Display:** Shows ground speed, altitude, track, vertical speed, and remaining flight time (when a destination is selected). Choose **NORMAL**, **WINDOW FLIP**, or **MIRROR H** orientation and **HUD GREEN**, **CYAN**, or **NIGHT RED** color.
* **Immersive Controls:** Automatically raises screen brightness for reflection and hides system bars. Tap anywhere to hide or show controls, and exit via the **EXIT** pill or the Android Back button.

---

## Quick Start

### Pre-Flight (on Wi-Fi / on the ground)
1. Open AeroSpeed and allow **"While using the app"** location access (AeroSpeed never requests **"All the time"** background location) — plus notifications if you want the live status bar readout and quick **Stop Tracking** button.
2. *(Optional)* In **Cockpit**, pick your **FROM** and **TO** airports to enable the great-circle route, progress bar, and local ETA.
3. *(Optional)* In **Map**, tap **GET MAPS** to download the **HD 50m World Vector Map** (~1.8 MB) and/or a **Dark** or **Satellite** route-corridor tile pack (`Z3–Z7`) for permanent offline viewing.
4. *(Optional)* Try everything from your desk by tapping **Demo Sim** in **Cockpit**. Simulated flights are clearly tagged `SIM` and never overwrite real recorded flights.

### In-Flight (Airplane Mode)
1. Switch on **Airplane Mode** — satellite positioning is receive-only and continues working normally on modern Android devices.
2. Hold or rest your phone flat against the window glass (away from the metal fuselage wall). Without cellular assistance, a first lock typically takes **1–3 minutes**.
3. Open **Satellites** to watch signal bars climb above ~25 dB-Hz until the top-bar GPS badge turns green.
4. Browse **Cockpit** or **Map**, or switch to **Window HUD** on night flights. Recording begins automatically once ground speed exceeds **75 kts** (or tap **Record** anytime).

### Post-Flight
1. Open **Flights** to view your recorded trip summary.
2. Tap the **Share** icon on a flight to export it as a **GPX 1.1** track file for viewing in compatible mapping, flight-review, or GIS apps.
3. Tap **Stop Background Tracking** (or **Stop Tracking** in the notification) once you're off the plane — or simply leave the app idle and let it shut down after 15 seconds.

---

## Aviation & Altimetry Disclaimers

* **Situational awareness & reference only:** AeroSpeed is built for passengers, enthusiasts, and educational reference. It is **not** certified aviation instrumentation and must never be used for primary navigation, separation, or flight-critical decisions.
* **What `GS MACH` means:** AeroSpeed computes `GS MACH` by dividing your satellite **groundspeed** by the standard speed of sound estimated for your altitude. Strong tailwinds push `GS MACH` higher and headwinds pull it lower — it is **not** indicated airspeed (IAS) or true airspeed (TAS).
* **Outside altitude vs. cabin barometer:** Your displayed flight altitude comes from satellite positioning (either adjusted to mean sea level or shown as raw height above the reference ellipsoid). By contrast, the **Cabin Barometer** reads the air pressure *inside* a pressurized aircraft cabin — during a 35,000 ft cruise, cabin altitude normally reads roughly 6,000–8,000 ft.
* **Estimated outside temperature & reception limits:** **ISA OAT** is derived from a standard atmosphere model, not an outside probe. Aircraft window tinting, seating position away from a window, and signal reflections can reduce accuracy or delay satellite lock.

---

## Privacy & Permissions

* **100% on-device data:** Flight logs, preferences, downloaded map packs, and local diagnostic logs stay strictly on your phone.
* **Zero tracking:** No ads, no analytics, no telemetry uploads, and no accounts.
* **No cloud backups:** Android cloud and device backups are disabled for this app so your flight history stays solely on your device.
* **Strict HTTPS-only optional downloads:** Unencrypted network connections are blocked. The app makes network requests **only** when you manually tap a download button in **Map → GET MAPS**.
* **Privacy-safe diagnostics:** Optional debug log exports contain only app lifecycle, permission, GPS status, and crash details — never GPS coordinates or personal identifiers.

AeroSpeed requests only these permissions (with GPS and barometer hardware both marked optional; granting **"While using the app"** location is all that is needed — **"All the time"** background location is not requested):

| Permission | Why It Is Used |
| :--- | :--- |
| `ACCESS_FINE_LOCATION` | High-accuracy satellite positioning for live speed, altitude, track, flight logging, and satellite signal diagnostics. |
| `ACCESS_COARSE_LOCATION` | Required companion permission alongside fine location on modern Android versions. |
| `FOREGROUND_SERVICE` | Allows active flight recording or demo simulation to keep running reliably when the screen is locked or you switch apps. |
| `FOREGROUND_SERVICE_LOCATION` | Declares that the background service tracks live location while an active flight log is running. |
| `POST_NOTIFICATIONS` | Shows the ongoing flight status notification with the one-tap **Stop Tracking** action on Android 13+. |
| `INTERNET` | Optional and user-initiated only: downloads HD offline vector maps or route-corridor map tiles over HTTPS when requested on Wi-Fi. |

---

## For Developers

### Requirements & Project Details
* **JDK:** 17
* **Android SDK:** `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`
* **Application ID:** `com.aerospeed.flight`
* **Build Stack:** Gradle 8.9 wrapper, Android Gradle Plugin 8.7.3, Kotlin 2.0.21, Jetpack Compose (Material 3)
* **Layout:**
  * `app/` — Android application module and unit tests
  * `.github/workflows/android-build.yml` — GitHub Actions CI workflow
  * `LICENSE` — MIT License

### Build & Test Commands

Run from the repository root:

```powershell
# Windows (PowerShell)
.\gradlew.bat testDebugUnitTest compileDebugKotlin --no-daemon
.\gradlew.bat lintDebug lintRelease --no-daemon
.\gradlew.bat assembleDebug --no-daemon
.\gradlew.bat assembleRelease --no-daemon
```

```bash
# Linux / macOS
./gradlew testDebugUnitTest compileDebugKotlin --no-daemon
./gradlew lintDebug lintRelease --no-daemon
./gradlew assembleDebug --no-daemon
./gradlew assembleRelease --no-daemon
```

### Release Signing & CI Artifacts

Release builds enable R8 code shrinking (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`).

To sign release builds persistently across local or CI runs, configure these values (Gradle properties or environment variables):

| Variable / Secret | Purpose |
| :--- | :--- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded release keystore (CI secret decoded to a temporary keystore file during the build). |
| `ANDROID_KEYSTORE_PATH` | Local filesystem path to the release keystore (set automatically by CI from `ANDROID_KEYSTORE_BASE64`). |
| `ANDROID_KEYSTORE_PASSWORD` | Release keystore password. |
| `ANDROID_KEY_ALIAS` | Signing key alias inside the keystore. |
| `ANDROID_KEY_PASSWORD` | Signing key password. |
| `ANDROID_VERSION_CODE` *(optional)* | Optional integer override for `versionCode` (defaults to `3` locally, or `github.run_number` in CI; also supported via `-PversionCode=...`). |

When signing secrets are not configured, Gradle falls back to the debug keystore (with a CI warning), which is not upgrade-compatible across separate CI builds.

On pushes and pull requests to `main` touching Android/Gradle files or the workflow (and on manual `workflow_dispatch`), `.github/workflows/android-build.yml` (using commit-SHA-pinned GitHub Actions):
1. Checks out the repository using a SHA-256-compatible `git clone` / `checkout` flow and validates the Gradle wrapper.
2. Runs `./gradlew testDebugUnitTest lintDebug lintRelease --no-daemon`.
3. Builds `./gradlew assembleRelease --no-daemon` (signing if secrets are configured).
4. Uploads two artifacts (30-day retention):
   * **`AeroSpeed-Android-APK`** — `app/build/outputs/apk/release/*.apk`
   * **`AeroSpeed-R8-Mapping`** — `app/build/outputs/mapping/release/mapping.txt` (for de-obfuscating release stack traces)

### Bundled Offline Assets
* `app/src/main/assets/world_land_110m.json` (~76 KB) — lightweight built-in world landmass outline
* `app/src/main/assets/airports.json` (~25 KB) — 197 global and regional airports with elevation, search aliases, and timezone metadata
* `app/src/main/assets/egm96_grid.json` (~1 KB) — coarse 15° EGM96 geoid undulation fallback grid when Android native MSL altitude is unavailable

### Data & Map Attribution
* **Natural Earth** — Public domain 110m bundled landmass geometry and optional 50m HD coastlines, country borders, lakes, and populated places (fetched on demand via the [`martynafford/natural-earth-geojson`](https://github.com/martynafford/natural-earth-geojson) mirror).
* **CARTO** — Optional **Dark Map** corridor basemap tiles (`basemaps.cartocdn.com/dark_all`), © OpenStreetMap contributors, © CARTO.
* **Esri** — Optional **Satellite** corridor basemap tiles (`World_Imagery` via ArcGIS Online).
* **EGM96** — Coarse 15° geoid height grid for offline sea-level altitude adjustment fallback.

### License

Licensed under the [MIT License](LICENSE).
