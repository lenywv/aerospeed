# AeroSpeed

**AeroSpeed** is an offline-first Android flight telemetry app built for air travel and window-seat passengers. It turns your phone into a live flight dashboard with real-time ground speed, altitude, route progress, an offline moving map, a satellite constellation monitor, a flight logbook, and a pure-black night window HUD — all working in **Airplane Mode** with no Wi-Fi or cellular signal.

---

## Smart Battery & Background Behavior

AeroSpeed is designed to respect your battery on long travel days and between flights:

* **15-second idle auto-stop:** When you leave the app and no flight log or demo simulation is active, background tracking stops automatically after **15 seconds**.
* **Motion sensors pause in the background:** G-force sampling stops automatically whenever you switch away from AeroSpeed or lock the screen, and resumes when you return to the app.
* **Instant Stop Tracking control:** Tap **Stop Tracking** right in the persistent notification (alongside a quick **Pause / Record** action) — or **STOP GPS** on **Cockpit** or **Flights** — to shut tracking down immediately and keep it stopped until you explicitly start tracking again.
* **Background recording only when needed:** Tracking stays active in the background only while a flight is actively recording or a demo simulation is running. Swiping the app away while idle stops it cleanly.
* **Long-haul display helpers:** Optional **Keep Screen Awake** and **OLED Dimmed Battery Saver** toggles live in the top-bar **Settings & Tools** sheet for comfortable window-seat viewing.

---

## App Tour

AeroSpeed is organized into four tabs plus a fullscreen window HUD. Two display themes are included: **Cockpit** (dark cyan instrumentation) and **Night Red** (pure-black red lighting for dark cabins, toggled inside the top-bar **Settings & Tools** sheet). The top bar also shows your flight phase, a live **REC** badge while recording (tap to open **Flights**), and a GPS accuracy pill (`OFF` when stopped; tap to open **Satellites**).

### Cockpit
* **Ground Speed & Units:** Large live readout selectable between **KTS**, **KM/H**, **MPH**, and **MACH**, paired with a horizontal speed bar plus **MAX**, **AVG**, and companion **GS MACH** / knots metrics.
* **Altitude & Vertical Speed:** Choose **FT**, **M**, or **FL** (sea-level geoid correction can be toggled in **Settings & Tools**), vertical speed indicator (**FT / MIN** while climbing or descending, **LEVEL** in cruise), **MAX ALT**, and estimated standard-atmosphere outside temperature (**OUTSIDE TEMP**).
* **Primary Control Bar:** Elevated one-tap **RECORD / PAUSE**, **STOP GPS / START GPS** (with confirmation before stopping an active recording), and **HUD** buttons placed directly beneath altitude for quick access without scrolling.
* **Route & Local ETA:** Search **5,338 commercial airports** worldwide by IATA code, city, country, or alias (with a nearest-airport suggestion when locked, a **CLEAR** route button, and a swap button between **FROM** and **TO**). Shows great-circle progress, remaining distance, time left, and destination **LOCAL ETA** adjusted for daylight saving time.
* **Compass, Barometer & G-Force:** Live ground-track compass rose showing bearing to your destination when a route is set, cabin barometer pressure and equivalent cabin altitude on supported phones, live G-force readout with tap-to-reset **MIN/MAX** peaks, and session distance/duration.
* **Nearest Place & Profile Chart:** Displays the closest city or airport (tap to copy coordinates to the clipboard), a clickable satellite count chip opening **Satellites**, and a live altitude/speed flight profile chart.

### Settings & Tools (Top-Bar Gear Button)
* **Cockpit & Battery Preferences:** Full-row switches for **Keep Screen Awake**, **Night-Vision Red Cockpit**, **OLED Dimmed Battery Saver**, **MSL Geoid Correction** (showing the active offset when locked), and **Dead Reckoning on Signal Loss**. When cabin GPS drops mid-flight, optional **ESTIMATED** mode projects your position from the last real heading and speed with clear amber badges and a dashed map path — estimated points are never saved to GPX logs.
* **Demo Flight Simulator:** Start or stop the built-in simulated jet flight to test every screen from your desk (warns before saving & resetting an active live session).
* **Diagnostics & Crash Log:** View size and share a rolling local log (capped at 200 KB) of service lifecycle, permission, GPS restart, and crash events — no coordinates or personal identifiers are recorded.

