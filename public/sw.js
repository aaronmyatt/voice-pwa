// Service Worker for Voice Relay PWA
// Caches the app shell for faster loads. Network requests (WebSocket, API)
// always go to the network.
// See: https://developer.mozilla.org/en-US/docs/Web/API/Service_Worker_API

const CACHE_NAME = 'voice-relay-v1';

// Install: skip waiting immediately, don't pre-cache during dev
// (shadow-cljs serves JS dynamically so addAll would fail)
self.addEventListener('install', (event) => {
  self.skipWaiting();
});

// Activate: clean old caches and claim clients
self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then(keys => Promise.all(
        keys.filter(k => k !== CACHE_NAME).map(k => caches.delete(k))
      ))
      .then(() => self.clients.claim())
  );
});

// Network-first strategy: try network, fall back to cache
self.addEventListener('fetch', (event) => {
  // Skip WebSocket, shadow-cljs, and API requests
  if (event.request.url.includes('/ws') ||
      event.request.url.includes('/api/') ||
      event.request.url.includes(':9630')) {
    return;
  }

  event.respondWith(
    fetch(event.request)
      .then(response => {
        // Only cache successful same-origin responses
        if (response.ok && response.type === 'basic') {
          const clone = response.clone();
          caches.open(CACHE_NAME).then(cache => cache.put(event.request, clone));
        }
        return response;
      })
      .catch(() => caches.match(event.request))
  );
});
