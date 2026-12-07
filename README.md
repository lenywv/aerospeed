# ✈️ AeroSpeed — In-Flight Offline GPS Tracker

**AeroSpeed** is an offline aviation-grade GPS speedometer, altimeter, and flight recorder designed specifically for airline passengers to track real-time flight metrics while in **Airplane Mode** without any Wi-Fi or cellular internet.

---

## 🌟 Key Features

* **100% Offline (Zero Internet Required):** Powered by an offline Service Worker (`sw.js`). Once installed, it launches and runs in the air with zero connectivity.
* **Aviation Glass Cockpit Display:**
  * **Ground Speed:** Readouts in **Knots (KTS)** (aviation standard), **KM/H**, **MPH**, and **Mach number**.
  * **Speed Tape Bar:** Dynamic Boeing/Airbus style visual speed tape.
  * **Altimeter:** Displays altitude in **Feet (FT)**, **Meters (M)**, and **Flight Level (FL)** (e.g., `FL360` = 36,000 ft).
  * **Vertical Speed Indicator (VSI):** Measures real-time climb and descent rates in **ft/min** with trend arrows.
  * **Estimated Mach & Outside Air Temperature (OAT):** Computed using standard ISA atmospheric lapse rate models.
* **Compass & Track Angle:** Dynamic rotating compass rose showing actual ground track bearing ($0^\circ - 360^\circ$).
* **G-Force & Turbulence Detector:** Uses the phone's internal accelerometer to monitor instantaneous G-forces and turbulence bumps.
* **Screen Wake Lock (Window Mode):** Automatically keeps your phone screen awake while resting against the window armrest.
* **HUD Night Mode:** Flips the display horizontally so you can place the phone on the window ledge at night and view the speed reflected on the window.
* **Flight Breadcrumb Trajectory:** Visualizes your flight path on an offline aviation canvas grid without needing online map tiles.
* **1-Click GPX Export:** Saves your flight track with coordinates, altitude, speed, and timestamps as a standard `.gpx` file for Google Earth, ForeFlight, or Strava.
* **Ground Simulator / Demo Mode:** Test all instruments and climb profiles right now while sitting at your desk!

---

## 📱 How to Install on Android

### Option A: Local Wi-Fi (Fastest for testing)
1. Ensure your PC and Android phone are connected to the same Wi-Fi network.
2. Run the server on your PC:
   ```bash
   python serve.py
   ```
3. Look at the network URL printed in the terminal (e.g., `http://192.168.0.4:8080`).
4. Open **Google Chrome** on your Android phone and visit that URL.
5. Tap the three dots menu (**⋮**) in Chrome and tap **"Install app"** or **"Add to Home screen"**.
6. The AeroSpeed icon will appear on your Android home screen and app drawer!

### Option B: Free 1-Click Online Hosting (Install from anywhere)
Because AeroSpeed is a static Progressive Web App (PWA), you can drop this folder into:
* **GitHub Pages**
* **Vercel** (`npx vercel`)
* **Netlify** / **Cloudflare Pages**

Once deployed, open the HTTPS link on your Android phone and tap **Install App**.

---

## ✈️ Tips for Tracking GPS on an Airplane

1. **Window Seat is Required:**
   The metal and carbon-composite fuselage of commercial airliners blocks satellite radio signals. Place or hold your phone close to the window.
2. **Keep Airplane Mode ON:**
   GPS is a passive receiver that does not transmit radio waves. On modern Android versions, Airplane Mode keeps GPS active.
3. **Wait for Satellite Lock (Cold Start):**
   Without internet (A-GPS), downloading satellite ephemeris data directly from satellites can take **1 to 3 minutes**. Once locked, updates are instantaneous (1 Hz).
4. **Civilian Speed Limits (COCOM Limits):**
   Commercial flights cruise between **450–580 knots (500–650 mph)** at **30,000–42,000 feet**, which is well within civilian GPS limits.
