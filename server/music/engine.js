'use strict';
// Motor de música de la web de Marea: busca en YouTube Music / YouTube con youtubei.js, saca el
// audio AAC (el que reproduce el iPhone) y arma radios. Los datos de artistas (fotos, parecidos,
// éxitos) vienen de Deezer, como en la app Android.

const vm = require('vm');
const fs = require('fs');
const path = require('path');
const T = require('./text');

// ---------- Conexión con YouTube: cookies y proxy opcionales ----------
// Si YouTube marca la IP del servidor como "robot" (LOGIN_REQUIRED), se arregla con:
//   - youtube-cookies.txt junto a index.js (cookies de una cuenta de YouTube, formato Netscape
//     de la extensión "Get cookies.txt LOCALLY"), o la variable MAREA_YT_COOKIE con el encabezado.
//   - MAREA_YT_PROXY=http://usuario:clave@host:puerto para salir a YouTube por otra IP.

const COOKIE_FILE = process.env.MAREA_YT_COOKIES_FILE || path.join(__dirname, '..', 'youtube-cookies.txt');

function readCookie() {
  if (process.env.MAREA_YT_COOKIE) return process.env.MAREA_YT_COOKIE.trim();
  let raw;
  try {
    raw = fs.readFileSync(COOKIE_FILE, 'utf8');
  } catch (_e) {
    return '';
  }
  raw = raw.replace(/^﻿/, '').trim();
  if (!raw) return '';
  // Formato Netscape (cookies.txt): dominio, flag, ruta, seguro, vence, nombre, valor.
  if (/\t/.test(raw)) {
    const pairs = [];
    for (const line of raw.split(/\r?\n/)) {
      const l = line.replace(/^#HttpOnly_/, '');
      if (!l || l.startsWith('#')) continue;
      const parts = l.split('\t');
      if (parts.length < 7) continue;
      if (!/(^|\.)youtube\.com$/i.test(parts[0])) continue;
      pairs.push(`${parts[5]}=${parts[6].trim()}`);
    }
    return pairs.join('; ');
  }
  // Encabezado "Cookie: a=b; c=d" pegado tal cual.
  return raw.replace(/^cookie:\s*/i, '').replace(/\s*\n\s*/g, ' ');
}

let baseFetch = fetch;
const PROXY = process.env.MAREA_YT_PROXY || '';
if (PROXY) {
  try {
    const undici = require('undici');
    const agent = new undici.ProxyAgent(PROXY);
    baseFetch = (input, init = {}) => {
      // youtubei.js a veces manda un Request en lugar de una URL.
      if (input && typeof input === 'object' && 'url' in input && !(input instanceof URL)) {
        const r = input;
        init = { method: r.method, headers: r.headers, body: r.body, duplex: r.body ? 'half' : undefined, ...init };
        input = r.url;
      }
      return undici.fetch(input, { ...init, dispatcher: agent });
    };
    console.log('[música] Saliendo a YouTube por el proxy configurado.');
  } catch (e) {
    console.error('[música] MAREA_YT_PROXY no es válido:', e.message);
  }
}

// Si la PC de casa (Marea Casa) está conectada, todo lo de YouTube sale por ella.
const relay = require('./relay');
const ytFetch = (input, init) => (relay.connected() ? relay.relayFetch(input, init) : baseFetch(input, init));

let ytLib = null;
let ytPromise = null;
let ytCreatedAt = 0;
let ytHasCookie = false;
const YT_TTL = 6 * 60 * 60 * 1000; // el reproductor de YouTube cambia: se renueva cada 6 h

async function lib() {
  if (!ytLib) {
    ytLib = await import('youtubei.js');
    // youtubei.js necesita ejecutar el script del reproductor para descifrar los enlaces de audio.
    ytLib.Platform.shim.eval = async (data, env) => {
      const code =
        `(function(){${data.output}\n` +
        `return process(${JSON.stringify(env.n ?? '')}, ${JSON.stringify(env.sp ?? '')}, ${JSON.stringify(env.sig ?? '')});})()`;
      return vm.runInNewContext(code, { URL, URLSearchParams, TextEncoder, TextDecoder }, { timeout: 5000 });
    };
    try {
      ytLib.Log.setLevel(ytLib.Log.Level.NONE);
    } catch (_e) {
      /* versiones sin Log */
    }
  }
  return ytLib;
}

async function yt(fresh = false) {
  if (fresh || !ytPromise || Date.now() - ytCreatedAt > YT_TTL) {
    ytCreatedAt = Date.now();
    ytPromise = lib()
      .then((m) => {
        const cookie = readCookie();
        ytHasCookie = !!cookie;
        return m.Innertube.create({
          retrieve_player: true,
          lang: 'es',
          location: 'MX',
          fetch: ytFetch,
          ...(cookie ? { cookie } : {}),
        });
      })
      .catch((e) => {
        ytPromise = null;
        throw e;
      });
  }
  return ytPromise;
}

// Los métodos de teléfono (ANDROID_VR, IOS) fallan si llevan cookies: van con una sesión sin ellas.
const NO_COOKIE_CLIENTS = new Set(['ANDROID_VR', 'IOS', 'VISIONOS', 'YTSTUDIO_ANDROID']);
let plainPromise = null;
let plainCreatedAt = 0;
async function ytFor(client, fresh = false) {
  const main = await yt(fresh);
  if (!ytHasCookie || !NO_COOKIE_CLIENTS.has(client)) return main;
  if (fresh || !plainPromise || Date.now() - plainCreatedAt > YT_TTL) {
    plainCreatedAt = Date.now();
    plainPromise = lib()
      .then((m) => m.Innertube.create({ retrieve_player: true, lang: 'es', location: 'MX', fetch: ytFetch }))
      .catch((e) => {
        plainPromise = null;
        throw e;
      });
  }
  return plainPromise;
}

// ---------- Utilidades ----------

const str = (v) => (v == null ? '' : typeof v === 'string' ? v : v.text ?? (typeof v.toString === 'function' ? v.toString() : ''));

function thumbOf(x, id) {
  const list = Array.isArray(x?.thumbnail) ? x.thumbnail : x?.thumbnail?.contents || x?.thumbnails || [];
  const best = [...list].sort((a, b) => (b.width || 0) - (a.width || 0))[0];
  let url = best?.url || (id ? `https://i.ytimg.com/vi/${id}/hqdefault.jpg` : '');
  // Las portadas de YouTube Music se pueden pedir más grandes.
  if (/googleusercontent\.com|ggpht\.com/.test(url)) url = url.replace(/=w\d+-h\d+.*$/, '=w544-h544-l90-rj');
  return url;
}

function makeTrack({ id, title, artist, album, duration, thumb, dz }) {
  const at = T.artistAndTrack(title || '', artist || '');
  return {
    id: id || null,
    dz: dz || null,
    title: at.title || T.cleanTitle(title || ''),
    artist: at.artist || T.cleanArtist(artist || ''),
    album: album || '',
    duration: Math.round(Number(duration) || 0),
    thumb: thumb || (id ? `https://i.ytimg.com/vi/${id}/hqdefault.jpg` : ''),
  };
}

const UA = 'Marea/1.0 (web)';
async function getJson(url, ms = 6000) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), ms);
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: ctrl.signal });
    return r.ok ? await r.json() : null;
  } catch (_e) {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

// Caché simple con vencimiento.
function ttlCache(max, ttlMs) {
  const m = new Map();
  return {
    get(k) {
      const v = m.get(k);
      if (!v) return undefined;
      if (Date.now() > v.exp) {
        m.delete(k);
        return undefined;
      }
      return v.value;
    },
    set(k, value, ttl = ttlMs) {
      m.delete(k);
      m.set(k, { value, exp: Date.now() + ttl });
      if (m.size > max) m.delete(m.keys().next().value);
      return value;
    },
    delete: (k) => m.delete(k),
  };
}
const memo = ttlCache(800, 30 * 60 * 1000);
async function cached(key, fn, ttl) {
  const hit = memo.get(key);
  if (hit !== undefined) return hit;
  const value = await fn();
  if (value != null) memo.set(key, value, ttl);
  return value;
}

function dedupe(tracks) {
  const seen = new Set();
  const out = [];
  for (const t of tracks) {
    const k = t.id || T.matchKey(t.artist, t.title);
    const k2 = T.matchKey(t.artist, t.title);
    if (seen.has(k) || seen.has(k2)) continue;
    seen.add(k);
    seen.add(k2);
    out.push(t);
  }
  return out;
}

// ---------- Búsqueda ----------

function fromMusicItem(i) {
  if (!i || !i.id) return null;
  if (i.item_type !== 'song' && i.item_type !== 'video') return null;
  const artist = (i.artists || i.authors || []).map((a) => a.name).filter(Boolean).join(', ') || i.author?.name || '';
  return {
    track: makeTrack({
      id: i.id,
      title: str(i.title),
      artist,
      album: i.album?.name || '',
      duration: i.duration?.seconds,
      thumb: thumbOf(i, i.id),
    }),
    song: i.item_type === 'song',
  };
}

async function musicSearch(q) {
  const y = await yt();
  const res = await y.music.search(q).catch(() => null);
  const items = (res?.contents || []).flatMap((c) => c.contents || []);
  const songs = [];
  const artists = [];
  for (const i of items) {
    if (i?.item_type === 'artist' && i.id) {
      artists.push({ id: i.id, name: str(i.name) || str(i.title), picture: thumbOf(i) });
      continue;
    }
    const r = fromMusicItem(i);
    if (r) songs.push(r);
  }
  return { songs, artists };
}

async function videoSearch(q) {
  const y = await yt();
  const res = await y.search(q, { type: 'video' }).catch(() => null);
  return (res?.videos || [])
    .filter((v) => v?.id && v.type === 'Video')
    .map((v) => ({
      track: makeTrack({
        id: v.id,
        title: str(v.title),
        artist: v.author?.name || '',
        duration: v.duration?.seconds,
        thumb: `https://i.ytimg.com/vi/${v.id}/hqdefault.jpg`,
      }),
      channel: v.author?.name || '',
      song: false,
    }));
}

function rankSongs(list, q) {
  return list
    .filter(({ track }) => !track.duration || (track.duration >= 45 && track.duration <= 900))
    .filter(({ track }) => T.isLikelyOriginal(`${track.title}`, track.artist, q))
    .map((r, idx) => {
      let score = -idx;
      if (r.song) score += 40;
      if (/- Topic$|VEVO|Official|Oficial/i.test(r.channel || '')) score += 6;
      return { ...r, score };
    })
    .sort((a, b) => b.score - a.score)
    .map((r) => r.track);
}

async function search(q) {
  q = String(q || '').trim().slice(0, 120);
  if (!q) return { songs: [], artists: [] };
  return cached(`s:${T.norm(q)}`, async () => {
    const [music, videos, dz] = await Promise.all([
      musicSearch(q).catch(() => ({ songs: [], artists: [] })),
      videoSearch(q).catch(() => []),
      getJson(`https://api.deezer.com/search/artist?q=${encodeURIComponent(q)}&limit=4`),
    ]);
    const songs = dedupe(rankSongs([...music.songs, ...videos], q)).slice(0, 30);
    const artists = (dz?.data || [])
      .filter((a) => a?.name && a.nb_fan > 1000)
      .slice(0, 3)
      .map((a) => ({ dz: a.id, name: a.name, picture: a.picture_xl || a.picture_big || '' }));
    return { songs, artists };
  });
}

async function suggest(q) {
  q = String(q || '').trim().slice(0, 80);
  if (!q) return [];
  return cached(`sg:${T.norm(q)}`, async () => {
    const y = await yt();
    const r = await y.music.getSearchSuggestions(q).catch(() => []);
    return (r?.[0]?.contents || [])
      .map((x) => str(x.suggestion))
      .filter(Boolean)
      .slice(0, 6);
  });
}

/** Busca en YouTube la canción que corresponde a un título/artista (p. ej. de Deezer). */
async function resolve({ title, artist, duration }) {
  const dur = Number(duration) || 0;
  const key = `r:${T.matchKey(artist || '', title || '')}`;
  return cached(
    key,
    async () => {
      const q = `${T.primaryArtist(artist || '')} ${T.cleanTitle(title || '')}`.trim();
      if (!q) return null;
      const [music, videos] = await Promise.all([musicSearch(q).catch(() => ({ songs: [] })), videoSearch(q).catch(() => [])]);
      const ranked = rankSongs([...music.songs, ...videos], q);
      const ok = ranked.filter((t) => T.sameTitle(t.title, title) && T.sameArtist(`${t.artist} ${t.title}`, artist));
      const near = ok.filter((t) => !dur || !t.duration || Math.abs(t.duration - dur) <= 12);
      const best = near[0] || ok[0];
      return best ? best.id : null;
    },
    24 * 60 * 60 * 1000
  );
}

// ---------- Radios ----------

/** Radio de una canción: lo que YouTube Music pone después (mezcla automática). */
async function songRadio(id) {
  return cached(`radio:${id}`, async () => {
    const y = await yt();
    const up = await y.music.getUpNext(id, true).catch(() => null);
    const list = (up?.contents || [])
      .filter((x) => x?.video_id)
      .map((x) =>
        makeTrack({
          id: x.video_id,
          title: str(x.title),
          artist: (x.artists || x.authors || []).map((a) => a.name).join(', ') || x.author?.name || '',
          album: x.album?.name || '',
          duration: x.duration?.seconds,
          thumb: thumbOf(x, x.video_id),
        })
      )
      .filter((t) => T.isLikelyOriginal(t.title, t.artist, ''));
    return dedupe(list);
  });
}

// ---------- Artistas (Deezer) ----------

function dzTrack(t) {
  return makeTrack({
    dz: t.id,
    title: t.title_short || t.title,
    artist: t.artist?.name || '',
    album: t.album?.title || '',
    duration: t.duration,
    thumb: t.album?.cover_xl || t.album?.cover_big || '',
  });
}

async function dzArtistByName(name) {
  return cached(`dza:${T.norm(name)}`, async () => {
    const j = await getJson(`https://api.deezer.com/search/artist?q=${encodeURIComponent(name)}&limit=5`);
    const list = j?.data || [];
    const target = T.norm(T.primaryArtist(name));
    const a = list.find((x) => T.norm(x.name) === target) || list[0];
    return a ? { dz: a.id, name: a.name, picture: a.picture_xl || a.picture_big || '', fans: a.nb_fan || 0 } : null;
  });
}

async function dzArtist(idOrName) {
  if (/^\d+$/.test(String(idOrName))) {
    return cached(`dzi:${idOrName}`, async () => {
      const a = await getJson(`https://api.deezer.com/artist/${idOrName}`);
      return a?.id ? { dz: a.id, name: a.name, picture: a.picture_xl || a.picture_big || '', fans: a.nb_fan || 0 } : null;
    });
  }
  return dzArtistByName(String(idOrName));
}

async function topTracks(dzId, limit = 20) {
  return cached(`dzt:${dzId}:${limit}`, async () => {
    const j = await getJson(`https://api.deezer.com/artist/${dzId}/top?limit=${limit}`);
    return dedupe((j?.data || []).map(dzTrack));
  });
}

async function related(dzId, limit = 12) {
  return cached(`dzr:${dzId}`, async () => {
    const j = await getJson(`https://api.deezer.com/artist/${dzId}/related?limit=20`);
    return (j?.data || [])
      .filter((a) => a.id && a.name)
      .slice(0, limit)
      .map((a) => ({ dz: a.id, name: a.name, picture: a.picture_xl || a.picture_big || '' }));
  });
}

async function artistPage(idOrName) {
  const a = await dzArtist(idOrName);
  if (!a) return null;
  const [tracks, similar] = await Promise.all([topTracks(a.dz, 20), related(a.dz, 12)]);
  return { artist: a, tracks, similar };
}

/** Radio de un artista: sus éxitos intercalados con los de artistas parecidos. */
async function artistRadio(idOrName) {
  const a = await dzArtist(idOrName);
  if (!a) return null;
  const [own, rel] = await Promise.all([topTracks(a.dz, 25), related(a.dz, 8)]);
  const others = await Promise.all(rel.slice(0, 7).map((r) => topTracks(r.dz, 6).catch(() => [])));
  const shuffle = (l) => [...l].sort(() => Math.random() - 0.5);
  const mine = shuffle(own).slice(0, 14);
  const pool = others.map((l) => shuffle(l).slice(0, 3));
  const out = [];
  let i = 0;
  while (mine.length || pool.some((l) => l.length)) {
    if (mine.length) out.push(mine.shift());
    if (mine.length && i % 2 === 0) out.push(mine.shift());
    const l = pool[i % Math.max(pool.length, 1)];
    if (l && l.length) out.push(l.shift());
    i++;
    if (i > 200) break;
  }
  return { artist: a, tracks: dedupe(out), similar: rel };
}

/** Lo más sonado: "Top Mexico" de Deezer (MAREA_CHART_PLAYLIST para otro país). */
async function charts() {
  const playlist = process.env.MAREA_CHART_PLAYLIST || '1111142361';
  return cached(
    'charts',
    async () => {
      let j = await getJson(`https://api.deezer.com/playlist/${playlist}/tracks?limit=40`);
      if (!j?.data?.length) j = await getJson('https://api.deezer.com/chart/0/tracks?limit=40');
      return dedupe((j?.data || []).map(dzTrack)).slice(0, 30);
    },
    60 * 60 * 1000
  );
}

async function similarToArtists(names) {
  const found = (await Promise.all(names.slice(0, 4).map((n) => dzArtistByName(n).catch(() => null)))).filter(Boolean);
  const lists = await Promise.all(found.map((a) => related(a.dz, 8).catch(() => [])));
  const have = new Set(names.map((n) => T.norm(n)));
  const out = [];
  const seen = new Set();
  for (let i = 0; i < 8; i++) {
    for (const l of lists) {
      const a = l[i];
      if (!a || seen.has(a.dz) || have.has(T.norm(a.name))) continue;
      seen.add(a.dz);
      out.push(a);
    }
  }
  return out.slice(0, 14);
}

// ---------- Audio ----------

// Sin cookies, los clientes de teléfono no piden token. Con cookies, el de TV es el que las acepta.
// VISIONOS y TV_SIMPLY: métodos extra que usa Nuvox (github.com/nuvox-project/Nuvox).
const CLIENTS = ['ANDROID_VR', 'IOS', 'VISIONOS', 'TV_SIMPLY', 'YTMUSIC', 'TV', 'WEB_EMBEDDED'];
const CLIENTS_COOKIE = ['YTMUSIC', 'TV', 'TV_SIMPLY', 'ANDROID_VR', 'IOS', 'VISIONOS', 'TV_EMBEDDED', 'WEB_EMBEDDED', 'MWEB', 'WEB'];
const streams = ttlCache(400, 4 * 60 * 60 * 1000);
// El método que funcionó se recuerda aunque el servidor se reinicie, para no probar los demás.
const CLIENT_FILE = path.join(path.dirname(process.env.MAREA_DB || path.join(__dirname, '..', 'marea.db')), 'marea-yt-client-v2.txt');
let goodClient = null;
try {
  goodClient = fs.readFileSync(CLIENT_FILE, 'utf8').trim() || null;
} catch (_e) {
  /* primera vez */
}
function rememberClient(client) {
  if (client === goodClient) return;
  goodClient = client;
  fs.writeFile(CLIENT_FILE, client, () => {});
}

/**
 * ¿YouTube entrega la canción completa con este enlace? Algunos métodos solo dejan bajar el primer
 * mega (≈ 1 minuto de audio) y luego responden 403, así que se prueba un pedazo de más adelante.
 */
async function probe(url, length = 0) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), 8000);
  const at = length > 1500000 ? Math.min(length - 2, 3 * 1024 * 1024) : 0;
  try {
    const r = await ytFetch(url, { headers: { Range: `bytes=${at}-${at + 1}` }, signal: ctrl.signal });
    try {
      await r.body?.cancel();
    } catch (_e) {
      /* nada */
    }
    return r.status;
  } catch (_e) {
    return 0;
  } finally {
    clearTimeout(timer);
  }
}

