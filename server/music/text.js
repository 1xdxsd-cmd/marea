'use strict';
// Limpieza de títulos de YouTube y comparación de canciones.
// Portado de la app Android (data/metadata/TitleCleaner.kt y LyricsMatch.kt).

const NOISE = [
  /\((?:official\s*(?:music\s*)?video|official\s*audio|lyric\s*video|lyrics?|audio|visualizer|hd|hq|4k|remastered.*?|explicit|clean|live.*?)\)/gi,
  /\[(?:official\s*(?:music\s*)?video|official\s*audio|lyric\s*video|lyrics?|audio|visualizer|hd|hq|4k|remastered.*?|explicit|clean|live.*?)\]/gi,
  /\s*[([][^)\]]*(?:oficial|official|v[ií]deo|audio|lyric|letra|visuali[sz]er)[^)\]]*[)\]]/gi,
  /\s*\|\s*.*$/g,
  /\s+(?:ft\.?|feat\.?)\s+.*$/gi,
];

const NON_ORIGINAL = [
  'cover', 'karaoke', 'instrumental', 'remix', '8d audio', '8d', 'nightcore', 'slowed', 'reverb',
  'sped up', 'mashup', 'tribute', 'parody', 'parodia', 'reaction', 'reaccion', 'tutorial',
  'piano version', 'guitar cover', 'drum cover', 'bass cover', 'acoustic cover', 'en vivo',
  'concierto', 'live at', 'bootleg', 'acapella', 'a cappella', 'bass boosted', 'festival de', 'en directo',
];

function cleanArtist(raw = '') {
  return String(raw).replace(/\s*-\s*Topic$/i, '').replace(/VEVO/gi, '').trim();
}

function primaryArtist(raw = '') {
  const c = cleanArtist(raw);
  const first = c.split(/\s*(?:,|&|feat\.?|ft\.?)\s*|\s+(?:x|con|with|y)\s+/i).find((s) => s && s.trim());
  return (first || c).trim();
}

function cleanTitle(raw = '') {
  let r = String(raw).trim();
  for (const p of NOISE) r = r.replace(p, '');
  return r.replace(/\s{2,}/g, ' ').trim();
}

/** "Artista - Canción" en el título gana sobre el nombre del canal. */
function artistAndTrack(rawTitle, rawArtist) {
  const t = cleanTitle(rawTitle);
  const a = cleanArtist(rawArtist);
  const i = t.indexOf(' - ');
  if (i > 0 && i < t.length - 3) {
    const pa = t.slice(0, i).trim();
    const pt = t.slice(i + 3).trim();
    if (pa && pt) return { artist: pa, title: pt };
  }
  return { artist: a, title: t };
}

function norm(text = '') {
  return String(text)
    .toLowerCase()
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/[^a-z0-9\s]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function matchKey(artist, title) {
  const at = artistAndTrack(title, artist);
  return norm(primaryArtist(at.artist)) + '|' + norm(cleanTitle(at.title));
}

function isLikelyOriginal(rawTitle, rawArtist, query = '') {
  const q = norm(query);
  const all = norm(`${rawTitle} ${rawArtist}`);
  for (const k of NON_ORIGINAL) {
    if (q.includes(k)) continue;
    if (new RegExp(`\\b${k.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`).test(all)) return false;
  }
  return true;
}

const tokens = (s) => new Set(s.split(' ').filter((x) => x.length > 1));

function sameTitle(found, wanted) {
  const clean = (t) => norm(String(t).replace(/[([{][^)\]}]*[)\]}]/g, ' ').replace(/\s+-\s+.*$/, ' '));
  const a = clean(found);
  const b = clean(wanted);
  if (!a || !b) return false;
  if (a === b) return true;
  const [s, l] = a.length <= b.length ? [a, b] : [b, a];
  if (s.length >= 4 && l.includes(s)) return true;
  const ta = tokens(a);
  const tb = tokens(b);
  if (!ta.size || !tb.size) return false;
  let common = 0;
  for (const x of ta) if (tb.has(x)) common++;
  return common / Math.max(ta.size, tb.size) >= 0.7;
}

function sameArtist(found, wanted) {
  const a = norm(primaryArtist(found));
  const b = norm(primaryArtist(wanted));
  if (!a || !b) return true;
  if (a === b || a.includes(b) || b.includes(a)) return true;
  return norm(found).includes(b);
}

module.exports = {
  cleanArtist,
  primaryArtist,
  cleanTitle,
  artistAndTrack,
  norm,
  matchKey,
  isLikelyOriginal,
  sameTitle,
  sameArtist,
};
