// AeroSpeed v2.0 - High-Reliability Offline In-Flight GPS Speedometer & Moving Map
(() => {
  'use strict';

  const STORAGE_KEY = 'aerospeed_state_v2';
  const TILE_CACHE_NAME = 'aerospeed-map-tiles-v2';

  // --- Application State ---
  const state = {
    speedUnit: 'kts',          // 'kts', 'kmh', 'mph', 'mach'
    altUnit: 'ft',             // 'ft', 'm', 'fl'
    isRecording: false,
    isSimulating: false,
    hudOpen: false,
    hudMirrored: true,
    hasFix: false,
    hasAltitude: false,
    rawSpeedMS: 0,
    rawAltM: 0,
    rawHeading: null,
    compassContinuousDeg: 0,
    planeMarkerContinuousDeg: 0,
    maxSpeedMS: 0,
    maxAltM: 0,
    totalDistanceM: 0,
    recordedPoints: [],        // Logged points for GPX & flight stats
    liveTrail: [],             // Lightweight trail shown on map even before pressing Record
    profileHistory: [],        // { t, altM, speedMS } capped for sparkline
    lastPosition: null,
    lastTime: null,
    lastFixTimestamp: 0,
    vsiFPM: 0,
    gForce: 1.0,
    gMin: 1.0,
    gMax: 1.0,
    flightStartTime: null,
    flightElapsedSeconds: 0,
    timerInterval: null,
    simInterval: null,
    wakeLock: null,
    wakeLockWanted: true,
    // Route State
    depAirport: null,
    arrAirport: null,
    routeArcPoints: [],        // [[lat, lon], ...]
    // Map State
    mapEngine: 'leaflet',      // 'leaflet' or 'vector'
    currentTileLayer: 'dark',
    cacheZoomRange: 'cruise',  // 'cruise', 'regional', 'local'
    cancelTileCache: false,
    mapCenterLon: 77.1,
    mapCenterLat: 22.0,
    mapZoom: 1.2,
    followPlane: true,
    currentLat: 0,
    currentLon: 0
  };

  // --- DOM Elements ---
  const el = {
    flightPhaseBadge: document.getElementById('flightPhaseBadge'),
    installAppBtn: document.getElementById('installAppBtn'),
    gpsBadge: document.getElementById('gpsBadge'),
    gpsStatusText: document.getElementById('gpsStatusText'),
    wakeLockBadge: document.getElementById('wakeLockBadge'),
    wakeLockText: document.getElementById('wakeLockText'),
    tipBanner: document.getElementById('tipBanner'),
    dismissTipBtn: document.getElementById('dismissTipBtn'),
    // Route
    depAirportInput: document.getElementById('depAirportInput'),
    arrAirportInput: document.getElementById('arrAirportInput'),
    airportList: document.getElementById('airportList'),
    swapRouteBtn: document.getElementById('swapRouteBtn'),
    clearRouteBtn: document.getElementById('clearRouteBtn'),
    routeBearingText: document.getElementById('routeBearingText'),
    routeProgressPanel: document.getElementById('routeProgressPanel'),
    routeDepCode: document.getElementById('routeDepCode'),
    routeArrCode: document.getElementById('routeArrCode'),
    routePercentText: document.getElementById('routePercentText'),
    routeBarFill: document.getElementById('routeBarFill'),
    routePlaneDot: document.getElementById('routePlaneDot'),
    routeRemDist: document.getElementById('routeRemDist'),
    routeEtaTime: document.getElementById('routeEtaTime'),
    routeTotalDist: document.getElementById('routeTotalDist'),
    // Speed & Altitude
    speedUnitSelector: document.getElementById('speedUnitSelector'),
    altUnitSelector: document.getElementById('altUnitSelector'),
    speedValue: document.getElementById('speedValue'),
    speedUnit: document.getElementById('speedUnit'),
    speedTape: document.getElementById('speedTape'),
    maxSpeedValue: document.getElementById('maxSpeedValue'),
    avgSpeedValue: document.getElementById('avgSpeedValue'),
    machEstimate: document.getElementById('machEstimate'),
    altValue: document.getElementById('altValue'),
    altUnitLabel: document.getElementById('altUnitLabel'),
    vsiArrow: document.getElementById('vsiArrow'),
    vsiText: document.getElementById('vsiText'),
    maxAltValue: document.getElementById('maxAltValue'),
    isaTemp: document.getElementById('isaTemp'),
    climbStatus: document.getElementById('climbStatus'),
    // Compass & Telemetry
    compassDial: document.getElementById('compassDial'),
    headingText: document.getElementById('headingText'),
    cardinalDirection: document.getElementById('cardinalDirection'),
    pointCountText: document.getElementById('pointCountText'),
    distCovered: document.getElementById('distCovered'),
    flightTimer: document.getElementById('flightTimer'),
    gpsAccuracy: document.getElementById('gpsAccuracy'),
    gForceValue: document.getElementById('gForceValue'),
    gForcePeaks: document.getElementById('gForcePeaks'),
    coordsDisplay: document.getElementById('coordsDisplay'),
    copyCoordsBtn: document.getElementById('copyCoordsBtn'),
    // Map
    btnEngineLeaflet: document.getElementById('btnEngineLeaflet'),
    btnEngineVector: document.getElementById('btnEngineVector'),
    layerSelectorGroup: document.getElementById('layerSelectorGroup'),
    vectorPresetGroup: document.getElementById('vectorPresetGroup'),
    btnMapWorld: document.getElementById('btnMapWorld'),
    btnMapRegional: document.getElementById('btnMapRegional'),
    btnMapClose: document.getElementById('btnMapClose'),
    btnZoomIn: document.getElementById('btnZoomIn'),
    btnZoomOut: document.getElementById('btnZoomOut'),
    btnRecenter: document.getElementById('btnRecenter'),
    btnOpenCacheModal: document.getElementById('btnOpenCacheModal'),
    cacheDrawer: document.getElementById('cacheDrawer'),
    btnCloseCacheDrawer: document.getElementById('btnCloseCacheDrawer'),
    cacheZoomSelector: document.getElementById('cacheZoomSelector'),
    btnCacheRouteCorridor: document.getElementById('btnCacheRouteCorridor'),
    btnStartCacheTiles: document.getElementById('btnStartCacheTiles'),
    btnCancelCacheTiles: document.getElementById('btnCancelCacheTiles'),
    btnClearTileCache: document.getElementById('btnClearTileCache'),
    cacheSizeText: document.getElementById('cacheSizeText'),
    cacheProgressContainer: document.getElementById('cacheProgressContainer'),
    cacheProgressStatus: document.getElementById('cacheProgressStatus'),
    cacheProgressPercent: document.getElementById('cacheProgressPercent'),
    cacheProgressBar: document.getElementById('cacheProgressBar'),
    leafletMap: document.getElementById('leafletMap'),
    flightCanvas: document.getElementById('flightCanvas'),
    mapHudText: document.getElementById('mapHudText'),
    offlineNetBadge: document.getElementById('offlineNetBadge'),
    // Profile Sparkline
    profileCanvas: document.getElementById('profileCanvas'),
    // Controls
    recordFlightBtn: document.getElementById('recordFlightBtn'),
    recordBtnText: document.getElementById('recordBtnText'),
    resetFlightBtn: document.getElementById('resetFlightBtn'),
    exportGpxBtn: document.getElementById('exportGpxBtn'),
    hudModeBtn: document.getElementById('hudModeBtn'),
    simModeBtn: document.getElementById('simModeBtn'),
    simBtnText: document.getElementById('simBtnText'),
    // Dedicated HUD Overlay
    hudOverlay: document.getElementById('hudOverlay'),
    hudContent: document.getElementById('hudContent'),
    hudToggleMirrorBtn: document.getElementById('hudToggleMirrorBtn'),
    hudExitBtn: document.getElementById('hudExitBtn'),
    hudSpeedValue: document.getElementById('hudSpeedValue'),
    hudSpeedUnit: document.getElementById('hudSpeedUnit'),
    hudAltValue: document.getElementById('hudAltValue'),
    hudHeadingValue: document.getElementById('hudHeadingValue'),
    hudVsiValue: document.getElementById('hudVsiValue'),
    hudEtaBlock: document.getElementById('hudEtaBlock'),
    hudEtaValue: document.getElementById('hudEtaValue')
  };

  const canvasCtx = el.flightCanvas ? el.flightCanvas.getContext('2d') : null;
  const profileCtx = el.profileCanvas ? el.profileCanvas.getContext('2d') : null;

  // --- Helpers: Math & Aviation ---
  const DEG2RAD = Math.PI / 180;
  const RAD2DEG = 180 / Math.PI;

  function shortestAngleDelta(fromDeg, toDeg) {
    return ((toDeg - fromDeg + 540) % 360) - 180;
  }

  function haversineDistanceMeters(lat1, lon1, lat2, lon2) {
    const R = 6371000;
    const dLat = (lat2 - lat1) * DEG2RAD;
    const dLon = (lon2 - lon1) * DEG2RAD;
    const a = Math.sin(dLat / 2) ** 2 +
              Math.cos(lat1 * DEG2RAD) * Math.cos(lat2 * DEG2RAD) *
              Math.sin(dLon / 2) ** 2;
    return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }

  function calculateBearing(lat1, lon1, lat2, lon2) {
    const dLon = (lon2 - lon1) * DEG2RAD;
    const y = Math.sin(dLon) * Math.cos(lat2 * DEG2RAD);
    const x = Math.cos(lat1 * DEG2RAD) * Math.sin(lat2 * DEG2RAD) -
              Math.sin(lat1 * DEG2RAD) * Math.cos(lat2 * DEG2RAD) * Math.cos(dLon);
    return (Math.atan2(y, x) * RAD2DEG + 360) % 360;
  }

  // Spherical linear interpolation for Great Circle route arcs
  function generateGreatCircleArc(lat1, lon1, lat2, lon2, numSteps = 48) {
    const p1 = lat1 * DEG2RAD, l1 = lon1 * DEG2RAD;
    const p2 = lat2 * DEG2RAD, l2 = lon2 * DEG2RAD;
    const x1 = Math.cos(p1) * Math.cos(l1), y1 = Math.cos(p1) * Math.sin(l1), z1 = Math.sin(p1);
    const x2 = Math.cos(p2) * Math.cos(l2), y2 = Math.cos(p2) * Math.sin(l2), z2 = Math.sin(p2);
    const dot = Math.max(-1, Math.min(1, x1 * x2 + y1 * y2 + z1 * z2));
    const omega = Math.acos(dot);
    if (omega < 1e-6) return [[lat1, lon1], [lat2, lon2]];

    const sinOmega = Math.sin(omega);
    const pts = [];
    for (let i = 0; i <= numSteps; i++) {
      const f = i / numSteps;
      const a = Math.sin((1 - f) * omega) / sinOmega;
      const b = Math.sin(f * omega) / sinOmega;
      const x = a * x1 + b * x2;
      const y = a * y1 + b * y2;
      const z = a * z1 + b * z2;
      const lat = Math.atan2(z, Math.sqrt(x * x + y * y)) * RAD2DEG;
      const lon = Math.atan2(y, x) * RAD2DEG;
      pts.push([lat, lon]);
    }
    return pts;
  }

  function getSpeedOfSoundAtAltitude(altMeters) {
    const clampedAlt = Math.max(0, altMeters);
    const tempC = clampedAlt <= 11000 ? 15.0 - (0.0065 * clampedAlt) : -56.5;
    const tempK = tempC + 273.15;
    const speedOfSound = 20.05 * Math.sqrt(Math.max(1, tempK));
    return { speedOfSound, tempC };
  }

  function speedInUnit(ms, unit) {
    switch (unit) {
      case 'kts': return ms * 1.94384;
      case 'kmh': return ms * 3.6;
      case 'mph': return ms * 2.23694;
      case 'mach': {
        const atm = getSpeedOfSoundAtAltitude(state.hasAltitude ? state.rawAltM : 0);
        return ms / atm.speedOfSound;
      }
      default: return ms;
    }
  }

  function altInUnit(meters, unit) {
    switch (unit) {
      case 'ft': return meters * 3.28084;
      case 'm': return meters;
      case 'fl': return (meters * 3.28084) / 100;
      default: return meters;
    }
  }

  function detectFlightPhase() {
    const kts = state.rawSpeedMS * 1.94384;
    const altFt = state.hasAltitude ? state.rawAltM * 3.28084 : 0;
    const vsi = state.vsiFPM;

    if (!state.hasFix && !state.isSimulating) return 'STANDBY';
    if (kts < 12 && altFt < 1500) return 'GROUND';
    if (kts >= 12 && kts < 65 && altFt < 2000) return 'TAXI';
    if (kts >= 65 && vsi > 350 && altFt < 8000) return 'TAKEOFF';
    if (vsi > 300 && kts > 80) return 'CLIMB';
    if (vsi < -300 && kts > 80) return 'DESCENT';
    if (kts >= 140) return 'CRUISE';
    return 'IN FLIGHT';
  }

  function formatDuration(totalSeconds) {
    const hrs = Math.floor(totalSeconds / 3600).toString().padStart(2, '0');
    const mins = Math.floor((totalSeconds % 3600) / 60).toString().padStart(2, '0');
    const secs = Math.floor(totalSeconds % 60).toString().padStart(2, '0');
    return `${hrs}:${mins}:${secs}`;
  }

  // --- Persistence (localStorage) ---
  let saveDebounceTimer = null;
  function saveStateDebounced() {
    if (saveDebounceTimer) clearTimeout(saveDebounceTimer);
    saveDebounceTimer = setTimeout(saveStateNow, 1500);
  }

  function saveStateNow() {
    try {
      // Cap saved track points so localStorage never overflows quota
      const pts = state.recordedPoints.length > 1500
        ? state.recordedPoints.filter((_, i) => i % Math.ceil(state.recordedPoints.length / 1500) === 0)
        : state.recordedPoints;
      const payload = {
        speedUnit: state.speedUnit,
        altUnit: state.altUnit,
        mapEngine: state.mapEngine,
        currentTileLayer: state.currentTileLayer,
        depCode: state.depAirport ? state.depAirport.c : '',
        arrCode: state.arrAirport ? state.arrAirport.c : '',
        maxSpeedMS: state.maxSpeedMS,
        maxAltM: state.maxAltM,
        totalDistanceM: state.totalDistanceM,
        flightElapsedSeconds: state.flightElapsedSeconds,
        gMin: state.gMin,
        gMax: state.gMax,
        recordedPoints: pts,
        tipDismissed: el.tipBanner && el.tipBanner.style.display === 'none'
      };
      localStorage.setItem(STORAGE_KEY, JSON.stringify(payload));
    } catch (err) {
      console.warn('[AeroSpeed] Could not persist state:', err);
    }
  }

  function loadSavedState() {
    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      if (!raw) return;
      const saved = JSON.parse(raw);

      if (saved.speedUnit) state.speedUnit = saved.speedUnit;
      if (saved.altUnit) state.altUnit = saved.altUnit;
      if (saved.mapEngine) state.mapEngine = saved.mapEngine;
      if (saved.currentTileLayer) state.currentTileLayer = saved.currentTileLayer;
      if (typeof saved.maxSpeedMS === 'number') state.maxSpeedMS = saved.maxSpeedMS;
      if (typeof saved.maxAltM === 'number') state.maxAltM = saved.maxAltM;
      if (typeof saved.totalDistanceM === 'number') state.totalDistanceM = saved.totalDistanceM;
      if (typeof saved.flightElapsedSeconds === 'number') state.flightElapsedSeconds = saved.flightElapsedSeconds;
      if (typeof saved.gMin === 'number') state.gMin = saved.gMin;
      if (typeof saved.gMax === 'number') state.gMax = saved.gMax;
      if (Array.isArray(saved.recordedPoints)) {
        state.recordedPoints = saved.recordedPoints;
        state.liveTrail = saved.recordedPoints.slice(-600);
      }
      if (saved.tipDismissed && el.tipBanner) {
        el.tipBanner.style.display = 'none';
      }

      // Sync unit button UI
      el.speedUnitSelector.querySelectorAll('.unit-btn').forEach((b) => {
        b.classList.toggle('active', b.dataset.unit === state.speedUnit);
      });
      el.altUnitSelector.querySelectorAll('.unit-btn').forEach((b) => {
        b.classList.toggle('active', b.dataset.unit === state.altUnit);
      });

      if (saved.depCode) el.depAirportInput.value = saved.depCode;
      if (saved.arrCode) el.arrAirportInput.value = saved.arrCode;
    } catch (err) {
      console.warn('[AeroSpeed] Failed to restore state:', err);
    }
  }

  // --- PWA Installation Prompt ---
  let deferredInstallPrompt = null;
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault();
    deferredInstallPrompt = e;
    if (el.installAppBtn) el.installAppBtn.style.display = 'inline-flex';
  });

  if (el.installAppBtn) {
    el.installAppBtn.addEventListener('click', async () => {
      if (!deferredInstallPrompt) return;
      deferredInstallPrompt.prompt();
      await deferredInstallPrompt.userChoice;
      deferredInstallPrompt = null;
      el.installAppBtn.style.display = 'none';
    });
  }

  window.addEventListener('appinstalled', () => {
    if (el.installAppBtn) el.installAppBtn.style.display = 'none';
  });

  if (window.matchMedia('(display-mode: standalone)').matches || window.navigator.standalone === true) {
    if (el.installAppBtn) el.installAppBtn.style.display = 'none';
  }

  // --- Service Worker Registration ---
  if ('serviceWorker' in navigator) {
    let swRefreshing = false;
    const hadController = Boolean(navigator.serviceWorker.controller);
    navigator.serviceWorker.addEventListener('controllerchange', () => {
      if (hadController && !swRefreshing) {
        swRefreshing = true;
        window.location.reload();
      }
    });

    window.addEventListener('load', () => {
      navigator.serviceWorker.register('./sw.js')
        .then((reg) => console.log('[AeroSpeed] ServiceWorker active:', reg.scope))
        .catch((err) => console.warn('[AeroSpeed] SW registration failed:', err));
    });
  }

  // --- Online / Offline Network Indicator ---
  function updateOnlineBadge() {
    if (!el.offlineNetBadge) return;
    if (navigator.onLine) {
      el.offlineNetBadge.textContent = 'ONLINE';
      el.offlineNetBadge.classList.remove('offline');
    } else {
      el.offlineNetBadge.textContent = 'OFFLINE MODE';
      el.offlineNetBadge.classList.add('offline');
    }
  }
  window.addEventListener('online', updateOnlineBadge);
  window.addEventListener('offline', updateOnlineBadge);
  updateOnlineBadge();

  // --- Honest Screen Wake Lock ---
  function updateWakeLockUI(isActive) {
    if (!el.wakeLockBadge || !el.wakeLockText) return;
    if (isActive) {
      el.wakeLockBadge.classList.add('badge-active');
      el.wakeLockText.textContent = '🔆 AWAKE ON';
    } else {
      el.wakeLockBadge.classList.remove('badge-active');
      el.wakeLockText.textContent = '🌙 AWAKE OFF';
    }
  }

  async function acquireWakeLock() {
    if (!('wakeLock' in navigator) || !state.wakeLockWanted) {
      updateWakeLockUI(false);
      return;
    }
    try {
      if (state.wakeLock) return;
      const lock = await navigator.wakeLock.request('screen');
      state.wakeLock = lock;
      updateWakeLockUI(true);
      lock.addEventListener('release', () => {
        state.wakeLock = null;
        updateWakeLockUI(false);
      });
    } catch (_) {
      state.wakeLock = null;
      updateWakeLockUI(false);
    }
  }

  async function releaseWakeLock() {
    if (state.wakeLock) {
      try { await state.wakeLock.release(); } catch (_) {}
      state.wakeLock = null;
    }
    updateWakeLockUI(false);
  }

  if (el.wakeLockBadge) {
    el.wakeLockBadge.addEventListener('click', () => {
      if (!('wakeLock' in navigator)) {
        alert('Screen Wake Lock is not supported by this browser.');
        return;
      }
      state.wakeLockWanted = !state.wakeLockWanted;
      if (state.wakeLockWanted) acquireWakeLock();
      else releaseWakeLock();
    });
  }

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible' && state.wakeLockWanted) {
      acquireWakeLock();
    }
  });

  // Try on load & first tap
  acquireWakeLock();
  window.addEventListener('pointerdown', () => {
    if (state.wakeLockWanted && !state.wakeLock) acquireWakeLock();
  }, { once: true });

  // Dismiss tip banner
  if (el.dismissTipBtn && el.tipBanner) {
    el.dismissTipBtn.addEventListener('click', () => {
      el.tipBanner.style.display = 'none';
      saveStateDebounced();
    });
  }

  // --- Accelerometer / G-Force Detection ---
  if (window.DeviceMotionEvent) {
    let lastMotionTs = 0;
    window.addEventListener('devicemotion', (evt) => {
      const acc = evt.accelerationIncludingGravity;
      if (!acc || acc.x === null || acc.y === null || acc.z === null) return;
      const now = performance.now();
      const dt = lastMotionTs ? Math.min(0.2, (now - lastMotionTs) / 1000) : 0.05;
      lastMotionTs = now;

      const totalAcc = Math.sqrt(acc.x * acc.x + acc.y * acc.y + acc.z * acc.z);
      const g = totalAcc / 9.80665;
      // Time-constant exponential filter (~0.2s tau) so it behaves consistently at 20Hz or 100Hz
      const alpha = 1 - Math.exp(-dt / 0.2);
      state.gForce = state.gForce + alpha * (g - state.gForce);

      if (state.gForce < state.gMin) state.gMin = state.gForce;
      if (state.gForce > state.gMax) state.gMax = state.gForce;

      el.gForceValue.textContent = state.gForce.toFixed(2) + ' G';
      if (el.gForcePeaks) {
        el.gForcePeaks.textContent = `${state.gMin.toFixed(2)} / ${state.gMax.toFixed(2)}`;
      }
      el.gForceValue.style.color = Math.abs(state.gForce - 1.0) > 0.35 ? 'var(--accent-amber)' : '#fff';
    });
  }

  // --- Offline Airport Database & Route Planner ---
  const airports = Array.isArray(window.WORLD_AIRPORTS) ? window.WORLD_AIRPORTS : [];
  if (el.airportList && airports.length) {
    const frag = document.createDocumentFragment();
    for (const apt of airports) {
      const opt = document.createElement('option');
      opt.value = `${apt.c} - ${apt.n}${apt.co ? ', ' + apt.co : ''}`;
      frag.appendChild(opt);
    }
    el.airportList.appendChild(frag);
  }

  function findAirportFromInput(str) {
    if (!str) return null;
    const cleaned = str.trim().toUpperCase();
    if (!cleaned) return null;
    const codeMatch = cleaned.slice(0, 3);
    let found = airports.find((a) => a.c === codeMatch);
    if (!found) {
      found = airports.find((a) => a.n.toUpperCase().includes(cleaned));
    }
    return found || null;
  }

  function applyRoute() {
    state.depAirport = findAirportFromInput(el.depAirportInput.value);
    state.arrAirport = findAirportFromInput(el.arrAirportInput.value);

    const hasRoute = Boolean(state.depAirport && state.arrAirport && state.depAirport.c !== state.arrAirport.c);

    if (hasRoute) {
      state.routeArcPoints = generateGreatCircleArc(
        state.depAirport.lat, state.depAirport.lon,
        state.arrAirport.lat, state.arrAirport.lon,
        64
      );
      el.routeProgressPanel.style.display = 'block';
      el.clearRouteBtn.style.display = 'inline-block';
      el.routeBearingText.style.display = 'inline-block';
      el.routeDepCode.textContent = state.depAirport.c;
      el.routeArrCode.textContent = state.arrAirport.c;
      if (el.btnCacheRouteCorridor) el.btnCacheRouteCorridor.style.display = 'inline-flex';
    } else {
      state.routeArcPoints = [];
      el.routeProgressPanel.style.display = 'none';
      el.clearRouteBtn.style.display = 'none';
      el.routeBearingText.style.display = 'none';
      if (el.btnCacheRouteCorridor) el.btnCacheRouteCorridor.style.display = 'none';
    }

    renderLeafletRoute();
    updateRouteMetrics();
    drawFlightCanvas();
    saveStateDebounced();
  }

  function updateRouteMetrics() {
    if (!state.depAirport || !state.arrAirport || state.depAirport.c === state.arrAirport.c) {
      if (el.hudEtaBlock) el.hudEtaBlock.style.display = 'none';
      return;
    }

    const totalM = haversineDistanceMeters(
      state.depAirport.lat, state.depAirport.lon,
      state.arrAirport.lat, state.arrAirport.lon
    );
    const totalNM = totalM / 1852;
    el.routeTotalDist.textContent = `${Math.round(totalNM).toLocaleString()} NM`;

    const refLat = (state.hasFix || state.isSimulating) ? state.currentLat : state.depAirport.lat;
    const refLon = (state.hasFix || state.isSimulating) ? state.currentLon : state.depAirport.lon;

    const remM = haversineDistanceMeters(refLat, refLon, state.arrAirport.lat, state.arrAirport.lon);
    const remNM = remM / 1852;
    const brg = calculateBearing(refLat, refLon, state.arrAirport.lat, state.arrAirport.lon);

    const pct = totalM > 0 ? Math.max(0, Math.min(100, ((totalM - remM) / totalM) * 100)) : 0;

    el.routeBearingText.textContent = `BRG ${Math.round(brg).toString().padStart(3, '0')}°`;
    el.routeRemDist.textContent = `${Math.round(remNM).toLocaleString()} NM`;
    el.routePercentText.textContent = `${Math.round(pct)}%`;
    el.routeBarFill.style.width = `${pct}%`;
    el.routePlaneDot.style.left = `${pct}%`;

    // Live ETA if moving at aviation speeds (> 50 kts)
    const speedKts = state.rawSpeedMS * 1.94384;
    if (speedKts > 50) {
      const remSec = remM / state.rawSpeedMS;
      const hrs = Math.floor(remSec / 3600);
      const mins = Math.floor((remSec % 3600) / 60);
      const etaStr = `${hrs}h ${mins.toString().padStart(2, '0')}m`;
      el.routeEtaTime.textContent = etaStr;
      if (el.hudEtaBlock && el.hudEtaValue) {
        el.hudEtaBlock.style.display = 'block';
        el.hudEtaValue.textContent = etaStr;
      }
    } else {
      el.routeEtaTime.textContent = '--:--';
      if (el.hudEtaBlock) el.hudEtaBlock.style.display = 'none';
    }
  }

  if (el.depAirportInput) el.depAirportInput.addEventListener('change', applyRoute);
  if (el.arrAirportInput) el.arrAirportInput.addEventListener('change', applyRoute);
  if (el.swapRouteBtn) {
    el.swapRouteBtn.addEventListener('click', () => {
      const tmp = el.depAirportInput.value;
      el.depAirportInput.value = el.arrAirportInput.value;
      el.arrAirportInput.value = tmp;
      applyRoute();
    });
  }
  if (el.clearRouteBtn) {
    el.clearRouteBtn.addEventListener('click', () => {
      el.depAirportInput.value = '';
      el.arrAirportInput.value = '';
      applyRoute();
    });
  }

  // --- Update Primary Cockpit Display & HUD ---
  function updateDisplay() {
    // Flight Phase
    if (el.flightPhaseBadge) {
      el.flightPhaseBadge.textContent = detectFlightPhase();
    }

    // 1. Speed
    const currentSpeedConv = speedInUnit(state.rawSpeedMS, state.speedUnit);
    const speedText = state.speedUnit === 'mach'
      ? currentSpeedConv.toFixed(2)
      : Math.round(currentSpeedConv).toString();
    const speedUnitLabel = state.speedUnit === 'kmh' ? 'KM/H' : state.speedUnit.toUpperCase();

    el.speedValue.textContent = speedText;
    el.speedUnit.textContent = speedUnitLabel;

    // Speed Tape (0–600 kts)
    const speedKts = state.rawSpeedMS * 1.94384;
    el.speedTape.style.width = `${Math.min(100, Math.max(0, (speedKts / 600) * 100))}%`;

    // Max Speed
    const maxSpeedConv = speedInUnit(state.maxSpeedMS, state.speedUnit);
    el.maxSpeedValue.textContent = state.speedUnit === 'mach'
      ? maxSpeedConv.toFixed(2)
      : Math.round(maxSpeedConv).toString();

    // Mach & ISA OAT
    const atm = getSpeedOfSoundAtAltitude(state.hasAltitude ? state.rawAltM : 0);
    const currentMach = state.rawSpeedMS / atm.speedOfSound;
    el.machEstimate.textContent = 'M ' + currentMach.toFixed(2);
    el.isaTemp.textContent = state.hasAltitude ? `${Math.round(atm.tempC)}°C` : '---';

    // Average Speed (accurate only when elapsed time and distance exist)
    if (state.flightElapsedSeconds >= 5 && state.totalDistanceM > 0) {
      const avgMS = state.totalDistanceM / state.flightElapsedSeconds;
      const avgConv = speedInUnit(avgMS, state.speedUnit);
      el.avgSpeedValue.textContent = state.speedUnit === 'mach'
        ? avgConv.toFixed(2)
        : Math.round(avgConv).toString();
    } else {
      el.avgSpeedValue.textContent = '0';
    }

    // 2. Altitude
    let altDisplayStr = '---';
    let altUnitStr = state.altUnit.toUpperCase();
    if (state.hasAltitude) {
      const currentAltConv = altInUnit(state.rawAltM, state.altUnit);
      if (state.altUnit === 'fl') {
        altDisplayStr = 'FL' + Math.max(0, Math.round(currentAltConv)).toString().padStart(3, '0');
        altUnitStr = '';
      } else {
        altDisplayStr = Math.round(currentAltConv).toLocaleString();
      }
    }
    el.altValue.textContent = altDisplayStr;
    if (el.altUnitLabel) el.altUnitLabel.textContent = altUnitStr;

    const maxAltConv = altInUnit(state.maxAltM, state.altUnit);
    el.maxAltValue.textContent = state.altUnit === 'fl'
      ? 'FL' + Math.max(0, Math.round(maxAltConv)).toString().padStart(3, '0')
      : Math.round(maxAltConv).toLocaleString();

    // 3. Vertical Speed Indicator (VSI)
    const vsi = Math.round(state.vsiFPM);
    let vsiShortStr = '0 FPM';
    if (!state.hasAltitude || Math.abs(vsi) < 100) {
      el.vsiArrow.textContent = '━';
      el.vsiArrow.className = 'vsi-arrow vsi-level';
      el.vsiText.textContent = 'LEVEL (0 FPM)';
      el.climbStatus.textContent = 'LEVEL';
    } else if (vsi > 0) {
      el.vsiArrow.textContent = '▲';
      el.vsiArrow.className = 'vsi-arrow vsi-climb';
      el.vsiText.textContent = `+${vsi.toLocaleString()} FT/MIN`;
      el.climbStatus.textContent = 'CLIMBING';
      vsiShortStr = `+${vsi}`;
    } else {
      el.vsiArrow.textContent = '▼';
      el.vsiArrow.className = 'vsi-arrow vsi-descend';
      el.vsiText.textContent = `${vsi.toLocaleString()} FT/MIN`;
      el.climbStatus.textContent = 'DESCENDING';
      vsiShortStr = `${vsi}`;
    }

    // 4. Compass (wrap-safe continuous rotation so 359° -> 0° never spins backward!)
    let headingStr = '---°';
    if (state.rawHeading !== null && !isNaN(state.rawHeading)) {
      const normalized = ((state.rawHeading % 360) + 360) % 360;
      headingStr = Math.round(normalized).toString().padStart(3, '0') + '°';
      el.headingText.textContent = headingStr;

      const delta = shortestAngleDelta(state.compassContinuousDeg, normalized);
      state.compassContinuousDeg += delta;
      el.compassDial.style.transform = `rotate(${-state.compassContinuousDeg}deg)`;

      const dirs = ['NORTH', 'NORTH-EAST', 'EAST', 'SOUTH-EAST', 'SOUTH', 'SOUTH-WEST', 'WEST', 'NORTH-WEST'];
      el.cardinalDirection.textContent = dirs[Math.round(normalized / 45) % 8];
    } else {
      el.headingText.textContent = '---°';
    }

    // 5. Distance, Timer, Point Count
    el.distCovered.textContent = `${(state.totalDistanceM / 1852).toFixed(1)} NM`;
    el.flightTimer.textContent = formatDuration(state.flightElapsedSeconds);
    if (el.pointCountText) {
      el.pointCountText.textContent = `${state.recordedPoints.length} PTS`;
    }

    // 6. Route Progress & ETA
    updateRouteMetrics();

    // 7. Dedicated OLED HUD Overlay Sync
    if (state.hudOpen) {
      el.hudSpeedValue.textContent = speedText;
      el.hudSpeedUnit.textContent = speedUnitLabel;
      el.hudAltValue.textContent = altUnitStr ? `${altDisplayStr} ${altUnitStr}` : altDisplayStr;
      el.hudHeadingValue.textContent = headingStr;
      el.hudVsiValue.textContent = vsiShortStr;
    }
  }

  // --- Flight Profile Sparkline Chart ---
  function drawProfileChart() {
    if (!profileCtx || !el.profileCanvas) return;
    const canvas = el.profileCanvas;
    const rect = canvas.getBoundingClientRect();
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const targetW = Math.max(1, Math.round(rect.width * dpr));
    const targetH = Math.max(1, Math.round(rect.height * dpr));
    if (canvas.width !== targetW || canvas.height !== targetH) {
      canvas.width = targetW;
      canvas.height = targetH;
    }

    const w = canvas.width;
    const h = canvas.height;
    profileCtx.clearRect(0, 0, w, h);
    profileCtx.fillStyle = '#06090e';
    profileCtx.fillRect(0, 0, w, h);

    // Subtle horizontal grid
    profileCtx.strokeStyle = '#111d30';
    profileCtx.lineWidth = dpr;
    for (let i = 1; i <= 3; i++) {
      const y = (h / 4) * i;
      profileCtx.beginPath();
      profileCtx.moveTo(0, y);
      profileCtx.lineTo(w, y);
      profileCtx.stroke();
    }

    const data = state.profileHistory;
    if (data.length < 2) {
      profileCtx.fillStyle = '#4e6582';
      profileCtx.font = `${11 * dpr}px ${getComputedStyle(document.body).fontFamily}`;
      profileCtx.textAlign = 'center';
      profileCtx.fillText('Altitude & speed trend will appear once GPS moves', w / 2, h / 2 + 4 * dpr);
      return;
    }

    const pad = 10 * dpr;
    let maxAlt = 1000; // at least 1000m scale
    let maxSpd = 50;   // at least ~100 kts scale
    for (const d of data) {
      if (d.altM > maxAlt) maxAlt = d.altM;
      if (d.speedMS > maxSpd) maxSpd = d.speedMS;
    }

    // Altitude filled area (cyan)
    profileCtx.beginPath();
    for (let i = 0; i < data.length; i++) {
      const x = pad + (i / (data.length - 1)) * (w - pad * 2);
      const y = h - pad - (Math.max(0, data[i].altM) / maxAlt) * (h - pad * 2);
      if (i === 0) profileCtx.moveTo(x, y);
      else profileCtx.lineTo(x, y);
    }
    profileCtx.strokeStyle = '#00e5ff';
    profileCtx.lineWidth = 2 * dpr;
    profileCtx.stroke();

    profileCtx.lineTo(w - pad, h - pad);
    profileCtx.lineTo(pad, h - pad);
    profileCtx.closePath();
    profileCtx.fillStyle = 'rgba(0, 229, 255, 0.12)';
    profileCtx.fill();

    // Speed trace (green)
    profileCtx.beginPath();
    for (let i = 0; i < data.length; i++) {
      const x = pad + (i / (data.length - 1)) * (w - pad * 2);
      const y = h - pad - (Math.max(0, data[i].speedMS) / maxSpd) * (h - pad * 2);
      if (i === 0) profileCtx.moveTo(x, y);
      else profileCtx.lineTo(x, y);
    }
    profileCtx.strokeStyle = '#00ff88';
    profileCtx.lineWidth = 1.8 * dpr;
    profileCtx.stroke();
  }

  // --- Antimeridian-Safe Interactive Vector Globe Canvas ---
  function drawFlightCanvas() {
    if (!canvasCtx || !el.flightCanvas || state.mapEngine !== 'vector') return;
    const canvas = el.flightCanvas;
    const rect = canvas.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0) return;

    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const targetW = Math.round(rect.width * dpr);
    const targetH = Math.round(rect.height * dpr);
    if (canvas.width !== targetW || canvas.height !== targetH) {
      canvas.width = targetW;
      canvas.height = targetH;
    }

    const w = canvas.width;
    const h = canvas.height;
    const worldW = w * state.mapZoom;
    const worldH = h * state.mapZoom;

    // 1. Ocean Background
    canvasCtx.fillStyle = '#060d1a';
    canvasCtx.fillRect(0, 0, w, h);

    function projectRaw(lon, lat) {
      const x = (w / 2) + ((lon - state.mapCenterLon) / 360) * worldW;
      const y = (h / 2) - ((lat - state.mapCenterLat) / 180) * worldH;
      return [x, y];
    }

    function projectWrapped(lon, lat) {
      let dLon = lon - state.mapCenterLon;
      while (dLon > 180) dLon -= 360;
      while (dLon < -180) dLon += 360;
      return [(w / 2) + (dLon / 360) * worldW, (h / 2) - ((lat - state.mapCenterLat) / 180) * worldH];
    }

    // 2. Graticule
    canvasCtx.lineWidth = dpr;
    canvasCtx.strokeStyle = '#0e2038';
    for (let lon = -180; lon <= 180; lon += 30) {
      const [x1] = projectWrapped(lon, 0);
      if (x1 >= 0 && x1 <= w) {
        canvasCtx.beginPath();
        canvasCtx.moveTo(x1, 0);
        canvasCtx.lineTo(x1, h);
        canvasCtx.stroke();
      }
    }
    for (let lat = -80; lat <= 80; lat += 20) {
      const [, y1] = projectWrapped(0, lat);
      if (y1 >= 0 && y1 <= h) {
        canvasCtx.beginPath();
        canvasCtx.moveTo(0, y1);
        canvasCtx.lineTo(w, y1);
        canvasCtx.stroke();
      }
    }

    // Equator highlight
    const [, eqY] = projectWrapped(0, 0);
    if (eqY >= 0 && eqY <= h) {
      canvasCtx.strokeStyle = 'rgba(0, 229, 255, 0.2)';
      canvasCtx.beginPath();
      canvasCtx.moveTo(0, eqY);
      canvasCtx.lineTo(w, eqY);
      canvasCtx.stroke();
    }

    // 3. World Continents (drawn across -360, 0, +360 shifts to completely avoid antimeridian streaks!)
    if (window.WORLD_LAND && Array.isArray(window.WORLD_LAND)) {
      canvasCtx.fillStyle = '#0f2540';
      canvasCtx.strokeStyle = '#1f4d82';
      canvasCtx.lineWidth = Math.max(1, Math.min(2.5, state.mapZoom * 0.4)) * dpr;

      const shifts = [-360, 0, 360];
      for (const shift of shifts) {
        // Quick horizontal visibility check for this world copy
        const [leftX] = projectRaw(-180 + shift, 0);
        const [rightX] = projectRaw(180 + shift, 0);
        if (rightX < 0 || leftX > w) continue;

        for (let i = 0; i < window.WORLD_LAND.length; i++) {
          const ring = window.WORLD_LAND[i];
          if (ring.length < 3) continue;

          canvasCtx.beginPath();
          for (let j = 0; j < ring.length; j++) {
            const [sx, sy] = projectRaw(ring[j][0] + shift, ring[j][1]);
            if (j === 0) canvasCtx.moveTo(sx, sy);
            else canvasCtx.lineTo(sx, sy);
          }
          canvasCtx.closePath();
          canvasCtx.fill();
          canvasCtx.stroke();
        }
      }
    }

    // 4. Planned Great-Circle Route Arc (dashed amber)
    if (state.routeArcPoints.length >= 2) {
      canvasCtx.save();
      canvasCtx.strokeStyle = 'rgba(255, 183, 0, 0.8)';
      canvasCtx.lineWidth = 2 * dpr;
      canvasCtx.setLineDash([6 * dpr, 4 * dpr]);
      canvasCtx.beginPath();
      let prevX = null;
      for (let i = 0; i < state.routeArcPoints.length; i++) {
        const [sx, sy] = projectWrapped(state.routeArcPoints[i][1], state.routeArcPoints[i][0]);
        if (i === 0 || (prevX !== null && Math.abs(sx - prevX) > w * 0.45)) {
          canvasCtx.moveTo(sx, sy);
        } else {
          canvasCtx.lineTo(sx, sy);
        }
        prevX = sx;
      }
      canvasCtx.stroke();
      canvasCtx.restore();
    }

    // 5. Major World Airports
    const showAllLabels = state.mapZoom >= 2.2;
    const showCityNames = state.mapZoom >= 4.2;
    for (const apt of airports) {
      const isRouteEnd = (state.depAirport && apt.c === state.depAirport.c) ||
                         (state.arrAirport && apt.c === state.arrAirport.c);
      const [ax, ay] = projectWrapped(apt.lon, apt.lat);
      if (ax < -40 || ax > w + 40 || ay < -20 || ay > h + 20) continue;

      if (!isRouteEnd && state.mapZoom < 1.8) continue;

      canvasCtx.fillStyle = isRouteEnd ? '#ffb700' : 'rgba(0, 229, 255, 0.65)';
      canvasCtx.beginPath();
      canvasCtx.arc(ax, ay, (isRouteEnd ? 4 : 2.2) * dpr, 0, Math.PI * 2);
      canvasCtx.fill();

      if (isRouteEnd || showAllLabels) {
        canvasCtx.font = `${(isRouteEnd ? 10 : 8.5) * dpr}px ${getComputedStyle(document.body).fontFamily}`;
        canvasCtx.fillStyle = isRouteEnd ? '#ffd666' : '#7ea5d1';
        canvasCtx.textAlign = 'left';
        const lbl = (showCityNames || isRouteEnd) ? `${apt.c} ${apt.n}` : apt.c;
        canvasCtx.fillText(lbl, ax + 6 * dpr, ay + 3 * dpr);
      }
    }

    // 6. Flight Track Trail (antimeridian-safe)
    const pts = state.liveTrail;
    if (pts.length >= 2) {
      canvasCtx.beginPath();
      canvasCtx.strokeStyle = '#00e5ff';
      canvasCtx.lineWidth = Math.max(2, Math.min(4, state.mapZoom * 0.7)) * dpr;
      canvasCtx.shadowColor = '#00e5ff';
      canvasCtx.shadowBlur = 8 * dpr;

      let prevX = null;
      for (let i = 0; i < pts.length; i++) {
        const [sx, sy] = projectWrapped(pts[i].lon, pts[i].lat);
        if (i === 0 || (prevX !== null && Math.abs(sx - prevX) > w * 0.45)) {
          canvasCtx.moveTo(sx, sy);
        } else {
          canvasCtx.lineTo(sx, sy);
        }
        prevX = sx;
      }
      canvasCtx.stroke();
      canvasCtx.shadowBlur = 0;

      const [startX, startY] = projectWrapped(pts[0].lon, pts[0].lat);
      canvasCtx.fillStyle = '#00ff88';
      canvasCtx.beginPath();
      canvasCtx.arc(startX, startY, 3.5 * dpr, 0, Math.PI * 2);
      canvasCtx.fill();
    }

    // 7. Aircraft Marker
    if (state.hasFix || state.isSimulating) {
      const [px, py] = projectWrapped(state.currentLon, state.currentLat);
      if (px >= -50 && px <= w + 50 && py >= -50 && py <= h + 50) {
        canvasCtx.strokeStyle = 'rgba(0, 229, 255, 0.35)';
        canvasCtx.lineWidth = 1.5 * dpr;
        canvasCtx.beginPath();
        canvasCtx.arc(px, py, 16 * dpr, 0, Math.PI * 2);
        canvasCtx.stroke();

        canvasCtx.save();
        canvasCtx.translate(px, py);
        canvasCtx.rotate(((state.rawHeading || 0) * Math.PI) / 180);
        canvasCtx.scale(dpr, dpr);

        canvasCtx.fillStyle = '#ffffff';
        canvasCtx.shadowColor = '#00e5ff';
        canvasCtx.shadowBlur = 8;
        canvasCtx.beginPath();
        canvasCtx.moveTo(0, -11);
        canvasCtx.lineTo(2, -3);
        canvasCtx.lineTo(11, 2);
        canvasCtx.lineTo(11, 5);
        canvasCtx.lineTo(2, 3);
        canvasCtx.lineTo(2, 8);
        canvasCtx.lineTo(5, 11);
        canvasCtx.lineTo(5, 13);
        canvasCtx.lineTo(0, 11.5);
        canvasCtx.lineTo(-5, 13);
        canvasCtx.lineTo(-5, 11);
        canvasCtx.lineTo(-2, 8);
        canvasCtx.lineTo(-2, 3);
        canvasCtx.lineTo(-11, 5);
        canvasCtx.lineTo(-11, 2);
        canvasCtx.lineTo(-2, -3);
        canvasCtx.closePath();
        canvasCtx.fill();
        canvasCtx.restore();
      }
    }

    updateMapHudText();
  }

  // --- Vector Canvas Gestures (Attached ONLY to #flightCanvas — never interferes with Leaflet!) ---
  const activePointers = new Map();
  let lastDragPos = null;
  let lastPinchDist = null;

  if (el.flightCanvas) {
    el.flightCanvas.addEventListener('pointerdown', (e) => {
      activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
      el.flightCanvas.setPointerCapture(e.pointerId);
      state.followPlane = false;

      if (activePointers.size === 1) {
        lastDragPos = { x: e.clientX, y: e.clientY };
        lastPinchDist = null;
      } else if (activePointers.size === 2) {
        const pts = Array.from(activePointers.values());
        lastPinchDist = Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
      }
    });

    el.flightCanvas.addEventListener('pointermove', (e) => {
      if (!activePointers.has(e.pointerId)) return;
      activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });

      const rect = el.flightCanvas.getBoundingClientRect();
      const w = rect.width || 300;
      const h = rect.height || 200;

      if (activePointers.size === 1 && lastDragPos) {
        const dx = e.clientX - lastDragPos.x;
        const dy = e.clientY - lastDragPos.y;
        lastDragPos = { x: e.clientX, y: e.clientY };

        state.mapCenterLon -= (dx / w) * (360 / state.mapZoom);
        if (state.mapCenterLon > 180) state.mapCenterLon -= 360;
        if (state.mapCenterLon < -180) state.mapCenterLon += 360;
        state.mapCenterLat = Math.max(-80, Math.min(80, state.mapCenterLat + (dy / h) * (180 / state.mapZoom)));
        drawFlightCanvas();
      } else if (activePointers.size === 2) {
        const pts = Array.from(activePointers.values());
        const dist = Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
        if (lastPinchDist && dist > 10) {
          const scale = dist / lastPinchDist;
          state.mapZoom = Math.max(0.8, Math.min(35.0, state.mapZoom * scale));
          drawFlightCanvas();
        }
        lastPinchDist = dist;
      }
    });

    const releasePointer = (e) => {
      activePointers.delete(e.pointerId);
      try { el.flightCanvas.releasePointerCapture(e.pointerId); } catch (_) {}
      if (activePointers.size === 1) {
        const remaining = Array.from(activePointers.values())[0];
        lastDragPos = { x: remaining.x, y: remaining.y };
        lastPinchDist = null;
      } else {
        lastDragPos = null;
        lastPinchDist = null;
      }
    };
    el.flightCanvas.addEventListener('pointerup', releasePointer);
    el.flightCanvas.addEventListener('pointercancel', releasePointer);

    el.flightCanvas.addEventListener('wheel', (e) => {
      e.preventDefault();
      const factor = e.deltaY < 0 ? 1.25 : 0.8;
      state.mapZoom = Math.max(0.8, Math.min(35.0, state.mapZoom * factor));
      drawFlightCanvas();
    }, { passive: false });
  }

  // Vector Globe Preset & Zoom Buttons
  function setVectorPresetActive(btn) {
    [el.btnMapWorld, el.btnMapRegional, el.btnMapClose].forEach((b) => b && b.classList.remove('active'));
    if (btn) btn.classList.add('active');
  }

  if (el.btnMapWorld) {
    el.btnMapWorld.addEventListener('click', () => {
      setVectorPresetActive(el.btnMapWorld);
      state.mapZoom = 1.0;
      state.mapCenterLon = state.hasFix ? state.currentLon : 20;
      state.mapCenterLat = 20;
      state.followPlane = false;
      drawFlightCanvas();
    });
  }
  if (el.btnMapRegional) {
    el.btnMapRegional.addEventListener('click', () => {
      setVectorPresetActive(el.btnMapRegional);
      state.mapZoom = 4.5;
      state.followPlane = true;
      if (state.hasFix || state.isSimulating) {
        state.mapCenterLon = state.currentLon;
        state.mapCenterLat = state.currentLat;
      }
      drawFlightCanvas();
    });
  }
  if (el.btnMapClose) {
    el.btnMapClose.addEventListener('click', () => {
      setVectorPresetActive(el.btnMapClose);
      state.mapZoom = 14.0;
      state.followPlane = true;
      if (state.hasFix || state.isSimulating) {
        state.mapCenterLon = state.currentLon;
        state.mapCenterLat = state.currentLat;
      }
      drawFlightCanvas();
    });
  }
  if (el.btnZoomIn) {
    el.btnZoomIn.addEventListener('click', () => {
      state.mapZoom = Math.min(35.0, state.mapZoom * 1.4);
      drawFlightCanvas();
    });
  }
  if (el.btnZoomOut) {
    el.btnZoomOut.addEventListener('click', () => {
      state.mapZoom = Math.max(0.8, state.mapZoom / 1.4);
      drawFlightCanvas();
    });
  }

  // --- Leaflet Map Engine ---
  let lMap = null;
  let activeTileLayer = null;
  let lPlaneMarker = null;
  let lPolyline = null;
  let lRouteLine = null;
  let lRouteMarkers = [];

  const TILE_SOURCES = {
    dark: {
      url: 'https://tile.openstreetmap.org/{z}/{x}/{y}.png',
      options: {
        attribution: '&copy; OpenStreetMap',
        className: 'dark-tiles',
        maxZoom: 18,
        crossOrigin: true
      }
    },
    satellite: {
      url: 'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
      options: {
        attribution: '&copy; Esri World Imagery',
        className: 'normal-tiles',
        maxZoom: 17,
        crossOrigin: true
      }
    },
    osm: {
      url: 'https://tile.openstreetmap.org/{z}/{x}/{y}.png',
      options: {
        attribution: '&copy; OpenStreetMap',
        className: 'normal-tiles',
        maxZoom: 18,
        crossOrigin: true
      }
    }
  };

  function initLeafletMap() {
    if (typeof L === 'undefined' || !el.leafletMap) return;

    lMap = L.map('leafletMap', {
      center: [22, 77],
      zoom: 4,
      zoomControl: true,
      attributionControl: true
    });

    const initialLayer = TILE_SOURCES[state.currentTileLayer] ? state.currentTileLayer : 'dark';
    activeTileLayer = L.tileLayer(TILE_SOURCES[initialLayer].url, TILE_SOURCES[initialLayer].options).addTo(lMap);

    const planeIcon = L.divIcon({
      className: 'aircraft-leaflet-icon',
      html: `<div class="aircraft-leaflet-marker" id="lPlaneMarkerIcon">
               <svg class="aircraft-leaflet-svg" viewBox="0 0 24 24">
                 <path d="M21 16v-2l-8-5V3.5c0-.83-.67-1.5-1.5-1.5S10 2.67 10 3.5V9l-8 5v2l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-5.5l8 2.5z"/>
               </svg>
             </div>`,
      iconSize: [32, 32],
      iconAnchor: [16, 16]
    });

    lPlaneMarker = L.marker([22, 77], { icon: planeIcon, opacity: 0 }).addTo(lMap);
    lPolyline = L.polyline([], { color: '#00e5ff', weight: 3, opacity: 0.9 }).addTo(lMap);

    // Restore any saved trail
    if (state.liveTrail.length > 0) {
      lPolyline.setLatLngs(state.liveTrail.map((p) => [p.lat, p.lon]));
    }

    lMap.on('dragstart', () => {
      state.followPlane = false;
      updateMapHudText();
    });
    lMap.on('zoomend', updateMapHudText);

    // Sync layer selector UI
    if (el.layerSelectorGroup) {
      el.layerSelectorGroup.querySelectorAll('.unit-btn').forEach((b) => {
        b.classList.toggle('active', b.dataset.layer === initialLayer);
      });
    }
  }

  function renderLeafletRoute() {
    if (!lMap) return;
    if (lRouteLine) {
      lMap.removeLayer(lRouteLine);
      lRouteLine = null;
    }
    for (const m of lRouteMarkers) lMap.removeLayer(m);
    lRouteMarkers = [];

    if (state.routeArcPoints.length >= 2) {
      lRouteLine = L.polyline(state.routeArcPoints, {
        color: '#ffb700',
        weight: 2.5,
        dashArray: '6, 6',
        opacity: 0.85
      }).addTo(lMap);

      const makePin = (apt, color) => L.circleMarker([apt.lat, apt.lon], {
        radius: 6,
        color,
        fillColor: color,
        fillOpacity: 0.9
      }).bindTooltip(`${apt.c} (${apt.n})`, { direction: 'top' }).addTo(lMap);

      lRouteMarkers.push(makePin(state.depAirport, '#00ff88'));
      lRouteMarkers.push(makePin(state.arrAirport, '#ffb700'));

      if (!state.hasFix && !state.isSimulating) {
        lMap.fitBounds(lRouteLine.getBounds(), { padding: [30, 30] });
      }
    }
  }

  function setTileLayer(type) {
    if (!lMap || !TILE_SOURCES[type]) return;
    if (activeTileLayer) lMap.removeLayer(activeTileLayer);
    state.currentTileLayer = type;
    activeTileLayer = L.tileLayer(TILE_SOURCES[type].url, TILE_SOURCES[type].options).addTo(lMap);
    updateMapHudText();
    saveStateDebounced();
  }

  function updateMapHudText() {
    if (!el.mapHudText) return;
    const followStr = state.followPlane ? 'LOCKED' : 'MANUAL PAN';
    if (state.mapEngine === 'leaflet') {
      const zoom = lMap ? lMap.getZoom() : 4;
      el.mapHudText.textContent = `MAP (${state.currentTileLayer.toUpperCase()}) • Z${zoom} • ${followStr}`;
    } else {
      el.mapHudText.textContent = `VECTOR GLOBE • ${state.mapZoom.toFixed(1)}x • ${followStr}`;
    }
  }

  function setMapEngine(engine) {
    state.mapEngine = engine;
    const isLeaflet = engine === 'leaflet';
    el.btnEngineLeaflet.classList.toggle('active', isLeaflet);
    el.btnEngineVector.classList.toggle('active', !isLeaflet);
    el.leafletMap.style.display = isLeaflet ? 'block' : 'none';
    el.flightCanvas.style.display = isLeaflet ? 'none' : 'block';
    el.layerSelectorGroup.style.display = isLeaflet ? 'flex' : 'none';
    el.vectorPresetGroup.style.display = isLeaflet ? 'none' : 'flex';

    if (isLeaflet && lMap) {
      setTimeout(() => {
        lMap.invalidateSize();
        if (state.hasFix || state.isSimulating) {
          lMap.panTo([state.currentLat, state.currentLon]);
        }
      }, 30);
    } else {
      drawFlightCanvas();
    }
    updateMapHudText();
    saveStateDebounced();
  }

  if (el.btnEngineLeaflet) el.btnEngineLeaflet.addEventListener('click', () => setMapEngine('leaflet'));
  if (el.btnEngineVector) el.btnEngineVector.addEventListener('click', () => setMapEngine('vector'));

  if (el.layerSelectorGroup) {
    el.layerSelectorGroup.querySelectorAll('.unit-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        el.layerSelectorGroup.querySelectorAll('.unit-btn').forEach((b) => b.classList.remove('active'));
        btn.classList.add('active');
        setTileLayer(btn.dataset.layer);
      });
    });
  }

  if (el.btnRecenter) {
    el.btnRecenter.addEventListener('click', () => {
      state.followPlane = true;
      if (state.hasFix || state.isSimulating) {
        state.mapCenterLon = state.currentLon;
        state.mapCenterLat = state.currentLat;
        if (lMap) lMap.panTo([state.currentLat, state.currentLon], { animate: true });
      }
      drawFlightCanvas();
      updateMapHudText();
    });
  }

  // --- Offline Tile Caching Engine (Visible Area + Route Corridor) ---
  function lon2tile(lon, zoom) {
    const n = Math.pow(2, zoom);
    const x = Math.floor(((lon + 180) / 360) * n);
    return Math.max(0, Math.min(n - 1, x));
  }

  function lat2tile(lat, zoom) {
    const clampedLat = Math.max(-85.0511, Math.min(85.0511, lat));
    const n = Math.pow(2, zoom);
    const rad = clampedLat * DEG2RAD;
    const y = Math.floor(((1 - Math.log(Math.tan(rad) + 1 / Math.cos(rad)) / Math.PI) / 2) * n);
    return Math.max(0, Math.min(n - 1, y));
  }

  function buildTileUrl(z, x, y) {
    if (state.currentTileLayer === 'satellite') {
      return `https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/${z}/${y}/${x}`;
    }
    return `https://tile.openstreetmap.org/${z}/${x}/${y}.png`;
  }

  function getSelectedZoomBounds() {
    switch (state.cacheZoomRange) {
      case 'regional': return [4, 8];
      case 'local': return [7, 10];
      case 'cruise':
      default: return [3, 6];
    }
  }

  async function updateCacheSizeEstimate() {
    if (!el.cacheSizeText || !('caches' in window)) return;
    try {
      const cache = await caches.open(TILE_CACHE_NAME);
      const keys = await cache.keys();
      const estMB = (keys.length * 22) / 1024;
      el.cacheSizeText.textContent = `${keys.length} tiles (~${estMB.toFixed(1)} MB)`;
    } catch (_) {
      el.cacheSizeText.textContent = '0 tiles';
    }
  }

  async function downloadTileList(tileUrls) {
    if (!('caches' in window)) {
      alert('Offline Cache API requires HTTPS or localhost.');
      return;
    }
    const uniqueUrls = Array.from(new Set(tileUrls));
    if (uniqueUrls.length === 0) {
      alert('No tiles matched the selected area.');
      return;
    }
    if (uniqueUrls.length > 800) {
      alert(`Too many tiles (${uniqueUrls.length}). Zoom in closer or pick a lower Detail Level to avoid overloading tile servers.`);
      return;
    }
    if (uniqueUrls.length > 250) {
      const estMB = ((uniqueUrls.length * 22) / 1024).toFixed(1);
      if (!confirm(`Download ${uniqueUrls.length} tiles (~${estMB} MB) for offline use?`)) return;
    }

    state.cancelTileCache = false;
    el.cacheProgressContainer.style.display = 'block';
    el.btnStartCacheTiles.disabled = true;
    el.btnCacheRouteCorridor.disabled = true;
    el.btnCancelCacheTiles.style.display = 'inline-flex';

    const cache = await caches.open(TILE_CACHE_NAME);
    let completed = 0;
    let succeeded = 0;
    const total = uniqueUrls.length;
    const chunkSize = 4;

    for (let i = 0; i < total; i += chunkSize) {
      if (state.cancelTileCache) break;
      const chunk = uniqueUrls.slice(i, i + chunkSize);

      await Promise.all(
        chunk.map(async (tileUrl) => {
          try {
            const existing = await cache.match(tileUrl, { ignoreVary: true });
            if (existing) {
              succeeded++;
            } else {
              const res = await fetch(tileUrl, { mode: 'cors' });
              if (res && (res.ok || res.type === 'opaque')) {
                await cache.put(tileUrl, res);
                succeeded++;
              }
            }
          } catch (_) {
            // Skip failed tile gracefully
          } finally {
            completed++;
            const pct = Math.round((completed / total) * 100);
            el.cacheProgressBar.style.width = `${pct}%`;
            el.cacheProgressPercent.textContent = `${pct}%`;
            el.cacheProgressStatus.textContent = `Caching ${completed}/${total} tiles (${succeeded} ok)...`;
          }
        })
      );
      // Polite pause to avoid hammering free tile servers
      await new Promise((r) => setTimeout(r, 80));
    }

    el.btnStartCacheTiles.disabled = false;
    el.btnCacheRouteCorridor.disabled = false;
    el.btnCancelCacheTiles.style.display = 'none';

    if (state.cancelTileCache) {
      el.cacheProgressStatus.textContent = `⚠️ Cancelled (${succeeded}/${total} tiles cached).`;
    } else {
      el.cacheProgressStatus.textContent = `✅ Cached ${succeeded}/${total} tiles! Ready for Airplane Mode.`;
    }
    updateCacheSizeEstimate();
  }

  if (el.btnOpenCacheModal && el.cacheDrawer) {
    el.btnOpenCacheModal.addEventListener('click', () => {
      const open = el.cacheDrawer.style.display !== 'none';
      el.cacheDrawer.style.display = open ? 'none' : 'block';
      updateCacheSizeEstimate();
    });
  }
  if (el.btnCloseCacheDrawer && el.cacheDrawer) {
    el.btnCloseCacheDrawer.addEventListener('click', () => {
      el.cacheDrawer.style.display = 'none';
    });
  }
  if (el.cacheZoomSelector) {
    el.cacheZoomSelector.querySelectorAll('.unit-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        el.cacheZoomSelector.querySelectorAll('.unit-btn').forEach((b) => b.classList.remove('active'));
        btn.classList.add('active');
        state.cacheZoomRange = btn.dataset.range;
      });
    });
  }
  if (el.btnCancelCacheTiles) {
    el.btnCancelCacheTiles.addEventListener('click', () => {
      state.cancelTileCache = true;
    });
  }
  if (el.btnClearTileCache) {
    el.btnClearTileCache.addEventListener('click', async () => {
      if (!confirm('Clear all downloaded offline map tiles?')) return;
      await caches.delete(TILE_CACHE_NAME);
      updateCacheSizeEstimate();
      el.cacheProgressContainer.style.display = 'none';
    });
  }

  // Cache Visible Area
  if (el.btnStartCacheTiles) {
    el.btnStartCacheTiles.addEventListener('click', () => {
      if (!lMap) return;
      const bounds = lMap.getBounds();
      const [minZ, maxZ] = getSelectedZoomBounds();
      const urls = [];

      for (let z = minZ; z <= maxZ; z++) {
        const x1 = lon2tile(bounds.getWest(), z);
        const x2 = lon2tile(bounds.getEast(), z);
        const y1 = lat2tile(bounds.getNorth(), z);
        const y2 = lat2tile(bounds.getSouth(), z);

        for (let x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) {
          for (let y = Math.min(y1, y2); y <= Math.max(y1, y2); y++) {
            urls.push(buildTileUrl(z, x, y));
          }
        }
      }
      downloadTileList(urls);
    });
  }

  // Cache Slim Route Corridor (saves ~70% space compared to bounding box!)
  if (el.btnCacheRouteCorridor) {
    el.btnCacheRouteCorridor.addEventListener('click', () => {
      if (state.routeArcPoints.length < 2) {
        alert('Select a From and To airport above first.');
        return;
      }
      const [minZ, maxZ] = getSelectedZoomBounds();
      const urls = [];
      for (let z = minZ; z <= maxZ; z++) {
        const n = Math.pow(2, z);
        const radius = z <= 6 ? 1 : 0; // 3x3 buffer at cruise zoom, tight corridor at high zoom
        for (const [lat, lon] of state.routeArcPoints) {
          const cx = lon2tile(lon, z);
          const cy = lat2tile(lat, z);
          for (let dx = -radius; dx <= radius; dx++) {
            for (let dy = -radius; dy <= radius; dy++) {
              const tx = (cx + dx + n) % n;
              const ty = Math.max(0, Math.min(n - 1, cy + dy));
              urls.push(buildTileUrl(z, tx, ty));
            }
          }
        }
      }
      downloadTileList(urls);
    });
  }

  // --- Process New GPS Position (Filtered, Glitch-Resistant) ---
  function onNewPosition(coords, timestamp, isSim = false) {
    const lat = coords.latitude;
    const lon = coords.longitude;
    const accuracy = typeof coords.accuracy === 'number' ? coords.accuracy : 0;
    const now = timestamp || Date.now();

    // Reject severely degraded indoor/cabin glitches (> 400m accuracy) once we already have a lock
    if (!isSim && state.hasFix && accuracy > 400) {
      el.gpsAccuracy.textContent = `±${Math.round(accuracy)} m`;
      return;
    }

    state.hasFix = true;
    state.lastFixTimestamp = Date.now();
    state.currentLat = lat;
    state.currentLon = lon;

    if (state.followPlane) {
      state.mapCenterLon = lon;
      state.mapCenterLat = lat;
    }

    // Update GPS Status Badge (keep Simulator badge distinct)
    if (isSim) {
      el.gpsBadge.className = 'badge badge-sim';
      el.gpsStatusText.textContent = 'SIMULATOR ACTIVE';
    } else {
      el.gpsBadge.className = 'badge badge-active';
      el.gpsStatusText.textContent = `GPS LOCKED (±${Math.round(accuracy)}m)`;
    }
    el.gpsAccuracy.textContent = `±${Math.round(accuracy)} m`;

    // Coordinates display
    const latStr = `${Math.abs(lat).toFixed(4)}° ${lat >= 0 ? 'N' : 'S'}`;
    const lonStr = `${Math.abs(lon).toFixed(4)}° ${lon >= 0 ? 'E' : 'W'}`;
    el.coordsDisplay.textContent = `${latStr}, ${lonStr}`;

    // Preserve previous altitude if a momentary 2D fix drops altitude to null!
    const validAlt = typeof coords.altitude === 'number' && !isNaN(coords.altitude);
    const alt = validAlt ? coords.altitude : (state.hasAltitude ? state.rawAltM : null);

    let computedSpeedMS = (typeof coords.speed === 'number' && !isNaN(coords.speed) && coords.speed >= 0)
      ? coords.speed
      : null;
    let computedHeading = (typeof coords.heading === 'number' && !isNaN(coords.heading) && coords.heading >= 0)
      ? coords.heading
      : null;

    if (state.lastPosition && state.lastTime) {
      const dtSeconds = (now - state.lastTime) / 1000.0;
      if (dtSeconds >= 0.4) {
        const distM = haversineDistanceMeters(state.lastPosition.lat, state.lastPosition.lon, lat, lon);
        const impliedSpeedMS = distM / dtSeconds;

        // Plausibility filter: reject teleport spikes (> 380 m/s = ~740 kts)
        const isPlausible = impliedSpeedMS <= 380;

        if (isPlausible) {
          // Only accumulate flight distance when recording (or moving cleanly > accuracy threshold)
          if (state.isRecording && distM > Math.max(8, accuracy * 0.5)) {
            state.totalDistanceM += distM;
          }

          if (computedSpeedMS === null) {
            // Suppress stationary GPS drift (< 1.2 m/s if distance < accuracy)
            computedSpeedMS = distM < Math.max(5, accuracy * 0.6) ? 0 : impliedSpeedMS;
          }

          if (computedHeading === null && distM > Math.max(12, accuracy * 0.5)) {
            computedHeading = calculateBearing(state.lastPosition.lat, state.lastPosition.lon, lat, lon);
          }
        }

        // VSI calculation only when both current and previous fixes have real 3D altitude
        if (validAlt && state.lastPosition.alt !== null && dtSeconds >= 0.8) {
          const dAltFeet = (alt - state.lastPosition.alt) * 3.28084;
          const instantVsi = (dAltFeet / dtSeconds) * 60;
          if (Math.abs(instantVsi) < 12000) { // Reject baro/GPS altitude spikes
            state.vsiFPM = state.vsiFPM * 0.72 + instantVsi * 0.28;
          }
        }
      }
    }

    if (computedSpeedMS === null) computedSpeedMS = 0;

    // Smooth ground speed
    state.rawSpeedMS = state.lastPosition
      ? (state.rawSpeedMS * 0.3 + computedSpeedMS * 0.7)
      : computedSpeedMS;

    if (validAlt) {
      state.hasAltitude = true;
      state.rawAltM = alt;
      if (alt > state.maxAltM) state.maxAltM = alt;
    }

    if (computedHeading !== null && state.rawSpeedMS > 1.5) {
      state.rawHeading = computedHeading;
    }

    if (state.rawSpeedMS > state.maxSpeedMS) state.maxSpeedMS = state.rawSpeedMS;

    const point = {
      lat,
      lon,
      alt: validAlt ? alt : 0,
      speed: state.rawSpeedMS,
      heading: state.rawHeading || 0,
      time: new Date(now).toISOString()
    };

    // Always append to capped liveTrail for moving map visual
    state.liveTrail.push(point);
    if (state.liveTrail.length > 800) state.liveTrail.shift();

    // Append to recordedPoints when recording (with smart spacing on ultra-long flights)
    if (state.isRecording) {
      const lastRec = state.recordedPoints[state.recordedPoints.length - 1];
      const shouldLog = !lastRec ||
        state.recordedPoints.length < 3000 ||
        (now - Date.parse(lastRec.time)) >= 4000;
      if (shouldLog) {
        state.recordedPoints.push(point);
      }
    }

    // Update profile history sparkline (keep ~240 samples)
    const lastProf = state.profileHistory[state.profileHistory.length - 1];
    if (!lastProf || (now - lastProf.t) >= 2000) {
      state.profileHistory.push({ t: now, altM: state.hasAltitude ? state.rawAltM : 0, speedMS: state.rawSpeedMS });
      if (state.profileHistory.length > 240) state.profileHistory.shift();
    }

    state.lastPosition = { lat, lon, alt: validAlt ? alt : (state.lastPosition ? state.lastPosition.alt : null) };
    state.lastTime = now;

    // Update Leaflet Marker & Trail
    if (lPlaneMarker) {
      lPlaneMarker.setOpacity(1);
      lPlaneMarker.setLatLng([lat, lon]);
      const markerElem = document.getElementById('lPlaneMarkerIcon');
      if (markerElem && state.rawHeading !== null) {
        const delta = shortestAngleDelta(state.planeMarkerContinuousDeg, state.rawHeading);
        state.planeMarkerContinuousDeg += delta;
        markerElem.style.transform = `rotate(${state.planeMarkerContinuousDeg}deg)`;
      }
    }
    if (lPolyline) {
      lPolyline.setLatLngs(state.liveTrail.map((p) => [p.lat, p.lon]));
    }
    if (state.followPlane && lMap && state.mapEngine === 'leaflet') {
      lMap.panTo([lat, lon], { animate: true, duration: 0.5 });
    }

    updateDisplay();
    drawFlightCanvas();
    drawProfileChart();
    saveStateDebounced();
  }

  // --- Stale GPS Signal Watchdog ---
  setInterval(() => {
    if (state.isSimulating || !state.hasFix || !state.lastFixTimestamp) return;
    const ageSec = Math.floor((Date.now() - state.lastFixTimestamp) / 1000);
    if (ageSec >= 12) {
      el.gpsBadge.className = 'badge badge-searching';
      el.gpsStatusText.textContent = `SIGNAL STALE (${ageSec}s)`;
    }
  }, 3000);

  // --- Real Geolocation Watcher ---
  function startGeolocation() {
    if (!('geolocation' in navigator)) {
      el.gpsBadge.className = 'badge badge-lost';
      el.gpsStatusText.textContent = 'NO GPS HARDWARE';
      return;
    }

    navigator.geolocation.watchPosition(
      (pos) => {
        if (!state.isSimulating) {
          onNewPosition(pos.coords, pos.timestamp, false);
        }
      },
      (err) => {
        if (state.isSimulating) return;
        if (err.code === 1) {
          el.gpsBadge.className = 'badge badge-lost';
          el.gpsStatusText.textContent = 'LOCATION DENIED';
        } else if (err.code === 2) {
          el.gpsBadge.className = 'badge badge-searching';
          el.gpsStatusText.textContent = 'NO SATELLITE FIX';
        } else {
          el.gpsBadge.className = 'badge badge-searching';
          el.gpsStatusText.textContent = 'SEARCHING SATELLITES...';
        }
      },
      {
        enableHighAccuracy: true,
        maximumAge: 0,
        timeout: 30000
      }
    );
  }

  // --- Unit Selectors ---
  el.speedUnitSelector.querySelectorAll('.unit-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      el.speedUnitSelector.querySelectorAll('.unit-btn').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');
      state.speedUnit = btn.dataset.unit;
      updateDisplay();
      saveStateDebounced();
    });
  });

  el.altUnitSelector.querySelectorAll('.unit-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      el.altUnitSelector.querySelectorAll('.unit-btn').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');
      state.altUnit = btn.dataset.unit;
      updateDisplay();
      saveStateDebounced();
    });
  });

  // --- Flight Recorder & Clean Reset ---
  function setRecording(active) {
    state.isRecording = active;
    if (active) {
      el.recordFlightBtn.classList.add('recording');
      el.recordBtnText.textContent = 'PAUSE LOG';
      if (!state.flightStartTime) state.flightStartTime = Date.now();
      if (!state.timerInterval) {
        state.timerInterval = setInterval(() => {
          state.flightElapsedSeconds++;
          el.flightTimer.textContent = formatDuration(state.flightElapsedSeconds);
        }, 1000);
      }
    } else {
      el.recordFlightBtn.classList.remove('recording');
      el.recordBtnText.textContent = state.flightElapsedSeconds > 0 ? 'RESUME LOG' : 'RECORD FLIGHT';
      if (state.timerInterval) {
        clearInterval(state.timerInterval);
        state.timerInterval = null;
      }
    }
  }

  el.recordFlightBtn.addEventListener('click', () => setRecording(!state.isRecording));

  function resetFlightData() {
    setRecording(false);
    state.maxSpeedMS = 0;
    state.maxAltM = 0;
    state.totalDistanceM = 0;
    state.recordedPoints = [];
    state.liveTrail = [];
    state.profileHistory = [];
    state.lastPosition = null;
    state.lastTime = null;
    state.vsiFPM = 0;
    state.gMin = 1.0;
    state.gMax = 1.0;
    state.flightStartTime = null;
    state.flightElapsedSeconds = 0;
    if (!state.isSimulating) {
      state.rawSpeedMS = 0;
      state.rawAltM = 0;
      state.hasAltitude = false;
      state.rawHeading = null;
    }
    if (lPolyline) lPolyline.setLatLngs([]);
    if (el.gForcePeaks) el.gForcePeaks.textContent = '1.00 / 1.00';
    el.recordBtnText.textContent = 'RECORD FLIGHT';
    updateDisplay();
    drawFlightCanvas();
    drawProfileChart();
    saveStateNow();
  }

  if (el.resetFlightBtn) {
    el.resetFlightBtn.addEventListener('click', () => {
      if (state.recordedPoints.length > 0 || state.totalDistanceM > 0) {
        if (!confirm('Reset current flight stats, distance, and recorded track?')) return;
      }
      resetFlightData();
    });
  }

  // --- GPX Export ---
  el.exportGpxBtn.addEventListener('click', () => {
    const pts = state.recordedPoints.length > 0 ? state.recordedPoints : state.liveTrail;
    if (pts.length === 0) {
      alert('No GPS points recorded yet. Start recording or run Demo Simulator first.');
      return;
    }

    const routeLabel = (state.depAirport && state.arrAirport)
      ? `${state.depAirport.c} to ${state.arrAirport.c}`
      : 'Recorded Flight';

    let gpx = `<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="AeroSpeed v2.0 Offline Flight Tracker" xmlns="http://www.topografix.com/GPX/1/1">
  <metadata>
    <name>${routeLabel} - AeroSpeed</name>
    <time>${new Date().toISOString()}</time>
  </metadata>
  <trk>
    <name>${routeLabel}</name>
    <trkseg>
`;
    for (const pt of pts) {
      gpx += `      <trkpt lat="${pt.lat.toFixed(6)}" lon="${pt.lon.toFixed(6)}">
        <ele>${(pt.alt || 0).toFixed(1)}</ele>
        <time>${pt.time}</time>
        <extensions>
          <speed>${(pt.speed || 0).toFixed(2)}</speed>
          <course>${(pt.heading || 0).toFixed(1)}</course>
        </extensions>
      </trkpt>\n`;
    }
    gpx += `    </trkseg>\n  </trk>\n</gpx>`;

    const blob = new Blob([gpx], { type: 'application/gpx+xml' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    const ts = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
    a.href = url;
    a.download = `AeroSpeed_${ts}.gpx`;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  });

  // --- Dedicated OLED Window HUD Overlay ---
  function openHud() {
    state.hudOpen = true;
    el.hudOverlay.style.display = 'flex';
    updateDisplay();
  }
  function closeHud() {
    state.hudOpen = false;
    el.hudOverlay.style.display = 'none';
  }
  if (el.hudModeBtn) el.hudModeBtn.addEventListener('click', openHud);
  if (el.hudExitBtn) el.hudExitBtn.addEventListener('click', closeHud);
  if (el.hudToggleMirrorBtn) {
    el.hudToggleMirrorBtn.addEventListener('click', () => {
      state.hudMirrored = !state.hudMirrored;
      el.hudContent.classList.toggle('hud-mirrored', state.hudMirrored);
      el.hudToggleMirrorBtn.textContent = state.hudMirrored ? 'MIRROR: ON' : 'MIRROR: OFF';
    });
  }

  // --- Copy Coordinates (with fallback) ---
  if (el.copyCoordsBtn) {
    el.copyCoordsBtn.addEventListener('click', () => {
      if (!state.hasFix && !state.isSimulating) return;
      const text = `${state.currentLat.toFixed(6)}, ${state.currentLon.toFixed(6)}`;
      const onSuccess = () => {
        el.copyCoordsBtn.textContent = 'COPIED!';
        setTimeout(() => { el.copyCoordsBtn.textContent = 'COPY'; }, 1800);
      };
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(onSuccess).catch(() => {});
      } else {
        const ta = document.createElement('textarea');
        ta.value = text;
        document.body.appendChild(ta);
        ta.select();
        try { document.execCommand('copy'); onSuccess(); } catch (_) {}
        document.body.removeChild(ta);
      }
    });
  }

  // --- Built-in Flight Demo Simulator (Flies selected route or DEL -> DXB!) ---
  function stopSimulator() {
    state.isSimulating = false;
    if (state.simInterval) {
      clearInterval(state.simInterval);
      state.simInterval = null;
    }
    el.simBtnText.textContent = 'DEMO SIMULATOR';
    el.simModeBtn.style.background = '';
    el.simModeBtn.style.borderColor = '';
    resetFlightData();
    state.hasFix = false;
    if (lPlaneMarker) lPlaneMarker.setOpacity(0);
    el.gpsBadge.className = 'badge badge-searching';
    el.gpsStatusText.textContent = 'SEARCHING GPS';
  }

  el.simModeBtn.addEventListener('click', () => {
    if (state.isSimulating) {
      stopSimulator();
      return;
    }

    // Start fresh simulator session
    resetFlightData();
    state.isSimulating = true;
    state.followPlane = true;
    el.simBtnText.textContent = 'STOP SIMULATOR';
    el.simModeBtn.style.background = 'rgba(255, 51, 75, 0.25)';
    el.simModeBtn.style.borderColor = 'var(--accent-red)';

    // If no route selected, load DEL -> DXB as a great demo route
    if (!state.depAirport || !state.arrAirport) {
      el.depAirportInput.value = 'DEL - Delhi, India';
      el.arrAirportInput.value = 'DXB - Dubai, UAE';
      applyRoute();
    }

    const arc = state.routeArcPoints.length >= 2
      ? generateGreatCircleArc(state.depAirport.lat, state.depAirport.lon, state.arrAirport.lat, state.arrAirport.lon, 400)
      : generateGreatCircleArc(28.5562, 77.1000, 25.2532, 55.3657, 400);

    if (lMap) lMap.setView(arc[0], 6);

    setRecording(true);

    let idx = 0;
    let simAltM = 250;
    let simSpeedKts = 165;

    state.simInterval = setInterval(() => {
      if (idx >= arc.length - 1) idx = 0;
      const [lat1, lon1] = arc[idx];
      const [lat2, lon2] = arc[Math.min(idx + 1, arc.length - 1)];
      const heading = calculateBearing(lat1, lon1, lat2, lon2);

      const progress = idx / (arc.length - 1);
      if (progress < 0.15) {
        simAltM = Math.min(11000, simAltM + 185);
        simSpeedKts = Math.min(485, simSpeedKts + 8);
      } else if (progress > 0.85) {
        simAltM = Math.max(200, simAltM - 180);
        simSpeedKts = Math.max(160, simSpeedKts - 6);
      } else {
        simAltM = 10970 + (Math.random() - 0.5) * 12;
        simSpeedKts = 485 + (Math.random() - 0.5) * 10;
      }

      onNewPosition({
        latitude: lat1,
        longitude: lon1,
        altitude: simAltM,
        accuracy: 3.8,
        speed: simSpeedKts / 1.94384,
        heading
      }, Date.now(), true);

      idx++;
    }, 1000);
  });

  // --- Boot Sequence ---
  loadSavedState();
  initLeafletMap();
  applyRoute();
  setMapEngine(state.mapEngine);
  updateCacheSizeEstimate();
  updateDisplay();
  drawProfileChart();
  startGeolocation();
})();