async function streamFor(id, { fresh = false } = {}) {
  if (!/^[\w-]{11}$/.test(id)) throw Object.assign(new Error('Id no válido'), { status: 400 });
  if (!fresh) {
    const hit = streams.get(id);
    if (hit) return hit;
  }
  await yt(fresh);
  const base = relay.connected() || !ytHasCookie ? CLIENTS : CLIENTS_COOKIE;
  const order = goodClient && base.includes(goodClient) ? [goodClient, ...base.filter((c) => c !== goodClient)] : base;
  const errors = [];
  for (const client of order) {
    try {
      const y = await ytFor(client, fresh);
      const info = await y.getBasicInfo(id, { client });
      const fmts = (info.streaming_data?.adaptive_formats || []).filter(
        (f) => f.has_audio && !f.has_video && String(f.mime_type).startsWith('audio/mp4')
      );
      const f = fmts.sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0))[0];
      if (!f) {
        errors.push(`${client}: sin audio (${info.playability_status?.status || '?'})`);
        continue;
      }
      const url = await f.decipher(y.session.player);
      // Con el método que ya sabemos que sirve no hace falta la prueba extra (ahorra una vuelta).
      if (fresh || client !== goodClient) {
        const status = await probe(url, Number(f.content_length) || 0);
        if (status !== 206 && status !== 200) {
          errors.push(`${client}: YouTube respondió ${status}`);
          continue;
        }
      }
      rememberClient(client);
      const exp = Number(new URL(url).searchParams.get('expire')) * 1000 || Date.now() + 4 * 3600 * 1000;
      const s = {
        url,
        length: Number(f.content_length) || 0,
        mime: String(f.mime_type).split(';')[0] || 'audio/mp4',
        client,
        duration: Math.round((f.approx_duration_ms || 0) / 1000) || info.basic_info?.duration || 0,
      };
      streams.set(id, s, Math.max(60 * 1000, exp - Date.now() - 10 * 60 * 1000));
      return s;
    } catch (e) {
      errors.push(`${client}: ${String(e.message || e).slice(0, 100)}`);
    }
  }
  const err = new Error('No se pudo sacar el audio de esta canción.');
  err.status = 502;
  err.details = errors;
  throw err;
}

