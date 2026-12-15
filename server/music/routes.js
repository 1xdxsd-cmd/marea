'use strict';
// API de música para la web de Marea (/v1/music/...). Solo para cuentas con sesión; por defecto,
// solo con plan Premium activo (MAREA_WEB_FREE=1 la abre también al plan gratis).

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const express = require('express');
const engine = require('./engine');
const { findLyrics } = require('./lyrics');

module.exports = function musicRouter({ d, bearer, rateLimit }) {
  const router = express.Router();

  // Llave para el audio: el reproductor del iPhone pide el audio con una URL, sin encabezados,
  // así que la sesión viaja como una firma que vence y no como el token de la cuenta.
  const secretFile = path.join(path.dirname(process.env.MAREA_DB || path.join(__dirname, '..', 'marea.db')), 'marea-stream.key');
  let secret;
  try {
    secret = fs.readFileSync(secretFile);
  } catch (_e) {
    secret = crypto.randomBytes(32);
    try {
      fs.writeFileSync(secretFile, secret, { mode: 0o600 });
    } catch (_e2) {
      /* sin disco: la llave dura lo que dure el proceso */
    }
  }
  const sign = (payload) => crypto.createHmac('sha256', secret).update(payload).digest('base64url');
  const makeKey = (userId) => {
    const exp = Date.now() + 7 * 24 * 3600 * 1000;
    const payload = `${userId}.${exp}`;
    return { key: `${payload}.${sign(payload)}`, expiresAt: exp };
  };
  const checkKey = (key) => {
    const m = /^(\d+)\.(\d+)\.([\w-]+)$/.exec(String(key || ''));
    if (!m || Number(m[2]) < Date.now()) return null;
    const good = sign(`${m[1]}.${m[2]}`);
    if (good.length !== m[3].length || !crypto.timingSafeEqual(Buffer.from(good), Buffer.from(m[3]))) return null;
    return Number(m[1]);
  };

  const allowFree = process.env.MAREA_WEB_FREE === '1';
  const premium = (user) => {
    const sub = d.subscriptionFor(user.id);
    return !!(sub && sub.active);
  };

  const err = (status, message) => Object.assign(new Error(message), { status });

  const handle = (fn) => async (req, res) => {
    try {
      await fn(req, res);
    } catch (e) {
      if (!e.status) console.error('[música]', e);
      if (res.headersSent) return res.end();
      res.status(e.status || 500).json({ error: e.status ? e.message : 'Error interno', details: e.details });
    }
  };

  const member = (req) => {
    const user = d.sessionUser(bearer(req), 'app');
    if (!user) throw err(401, 'Tu sesión se cerró. Vuelve a iniciar sesión.');
    if (!allowFree && !premium(user)) throw err(402, 'La versión web es para cuentas Premium.');
    return user;
  };

  const limitSearch = rateLimit('music', 240, 10 * 60 * 1000);

  router.get('/diag', rateLimit('diag', 6, 10 * 60 * 1000), handle(async (req, res) => res.json(await engine.diag({ all: req.query.all === '1' }))));

  router.get(
    '/key',
    handle(async (req, res) => {
      const user = member(req);
      res.setHeader('Cache-Control', 'no-store');
      res.json({ ok: true, ...makeKey(user.id) });
    })
  );

  router.get(
    '/search',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      res.json({ ok: true, ...(await engine.search(req.query.q)) });
    })
  );

  router.get(
    '/suggest',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      res.json({ ok: true, suggestions: await engine.suggest(req.query.q) });
    })
  );

  router.get(
    '/resolve',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      const { title, artist, duration } = req.query;
      const id = await engine.resolve({ title, artist, duration });
      if (!id) throw err(404, 'No encontré esta canción.');
      res.json({ ok: true, id });
    })
  );

  router.get(
    '/radio/:id',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      res.json({ ok: true, tracks: await engine.songRadio(String(req.params.id)) });
    })
  );

  router.get(
    '/artist',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      const page = await engine.artistPage(String(req.query.dz || req.query.name || ''));
      if (!page) throw err(404, 'No encontré a este artista.');
      res.json({ ok: true, ...page });
    })
  );

  router.get(
    '/artist-radio',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      const r = await engine.artistRadio(String(req.query.dz || req.query.name || ''));
      if (!r) throw err(404, 'No encontré a este artista.');
      res.json({ ok: true, ...r });
    })
  );

  router.get(
    '/home',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      const names = String(req.query.artists || '')
        .split('|')
        .map((s) => s.trim())
        .filter(Boolean)
        .slice(0, 8);
      const [charts, similar, mine] = await Promise.all([
        engine.charts().catch(() => []),
        names.length ? engine.similarToArtists(names.slice(0, 4)).catch(() => []) : [],
        Promise.all(names.map((n) => engine.artistByName(n).catch(() => null))),
      ]);
      res.json({ ok: true, charts, similar, mine: mine.filter(Boolean) });
    })
  );

  router.get(
    '/lyrics',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      const { title, artist, duration } = req.query;
      const r = await findLyrics({ title, artist, duration });
      res.setHeader('Cache-Control', 'private, max-age=86400');
      res.json({ ok: true, lyrics: r });
    })
  );

  // Baja por adelantado la siguiente canción de la fila.
  router.post(
    '/prefetch/:id',
    limitSearch,
    handle(async (req, res) => {
      member(req);
      engine.prefetchAudio(String(req.params.id));
      res.json({ ok: true });
    })
  );

  // Audio: /v1/music/stream/ID?k=LLAVE
  const audio = handle(async (req, res) => {
    const userId = checkKey(req.query.k);
    if (!userId) throw err(401, 'Llave de audio vencida.');
    await engine.pipeAudio(String(req.params.id), req, res);
  });
  router.get('/stream/:id', audio);
  router.head('/stream/:id', audio);

  return router;
};
