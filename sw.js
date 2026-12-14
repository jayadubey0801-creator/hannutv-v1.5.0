const CACHE = 'hannutv-pwa-v3.2.0';
const STATIC_ASSETS = ['./manifest.json', './icon-192.png', './icon-512.png', './apple-touch-icon.png'];
const FIREBASE_DB = 'https://hannutv-54545-default-rtdb.firebaseio.com';
const SEEN_CACHE = 'hannutv-seen-meta';

self.addEventListener('install', e => {
  self.skipWaiting();
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(STATIC_ASSETS)).catch(() => {}));
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys()
      .then(keys => Promise.all(keys.filter(k => k !== CACHE && k !== SEEN_CACHE).map(k => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', e => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const u = new URL(req.url);
  // NEVER intercept cross-origin requests, APIs, /play, or HTML documents (prevents old v2.8 cache freeze!)
  if (u.origin !== location.origin || u.pathname.startsWith('/api/') || u.pathname.startsWith('/play') || u.pathname.startsWith('/_next/')) return;
  const isDoc = req.mode === 'navigate' || u.pathname === '/' || u.pathname.endsWith('/') || u.pathname.endsWith('.html');
  if (isDoc) {
    e.respondWith(
      fetch(new Request(req, { cache: 'no-store' })).catch(() => caches.match(req))
    );
    return;
  }
  e.respondWith(
    fetch(req).then(res => {
      if (res && res.ok) {
        const clone = res.clone();
        caches.open(CACHE).then(c => c.put(req, clone)).catch(() => {});
      }
      return res;
    }).catch(() => caches.match(req))
  );
});

async function getLastSeenTs() {
  try {
    const c = await caches.open(SEEN_CACHE);
    const r = await c.match('/__last_seen_bc');
    if (r) return Number(await r.text()) || 0;
  } catch {}
  return 0;
}

async function setLastSeenTs(ts) {
  try {
    const c = await caches.open(SEEN_CACHE);
    await c.put('/__last_seen_bc', new Response(String(ts)));
  } catch {}
}

async function checkFirebaseBroadcastsInBg() {
  try {
    const res = await fetch(FIREBASE_DB + '/broadcasts.json?t=' + Date.now(), { cache: 'no-store' });
    if (!res.ok) return;
    const data = await res.json();
    if (!data || typeof data !== 'object') return;
    const lastSeen = await getLastSeenTs();
    const cutoff = Date.now() - 48 * 3600 * 1000;
    const items = Object.keys(data)
      .map(k => Object.assign({ _k: k }, data[k]))
      .filter(m => m && (Number(m.time || m.id) || 0) >= cutoff)
      .sort((a, b) => (Number(b.time || b.id) || 0) - (Number(a.time || a.id) || 0));
    if (!items.length) return;
    const newest = items[0];
    const ts = Number(newest.time || newest.id) || 0;
    if (ts > lastSeen) {
      await setLastSeenTs(ts);
      await self.registration.showNotification(newest.title || 'HANNUTV Alert', {
        body: newest.body || 'New update on HANNUTV!',
        icon: './icon-192.png',
        badge: './icon-192.png',
        tag: 'hannutv-bc-' + ts,
        renotify: true,
        vibrate: [180, 90, 180],
        data: { url: newest.url || './index.html' }
      });
    }
  } catch {}
}

self.addEventListener('periodicsync', e => {
  if (e.tag === 'hannutv-broadcast-check') e.waitUntil(checkFirebaseBroadcastsInBg());
});

self.addEventListener('push', e => {
  let payload = { title: 'HANNUTV', body: 'New release available!', url: './index.html' };
  try { if (e.data) payload = Object.assign(payload, e.data.json()); } catch {
    try { if (e.data) payload.body = e.data.text(); } catch {}
  }
  e.waitUntil(
    self.registration.showNotification(payload.title || 'HANNUTV', {
      body: payload.body || '',
      icon: './icon-192.png',
      badge: './icon-192.png',
      vibrate: [180, 90, 180],
      tag: 'hannutv-push-' + Date.now(),
      data: { url: payload.url || './index.html' }
    })
  );
});

self.addEventListener('message', e => {
  if (!e.data) return;
  if (e.data.type === 'SHOW_NOTIF') {
    const m = e.data.payload || {};
    const ts = Number(m.time || m.id) || Date.now();
    e.waitUntil(
      setLastSeenTs(ts).then(() =>
        self.registration.showNotification(m.title || 'HANNUTV Alert', {
          body: m.body || '',
          icon: './icon-192.png',
          badge: './icon-192.png',
          tag: 'hannutv-bc-' + ts,
          renotify: true,
          vibrate: [180, 90, 180],
          data: { url: m.url || './index.html' }
        })
      )
    );
  } else if (e.data.type === 'CHECK_BG') {
    e.waitUntil(checkFirebaseBroadcastsInBg());
  }
});

self.addEventListener('notificationclick', e => {
  e.notification.close();
  const targetUrl = (e.notification.data && e.notification.data.url) || './index.html';
  e.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(list => {
      for (const client of list) {
        if ('focus' in client) {
          client.focus();
          if (targetUrl.startsWith('http') && client.navigate) client.navigate(targetUrl).catch(() => {});
          return;
        }
      }
      return self.clients.openWindow(targetUrl);
    })
  );
});