async function lengthOf(s) {
  if (s.length) return s.length;
  const r = await ytFetch(s.url, { method: 'HEAD' }).catch(() => null);
  s.length = Number(r?.headers.get('content-length')) || 0;
  return s.length;
}

const CHUNK = 1024 * 1024; // YouTube limita la velocidad de rangos grandes: se pide en trozos

const audioCache = require('./audiocache')({
  streamFor: (id, o) => streamFor(id, o),
  ytFetch: (...a) => ytFetch(...a),
  lengthOf: (s) => lengthOf(s),
  dir:
    process.env.MAREA_AUDIO_CACHE ||
    path.join(path.dirname(process.env.MAREA_DB || path.join(__dirname, '..', 'marea.db')), 'audio-cache'),
  limitMb: process.env.MAREA_AUDIO_CACHE_MB,
});

/** Entrega el audio desde la caché del servidor; si algo falla, lo pide directo a YouTube. */
async function pipeAudio(id, req, res) {
  if (!/^[\w-]{11}$/.test(id)) throw Object.assign(new Error('Id no válido'), { status: 400 });
  try {
    return await audioCache.serve(id, req, res);
  } catch (e) {
    if (res.headersSent) return res.end();
    console.error('[música] caché de audio:', e.message);
  }
  return pipeDirect(id, req, res);
}

