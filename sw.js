// AeroSpeed Service Worker v2.0 - 100% Offline Flight Tracker with Map Tile Caching
const CACHE_NAME = 'aerospeed-v2.0.0';
const TILE_CACHE_NAME = 'aerospeed-map-tiles-v2';

const ASSETS_TO_CACHE = [
  './',
  './index.html',
  './style.css',
  './leaflet.css',
  './leaflet.js',
  './world-map-data.js',
  './app.js',
  './manifest.json',
  './icon.svg',
  './icon-192.png',
  './icon-512.png'
];

const TILE_HOSTS = [
  'tile.openstreetmap.org',
  'server.arcgisonline.com',
  'basemaps.cartocdn.com',
  'tile.opentopomap.org'
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME)
      .then((cache) => cache.addAll(ASSETS_TO_CACHE))
      .then(() => self.skipWaiting())
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(
        keys.map((k) => {
          if (k !== CACHE_NAME && k !== TILE_CACHE_NAME) {
            return caches.delete(k);
          }
        })
      ))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  if (event.request.method !== 'GET') return;

  const url = new URL(event.request.url);
  const isSameOrigin = url.origin === self.location.origin;

  // 1. Third-party map tiles -> Tile Cache (never intercepts local app PNG icons!)
  const isMapTile = !isSameOrigin && TILE_HOSTS.some((h) => url.hostname.endsWith(h));

  if (isMapTile) {
    event.respondWith(
      caches.open(TILE_CACHE_NAME).then((tileCache) => {
        return tileCache.match(event.request.url, { ignoreVary: true }).then((cached) => {
          if (cached) return cached;
          return fetch(event.request).then((networkRes) => {
            if (networkRes && (networkRes.ok || networkRes.type === 'opaque')) {
              tileCache.put(event.request.url, networkRes.clone());
            }
            return networkRes;
          }).catch(() => {
            return new Response('', { status: 504, statusText: 'Tile Offline' });
          });
        });
      })
    );
    return;
  }

  // 2. Same-origin app shell -> Cache-first with background/offline safety
  if (isSameOrigin) {
    event.respondWith(
      caches.open(CACHE_NAME).then((cache) => {
        return cache.match(event.request, { ignoreSearch: true }).then((cachedResponse) => {
          if (cachedResponse) return cachedResponse;
          return fetch(event.request).then((networkResponse) => {
            if (networkResponse && networkResponse.ok) {
              cache.put(event.request, networkResponse.clone());
            }
            return networkResponse;
          }).catch(() => {
            if (event.request.mode === 'navigate') {
              return cache.match('./index.html');
            }
            return new Response('Offline', { status: 503, statusText: 'Offline' });
          });
        });
      })
    );
  }
});