### Map
* **Offline Moving Map & 3D Globe:** Full-screen map supporting four layers — **VECTOR**, **DARK MAP**, **SATELLITE**, and a hardware-accelerated OpenGL ES 3.0 **GLOBE** view. Gestures include smooth pinch-to-zoom, drag orbit/pan (with fling inertia on 2D layers), double-tap to zoom in, two-finger tap to zoom out (2D), **Zoom +/-**, **Fit Route**, recenter/follow-plane controls, and a live **Day/Night Solar Terminator**.
* **Interactive 3D Globe Mode:** Works completely offline right out of the box with zero extra APK bloat using a procedural deep-navy globe and Natural Earth coastlines and borders. Add the optional **3D Globe Pack (~3.5 MB)** for **NASA Blue Marble** daylight imagery, **GEBCO** displaced mountain relief, and **Black Marble** night city lights blended across a live solar terminator with an atmospheric rim glow, plus elevated 3D great-circle route arcs, altitude-raised flight tracks, and orbit/follow camera controls.
* **Route, Trail & Replay Overlays:** Draws your dashed great-circle route arc, flown flight trail, dashed amber dead-reckoning projection (when enabled during signal loss), aircraft marker, airports, and (when installed) world city labels. Opening any saved flight from **Flights** replays its full track on both 2D maps and the 3D Globe with start/end markers and a **BACK TO LIVE** pill.
* **One-Tap Offline Map Downloads:** Layer tabs flag packs that aren't cached yet, and a one-tap download pill appears right above the bottom telemetry strip for **3D Globe**, **HD Borders & Cities**, or uncached **Dark Map** / **Satellite** views — complete with an inline live progress bar and cancel button. Tap **MAPS** (changes to **HD OK** once installed) on Wi-Fi before boarding to manage:
  * **3D Globe Pack (~3.5 MB):** NASA Blue Marble day imagery, GEBCO 3D elevation relief, and Black Marble night city lights.
  * **HD World Borders & Cities (~4.5 MB):** sharper 50m coastlines, country borders, lakes, and 1,200+ world cities.
  * **Current Area & Route Corridor Tile Packs (`Z3–Z7`):** cached **Dark Map** (powered by **Esri World Dark Gray Base**, no API key required) or **Satellite** imagery for the visible map region or along your selected route, with smooth scaling past `Z7` and automatic fallback to the offline vector map wherever tiles are absent.
  * **Per-layer Storage Controls:** Inspect and clear the **3D Globe Pack**, **HD World Borders & Cities**, **Dark Map** tiles, or **Satellite** tiles independently with confirmation prompts.

### Satellites
* **Polar Sky Plot:** Live positions of satellites across **GPS**, **Galileo**, **GLONASS**, **BeiDou**, and **NavIC** (plus **QZSS** and **SBAS** when reported by your phone), with a complete constellation legend. Filled circles indicate satellites actively used in your position fix; outlined circles are tracked in view.
* **Signal Quality (`C/N0`):** Summary strip (**IN FIX**, **IN VIEW**, **ACCURACY**, **SYSTEMS**), a quick RF key (`≥25 dB-Hz` good), and color-coded signal strength bars showing the strongest satellites in view.
* **Cold-Start Guide & Controls:** While actively searching for an in-flight lock, displays elapsed search time and placement tips alongside a **RESTART GPS** (or **START GPS** when stopped) button.

### Flights
* **Clean Flight Logbook First:** When idle, the **Saved Flight Logbook** appears right at the top with a compact GPS status strip underneath. While a flight is actively recording (or has recorded points), a compact **Active Flight** card appears above the list with **PAUSE / RECORD**, **NEW FLIGHT**, and **STOP GPS / START GPS** controls. Real flights also auto-start recording once airborne above **75 kts** unless paused manually.
* **GPX 1.1 Import & Export:** Tap **IMPORT GPX** to bring in compatible `.gpx` tracks directly into your offline logbook, or tap **Share** on any flight to export a standard **GPX 1.1** file (including speed, heading, altitude, accuracy, satellite count, flight phase, and cabin pressure where available).
* **Flight Detail Sheet & Map Replay:** Tap any saved flight card to inspect full stats (unit-consistent distance, max speed, max altitude, duration, G-force peaks, and point count) plus its altitude/speed profile chart, **VIEW ON MAP**, **EDIT ROUTE**, **EXPORT GPX**, and **DELETE** (protected while a flight is marked `LIVE`).

### Window HUD
* **Night Window Reflection:** Pure-black high-contrast fullscreen display built to sit on a window ledge or reflect off aircraft glass at night.
* **Customizable Display:** Shows ground speed, altitude, track, vertical speed, and remaining flight time (when a destination is selected). Choose **NORMAL**, **WINDOW FLIP**, or **MIRROR H** orientation and **HUD GREEN**, **CYAN**, or **NIGHT RED** color.
* **Immersive Controls:** Automatically raises screen brightness for reflection and hides system bars. Tap anywhere to hide or show controls, and exit via the **EXIT** pill or the Android Back button.

---

## Quick Start