function prefetchAudio(id) {
  if (!/^[\w-]{11}$/.test(id)) return;
  audioCache.prefetch(id).catch(() => {});
}

/** Sirve el audio con soporte de Range (Safari lo exige) pidiéndolo a YouTube por trozos. */
async function pipeDirect(id, req, res) {
  let s = await streamFor(id);
  const total = await lengthOf(s);
  if (!total) throw Object.assign(new Error('Audio sin tamaño'), { status: 502 });

  let start = 0;
  let end = total - 1;
  const range = /^bytes=(\d*)-(\d*)$/.exec(req.get('range') || '');
  if (range) {
    if (range[1] === '' && range[2] !== '') {
      start = Math.max(0, total - Number(range[2]));
    } else {
      start = Number(range[1] || 0);
      if (range[2] !== '') end = Math.min(total - 1, Number(range[2]));
    }
    if (start >= total || start > end) {
      res.status(416).setHeader('Content-Range', `bytes */${total}`);
      return res.end();
    }
  }

  res.status(range ? 206 : 200);
  res.setHeader('Content-Type', s.mime);
  res.setHeader('Accept-Ranges', 'bytes');
  res.setHeader('Content-Length', String(end - start + 1));
  res.setHeader('Cache-Control', 'private, max-age=3600');
  if (range) res.setHeader('Content-Range', `bytes ${start}-${end}/${total}`);
  if (req.method === 'HEAD') return res.end();

  let closed = false;
  const ctrl = new AbortController();
  req.on('close', () => {
    closed = true;
    ctrl.abort();
  });

  let pos = start;
  let retried = false;
  while (pos <= end && !closed) {
    const to = Math.min(end, pos + CHUNK - 1);
    let r;
    try {
      r = await ytFetch(s.url, { headers: { Range: `bytes=${pos}-${to}` }, signal: ctrl.signal });
    } catch (_e) {
      break;
    }
    if (r.status === 403 && !retried) {
      // El enlace venció: se pide otro y se sigue desde el mismo byte.
      retried = true;
      streams.delete(id);
      s = await streamFor(id, { fresh: true }).catch(() => null);
      if (!s) break;
      continue;
    }
    if (r.status !== 206 && r.status !== 200) break;
    const reader = r.body.getReader();
    for (;;) {
      const { done, value } = await reader.read().catch(() => ({ done: true }));
      if (done || closed) break;
      pos += value.length;
      if (!res.write(value)) await new Promise((ok) => res.once('drain', ok));
    }
  }
  res.end();
}

