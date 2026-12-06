// Service worker - האפליקציה תמיד מנסה להביא את הגרסה החדשה מהרשת,
// ואם אין אינטרנט - נפתחת מהעותק השמור
const CACHE = 'kalkalili-v4';
const FILES = ['./', './index.html', './manifest.json', './icon-192.png', './icon-512.png', './icon-maskable.png'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES)));
  self.skipWaiting();
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys().then(keys => Promise.all(keys.filter(k => k !== CACHE).map(k => caches.delete(k))))
  );
  self.clients.claim();
});

self.addEventListener('fetch', e => {
  const url = new URL(e.request.url);
  // נתונים מגוגל תמיד מהרשת - לא שומרים אותם כאן
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  // רשת קודם (כדי לקבל עדכונים מיד), ואם אין רשת - מהשמור
  e.respondWith(
    fetch(e.request, {cache: 'no-cache'}).then(res => {
      if (res.ok) { const copy = res.clone(); caches.open(CACHE).then(c => c.put(e.request, copy)); }
      return res;
    }).catch(() => caches.match(e.request).then(r => r || caches.match('./index.html')))
  );
});
