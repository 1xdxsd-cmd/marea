// Skill de Alexa para Marea (sin dependencias npm).
//
// Alexa manda cada petición por POST a  /alexa  (HTTPS obligatorio). Este módulo:
//   - busca en YouTube Music (InnerTube WEB_REMIX) lo que pides por voz,
//   - arma una cola: la canción + la radio oficial de YouTube Music (RDAMVM<id>),
//   - le pasa a la Echo la URL  /alexa/audio?v=<id>  (MP3 convertido con ffmpeg desde /audio,
//     que ya resuelve el audio con el camino rápido o yt-dlp) o, sin ffmpeg, /audio directo.
//
// Variables (en marea.env):
//   ALEXA_SKILL_ID    id de tu skill (amzn1.ask.skill....). Si está, se rechazan las demás.
//   ALEXA_PUBLIC_URL  https://tu-dominio (opcional; por defecto se usa el Host de la petición).
//   ALEXA_DEFAULT_QUERY  qué poner al decir "abre marea" la primera vez (por defecto "Tusa Karol G": su radio son éxitos latinos).
//   ALEXA_VERIFY=0    apaga la verificación de firma de Amazon (solo para pruebas locales).
//   FFMPEG_PATH       ruta de ffmpeg (si no, busca marea/bin/ffmpeg y luego el PATH).
//   CLOUDFLARED_TOKEN / ALEXA_TUNNEL=quick  HTTPS con Cloudflare Tunnel (ver abajo).
"use strict";
const fs = require("fs");
const path = require("path");
const https = require("https");
const http = require("http");
const tls = require("tls");
const crypto = require("crypto");
const { spawn, spawnSync } = require("child_process");