/** Prueba cada método de YouTube con una canción y dice cuáles entregan la canción completa. */
async function diagClients(id) {
  await yt();
  const list = relay.connected() || !ytHasCookie ? CLIENTS : CLIENTS_COOKIE;
  // Todos al mismo tiempo y con tiempo límite, para que la página no tarde más de un minuto.
  const one = async (client) => {
    try {
      const y = await ytFor(client);
      const info = await y.getBasicInfo(id, { client });
      const f = (info.streaming_data?.adaptive_formats || [])
        .filter((x) => x.has_audio && !x.has_video && String(x.mime_type).startsWith('audio/mp4'))
        .sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0))[0];
      if (!f) return `sin audio (${info.playability_status?.status || '?'})`;
      const url = await f.decipher(y.session.player);
      const len = Number(f.content_length) || 0;
      const [first, far] = await Promise.all([probe(url, 0), probe(url, len)]);
      return far === 206 || far === 200 ? 'completa' : first === 206 || first === 200 ? `solo el primer minuto (${far})` : `bloqueado (${first})`;
    } catch (e) {
      return String(e.message || e).slice(0, 80);
    }
  };
  const limit = (p) => Promise.race([p, new Promise((ok) => setTimeout(() => ok('tardó demasiado'), 40000))]);
  const results = await Promise.all(list.map((c) => limit(one(c))));
  return Object.fromEntries(list.map((c, i) => [c, results[i]]));
}

