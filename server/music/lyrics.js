'use strict';
// Letras para la web de Marea, con el mismo orden de fuentes que la app Android
// (data/metadata/LyricsRepository.kt):
//   1. BetterLyrics: TTML con tiempo por palabra ("en vivo" palabra por palabra).
//   2. LRCLIB: LRC sincronizado por línea (o por palabra si es LRC mejorado).
//   3. lyrics.ovh: solo texto.
// Respuesta: { kind: 'word' | 'line' | 'plain', source, lines: [{ t, e, text, words: [{ t, e, w, bg }] }], plain }

const { artistAndTrack, primaryArtist, sameTitle, sameArtist, norm } = require('./text');

const UA = 'Marea/1.0 (web)';

async function getJson(url, ms = 5000) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), ms);
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: ctrl.signal });
    if (!r.ok) return null;
    return await r.json();
  } catch (_e) {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

// ---------- TTML (palabra por palabra) ----------

function ttmlTime(v) {
  if (!v) return null;
  const s = String(v).trim();
  let m = /^(?:(\d+):)?(\d{1,2}):(\d{1,2}(?:\.\d+)?)$/.exec(s);
  if (m) return (Number(m[1] || 0) * 3600 + Number(m[2]) * 60 + Number(m[3])) * 1000;
  m = /^(\d+(?:\.\d+)?)(ms|h|m|s)?$/.exec(s);
  if (m) {
    const n = Number(m[1]);
    const unit = { h: 3600000, m: 60000, s: 1000, ms: 1 }[m[2] || 's'];
    return Math.round(n * unit);
  }
  return null;
}

function attr(attrs, name) {
  const m = new RegExp(`(?:^|\\s)(?:[\\w-]+:)?${name}\\s*=\\s*"([^"]*)"`).exec(attrs);
  return m ? m[1] : null;
}

const decode = (s) =>
  s
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&#(\d+);/g, (_m, n) => String.fromCodePoint(Number(n)))
    .replace(/&#x([0-9a-f]+);/gi, (_m, n) => String.fromCodePoint(parseInt(n, 16)))
    .replace(/&amp;/g, '&');

function parseTtml(raw) {
  const bodyStart = raw.indexOf('<body');
  if (bodyStart < 0) return null;
  const body = raw.slice(bodyStart);
  const re = /<(\/?)([\w:]+)([^>]*?)(\/?)>|([^<]+)/g;
  const lines = [];
  let line = null;
  const stack = []; // spans abiertos: { t, e, bg }
  let m;
  while ((m = re.exec(body))) {
    const [, closing, tagRaw, attrs, selfClose, text] = m;
    if (text != null) {
      if (!line) continue;
      const piece = decode(text);
      const span = stack.length ? stack[stack.length - 1] : null;
      if (span && span.t != null && piece.trim()) {
        line.words.push({ t: span.t, e: span.e ?? span.t + 300, w: piece, bg: stack.some((s) => s.bg) });
        line.text += piece;
      } else if (/\s/.test(piece) && line.words.length) {
        const last = line.words[line.words.length - 1];
        if (!/\s$/.test(last.w)) last.w += ' ';
        line.text += ' ';
      } else if (piece.trim()) {
        line.text += piece;
      }
      continue;
    }
    const tag = tagRaw.replace(/^.*:/, '');
    if (tag === 'p' && !closing) {
      line = { t: ttmlTime(attr(attrs, 'begin')), e: ttmlTime(attr(attrs, 'end')), text: '', words: [] };
      if (selfClose) line = null;
    } else if (tag === 'p' && closing) {
      if (line) {
        if (line.t == null && line.words.length) line.t = line.words[0].t;
        line.text = line.text.replace(/\s+/g, ' ').trim();
        lines.push(line);
      }
      line = null;
      stack.length = 0;
    } else if (tag === 'span' && line) {
      if (closing) stack.pop();
      else if (!selfClose) {
        const role = attr(attrs, 'role');
        const parent = stack[stack.length - 1];
        stack.push({
          t: ttmlTime(attr(attrs, 'begin')) ?? parent?.t ?? null,
          e: ttmlTime(attr(attrs, 'end')) ?? parent?.e ?? null,
          bg: role === 'x-bg',
        });
      }
    } else if (tag === 'br' && line) {
      line.text += ' ';
    }
  }
  if (!lines.length || lines.some((l) => l.t == null)) return null;
  for (const l of lines) for (const w of l.words) w.w = w.w.replace(/^\s+/, '');
  return lines;
}

// ---------- LRC (por línea, o por palabra si es LRC mejorado) ----------

const LRC_TIME = /\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]/g;
const WORD_TAG = /<(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?>/g;
const toMs = (m, s, f = '') => Number(m) * 60000 + Number(s) * 1000 + (f ? Number(f.padEnd(3, '0').slice(0, 3)) : 0);

function parseLrc(lrc) {
  if (!lrc) return [];
  const out = [];
  for (const raw of String(lrc).split(/\r?\n/)) {
    const times = [...raw.matchAll(LRC_TIME)];
    if (!times.length) continue;
    const body = raw.replace(LRC_TIME, '');
    const marks = [...body.matchAll(WORD_TAG)];
    let words = [];
    if (marks.length) {
      marks.forEach((mk, i) => {
        const start = toMs(mk[1], mk[2], mk[3]);
        const next = marks[i + 1];
        const end = next ? toMs(next[1], next[2], next[3]) : start + 400;
        const w = body.slice(mk.index + mk[0].length, next ? next.index : undefined);
        if (w.trim()) words.push({ t: start, e: end, w: w.replace(/^\s+/, '') });
      });
    }
    const text = body.replace(WORD_TAG, '').replace(/\s+/g, ' ').trim();
    for (const tm of times) {
      out.push({ t: toMs(tm[1], tm[2], tm[3]), text, words: times.length === 1 ? words : [] });
    }
  }
  out.sort((a, b) => a.t - b.t);
  for (let i = 0; i < out.length; i++) out[i].e = out[i + 1]?.t ?? out[i].t + 5000;
  return out;
}

/** Agrega una línea vacía en silencios largos para que la última no se quede encendida. */
function withGaps(lines) {
  const out = [];
  lines.forEach((l, i) => {
    out.push(l);
    const next = lines[i + 1];
    if (l.e != null && (!next || next.t - l.e >= 3000) && l.text) out.push({ t: l.e, e: next?.t ?? l.e, text: '', words: [] });
  });
  return out;
}

// ---------- Fuentes ----------

async function betterLyrics(artist, track, dur) {
  const url =
    'https://lyrics-api.boidu.dev/getLyrics?s=' +
    encodeURIComponent(track) +
    '&a=' +
    encodeURIComponent(primaryArtist(artist)) +
    (dur > 0 ? `&d=${dur}` : '');
  const j = await getJson(url, 6000);
  const ttml = j && typeof j.ttml === 'string' && j.ttml.startsWith('<') ? j.ttml : null;
  if (!ttml) return null;
  let lines;
  try {
    lines = parseTtml(ttml);
  } catch (_e) {
    lines = null;
  }
  if (!lines) return null;
  // Busca por nombre: si los tiempos no cuadran con la duración real, es otra versión.
  if (dur > 0) {
    const last = [...lines].reverse().find((l) => l.text);
    if (!last || last.t > dur * 1000 + 5000 || last.t < (dur * 1000) / 2) return null;
  }
  const hasWords = lines.some((l) => l.words.length);
  return { kind: hasWords ? 'word' : 'line', source: 'BetterLyrics', lines: withGaps(lines) };
}

function fromLrclib(o) {
  if (!o) return null;
  const synced = o.syncedLyrics && o.syncedLyrics !== 'null' ? o.syncedLyrics : null;
  const plain = o.plainLyrics && o.plainLyrics !== 'null' ? o.plainLyrics : null;
  if (synced) {
    const lines = parseLrc(synced);
    if (lines.length) {
      const words = lines.some((l) => l.words.length);
      return { kind: words ? 'word' : 'line', source: 'LRCLIB', lines: withGaps(lines), plain };
    }
  }
  if (plain) return { kind: 'plain', source: 'LRCLIB', lines: [], plain };
  return null;
}

async function lrclib(artist, track, dur) {
  const exactUrl =
    `https://lrclib.net/api/get?artist_name=${encodeURIComponent(artist)}&track_name=${encodeURIComponent(track)}` +
    (dur > 0 ? `&duration=${dur}` : '');
  const exact = fromLrclib(await getJson(exactUrl));
  if (exact && exact.kind !== 'plain') return exact;
  for (const q of [
    `track_name=${encodeURIComponent(track)}&artist_name=${encodeURIComponent(artist)}`,
    `q=${encodeURIComponent(`${artist} ${track}`)}`,
  ]) {
    const arr = await getJson(`https://lrclib.net/api/search?${q}`);
    if (!Array.isArray(arr)) continue;
    const cands = arr
      .slice(0, 15)
      .filter((o) => o.plainLyrics || o.syncedLyrics)
      .filter((o) => !(dur > 0) || Math.abs(Number(o.duration || 0) - dur) <= 8)
      .filter((o) => sameTitle(o.trackName || '', track) && sameArtist(o.artistName || '', artist));
    const best = cands.find((o) => o.syncedLyrics) || cands[0];
    const r = fromLrclib(best);
    if (r && r.kind !== 'plain') return r;
    if (r && !exact) return r;
  }
  return exact;
}

async function lyricsOvh(artist, track) {
  const j = await getJson(`https://api.lyrics.ovh/v1/${encodeURIComponent(primaryArtist(artist))}/${encodeURIComponent(track)}`);
  const text = j && typeof j.lyrics === 'string' ? j.lyrics.replace(/\r\n/g, '\n').trim() : '';
  return text ? { kind: 'plain', source: 'lyrics.ovh', lines: [], plain: text } : null;
}

// ---------- Caché en memoria ----------

const cache = new Map();
const CACHE_MAX = 600;
function remember(key, value) {
  cache.delete(key);
  cache.set(key, value);
  if (cache.size > CACHE_MAX) cache.delete(cache.keys().next().value);
}

async function findLyrics({ title, artist, duration }) {
  const at = artistAndTrack(title || '', artist || '');
  const dur = Math.round(Number(duration) || 0);
  if (!at.title) return null;
  const key = `${norm(at.artist)}|${norm(at.title)}|${Math.round(dur / 5)}`;
  if (cache.has(key)) return cache.get(key);

  const [timed, lrc] = await Promise.all([
    betterLyrics(at.artist, at.title, dur).catch(() => null),
    lrclib(at.artist, at.title, dur).catch(() => null),
  ]);
  let result = null;
  if (timed && timed.kind === 'word') result = { ...timed, plain: lrc?.plain ?? null };
  else if (lrc && lrc.kind !== 'plain') result = lrc;
  else if (timed) result = { ...timed, plain: lrc?.plain ?? null };
  else result = lrc || (await lyricsOvh(at.artist, at.title).catch(() => null));
  if (result) remember(key, result);
  return result;
}

module.exports = { findLyrics, parseTtml, parseLrc };