module.exports = function createAlexa(opts) {
  const { postJSON, port, dataDir, spawnYtdlpStream } = opts;
  const SKILL_ID = (process.env.ALEXA_SKILL_ID || "").trim();
  // Nombre que dice Alexa: "Reproduciendo Tusa, de Karol G, en Marea Music."
  const BRAND = (process.env.ALEXA_BRAND || "Marea Music").trim();
  const PUBLIC_URL = (process.env.ALEXA_PUBLIC_URL || "").trim().replace(/\/+$/, "");
  const VERIFY = process.env.ALEXA_VERIFY !== "0";
  const ffLocal = path.join(__dirname, "bin", process.platform === "win32" ? "ffmpeg.exe" : "ffmpeg");
  try { if (process.platform !== "win32" && fs.existsSync(ffLocal)) fs.chmodSync(ffLocal, 0o755); } catch (e) {}
  const FFMPEG = process.env.FFMPEG_PATH || (fs.existsSync(ffLocal) ? ffLocal : "ffmpeg");
  const HAS_FFMPEG = (() => { try { return spawnSync(FFMPEG, ["-version"], { windowsHide: true }).status === 0; } catch (e) { return false; } })();

  /* ---------- estado por usuario (cola) ---------- */
  const stateFile = path.join(dataDir, "alexa.json");
  let users = {};
  try { users = JSON.parse(fs.readFileSync(stateFile, "utf8")) || {}; } catch (e) {}
  let saveTimer = null;
  function save() {
    clearTimeout(saveTimer);
    saveTimer = setTimeout(() => { try { fs.writeFileSync(stateFile, JSON.stringify(users)); } catch (e) {} }, 500);
  }
  /* ---------- cuenta vinculada: Premium o Free ----------
     Con la cuenta vinculada, cada petición trae context.System.user.accessToken; se lo preguntamos al
     servidor de cuentas (127.0.0.1:ACCOUNTS_PORT/alexa/oauth/me) y lo guardamos 5 minutos. */
  const ACCOUNTS_PORT = parseInt(process.env.ACCOUNTS_PORT || "0", 10);
  const planCache = new Map(); // token → { linked, premium, name, at }
  function fetchPlan(token) {
    return new Promise((resolve) => {
      if (!ACCOUNTS_PORT) return resolve(null);
      const rq = http.get({ host: "127.0.0.1", port: ACCOUNTS_PORT, path: "/alexa/oauth/me", headers: { Authorization: "Bearer " + token }, timeout: 3000 }, (r) => {
        let b = ""; r.setEncoding("utf8"); r.on("data", (d) => (b += d));
        r.on("end", () => {
          if (r.statusCode === 401) return resolve({ linked: false, premium: false });
          try { const j = JSON.parse(b); resolve({ linked: true, premium: !!j.premium, name: j.name || "" }); } catch (e) { resolve(null); }
        });
      });
      rq.on("error", () => resolve(null));
      rq.on("timeout", () => rq.destroy());
    });
  }
  async function planOf(body, u) {
    const token = (((body.context || {}).System || {}).user || {}).accessToken || "";
    if (!token) { u.linked = false; u.premium = false; return u; }
    const c = planCache.get(token);
    if (c && Date.now() - c.at < 5 * 60e3) { u.linked = c.linked; u.premium = c.premium; return u; }
    const p = await fetchPlan(token);
    if (p) { planCache.set(token, Object.assign(p, { at: Date.now() })); u.linked = p.linked; u.premium = p.premium; }
    else if (c) { u.linked = c.linked; u.premium = c.premium; } // el servidor de cuentas no contestó: lo último que sabíamos
    else { u.linked = true; u.premium = false; }
    return u;
  }

  /* ---------- anuncios (solo Free) ----------
     MP3 en alexa/ads/. Cada ALEXA_AD_EVERY canciones (3 por defecto) se mete un anuncio en la cola. */
  const ADS_DIR = path.join(__dirname, "ads");
  const AD_EVERY = Math.max(1, parseInt(process.env.ALEXA_AD_EVERY || "3", 10) || 3);
  const isAd = (it) => !!it && String(it.id).startsWith("ad:");
  function adFiles() { try { return fs.readdirSync(ADS_DIR).filter((n) => /\.mp3$/i.test(n)).sort(); } catch (e) { return []; } }
  function maybeInsertAd(u) {
    if (u.premium || (u.sinceAd || 0) < AD_EVERY || isAd(u.items[u.i]) || isAd(u.items[u.i + 1])) return;
    const files = adFiles();
    if (!files.length) return;
    u.adTurn = ((u.adTurn || 0) + 1) % files.length;
    const f = files[u.adTurn];
    u.items.splice(u.i + 1, 0, { id: "ad:" + f + ":" + Date.now().toString(36), t: "Anuncio", a: BRAND + " · Hazte Premium para quitar los anuncios" });
  }
  // Recordatorio para vincular la cuenta (una vez al día como mucho).
  function linkNudge(u, response) {
    if (u.linked || Date.now() - (u.nudgedAt || 0) < 24 * 3600e3) return response;
    u.nudgedAt = Date.now(); save();
    response.card = { type: "LinkAccount" };
    if (response.outputSpeech) response.outputSpeech = say(response.outputSpeech.ssml.replace(/<\/?speak>/g, "") + " Para usar tu Premium, vincula tu cuenta de Marea en la app Alexa.");
    return response;
  }

  function userOf(body) {
    const id = (((body.context || {}).System || {}).user || {}).userId || ((body.session || {}).user || {}).userId || "anon";
    const key = crypto.createHash("sha1").update(id).digest("hex").slice(0, 16);
    if (!users[key]) users[key] = { gen: 0, items: [], i: 0, offset: 0 };
    return users[key];
  }

  /* ---------- YouTube Music ---------- */
  const YTM_CTX = { client: { clientName: "WEB_REMIX", clientVersion: "1.20241127.01.00", hl: "es", gl: "MX" } };
  const YTM_HEADERS = { Origin: "https://music.youtube.com", Referer: "https://music.youtube.com/", "User-Agent": "Mozilla/5.0" };
  const SONGS_FILTER = "EgWKAQIIAWoKEAkQBRAKEAMQBA==";
  function walk(o, key, out) {
    if (!o || typeof o !== "object") return out;
    if (Array.isArray(o)) { for (const x of o) walk(x, key, out); return out; }
    for (const k of Object.keys(o)) { if (k === key) out.push(o[k]); else walk(o[k], key, out); }
    return out;
  }
  const runsText = (t) => ((t && t.runs) || []).map((r) => r.text).join("");
  async function ytmPost(endpoint, body) {
    return postJSON("https://music.youtube.com/youtubei/v1/" + endpoint + "?prettyPrint=false", YTM_HEADERS, Object.assign({ context: YTM_CTX }, body), 10000);
  }
  async function searchSongs(q) {
    const j = await ytmPost("search", { query: q, params: SONGS_FILTER });
    const out = [];
    for (const it of walk(j, "musicResponsiveListItemRenderer", [])) {
      const id = (it.playlistItemData && it.playlistItemData.videoId) || (walk(it, "videoId", [])[0]);
      const cols = (it.flexColumns || []).map((c) => runsText((c.musicResponsiveListItemFlexColumnRenderer || {}).text));
      if (!id || !cols[0]) continue;
      // Byline: "Artista1 & Artista2 • Álbum • 3:05" → todos los artistas antes del primer " • ".
      const byline = (cols[1] || "").split(" • ")[0];
      const artists = byline.split(/\s*,\s*|\s+(?:&|y|x|feat\.?|ft\.?)\s+/i).map((x) => x.trim()).filter(Boolean);
      out.push({ id, t: cols[0], a: artists[0] || "", all: byline });
    }
    return rank(out, q);
  }
  // Primero lo que coincide con lo pedido: artista principal > cualquier artista > título.
  function rank(list, q) {
    const nq = norm(q), words = nq.split(" ").filter((w) => w.length > 1);
    const score = (x) => {
      const a = norm(x.a), all = norm(x.all), t = norm(x.t);
      let s = 0;
      if (a && (nq === a || nq.startsWith(a + " ") || nq.endsWith(" " + a))) s += 6;
      else if (a && nq.includes(a)) s += 4;
      if (t === nq || t.startsWith(nq + " ")) s += 7; // "ella baila sola" → la canción, no la banda
      // "peso pluma ella baila sola": si además de nombrar al artista se pide un título, el título manda.
      const rest = a && nq.includes(a) ? nq.replace(a, " ").split(" ").filter((w) => w.length > 1) : [];
      if (rest.length) { const tw = t.split(" "); const hit = rest.filter((w) => tw.includes(w)).length; s += hit === rest.length ? 6 : hit ? 1 : -4; }
      if (all && all !== a && all.split(" ").length && words.length && words.every((w) => all.includes(w))) s += 2;
      const hay = (t + " " + all).split(" ");
      s += words.filter((w) => hay.includes(w)).length / Math.max(1, words.length) * 3;
      return s;
    };
    // El orden de YouTube Music también cuenta (es su relevancia): resta un poco por posición.
    return list.map((x, i) => ({ x, i, s: score(x) - i * 0.4 })).sort((p, r) => r.s - p.s || p.i - r.i).map((o) => o.x);
  }
  async function radio(videoId) {
    const j = await ytmPost("next", { videoId, playlistId: "RDAMVM" + videoId, isAudioOnly: true });
    const out = [];
    for (const v of walk(j, "playlistPanelVideoRenderer", [])) {
      if (!v.videoId) continue;
      out.push({ id: v.videoId, t: runsText(v.title), a: ((v.shortBylineText || v.longBylineText || {}).runs || [{}])[0].text || "" });
    }
    return out;
  }
  const norm = (s) => String(s || "").toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").replace(/[^a-z0-9 ]/g, " ").replace(/\s+/g, " ").trim();
  function dedupe(list) {
    const seen = new Set();
    return list.filter((x) => { const k = x.id; if (seen.has(k)) return false; seen.add(k); return true; });
  }

  /* ---------- respuestas ---------- */
  const say = (text) => ({ type: "SSML", ssml: "<speak>" + String(text).replace(/[<>&]/g, " ") + "</speak>" });
  const reply = (response) => ({ version: "1.0", response: Object.assign({ shouldEndSession: true }, response) });
  const empty = () => ({ version: "1.0", response: {} });
  function baseUrl(req) { return PUBLIC_URL || "https://" + (req.headers["x-forwarded-host"] || req.headers.host); }
  // Dónde se pausó cada canción. Si la Echo continúa por su cuenta vuelve a pedir la misma URL
  // desde 0 (sin Range), así que el servidor manda el audio desde ese punto.
  const pausedAt = new Map(); // videoId → { ms, at }
  function playDirective(req, u, behavior, prevToken) {
    const it = u.items[u.i];
    if (isAd(it)) {
      const file = it.id.split(":")[1];
      const next = u.items[u.i + 1];
      if (next && !isAd(next)) warm(next.id);
      return {
        type: "AudioPlayer.Play", playBehavior: behavior,
        audioItem: {
          stream: Object.assign({ url: baseUrl(req) + "/alexa/ad/" + encodeURIComponent(file), token: u.gen + "|" + u.i + "|" + it.id, offsetInMilliseconds: 0 }, behavior === "ENQUEUE" ? { expectedPreviousToken: prevToken } : {}),
          metadata: { title: it.t, subtitle: it.a },
        },
      };
    }
    pausedAt.delete(it.id); // esta orden ya dice desde dónde (&t=) o empieza de 0
    warm(it.id);
    if (u.items[u.i + 1] && !isAd(u.items[u.i + 1])) warm(u.items[u.i + 1].id);
    // Continuar a la mitad: la Echo no salta bien dentro del audio, así que el servidor manda la
    // canción ya recortada desde ese segundo (&t=) y el token guarda dónde empieza ese recorte.
    const sec = HAS_FFMPEG && (u.offset || 0) > 1500 ? Math.floor(u.offset / 1000) : 0;
    const stream = {
      url: baseUrl(req) + (HAS_FFMPEG ? "/alexa/audio?v=" : "/audio?v=") + encodeURIComponent(it.id) + (sec ? "&t=" + sec : ""),
      token: u.gen + "|" + u.i + "|" + it.id + (sec ? "|" + sec * 1000 : ""),
      offsetInMilliseconds: HAS_FFMPEG ? 0 : (u.offset || 0),
    };
    if (behavior === "ENQUEUE") stream.expectedPreviousToken = prevToken;
    return {
      type: "AudioPlayer.Play", playBehavior: behavior,
      audioItem: { stream, metadata: { title: it.t, subtitle: it.a, art: { sources: [{ url: "https://i.ytimg.com/vi/" + it.id + "/hqdefault.jpg" }] } } },
    };
  }
  const stopDirective = () => ({ type: "AudioPlayer.Stop" });
  function parseToken(tok) { const p = String(tok || "").split("|"); return { gen: +p[0], i: +p[1], id: p[2], base: +p[3] || 0 }; }

  async function extendIfNeeded(u) {
    if (u.items.length - u.i > 3 || u.extending) return;
    u.extending = true;
    try {
      const last = u.items.slice().reverse().find((x) => !isAd(x));
      const more = await radio(last.id);
      u.items = dedupe(u.items.concat(more)).slice(-200);
    } catch (e) { console.error("[alexa] no pude extender la cola: " + e.message); }
    u.extending = false;
  }
  function startQueue(u, items) {
    u.gen = (u.gen || 0) + 1; u.items = items; u.i = 0; u.offset = 0; save();
  }

  /* ---------- intents ---------- */
  function slot(body, name) {
    const s = (((body.request || {}).intent || {}).slots || {})[name];
    return s && s.value ? String(s.value).trim() : "";
  }
  async function playQuery(req, body, q) {
    const u = userOf(body);
    if (!q) return reply({ outputSpeech: say("¿Qué quieres escuchar?"), reprompt: { outputSpeech: say("Dime una canción o un artista.") }, shouldEndSession: false });
    const found = await searchSongs(q);
    if (!found.length) return reply({ outputSpeech: say("No encontré " + q + " en Marea.") });
    // Solo el nombre de un artista ("pon peso pluma") → su radio, no una canción suelta.
    if (norm(found[0].a) === norm(q) && norm(found[0].t) !== norm(q)) return playArtist(req, body, q);
    let rest = [];
    try { rest = await radio(found[0].id); } catch (e) {}
    startQueue(u, dedupe([found[0]].concat(rest)));
    await waitReady(u.items[0].id, 5500);
    return reply({ outputSpeech: say("Reproduciendo " + found[0].t + (found[0].a ? ", de " + found[0].a : "") + ", en " + BRAND + "."), directives: [playDirective(req, u, "REPLACE_ALL")] });
  }
  async function playArtist(req, body, name) {
    const u = userOf(body);
    if (!name) return reply({ outputSpeech: say("¿De qué artista pongo la radio?"), shouldEndSession: false });
    const found = await searchSongs(name);
    if (!found.length) return reply({ outputSpeech: say("No encontré a " + name + ".") });
    const n = norm(name);
    let own = found.filter((x) => x.a && (norm(x.a).includes(n) || n.includes(norm(x.a))));
    if (!own.length) own = found.slice(0, 1);
    own = own.slice(0, 8).sort(() => Math.random() - 0.5);
    let rest = [];
    try { rest = await radio(own[0].id); } catch (e) {}
    startQueue(u, dedupe(own.concat(rest)));
    await waitReady(u.items[0].id, 5500);
    return reply({ outputSpeech: say("Reproduciendo la radio de " + (own[0].a || name) + ", en " + BRAND + "."), directives: [playDirective(req, u, "REPLACE_ALL")] });
  }
  async function move(req, body, delta, speak) {
    const u = userOf(body);
    if (!u.items.length) return reply({ outputSpeech: say("No hay nada en la cola. Pídeme una canción.") });
    if (delta > 0 && isAd(u.items[u.i]) && !u.premium) {
      const r = { outputSpeech: say("Tu música sigue en cuanto termine el anuncio. Con Premium no hay anuncios.") };
      return speak ? reply(r) : empty();
    }
    if (delta > 0) await extendIfNeeded(u);
    let ni = u.i + delta;
    while (delta < 0 && ni > 0 && isAd(u.items[ni])) ni--;
    if (ni < 0) { u.offset = 0; }
    else if (ni >= u.items.length) return reply({ outputSpeech: say("Ya no hay más canciones en la cola.") });
    else { u.i = ni; u.offset = 0; }
    save();
    const r = { directives: [playDirective(req, u, "REPLACE_ALL")] };
    return speak ? reply(r) : { version: "1.0", response: r };
  }

  // Cada orden de voz trae dónde va el reproductor (context.AudioPlayer): con eso sabemos el segundo
  // exacto aunque Alexa no mande PlaybackStopped al pausar.
  function syncFromContext(body, u) {
    const ap = (body.context || {}).AudioPlayer || {};
    if (!ap.token || ap.offsetInMilliseconds == null) return;
    const tok = parseToken(ap.token);
    if (tok.gen !== u.gen || !u.items[tok.i] || u.items[tok.i].id !== tok.id) return;
    u.i = tok.i;
    u.offset = tok.base + (ap.offsetInMilliseconds || 0);
    if (u.offset > 1500) pausedAt.set(tok.id, { ms: u.offset, at: Date.now() });
    save();
  }

  async function handleIntent(req, body) {
    const name = body.request.intent.name;
    const u = userOf(body);
    await planOf(body, u);
    if (/Pause|Stop|Cancel|Resume|Forward|Rewind/.test(name)) syncFromContext(body, u);
    switch (name) {
      case "PlayIntent": return playQuery(req, body, slot(body, "query"));
      case "ArtistRadioIntent": return playArtist(req, body, slot(body, "artist"));
      case "ForwardIntent": case "RewindIntent": {
        if (!u.items[u.i]) return reply({ outputSpeech: say("No está sonando nada.") });
        const num = (n) => { const x = parseInt(slot(body, n), 10); return isNaN(x) ? 0 : x; };
        let ms = (num("seconds") + num("minutes") * 60) * 1000;
        if (!ms) ms = 30000; // "adelanta" sin cantidad → 30 segundos
        const before = u.offset || 0;
        u.offset = Math.max(0, before + (name === "ForwardIntent" ? ms : -ms));
        save();
        return reply({ directives: [playDirective(req, u, "REPLACE_ALL")] });
      }
      case "NowPlayingIntent": {
        const it = u.items[u.i];
        if (isAd(it)) return reply({ outputSpeech: say("Es un anuncio de " + BRAND + ". Tu música sigue en unos segundos.") });
        return reply({ outputSpeech: say(it ? "Está sonando " + it.t + (it.a ? ", de " + it.a : "") + ", en " + BRAND + "." : "No está sonando nada.") });
      }
      case "AMAZON.PauseIntent": case "AMAZON.StopIntent": case "AMAZON.CancelIntent":
        return reply({ directives: [stopDirective()] });
      case "AMAZON.ResumeIntent":
        if (!u.items.length) return reply({ outputSpeech: say("No hay nada que reanudar. Pídeme una canción.") });
        return reply({ directives: [playDirective(req, u, "REPLACE_ALL")] });
      case "AMAZON.NextIntent": return move(req, body, 1, true);
      case "AMAZON.PreviousIntent": return move(req, body, -1, true);
      case "AMAZON.StartOverIntent": u.offset = 0; return move(req, body, 0, true);
      case "AMAZON.HelpIntent":
        return reply({ outputSpeech: say("Al abrir Marea sigue lo último que escuchaste. Puedes decir: pon Bad Bunny, adelanta 30 segundos, pon la radio de Karol G, siguiente, pausa, o qué canción es. ¿Qué quieres escuchar?"), shouldEndSession: false });
      case "AMAZON.LoopOnIntent": case "AMAZON.LoopOffIntent": case "AMAZON.ShuffleOnIntent": case "AMAZON.ShuffleOffIntent": case "AMAZON.RepeatIntent":
        return reply({ outputSpeech: say("Eso todavía no lo puedo hacer en Marea.") });
      case "AMAZON.FallbackIntent": default:
        return reply({ outputSpeech: say("No te entendí. Di, por ejemplo: pon Bad Bunny."), shouldEndSession: false });
    }
  }

  async function handleAudioEvent(req, body) {
    const r = body.request, type = r.type.split(".")[1];
    const u = userOf(body);
    const tok = parseToken(r.token);
    const fresh = tok.gen === u.gen;
    if (type === "PlaybackStarted" && fresh) {
      u.i = tok.i; u.offset = 0; u.fails = 0; u.retried = {};
      if (isAd(u.items[u.i])) u.sinceAd = 0; else if (!tok.base) u.sinceAd = (u.sinceAd || 0) + 1;
      save(); return empty();
    }
    if (type === "PlaybackStopped" && fresh) { u.i = tok.i; u.offset = tok.base + (r.offsetInMilliseconds || 0); if (u.offset > 1500) pausedAt.set(tok.id, { ms: u.offset, at: Date.now() }); save(); return empty(); }
    if (type === "PlaybackNearlyFinished" && fresh && tok.i === u.i) {
      await planOf(body, u);
      await extendIfNeeded(u);
      maybeInsertAd(u);
      if (u.i + 1 >= u.items.length) return empty();
      const cur = r.token;
      u.i += 1; u.offset = 0;
      const d = playDirective(req, u, "ENQUEUE", cur);
      u.i -= 1; // se confirma en PlaybackStarted
      return { version: "1.0", response: { directives: [d] } };
    }
    if (type === "PlaybackFailed") {
      console.error("[alexa] falló " + tok.id + ": " + JSON.stringify(r.error || {}));
      u.fails = (u.fails || 0) + 1;
      if (u.fails >= 3) { console.error("[alexa] 3 fallos seguidos: me detengo"); u.fails = 0; save(); return empty(); }
      // La Echo se cansó de esperar (yt-dlp tarda): reintenta la MISMA canción cuando ya esté lista.
      const slow = /SERVICE_UNAVAILABLE|INTERNAL_SERVER_ERROR/.test(String((r.error || {}).type));
      u.retried = u.retried || {};
      if (fresh && slow && !u.retried[tok.id]) {
        u.retried[tok.id] = 1;
        if (await waitReady(tok.id, 6000)) {
          u.fails = Math.max(0, u.fails - 1); u.i = tok.i; u.offset = 0; save();
          console.log("[alexa] reintento " + tok.id + " (ya está listo)");
          return { version: "1.0", response: { directives: [playDirective(req, u, "REPLACE_ALL")] } };
        }
      }
      if (fresh && tok.i + 1 < u.items.length) { u.i = tok.i + 1; u.offset = 0; save(); return { version: "1.0", response: { directives: [playDirective(req, u, "REPLACE_ALL")] } }; }
    }
    return empty();
  }

  async function handleController(req, body) {
    const t = body.request.type.split(".")[1];
    if (t === "NextCommandIssued") return move(req, body, 1, false);
    if (t === "PreviousCommandIssued") return move(req, body, -1, false);
    if (t === "PauseCommandIssued") return { version: "1.0", response: { directives: [stopDirective()] } };
    if (t === "PlayCommandIssued") { const u = userOf(body); if (u.items.length) return { version: "1.0", response: { directives: [playDirective(req, u, "REPLACE_ALL")] } }; }
    return empty();
  }

  // "Alexa, abre marea" → suena de una vez: sigue lo último que escuchaste o, si no hay, una radio.
  const DEFAULT_QUERY = (process.env.ALEXA_DEFAULT_QUERY || "Tusa Karol G").trim();
  async function launch(req, body) {
    const u = userOf(body);
    const it = u.items[u.i];
    if (it) {
      await extendIfNeeded(u);
      await waitReady(it.id, 5000);
      return reply({ outputSpeech: say("Continuando con " + it.t + (it.a ? ", de " + it.a : "") + ", en " + BRAND + "."), directives: [playDirective(req, u, "REPLACE_ALL")] });
    }
    return playQuery(req, body, DEFAULT_QUERY);
  }

  async function dispatch(req, body) {
    const t = body.request.type;
    const rq = body.request;
    if (t !== "SessionEndedRequest") console.log("[alexa] ← " + t + (rq.intent ? " " + rq.intent.name : "") + (rq.token ? " " + rq.token : "") + (rq.offsetInMilliseconds != null ? " @" + Math.round(rq.offsetInMilliseconds / 1000) + "s" : "") + (((body.context || {}).AudioPlayer || {}).offsetInMilliseconds != null ? " [reproductor " + body.context.AudioPlayer.playerActivity + " @" + Math.round(body.context.AudioPlayer.offsetInMilliseconds / 1000) + "s]" : ""));
    if (t === "LaunchRequest" || t === "IntentRequest") {
      const u = userOf(body);
      await planOf(body, u);
      const out = t === "LaunchRequest" ? await launch(req, body) : await handleIntent(req, body);
      // Al empezar a sonar algo, recordar (máx. 1 vez al día) que vincule su cuenta.
      const r = out && out.response;
      if (r && r.outputSpeech && (r.directives || []).some((x) => x.type === "AudioPlayer.Play")) linkNudge(u, r);
      return out;
    }
    if (t.startsWith("AudioPlayer.")) return handleAudioEvent(req, body);
    if (t.startsWith("PlaybackController.")) return handleController(req, body);
    return empty(); // SessionEndedRequest, System.ExceptionEncountered…
  }

  /* ---------- verificación de que la petición viene de Amazon ---------- */
  const certCache = new Map();
  function getText(url) {
    return new Promise((resolve, reject) => {
      https.get(url, { timeout: 5000 }, (r) => {
        if (r.statusCode !== 200) { r.resume(); return reject(new Error("HTTP " + r.statusCode)); }
        let s = ""; r.setEncoding("utf8"); r.on("data", (d) => (s += d)); r.on("end", () => resolve(s));
      }).on("error", reject).on("timeout", function () { this.destroy(new Error("timeout")); });
    });
  }
  const ROOTS = tls.rootCertificates.map((p) => { try { return new crypto.X509Certificate(p); } catch (e) { return null; } }).filter(Boolean);
  async function verifyAmazon(req, raw) {
    const certUrl = req.headers["signaturecertchainurl"], sig = req.headers["signature-256"];
    if (!certUrl || !sig) throw new Error("faltan cabeceras de firma");
    const cu = new URL(certUrl);
    if (cu.protocol !== "https:" || cu.hostname.toLowerCase() !== "s3.amazonaws.com" || !path.posix.normalize(cu.pathname).startsWith("/echo.api/") || (cu.port && cu.port !== "443")) throw new Error("URL de certificado no válida");
    let leaf = certCache.get(certUrl);
    if (!leaf || Date.now() > new Date(leaf.validTo).getTime()) {
      const pem = await getText(certUrl);
      const certs = pem.match(/-----BEGIN CERTIFICATE-----[\s\S]+?-----END CERTIFICATE-----/g).map((p) => new crypto.X509Certificate(p));
      leaf = certs[0];
      const now = Date.now();
      if (now < new Date(leaf.validFrom).getTime() || now > new Date(leaf.validTo).getTime()) throw new Error("certificado vencido");
      if (!/DNS:echo-api\.amazon\.com(,|$)/.test(leaf.subjectAltName || "")) throw new Error("certificado sin echo-api.amazon.com");
      for (let k = 0; k < certs.length - 1; k++) if (!certs[k].verify(certs[k + 1].publicKey)) throw new Error("cadena rota");
      // La cadena de Amazon trae raíces con firma cruzada: basta que un eslabón llegue a una raíz confiable.
      const anchored = certs.some((c) => ROOTS.some((rt) => rt.fingerprint256 === c.fingerprint256 || (c.checkIssued(rt) && c.verify(rt.publicKey))));
      if (!anchored) throw new Error("raíz no confiable");
      certCache.set(certUrl, leaf);
    }
    if (!crypto.verify("sha256", raw, leaf.publicKey, Buffer.from(sig, "base64"))) throw new Error("firma no válida");
  }

  /* ---------- HTTP ---------- */
  function readRaw(req) {
    return new Promise((resolve, reject) => {
      const chunks = []; let n = 0;
      req.on("data", (d) => { n += d.length; if (n > 128 * 1024) { reject(new Error("demasiado grande")); req.destroy(); } else chunks.push(d); });
      req.on("end", () => resolve(Buffer.concat(chunks))); req.on("error", reject);
    });
  }
  function send(res, code, obj) {
    const s = JSON.stringify(obj);
    res.writeHead(code, { "Content-Type": "application/json;charset=UTF-8", "Content-Length": Buffer.byteLength(s) });
    res.end(s);
  }
  async function handleRequest(req, res) {
    if (req.method !== "POST") return send(res, 405, { error: "usa POST" });
    let body;
    try {
      const raw = await readRaw(req);
      if (VERIFY) await verifyAmazon(req, raw);
      body = JSON.parse(raw.toString("utf8"));
      const ts = Date.parse((body.request || {}).timestamp);
      if (VERIFY && !(Math.abs(Date.now() - ts) <= 150000)) throw new Error("petición vieja");
      const appId = (((body.context || {}).System || {}).application || {}).applicationId || (((body.session || {}).application || {}).applicationId);
      if (SKILL_ID && appId !== SKILL_ID) throw new Error("skill desconocida");
    } catch (e) {
      console.error("[alexa] rechazada: " + e.message);
      return send(res, 400, { error: "petición no válida" });
    }
    try {
      send(res, 200, await dispatch(req, body));
    } catch (e) {
      console.error("[alexa] error en " + (body.request || {}).type + ": " + (e.stack || e));
      const t = (body.request || {}).type || "";
      send(res, 200, t === "IntentRequest" || t === "LaunchRequest" ? reply({ outputSpeech: say("Marea tuvo un problema. Intenta otra vez.") }) : empty());
    }
  }

  // MP3 completo en disco, con tamaño y Range: las Echo rechazan el audio "en vivo" sin tamaño.
  // ffmpeg lee el m4a de nuestro propio /audio (camino rápido o caché de yt-dlp) y lo convierte una vez.
  const mp3Dir = path.join(dataDir, "alexa-mp3");
  try { fs.mkdirSync(mp3Dir, { recursive: true }); } catch (e) {}
  const building = new Map();
  function pruneMp3() {
    try {
      const files = fs.readdirSync(mp3Dir).filter((n) => n.endsWith(".mp3")).map((n) => ({ n, t: fs.statSync(path.join(mp3Dir, n)).mtimeMs })).sort((a, b) => b.t - a.t);
      for (const f of files.slice(80)) fs.unlinkSync(path.join(mp3Dir, f.n));
    } catch (e) {}
  }
  // Convierte a MP3 MIENTRAS se descarga: yt-dlp → (salida estándar) → ffmpeg → archivo .part.
  // La Echo puede ir recibiendo ese archivo mientras crece (ver handleAudio), sin esperar la canción entera.
  // Si yt-dlp no da nada, se intenta como antes: ffmpeg leyendo nuestro /audio.
  function convert(v, tmp, viaYtdlp, entry) {
    return new Promise((resolve, reject) => {
      const t0 = Date.now();
      const net = ["-reconnect", "1", "-reconnect_on_network_error", "1", "-reconnect_on_http_error", "4xx,5xx", "-reconnect_delay_max", "10"];
      const input = viaYtdlp ? ["-i", "pipe:0"] : net.concat(["-i", "http://127.0.0.1:" + port + "/audio?v=" + encodeURIComponent(v)]);
      const ff = spawn(FFMPEG, ["-hide_banner", "-loglevel", "error"].concat(input, ["-vn", "-ac", "2", "-ar", "44100", "-b:a", "160k", "-f", "mp3", "-y", tmp]), { windowsHide: true });
      let yt = null, err = "", ytErr = "";
      ff.stderr.on("data", (d) => { err += d; if (err.length > 2000) err = err.slice(-2000); });
      if (viaYtdlp) {
        yt = spawnYtdlpStream(v);
        yt.stdout.pipe(ff.stdin);
        ff.stdin.on("error", () => {});
        yt.stderr.on("data", (d) => { ytErr += d; if (ytErr.length > 4000) ytErr = ytErr.slice(-4000); });
        yt.on("error", (e) => { ytErr += e.message; try { ff.stdin.end(); } catch (x) {} });
      }
      const timer = setTimeout(() => { for (const c of [yt, ff]) try { c && c.kill("SIGKILL"); } catch (e) {} }, 240000);
      ff.on("error", (e) => { clearTimeout(timer); reject(e); });
      ff.on("close", (code) => {
        clearTimeout(timer);
        let size = 0; try { size = fs.statSync(tmp).size; } catch (e) {}
        if (code === 0 && size > 20000) {
          console.log("[alexa] mp3 " + v + " listo en " + ((Date.now() - t0) / 1000).toFixed(1) + "s (" + Math.round(size / 1024) + " KB" + (viaYtdlp ? ", yt-dlp directo" : "") + ")");
          return resolve(size);
        }
        const why = (viaYtdlp ? ytErr.trim().split("\n").pop() + " / " : "") + err.trim().split("\n").pop();
        reject(Object.assign(new Error("conversión falló (" + code + "): " + why), { size }));
      });
    });
  }
  function buildMp3(v) {
    const file = path.join(mp3Dir, v + ".mp3");
    if (fs.existsSync(file)) { try { const now = new Date(); fs.utimesSync(file, now, now); } catch (e) {} return Promise.resolve(file); }
    if (building.has(v)) return building.get(v).p;
    const tmp = path.join(mp3Dir, v + ".part");
    const entry = { tmp, done: false, failed: false };
    entry.p = (async () => {
      if (!HAS_FFMPEG) throw new Error("no hay ffmpeg");
      try {
        if (!spawnYtdlpStream) throw Object.assign(new Error("sin yt-dlp directo"), { size: 0 });
        await convert(v, tmp, true, entry);
      } catch (e) {
        // Si ya salió audio, alguien lo puede estar escuchando: no reiniciamos el archivo.
        if (e.size > 0) throw e;
        console.error("[alexa] " + v + " yt-dlp directo falló, pruebo /audio: " + e.message);
        await convert(v, tmp, false, entry);
      }
      fs.renameSync(tmp, file); pruneMp3();
      return file;
    })();
    entry.p.then(() => { entry.done = true; building.delete(v); }, () => { entry.done = entry.failed = true; building.delete(v); try { fs.unlinkSync(tmp); } catch (e) {} });
    building.set(v, entry);
    return entry.p;
  }
  // Espera a que el MP3 esté listo, como mucho ms milisegundos. true si quedó listo.
  // "Listo" = el MP3 terminó o ya hay suficiente audio convertido para empezar a sonar.
  function waitReady(v, ms) {
    const p = buildMp3(v).then(() => true, () => false);
    const tmp = path.join(mp3Dir, v + ".part");
    return new Promise((resolve) => {
      const end = Date.now() + ms;
      let over = false;
      p.then((ok) => { if (!over) { over = true; resolve(ok); } });
      (function poll() {
        if (over) return;
        let size = 0; try { size = fs.statSync(tmp).size; } catch (e) {}
        if (size > 96 * 1024) { over = true; return resolve(true); }
        if (Date.now() >= end) { over = true; return resolve(false); }
        setTimeout(poll, 200);
      })();
    });
  }
  function warm(v) { if (v && !String(v).startsWith("ad:")) buildMp3(v).catch((e) => console.error("[alexa] no pude preparar " + v + ": " + e.message)); }

  // Manda el MP3 mientras ffmpeg lo escribe (sin tamaño): el sonido empieza en cuanto hay datos.
  function streamGrowing(v, entry, req, res) {
    const t0 = Date.now();
    let fd = null, pos = 0, closed = false, sent = false;
    const buf = Buffer.alloc(64 * 1024);
    req.on("close", () => { closed = true; });
    const finish = (code) => {
      try { if (fd !== null) fs.closeSync(fd); } catch (e) {}
      if (!sent && !res.headersSent) { res.writeHead(code || 502); }
      res.end();
    };
    (function tick() {
      if (closed) return finish();
      if (fd === null) {
        try { fd = fs.openSync(entry.tmp, "r"); } catch (e) {
          if (entry.done) { const f = path.join(mp3Dir, v + ".mp3"); try { fd = fs.openSync(f, "r"); } catch (x) { return finish(502); } }
          else return setTimeout(tick, 200);
        }
      }
      let n = 0;
      try { n = fs.readSync(fd, buf, 0, buf.length, pos); } catch (e) { return finish(502); }
      if (n > 0) {
        if (!sent) { sent = true; res.writeHead(200, { "Content-Type": "audio/mpeg", "Cache-Control": "no-store", "Accept-Ranges": "none" }); console.log("[alexa] audio " + v + " primeros datos en " + ((Date.now() - t0) / 1000).toFixed(1) + "s"); }
        pos += n;
        const more = res.write(Buffer.from(buf.subarray(0, n)));
        return more ? setImmediate(tick) : res.once("drain", tick);
      }
      if (entry.done) return entry.failed && !sent ? finish(502) : finish();
      setTimeout(tick, 250);
    })();
  }

  // La canción desde el segundo t (para "continúa"): se corta el MP3 ya guardado, sin volver a convertir.
  async function serveFrom(v, t, req, res) {
    console.log("[alexa] audio " + v + " desde " + t + "s ua=" + String(req.headers["user-agent"] || "-").slice(0, 40));
    let file;
    try { file = await buildMp3(v); } catch (e) { res.writeHead(502); return res.end(); }
    res.writeHead(200, { "Content-Type": "audio/mpeg", "Cache-Control": "no-store", "Accept-Ranges": "none" });
    if (req.method === "HEAD") return res.end();
    const ff = spawn(FFMPEG, ["-hide_banner", "-loglevel", "error", "-ss", String(t), "-i", file, "-c", "copy", "-f", "mp3", "pipe:1"], { windowsHide: true });
    ff.stdout.pipe(res);
    ff.on("error", () => res.end());
    ff.on("close", () => res.end());
    req.on("close", () => { try { ff.kill("SIGKILL"); } catch (e) {} });
  }

  // Anuncios: archivos fijos de alexa/ads, con tamaño y Range.
  function handleAd(req, res, u) {
    const name = decodeURIComponent(u.pathname.slice("/alexa/ad/".length));
    if (!/^[\w.-]+\.mp3$/i.test(name)) { res.writeHead(400); return res.end(); }
    const file = path.join(ADS_DIR, name);
    let size;
    try { size = fs.statSync(file).size; } catch (e) { res.writeHead(404); return res.end(); }
    const m = /bytes=(\d*)-(\d*)/.exec(req.headers.range || "");
    let start = 0, end = size - 1, status = 200;
    const headers = { "Content-Type": "audio/mpeg", "Accept-Ranges": "bytes", "Cache-Control": "public, max-age=86400" };
    if (m && (m[1] || m[2])) {
      if (m[1]) start = parseInt(m[1], 10); else start = Math.max(0, size - parseInt(m[2], 10));
      if (m[1] && m[2]) end = Math.min(size - 1, parseInt(m[2], 10));
      if (start > end) { res.writeHead(416, { "Content-Range": "bytes */" + size }); return res.end(); }
      status = 206; headers["Content-Range"] = "bytes " + start + "-" + end + "/" + size;
    }
    headers["Content-Length"] = end - start + 1;
    console.log("[alexa] anuncio " + name);
    res.writeHead(status, headers);
    if (req.method === "HEAD") return res.end();
    fs.createReadStream(file, { start, end }).pipe(res);
  }

  async function handleAudio(req, res, u) {
    const v = (u.searchParams.get("v") || "").trim();
    if (!/^[\w-]{6,20}$/.test(v)) { res.writeHead(400); return res.end(); }
    const range = req.headers.range || "";
    const t = Math.max(0, parseInt(u.searchParams.get("t") || "0", 10) || 0);
    if (t > 0 && HAS_FFMPEG) return serveFrom(v, t, req, res);
    const paused = pausedAt.get(v);
    if (HAS_FFMPEG && paused && !/bytes=[1-9]/.test(range) && Date.now() - paused.at < 12 * 3600e3) return serveFrom(v, Math.floor(paused.ms / 1000), req, res);
    console.log("[alexa] audio " + v + " " + req.method + (range ? " " + range : "") + " ua=" + String(req.headers["user-agent"] || "-").slice(0, 60));
    if (!HAS_FFMPEG) { res.writeHead(302, { Location: "/audio?v=" + v }); return res.end(); }
    const ready = path.join(mp3Dir, v + ".mp3");
    if (!fs.existsSync(ready) && !/bytes=[1-9]/.test(range) && req.method !== "HEAD") {
      buildMp3(v).catch(() => {});
      const entry = building.get(v);
      if (entry) return streamGrowing(v, entry, req, res);
    }
    let file;
    try { file = await buildMp3(v); }
    catch (e) {
      console.error("[alexa] audio " + v + " falló: " + e.message);
      if (!res.headersSent) { res.writeHead(502, { "Content-Type": "text/plain" }); res.end("sin audio"); }
      return;
    }
    const size = fs.statSync(file).size;
    const headers = { "Content-Type": "audio/mpeg", "Accept-Ranges": "bytes", "Cache-Control": "public, max-age=3600" };
    let start = 0, end = size - 1, status = 200;
    const m = /bytes=(\d*)-(\d*)/.exec(range);
    if (m) {
      if (m[1]) start = parseInt(m[1], 10);
      else if (m[2]) { start = Math.max(0, size - parseInt(m[2], 10)); }
      if (m[1] && m[2]) end = Math.min(size - 1, parseInt(m[2], 10));
      if (start > end || start >= size) { res.writeHead(416, { "Content-Range": "bytes */" + size }); return res.end(); }
      status = 206; headers["Content-Range"] = "bytes " + start + "-" + end + "/" + size;
    }
    headers["Content-Length"] = end - start + 1;
    res.writeHead(status, headers);
    if (req.method === "HEAD") return res.end();
    fs.createReadStream(file, { start, end }).pipe(res);
  }

  /* ---------- HTTPS con Cloudflare Tunnel (opcional) ----------
     CLOUDFLARED_TOKEN=<token>  → túnel fijo con tu dominio (recomendado).
     ALEXA_TUNNEL=quick         → túnel de prueba *.trycloudflare.com (la URL cambia al reiniciar).
     El binario va en marea/bin/cloudflared (o en el PATH, o CLOUDFLARED_PATH). */
  (function startTunnel() {
    const token = (process.env.CLOUDFLARED_TOKEN || "").trim();
    const quick = process.env.ALEXA_TUNNEL === "quick";
    if (!token && !quick) return;
    const local = path.join(__dirname, "bin", process.platform === "win32" ? "cloudflared.exe" : "cloudflared");
    const bin = process.env.CLOUDFLARED_PATH || (fs.existsSync(local) ? local : "cloudflared");
    try { if (process.platform !== "win32" && fs.existsSync(local)) fs.chmodSync(local, 0o755); } catch (e) {}
    const args = token ? ["tunnel", "--no-autoupdate", "run", "--token", token] : ["tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:" + port];
    let tries = 0;
    (function launch() {
      let child;
      try { child = spawn(bin, args, { windowsHide: true }); } catch (e) { return console.error("[tunel] no se pudo iniciar cloudflared: " + e.message); }
      child.on("error", (e) => console.error("[tunel] cloudflared no encontrado (" + e.message + "): súbelo a marea/bin/cloudflared"));
      let shown = false;
      child.stderr.on("data", (d) => {
        const txt = String(d);
        const m = /https:\/\/[a-z0-9-]+\.trycloudflare\.com/.exec(txt);
        if (m && !shown) { shown = true; console.log("[tunel] URL pública: " + m[0] + "   → endpoint de la skill: " + m[0] + "/alexa"); }
        if (/Registered tunnel connection/.test(txt) && !shown) { shown = true; console.log("[tunel] conectado a Cloudflare"); }
      });
      child.on("exit", (code) => {
        if (++tries > 20) return console.error("[tunel] cloudflared se cerró demasiadas veces; me rindo");
        console.error("[tunel] cloudflared salió (" + code + "); reinicio en 10 s");
        setTimeout(launch, 10000);
      });
      process.on("exit", () => { try { child.kill(); } catch (e) {} });
    })();
  })();

  console.log("alexa: /alexa listo" + (SKILL_ID ? " (skill " + SKILL_ID.slice(-8) + ")" : " (sin ALEXA_SKILL_ID: acepta cualquier skill)") + (VERIFY ? "" : " [firma SIN verificar]") + (HAS_FFMPEG ? ", audio MP3 con ffmpeg" : ", sin ffmpeg: se manda el m4a"));
  return { handleRequest, handleAudio, handleAd, _searchSongs: searchSongs, _radio: radio };
};