/** Revisión rápida para saber si el servidor puede sacar música (página /v1/music/diag). */
async function diag({ all = false } = {}) {
  const out = { node: process.version, search: false, stream: false, cookies: !!readCookie(), proxy: !!PROXY, casa: relay.status() };
  // ¿La PC de casa contesta? (una petición chiquita a YouTube por ella)
  if (out.casa.connected) {
    const t0 = Date.now();
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 10000);
      const r = await relay.relayFetch('https://www.youtube.com/generate_204', { signal: ctrl.signal });
      clearTimeout(timer);
      out.casa.ping = `${r.status} en ${Date.now() - t0} ms`;
    } catch (e) {
      out.casa.ping = `no contestó (${e.message})`;
    }
  }
  let id = '_PJvpq8uOZM';
  try {
    const within = (p, ms, what) =>
      Promise.race([p, new Promise((_, no) => setTimeout(() => no(new Error(`${what} tardó más de ${ms / 1000} s`)), ms))]);
    const r = await within(videoSearch('Bad Bunny Monaco'), 15000, 'La búsqueda');
    out.search = r.length > 0;
    id = r[0]?.track.id || id;
    streams.delete(id);
    const t0 = Date.now();
    const s = await within(streamFor(id), 45000, 'Sacar el audio');
    out.stream = true;
    out.client = s.client;
    out.ms = Date.now() - t0;
  } catch (e) {
    out.error = e.message;
    if (e.details) out.details = e.details;
    if ((e.details || []).some((x) => /LOGIN_REQUIRED/.test(x))) {
      out.fix = out.cookies
        ? 'YouTube sigue pidiendo iniciar sesión: las cookies vencieron o no son válidas. Vuelve a exportarlas.'
        : 'YouTube bloquea la IP del servidor. Sube youtube-cookies.txt (cookies de una cuenta de YouTube) junto a index.js y reinicia.';
    } else if ((e.details || []).some((x) => /403/.test(x))) {
      out.fix = 'Desde la IP de este servidor YouTube solo entrega el primer minuto. Usa MAREA_YT_PROXY con un proxy de casa (IP residencial).';
    }
  }
  if (all) out.clients = await diagClients(id).catch((e) => ({ error: e.message }));
  return out;
}

module.exports = {
  search,
  suggest,
  resolve,
  songRadio,
  artistPage,
  artistRadio,
  charts,
  similarToArtists,
  artistByName: dzArtistByName,
  pipeAudio,
  prefetchAudio,
  streamFor,
  diag,
};
