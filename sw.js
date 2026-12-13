// Light Weight — сервис-воркер установленного приложения (T4): приложение открывается и работает без сети.
// Свои файлы: сначала сеть (обновления приходят сразу), без сети — из кэша.
// Библиотеки: supabase-js и ZXing теперь лежат у нас (vendor/, update41); Telegram SDK и шрифты: из кэша, в фоне обновляем — без них приложение не запустится офлайн.
// Данные (Supabase, функции бота) НЕ кэшируются: тренировки хранит само приложение на телефоне (IndexedDB).
const CACHE = 'lw-shell-v7';
const SHELL = ['./', './index.html', './i18n.js', './manifest.webmanifest', './icons/icon-192.png', './icons/apple-touch-icon.png',
  './img/lwtext/100.webp', './img/lwtext/white.webp',
  './vendor/supabase.min.js', './food.js', 'https://telegram.org/js/telegram-web-app.js'];
const LIBS = /^https:\/\/(cdn\.jsdelivr\.net\/npm\/@supabase\/|telegram\.org\/js\/|fonts\.googleapis\.com\/|fonts\.gstatic\.com\/)/;

self.addEventListener('install', e => {
  e.waitUntil(caches.open(CACHE).then(c => Promise.all(SHELL.map(u => c.add(new Request(u, { mode: u.startsWith('http') ? 'no-cors' : 'same-origin' })).catch(() => {}))))
    .then(() => self.skipWaiting()));
});
self.addEventListener('activate', e => {
  e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))).then(() => self.clients.claim()));
});
const staleWhileRevalidate = req => caches.open(CACHE).then(async c => {
  const hit = await c.match(req, { ignoreVary: true });
  const net = fetch(req).then(r => { if (r.ok || r.type === 'opaque') c.put(req, r.clone()); return r; }).catch(() => hit);
  return hit || net;
});
self.addEventListener('fetch', e => {
  const req = e.request; if (req.method !== 'GET') return;
  const u = new URL(req.url);
  if (LIBS.test(req.url)) { e.respondWith(staleWhileRevalidate(req)); return; }
  if (u.origin !== location.origin) return;                       // Supabase и прочее — мимо кэша
  if (/\.(webp|jpg|jpeg|png|woff2?|svg|json)$/.test(u.pathname)) { e.respondWith(staleWhileRevalidate(req)); return; }
  // cache:'no-cache' — всегда сверяемся с сервером (GitHub Pages иначе отдаёт старое до 10 минут)
  e.respondWith(fetch(req, { cache: 'no-cache' }).then(r => { if (r.ok) caches.open(CACHE).then(c => c.put(req, r.clone())); return r; })
    .catch(() => caches.match(req, { ignoreSearch: true }).then(h => h || caches.match('./index.html'))));
});