### Pre-Flight (on Wi-Fi / on the ground)
1. Open AeroSpeed and allow **"While using the app"** location access (AeroSpeed never requests **"All the time"** background location) — plus notifications if you want the live status bar readout with quick **Pause / Record** and **Stop Tracking** actions.
2. *(Optional)* In **Cockpit**, pick your **FROM** and **TO** airports to enable the great-circle route, progress bar, and local ETA.
3. *(Optional)* In **Map**, use the one-tap download pill or tap **MAPS** to grab the **3D Globe Pack (~3.5 MB)**, **HD World Borders & Cities (~4.5 MB)**, and/or **Dark Map** or **Satellite** imagery for your route corridor or current map area for permanent offline viewing.
4. *(Optional)* Try everything from your desk by opening the top-bar **Settings & Tools** button and starting the **Demo Flight Simulator**. Simulated flights are clearly tagged `SIM` and never overwrite real recorded flights.

### In-Flight (Airplane Mode)
1. Switch on **Airplane Mode** — satellite positioning is receive-only and continues working normally on modern Android devices.
2. Hold or rest your phone flat against the window glass (away from the metal fuselage wall). Without cellular assistance, a first lock typically takes **1–3 minutes**.
3. Open **Satellites** to watch signal bars climb above ~25 dB-Hz until the top-bar GPS badge turns green.
4. Browse **Cockpit** or **Map**, or tap **HUD** in **Cockpit** on night flights. Recording begins automatically once ground speed exceeds **75 kts** (or tap **RECORD** anytime).

### Post-Flight
1. Open **Flights** to review your recorded trip summary, tap any flight card to view its profile chart or edit its route, or tap the map icon to replay the track on **Map**.
2. Tap **Share** on a flight to export it as a **GPX 1.1** track file, or tap **IMPORT GPX** to bring saved tracks back into your logbook.
3. Tap **STOP GPS** (or **Stop Tracking** in the notification) once you're off the plane — or simply leave the app idle and let it shut down after 15 seconds.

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
* **Strict HTTPS-only optional downloads:** Unencrypted network connections are blocked. The app makes network requests **only** when you manually tap a download button in **Map** (the on-screen pill or **MAPS** sheet).
* **Privacy-safe diagnostics:** Optional debug log exports contain only app lifecycle, permission, GPS status, and crash details — never GPS coordinates or personal identifiers.

AeroSpeed requests only these permissions (with GPS and barometer hardware both marked optional; granting **"While using the app"** location is all that is needed — **"All the time"** background location is not requested):

| Permission | Why It Is Used |
| :--- | :--- |
| `ACCESS_FINE_LOCATION` | High-accuracy satellite positioning for live speed, altitude, track, flight logging, and satellite signal diagnostics. |
| `ACCESS_COARSE_LOCATION` | Required companion permission alongside fine location on modern Android versions. |
| `FOREGROUND_SERVICE` | Allows active flight recording or demo simulation to keep running reliably when the screen is locked or you switch apps. |
| `FOREGROUND_SERVICE_LOCATION` | Declares that the background service tracks live location while an active flight log is running. |
| `POST_NOTIFICATIONS` | Shows the ongoing flight status notification with the one-tap **Stop Tracking** action on Android 13+. |
| `INTERNET` | Optional and user-initiated only: downloads optional 3D Globe textures, HD offline vector maps, or Dark/Satellite map tiles over HTTPS when requested on Wi-Fi. |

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
* `app/src/main/assets/world_land_110m.json` (~75 KB) — lightweight built-in world landmass outline
* `app/src/main/assets/airports.json` (~737 KB) — 5,338 commercial airports worldwide with elevation, search aliases, and timezone metadata
* `app/src/main/assets/egm96_grid.json` (~1 KB) — coarse 15° EGM96 geoid undulation fallback grid when Android native MSL altitude is unavailable

### Data & Map Attribution
* **Natural Earth** — Public domain 110m bundled landmass geometry and optional 50m HD coastlines, country borders, lakes, and populated places (fetched on demand via the [`martynafford/natural-earth-geojson`](https://github.com/martynafford/natural-earth-geojson) mirror).
* **NASA / GEBCO** — Optional **3D Globe** textures fetched on demand from NASA: Blue Marble daylight imagery, GEBCO elevation relief, and Black Marble night city lights.
* **Esri** — Optional **Dark Map** tiles (`Canvas/World_Dark_Gray_Base` via ArcGIS Online, no API key required; © Esri, HERE, Garmin, OpenStreetMap contributors) and **Satellite** tiles (`World_Imagery` via ArcGIS Online; © Esri, Maxar, Earthstar Geographics).
* **EGM96** — Coarse 15° geoid height grid for offline sea-level altitude adjustment fallback.

### License

Licensed under the [MIT License](LICENSE).
