import { modelCache, modelFiles, runtimeFiles, offlineModelResponse } from '/offline-v2.mjs';

const shellCache = 'morphoface-shell-v4';
const shellFiles = [
  '/', '/pwa', '/download', '/download-app.mjs', '/engine.mjs', '/offline-v2.mjs', '/manifest.webmanifest',
  '/icon-180.png', '/icon-192.png', '/icon-512.png',
];

self.addEventListener('install', event => {
  event.waitUntil((async () => {
    const cache = await caches.open(shellCache);
    await cache.addAll(shellFiles.map(url => new Request(url, { cache: 'reload' })));
    await self.skipWaiting();
  })());
});

self.addEventListener('activate', event => {
  event.waitUntil((async () => {
    const current = new Set([shellCache, modelCache]);
    const stale = (await caches.keys()).filter(key =>
      /^morphoface-(shell|models)-v/.test(key) && !current.has(key));
    await Promise.all(stale.map(key => caches.delete(key)));
    await self.clients.claim();
  })());
});

self.addEventListener('fetch', event => {
  const { request } = event;
  const url = new URL(request.url);
  if (request.method !== 'GET' || url.origin !== self.location.origin) return;
  if (url.searchParams.has('chunk')) return;
  const isModel = modelFiles.includes(url.pathname);
  const cacheName = (isModel || runtimeFiles.includes(url.pathname)) ? modelCache
    : shellFiles.includes(url.pathname) ? shellCache : null;
  if (!cacheName) return;
  event.respondWith((async () => {
    const cache = await caches.open(cacheName);
    const cached = isModel ? await offlineModelResponse(cache, url.pathname) : await cache.match(url.pathname);
    return cached ?? fetch(request);
  })());
});
