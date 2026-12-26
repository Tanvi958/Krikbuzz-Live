const CACHE_NAME = 'krikbuzz-offline-v1';
const SCORECARD_URL = '/pwa/scorecard.html';
const OFFLINE_FILES = [SCORECARD_URL, '/pwa/manifest.json', '/pwa/icon-192.png', '/pwa/icon-512.png'];

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE_NAME).then((cache) => cache.addAll(OFFLINE_FILES)));
});

self.addEventListener('activate', (event) => {
  event.waitUntil((async () => {
    const names = await caches.keys();
    await Promise.all(names.filter((name) => name.startsWith('krikbuzz-offline-') && name !== CACHE_NAME)
      .map((name) => caches.delete(name)));
    await self.clients.claim();
  })());
});

self.addEventListener('fetch', (event) => {
  const { request } = event;
  const url = new URL(request.url);
  if (request.method !== 'GET' || url.origin !== self.location.origin) return;

  if (request.mode === 'navigate' && (url.pathname === '/' || url.pathname === '/index.html')) {
    event.respondWith((async () => {
      try {
        const response = await fetch(request);
        if (response.status < 500) return response;
      } catch {
        // No connection. Open the saved scorecard below.
      }
      const cache = await caches.open(CACHE_NAME);
      return (await cache.match(SCORECARD_URL)) || Response.error();
    })());
  } else if (OFFLINE_FILES.includes(url.pathname)) {
    event.respondWith(caches.open(CACHE_NAME).then(async (cache) => (
      (await cache.match(url.pathname)) || fetch(request)
    )));
  }
});
