// Motor de audio de Marea para la skill de Alexa (sin dependencias npm).
// Lo arranca ../server.js (alexa/engine.js) escuchando SOLO en 127.0.0.1; desde fuera solo se
// llega a /alexa y /alexa/audio a través del servidor de cuentas.
// Origen: el servidor de la PWA de Marea (proxy de audio de YouTube con yt-dlp).
// Uso: node marea/server.js  →  http://localhost:5180
//
// El navegador pide  /api/stream?v=<videoId>  y el servidor:
//   1) con yt-dlp descarga SOLO la pista de audio nativa (m4a/AAC; sin transcodificar,
//      que es lo que hacía lento convertir a MP3),
//   2) la guarda en una caché local y la sirve desde disco con soporte de Range.
// Se sirve desde un archivo local (no como proxy a un host externo) para que la
// reproducción y el salto en la pista funcionen de forma fiable en el navegador.
//
// Requisitos en el host: yt-dlp. ffmpeg es opcional (no se usa aquí). En Windows es
// un .exe suelto; ponlo en el PATH, en marea/bin/ o indica su ruta con YTDLP_PATH.

// Configuración por archivo: marea.env (líneas CLAVE=valor). Útil en Pterodactyl, donde solo llegan
// al proceso las variables definidas en el egg. Las variables de entorno reales tienen prioridad.
(function loadEnvFile() {
  try {
    const f = require("path").join(__dirname, "marea.env");
    if (!require("fs").existsSync(f)) { console.log("marea.env: no existe en " + __dirname + " (opcional)"); return; }
    const loaded = [];
    for (const line of require("fs").readFileSync(f, "utf8").split(/\r?\n/)) {
      const m = /^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*?)\s*$/.exec(line);
      if (!m || line.trim().startsWith("#")) continue;
      const v = m[2].replace(/^(["'])(.*)\1$/, "$2");
      if (!process.env[m[1]]) { process.env[m[1]] = v; loaded.push(m[1]); } // vacía cuenta como no definida
    }
    console.log("marea.env: " + (loaded.length ? "cargadas " + loaded.join(", ") : "encontrado en " + __dirname + " pero sin claves nuevas (¿ya definidas en el panel?)"));
  } catch (e) { console.error("marea.env: " + e.message); }
})();

const http = require("http");
const fs = require("fs");
const path = require("path");
const { spawn } = require("child_process");

const root = __dirname;
// En Pterodactyl los archivos subidos llegan sin permiso de ejecución.
try { for (const n of fs.readdirSync(path.join(root, "bin"))) { const f = path.join(root, "bin", n); if (fs.statSync(f).isFile()) fs.chmodSync(f, 0o755); } } catch (e) {}
// SERVER_PORT lo pone Pterodactyl; PORT es el estándar de Node.
const port = process.env.PORT || process.env.SERVER_PORT || 5180;
const host = process.env.HOST || "0.0.0.0"; // Pterodactyl necesita 0.0.0.0

/* ---------- localizar yt-dlp ---------- */
function localBin(name) {
  for (const ext of ["", ".exe"]) {
    const p = path.join(root, "bin", name + ext);
    if (fs.existsSync(p)) return p;
  }
  return null;
}
const YTDLP = process.env.YTDLP_PATH || localBin("yt-dlp") || "yt-dlp";
// Si existe el zipapp de yt-dlp (bin/yt-dlp.pyz) y hay Python, lo preferimos: arranca
// al instante porque NO se auto-descomprime como el binario _linux (mucho más rápido).
const YTDLP_PYZ =
  process.env.YTDLP_PYZ ||
  (fs.existsSync(path.join(root, "bin", "yt-dlp.pyz")) ? path.join(root, "bin", "yt-dlp.pyz") : null);
const PYTHON = process.env.PYTHON || "python3";
function ytdlpCommand(args) {
  if (YTDLP_PYZ) return { cmd: PYTHON, args: [YTDLP_PYZ].concat(args) };
  return { cmd: YTDLP, args: args };
}
// Cookies de YouTube para evitar el bloqueo "confirm you're not a bot" en VPS.
// Sube un cookies.txt (formato Netscape) a la raíz del proyecto, o indica YTDLP_COOKIES.
const COOKIES = process.env.MAREA_NO_COOKIES === "1" ? null :
  process.env.YTDLP_COOKIES ||
  (fs.existsSync(path.join(root, "cookies.txt")) ? path.join(root, "cookies.txt") : null);

// Motor de JavaScript para que yt-dlp resuelva los retos (firma / n) de YouTube.
// Deno es el más fiable; si no está, caemos al Node que corre este servidor.
function detectJsRuntime() {
  if (process.env.YTDLP_JS_RUNTIME) return process.env.YTDLP_JS_RUNTIME; // "deno:/ruta" o "node:/ruta"
  const denoCandidates = [
    localBin("deno"),
    path.join(root, ".deno", "bin", "deno"),
    "/home/container/.deno/bin/deno",
    process.env.HOME ? path.join(process.env.HOME, ".deno", "bin", "deno") : null,
  ].filter(Boolean);
  for (const d of denoCandidates) { try { if (fs.existsSync(d)) return "deno:" + d; } catch (e) {} }
  return "node:" + process.execPath;
}
const JS_RUNTIME = detectJsRuntime();

/* ---------- caché en disco ----------
   Guardamos la caché y el temporal de yt-dlp bajo la carpeta del proyecto
   (/home/container en Pterodactyl), NO en /tmp, que en los contenedores suele ser
   diminuto y se llena (errores "No space left on device" / "PYI Failed to extract").
   Además limitamos la caché a las últimas MAX_CACHE canciones. */
const cacheDir = process.env.MAREA_CACHE_DIR || path.join(root, "audio-cache");
const ytTmp = path.join(root, "yt-tmp"); // donde yt-dlp se auto-extrae (binario PyInstaller)
const MAX_CACHE = parseInt(process.env.MAREA_MAX_CACHE || "40", 10);
try { fs.mkdirSync(cacheDir, { recursive: true }); } catch (e) {}
try { fs.mkdirSync(ytTmp, { recursive: true }); } catch (e) {}
// Al arrancar: vacía restos de extracciones de yt-dlp y recorta la caché.
try { for (const f of fs.readdirSync(ytTmp)) { try { fs.rmSync(path.join(ytTmp, f), { recursive: true, force: true }); } catch (e) {} } } catch (e) {}
function pruneCache() {
  try {
    // Solo archivos FINALES; nunca tocamos .temp./.part (los usa yt-dlp en pleno proceso).
    const files = fs.readdirSync(cacheDir)
      .filter((n) => /\.(m4a|mp4|webm|opus|ogg|mp3)$/i.test(n) && !n.includes(".temp.") && !n.endsWith(".part"))
      .map((n) => { const fp = path.join(cacheDir, n); return { fp, t: fs.statSync(fp).mtimeMs }; })
      .sort((a, b) => b.t - a.t);
    for (const x of files.slice(MAX_CACHE)) { try { fs.unlinkSync(x.fp); } catch (e) {} }
  } catch (e) {}
}
pruneCache();
function findCached(videoId) {
  try {
    const f = fs.readdirSync(cacheDir).find((n) =>
      n.startsWith(videoId + ".") &&
      /\.(m4a|mp4|webm|opus|ogg|mp3)$/i.test(n) &&
      !n.includes(".temp.") && !n.endsWith(".part")
    );
    if (f) { const fp = path.join(cacheDir, f); if (fs.statSync(fp).size > 0) return fp; }
  } catch (e) {}
  return null;
}


/* ---------- camino RÁPIDO (idea de PEGO/NewPipe): URL directa de googlevideo ----------
   En vez de bajar el archivo entero con yt-dlp (10-19 s), pedimos a InnerTube la URL
   directa del audio (≈0,5-1 s) y la servimos al navegador por rangos HTTP, igual que
   PEGO con ExoPlayer. Si falla (YouTube cambió algo, pide PO token, etc.) se cae
   automáticamente a yt-dlp, así que nunca empeora lo que ya tenías. */
const https = require("https");

/* ---------- salida por proxy SOCKS5 (p. ej. Cloudflare WARP) ----------
   MAREA_PROXY=socks5://172.18.0.1:40001  → el camino rápido (InnerTube + googlevideo) y yt-dlp
   salen por esa IP. Las URLs de googlevideo van ligadas a la IP que pidió el player, así que
   TODO (resolver + streaming) debe pasar por el mismo proxy. Sin dependencias: SOCKS5 a mano. */
const net = require("net");
const tls = require("tls");
function parseProxy(v) {
  if (!v) return null;
  try { const u = new URL(v); if (!/^socks5h?:$/.test(u.protocol)) throw new Error("solo socks5://"); return { host: u.hostname, port: parseInt(u.port || "1080", 10), raw: v }; }
  catch (e) { console.error("[proxy] MAREA_PROXY no válido (" + e.message + "): se ignora"); return null; }
}
function socks5Connect(proxy, host, port) {
  return new Promise((resolve, reject) => {
    const sock = net.connect(proxy.port, proxy.host);
    let buf = Buffer.alloc(0), stage = 0, done = false;
    const fail = (e) => { if (done) return; done = true; sock.destroy(); reject(e instanceof Error ? e : new Error(String(e))); };
    sock.setTimeout(8000, () => fail(new Error("el proxy SOCKS5 tardó demasiado")));
    sock.on("error", fail);
    sock.on("close", () => fail(new Error("el proxy SOCKS5 cerró la conexión")));
    sock.on("connect", () => sock.write(Buffer.from([5, 1, 0]))); // v5, 1 método: sin autenticación
    sock.on("data", (d) => {
      buf = Buffer.concat([buf, d]);
      if (stage === 0) {
        if (buf.length < 2) return;
        if (buf[0] !== 5 || buf[1] !== 0) return fail(new Error("el proxy no acepta conexión sin autenticación"));
        buf = buf.slice(2); stage = 1;
        const h = Buffer.from(host);
        sock.write(Buffer.concat([Buffer.from([5, 1, 0, 3, h.length]), h, Buffer.from([port >> 8, port & 255])]));
      }
      if (stage === 1) {
        if (buf.length < 5) return;
        const need = 4 + (buf[3] === 1 ? 4 : buf[3] === 4 ? 16 : 1 + buf[4]) + 2;
        if (buf.length < need) return;
        if (buf[1] !== 0) return fail(new Error("SOCKS5 rechazó la conexión a " + host + ":" + port + " (código " + buf[1] + ")"));
        done = true; stage = 2; sock.removeAllListeners("data"); sock.removeAllListeners("close"); sock.setTimeout(0);
        if (buf.length > need) sock.unshift(buf.slice(need));
        resolve(sock);
      }
    });
  });
}
class SocksAgent extends https.Agent {
  constructor(proxy) { super({ keepAlive: true, maxSockets: 32 }); this.proxy = proxy; }
  createConnection(opts, cb) {
    const host = opts.host || opts.hostname, port = parseInt(opts.port || 443, 10);
    socks5Connect(this.proxy, host, port).then(
      (sock) => { const t = tls.connect({ socket: sock, servername: opts.servername || host }); cb(null, t); },
      (e) => cb(e)
    );
  }
}
const PROXY = parseProxy(process.env.MAREA_PROXY);
const AGENT = PROXY ? new SocksAgent(PROXY) : undefined;

const YTDLP_DEBUG = process.env.YTDLP_DEBUG === "1";
const FAST_ENABLED = process.env.MAREA_FAST !== "0";
// Pegar un GVS PO token (del servidor bgutil) a la URL directa. Es lo que evita el 403 al
// pasar del primer MiB. Best-effort: si bgutil no responde, se sirve sin token como antes.
const FAST_POT = process.env.MAREA_FAST_POT !== "0";
// Petición "hedged": para una canción NUEVA que se pide para reproducir (no un sondeo de 2 bytes),
// si la vía rápida no se ha comprometido a servir en SPEC_DELAY ms, lanzamos yt-dlp en paralelo. Así
// la canción clicada en frío no espera los ~10 s completos, pero si la vía rápida gana no gastamos
// yt-dlp. MAREA_SPECULATIVE=0 lo apaga.
const SPECULATIVE = process.env.MAREA_SPECULATIVE !== "0";
const SPEC_DELAY = parseInt(process.env.MAREA_SPEC_DELAY_MS || "500", 10);
const fastServing = new Set(); // videoIds que la vía rápida está sirviendo ahora mismo (no especular)
// googlevideo (cliente IOS) acepta rangos de hasta 1 MiB y responde 403 con 4 MiB (comprobado con probe.sh).
// 1 MiB ≈ 65 s de audio a 128 kbps, así que el navegador nunca se queda sin datos entre trozos.
const CHUNK = parseInt(process.env.MAREA_CHUNK || String(1024 * 1024), 10);
const URL_TTL_MS = 20 * 60 * 1000; // PEGO cachea 15 min; las URLs viven horas
const CLIENTS = [
  { // ANDROID_VR: entrega URLs directas sin firma. Versiones editables por variable de entorno.
    ua: "com.google.android.apps.youtube.vr.oculus/" + (process.env.YT_VR_VERSION || "1.60.19") + " (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
    id: 28,
    ctx: { clientName: "ANDROID_VR", clientVersion: process.env.YT_VR_VERSION || "1.60.19", deviceMake: "Oculus", deviceModel: "Quest 3", osName: "Android", osVersion: "12L", androidSdkVersion: 32, hl: "es", gl: "MX" },
  },
  {
    ua: "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
    id: 5,
    ctx: { clientName: "IOS", clientVersion: "20.10.4", deviceMake: "Apple", deviceModel: "iPhone16,2", osName: "iPhone", osVersion: "18.3.2.22D82", hl: "es", gl: "MX" },
  },
];
let fastBlockedUntil = 0;
const BLOCK_MS = parseInt(process.env.MAREA_FAST_PAUSE_MIN || "10", 10) * 60000;
const urlCache = new Map();     // videoId -> { url, ua, size, mime, t }
const resolving = new Map();    // videoId -> Promise (evita resolver 2 veces a la vez)

function postJSON(url, headers, body, timeoutMs) {
  return new Promise((resolve, reject) => {
    const data = Buffer.from(JSON.stringify(body));
    const req = https.request(url, { method: "POST", agent: AGENT, headers: Object.assign({ "Content-Type": "application/json", "Content-Length": data.length }, headers) }, (r) => {
      const parts = [];
      r.on("data", (c) => parts.push(c));
      r.on("end", () => {
        try { resolve(JSON.parse(Buffer.concat(parts).toString("utf8"))); }
        catch (e) { reject(new Error("respuesta no válida de YouTube (HTTP " + r.statusCode + ")")); }
      });
    });
    req.setTimeout(timeoutMs || 8000, () => req.destroy(new Error("YouTube tardó demasiado")));
    req.on("error", reject);
    req.end(data);
  });
}
function pickAudio(formats) {
  // Como selectBestM4aUrl/selectFastStreamingUrl de PEGO: solo URLs directas, m4a preferido.
  const audio = (formats || []).filter((f) => f.url && /^audio\//.test(f.mimeType || ""));
  const m4a = audio.filter((f) => /audio\/mp4/.test(f.mimeType));
  const pool = m4a.length ? m4a : audio;
  // 90-165 kbps: arranca casi al instante (itag 140 ≈ 128 kbps).
  const balanced = pool.filter((f) => f.bitrate >= 90000 && f.bitrate <= 165000);
  const best = (balanced.length ? balanced : pool).sort((a, b) => (b.bitrate || 0) - (a.bitrate || 0))[0];
  return best || null;
}
/* ---------- PO token (bgutil) para el camino rápido ----------
   googlevideo exige un GVS PO token ligado al visitorData del player. Se lo pedimos al MISMO
   servidor bgutil local que usa yt-dlp (http://127.0.0.1:POT_PORT/get_pot) y lo pegamos como
   &pot= a la URL. Como el visitorData sale del mismo player response, el token cuadra con la
   sesión de la URL. Cacheamos por visitorData (los tokens viven horas). Best-effort: cualquier
   fallo → null y se sirve sin token (comportamiento anterior). */
const potCache = new Map(); // contentBinding(visitorData) -> { pot, t }
const POT_TTL_MS = 2 * 60 * 60 * 1000;
function fetchPotToken(contentBinding) {
  return new Promise((resolve) => {
    if (!contentBinding) return resolve(null);
    const hit = potCache.get(contentBinding);
    if (hit && Date.now() - hit.t < POT_TTL_MS) return resolve(hit.pot);
    const body = Buffer.from(JSON.stringify({ content_binding: contentBinding }));
    const req = http.request(
      { host: "127.0.0.1", port: POT_PORT, path: "/get_pot", method: "POST",
        headers: { "Content-Type": "application/json", "Content-Length": body.length }, timeout: 6000 },
      (r) => {
        const parts = [];
        r.on("data", (c) => parts.push(c));
        r.on("end", () => {
          try {
            const j = JSON.parse(Buffer.concat(parts).toString("utf8"));
            const pot = j && (j.po_token || j.poToken);
            if (pot) {
              if (potCache.size > 300) potCache.delete(potCache.keys().next().value);
              potCache.set(contentBinding, { pot: pot, t: Date.now() });
              resolve(pot);
            } else resolve(null);
          } catch (e) { resolve(null); }
        });
      }
    );
    req.on("error", () => resolve(null));
    req.on("timeout", () => { req.destroy(); resolve(null); });
    req.end(body);
  });
}
async function resolveWithClient(videoId, c) {
  const j = await postJSON(
    "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
    { "User-Agent": c.ua, "X-YouTube-Client-Name": String(c.id), "X-YouTube-Client-Version": c.ctx.clientVersion, Origin: "https://www.youtube.com" },
    { context: { client: c.ctx }, videoId: videoId, contentCheckOk: true, racyCheckOk: true }
  );
  const st = j.playabilityStatus && j.playabilityStatus.status;
  if (st && st !== "OK") throw new Error(c.ctx.clientName + ": " + st + (j.playabilityStatus.reason ? " (" + j.playabilityStatus.reason + ")" : ""));
  const f = pickAudio(j.streamingData && j.streamingData.adaptiveFormats);
  if (!f) throw new Error(c.ctx.clientName + ": sin audio con URL directa");
  const m = /[?&]clen=(\d+)/.exec(f.url);
  const size = parseInt(f.contentLength || (m && m[1]) || "0", 10);
  if (!size) throw new Error(c.ctx.clientName + ": sin tamaño de audio");
  // PO token: solo si el servidor bgutil respondió al ping (si no, no añadimos latencia).
  let url = f.url;
  if (FAST_POT && potReachable && !/[?&]pot=/.test(url)) {
    const vd = j.responseContext && j.responseContext.visitorData;
    try {
      const pot = await fetchPotToken(vd);
      if (pot) url += (url.includes("?") ? "&" : "?") + "pot=" + encodeURIComponent(pot);
    } catch (e) {}
  }
  return { url: url, ua: c.ua, client: c.ctx.clientName, size: size, mime: (f.mimeType || "audio/mp4").split(";")[0], t: Date.now() };
}
// Clientes que dan 403 en googlevideo varias veces seguidas se apartan un rato (p. ej. IOS sin PO token).
const clientBad = new Map(); // nombre -> { fails, until }
let lastDirectOk = 0; // última vez que alguna URL directa se sirvió bien
function clientFail(name) { const b = clientBad.get(name) || { fails: 0, until: 0 }; b.fails++; if (b.fails >= 3) { b.until = Date.now() + 30 * 60000; b.fails = 0; console.log("[/audio] cliente " + name + " apartado 30 min (3 fallos seguidos)"); } clientBad.set(name, b); }
function clientOk(name) { const b = clientBad.get(name); if (b) b.fails = 0; }
const clientSkipped = (name) => { const b = clientBad.get(name); return !!(b && b.until > Date.now()); };
function resolveDirect(videoId, force, exclude) {
  const hit = urlCache.get(videoId);
  if (!force && hit && Date.now() - hit.t < URL_TTL_MS) return Promise.resolve(hit);
  if (!exclude && resolving.has(videoId)) return resolving.get(videoId);
  const p = (async () => {
    const errs = [];
    for (const c of CLIENTS) {
      if ((exclude && exclude.includes(c.ctx.clientName)) || clientSkipped(c.ctx.clientName)) continue;
      try {
        const t0 = Date.now();
        const info = await resolveWithClient(videoId, c);
        urlCache.set(videoId, info);
        if (urlCache.size > 300) urlCache.delete(urlCache.keys().next().value);
        if (YTDLP_DEBUG && errs.length) console.log("[/audio] " + videoId + " clientes descartados antes: " + errs.join(" | "));
        console.log("[/audio] " + videoId + " URL directa (" + c.ctx.clientName + ") en " + (Date.now() - t0) + " ms");
        return info;
      } catch (e) { errs.push(e.message || String(e)); clientFail(c.ctx.clientName); }
    }
    const all = errs.join(" | ");
    // Pausa SOLO si se probaron todos los clientes, todos fallaron por bloqueo anti-bot y nada ha
    // funcionado en los últimos 10 min. (Antes pausaba aunque IOS funcionara, solo porque ANDROID_VR fallaba.)
    const triedAll = !exclude && errs.length === CLIENTS.length;
    if (triedAll && Date.now() - lastDirectOk > BLOCK_MS && /LOGIN_REQUIRED|not a bot|bot/i.test(all)) {
      // YouTube bloquea esta IP para los clientes móviles: no insistimos durante un rato.
      fastBlockedUntil = Date.now() + BLOCK_MS;
      console.log("[/audio] camino rápido en pausa " + (BLOCK_MS / 60000) + " min: YouTube bloquea esta IP para clientes móviles (" + all + "). Se usa yt-dlp.");
    }
    throw new Error(all || "no se pudo resolver");
  })().finally(() => { if (!exclude) resolving.delete(videoId); });
  if (!exclude) resolving.set(videoId, p);
  return p;
}
function upstream(info, s, e, url, hops) {
  return new Promise((resolve, reject) => {
    const target = url || info.url;
    const req = https.get(target, { agent: AGENT, headers: { Range: "bytes=" + s + "-" + e, "User-Agent": info.ua } }, (r) => {
      // googlevideo a veces responde 30x para mandarte a otro nodo CDN: lo seguimos en vez de fallar.
      if (r.statusCode >= 300 && r.statusCode < 400 && r.headers.location && (hops || 0) < 3) {
        r.resume();
        let next; try { next = new URL(r.headers.location, target).toString(); } catch (_) { return reject(new Error("googlevideo redirección no válida en bytes " + s + "-" + e)); }
        return resolve(upstream(info, s, e, next, (hops || 0) + 1));
      }
      if (r.statusCode !== 206 && r.statusCode !== 200) { r.resume(); return reject(new Error("googlevideo HTTP " + r.statusCode + " en bytes " + s + "-" + e)); }
      resolve(r);
    });
    req.setTimeout(10000, () => req.destroy(new Error("googlevideo tardó demasiado")));
    req.on("error", reject);
  });
}
// Sirve el rango pedido por el navegador pidiendo trozos de CHUNK (1 MiB) a googlevideo.
let directProven = false; // solo informativo: primera vez que un stream real termina bien por la vía directa
// Tras un sondeo de prefetch (2 bytes) comprobamos si ESTA canción admite el SEGUNDO trozo: muchas URLs
// (p. ej. IOS sin PO token válido) sirven el 1er MiB y dan 403 después, así que probar el 1er MiB no vale.
// Pedimos 1 byte al inicio del 2º trozo; si da 403, calentamos ya la caché con yt-dlp.
function verifyOrWarm(info, videoId) {
  if (info.verified || info.verifying) return;
  if (info.size <= CHUNK) { info.verified = true; return; } // cabe en un trozo: nada que verificar
  info.verifying = true;
  upstream(info, CHUNK, CHUNK).then((r) => { r.destroy(); info.verified = true; info.verifying = false; if (YTDLP_DEBUG) console.log("[/audio] " + videoId + " vía directa verificada (" + info.client + ")"); })
    .catch((e) => {
      info.verifying = false;
      urlCache.delete(videoId); clientFail(info.client);
      console.log("[/audio] " + videoId + " la vía directa no sirve más allá del primer trozo (" + ((e && e.message) || e) + "): calentando caché con yt-dlp");
      ensureCached(videoId).catch(() => {});
    });
}
async function serveDirect(info, req, res, videoId) {
  const size = info.size;
  let start = 0, end = size - 1, partial = false;
  const m = /bytes=(\d*)-(\d*)/.exec(req.headers.range || "");
  if (m) {
    partial = true;
    if (m[1] === "" && m[2] !== "") start = Math.max(0, size - parseInt(m[2], 10));
    else { if (m[1] !== "") start = parseInt(m[1], 10); if (m[2] !== "") end = Math.min(size - 1, parseInt(m[2], 10)); }
  }
  if (isNaN(start) || isNaN(end) || start > end || start >= size) {
    res.writeHead(416, { "Content-Range": "bytes */" + size }); return res.end();
  }
  let pos = start, aborted = false, cur = null;
  res.on("close", () => { fastServing.delete(videoId); if (!res.writableFinished) { aborted = true; if (cur) cur.destroy(); } }); // el cliente cortó
  // El primer trozo se pide ANTES de escribir cabeceras: si falla, el llamador reintenta o cae a yt-dlp.
  cur = await upstream(info, pos, Math.min(end, pos + CHUNK - 1));
  // Pre-verificación: si esta reproducción necesitará un 2º trozo y la URL aún no está verificada,
  // comprobamos AHORA (antes de enviar cabeceras) que el 2º trozo no da 403. Si lo da (IOS corta al
  // 1er MiB), lanzamos para caer a yt-dlp limpio en vez de mandar media canción y cortarla.
  if (!info.verified && size > CHUNK && end > pos + CHUNK - 1) {
    try { const pr = await upstream(info, CHUNK, CHUNK); pr.destroy(); info.verified = true; }
    catch (e) { try { cur.destroy(); } catch (_) {} throw new Error("googlevideo no sirve más allá del primer trozo (" + ((e && e.message) || e) + ")"); }
  }
  const headers = {
    "Content-Type": info.mime, "Accept-Ranges": "bytes", "Content-Length": end - start + 1,
    "Access-Control-Allow-Origin": "*", "Cache-Control": "public, max-age=3600",
  };
  if (partial) headers["Content-Range"] = "bytes " + start + "-" + end + "/" + size;
  fastServing.add(videoId); // la vía rápida pasó la pre-verificación: cancela la especulación con yt-dlp
  res.writeHead(partial ? 206 : 200, headers);
  clientOk(info.client); lastDirectOk = Date.now();
  // Sondeo de prefetch (2 bytes) y vía directa aún sin probar: descarga en segundo plano con yt-dlp
  // para que, si la reproducción real da 403, el audio ya esté listo (comportamiento original).
  if (end - start <= 1 && !findCached(videoId)) verifyOrWarm(info, videoId);
  if (YTDLP_DEBUG) console.log("[/audio] sirviendo directo (" + info.client + ") bytes " + start + "-" + end);
  while (true) {
    const chunkEnd = Math.min(end, pos + CHUNK - 1);
    await new Promise((ok, ko) => { cur.on("end", ok); cur.on("error", ko); cur.on("close", ok); cur.pipe(res, { end: false }); });
    pos = chunkEnd + 1;
    if (pos > end || aborted) break;
    cur = await upstream(info, pos, Math.min(end, pos + CHUNK - 1));
  }
  if (!aborted && end - start + 1 > 65536 && !directProven) { directProven = true; console.log("[/audio] vía directa PROBADA con un stream real (" + info.client + ")"); }
  res.end();
}


/* ---------- servidor de PO tokens (bgutil) como proceso hijo ----------
   Instálalo una vez con:  npm run setup-pot
   Si existe bgutil/server/build/main.js, se lanza solo y se reinicia si se cae.
   El plugin de yt-dlp lo encuentra en http://127.0.0.1:4416 sin configurar nada. */
const POT_MAIN = process.env.POT_SERVER_MAIN || path.join(root, "bgutil", "server", "build", "main.js");
const POT_PORT = parseInt(process.env.POT_PORT || "4416", 10);
let potChild = null, potFails = 0, potSetupTried = false;
// ¿El servidor bgutil responde? De esto depende que pidamos el PO token "always" (si no, 'auto').
let potReachable = false;
function pingPot(tries) {
  if (process.env.POT_DISABLE === "1") return;
  const req = http.request({ host: "127.0.0.1", port: POT_PORT, path: "/ping", timeout: 2500 }, (r) => {
    r.resume();
    potReachable = r.statusCode === 200;
    if (potReachable) console.log("[pot] servidor responde en 127.0.0.1:" + POT_PORT + " → yt-dlp pedirá el PO token (fetch_pot=always)");
    else if ((tries || 0) < 5) setTimeout(() => pingPot((tries || 0) + 1), 4000);
    else console.log("[pot] servidor devolvió HTTP " + r.statusCode + "; yt-dlp irá sin PO token (fetch_pot=auto)");
  });
  req.on("error", () => {
    potReachable = false;
    if ((tries || 0) < 5) setTimeout(() => pingPot((tries || 0) + 1), 4000); // aún arrancando
    else console.log("[pot] servidor NO responde en 127.0.0.1:" + POT_PORT + ": sin PO token googlevideo puede dar 403. Revisa 'npm run setup-pot'.");
  });
  req.on("timeout", () => req.destroy());
  req.end();
}
function startPot() {
  if (process.env.POT_DISABLE === "1") return;
  if (!fs.existsSync(POT_MAIN)) {
    // El panel no ejecutó "npm install": lo instalamos nosotros en segundo plano (una sola vez por arranque).
    if (!potSetupTried && fs.existsSync(path.join(root, "setup-pot.js"))) {
      potSetupTried = true;
      console.log("[pot] no instalado: ejecuto setup-pot en segundo plano (tarda ~1 min)");
      const st = spawn(process.execPath, [path.join(root, "setup-pot.js")], { cwd: root, windowsHide: true, stdio: "inherit" });
      st.on("close", () => { if (fs.existsSync(POT_MAIN)) startPot(); else console.log("[pot] sigo sin servidor de tokens (revisa los mensajes [setup-pot])"); });
    } else console.log("[pot] servidor de tokens no instalado (opcional: npm run setup-pot)");
    return;
  }
  try {
    potChild = spawn(process.execPath, [POT_MAIN, "--port", String(POT_PORT)], { cwd: path.dirname(POT_MAIN), windowsHide: true });
  } catch (e) { console.error("[pot] no se pudo iniciar: " + e.message); return; }
  const started = Date.now();
  potChild.stdout.on("data", (d) => { const l = String(d).trim(); if (l) console.log("[pot] " + l.split("\n").pop()); });
  potChild.stderr.on("data", (d) => { const l = String(d).trim(); if (l) console.error("[pot] " + l.split("\n").pop()); });
  potChild.on("error", (e) => console.error("[pot] error: " + e.message));
  potChild.on("close", (code) => {
    potChild = null;
    potFails = Date.now() - started > 60000 ? 0 : potFails + 1; // si vivió >1 min, no cuenta como fallo
    if (potFails >= 5) return console.error("[pot] se cayó 5 veces seguidas; no se reinicia más (revisa los logs de arriba)");
    console.error("[pot] terminó (código " + code + "), reinicio en 5 s");
    setTimeout(startPot, 5000);
  });
  console.log("[pot] servidor de PO tokens en 127.0.0.1:" + POT_PORT);
}
process.on("exit", () => { try { if (potChild) potChild.kill(); } catch (e) {} });
for (const sig of ["SIGINT", "SIGTERM"]) process.on(sig, () => { try { if (potChild) potChild.kill(); } catch (e) {} process.exit(0); });

const CT = { ".m4a": "audio/mp4", ".mp4": "audio/mp4", ".webm": "audio/webm", ".opus": "audio/ogg", ".ogg": "audio/ogg", ".mp3": "audio/mpeg" };
const types = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json",
  ".png": "image/png",
  ".svg": "image/svg+xml",
  ".ico": "image/x-icon",
  ".webmanifest": "application/manifest+json",
  ".mp3": "audio/mpeg",
  ".m4a": "audio/mp4",
  ".ogg": "audio/ogg",
  ".webm": "audio/webm",
};

/* ---------- descargar el audio con yt-dlp ---------- */
// Argumentos de yt-dlp para un video; output es la plantilla de archivo o "-" (salida estándar).
function ytdlpArgs(videoId, output) {
    const args = [
      // Preferimos audio m4a; si no hay audio-solo, caemos a lo mejor disponible.
      "-f", "bestaudio[ext=m4a]/bestaudio/best[ext=mp4]/best",
      "-o", output,
      "--no-playlist",
      "--no-part",
      "--force-overwrites",
      "-4",
      // Caché persistente: guarda la solución del reto (firma/n) del reproductor de
      // YouTube, así a partir de la 1ª canción las demás se saltan ese cálculo y van rápido.
      "--cache-dir", path.join(root, ".ytcache"),
      // Sin "fixup": nos ahorramos un pase de ffmpeg; el m4a se reproduce igual.
      "--fixup", "never",
      // yt-dlp necesita un motor JS para resolver los retos de YouTube.
      "--js-runtimes", JS_RUNTIME,
    ];
    // Con --no-warnings se ocultan mensajes CLAVE como "formats have been skipped as they are
    // missing a GVS PO Token", que es justo lo que explica los 403. Solo lo silenciamos cuando NO
    // estamos depurando.
    if (!YTDLP_DEBUG) args.push("--no-warnings");
    if (PROXY && !/--proxy/.test(process.env.YTDLP_EXTRA || "")) args.push("--proxy", PROXY.raw);
    // Clientes de reproductor + PO token. Por qué: YouTube ya exige un GVS PO token para servir la
    // pista; sin él googlevideo responde 403 al bajar los bytes (aunque el player resuelva bien).
    // - Elegimos clientes que SÍ aceptan el pot del servidor bgutil (web_safari/tv) además de los
    //   por defecto, en vez de depender de ios (que ahora corta a ~1 MiB).
    // - fetch_pot=always obliga a pedir el token SIEMPRE, pero solo si el servidor bgutil responde
    //   (si no, 'auto' para no romper las descargas). Configurable con YTDLP_CLIENTS / MAREA_FETCH_POT.
    if (!/youtube:.*player_client/.test(process.env.YTDLP_EXTRA || "")) {
      const clients = process.env.YTDLP_CLIENTS || "default,web_safari,tv";
      const fetchPot = process.env.MAREA_FETCH_POT || (potReachable ? "always" : "auto");
      args.push("--extractor-args", "youtube:player_client=" + clients + ";fetch_pot=" + fetchPot);
    }
    if (POT_PORT !== 4416) args.push("--extractor-args", "youtubepot-bgutilhttp:base_url=http://127.0.0.1:" + POT_PORT);
    if (COOKIES) args.push("--cookies", COOKIES);
    if (YTDLP_DEBUG) args.push("-v"); // diagnóstico: ver en qué paso se va el tiempo
    // Opcional: YTDLP_EXTRA="--proxy socks5://127.0.0.1:40000 --extractor-args youtube:player_client=tv"
    if (process.env.YTDLP_EXTRA) args.push.apply(args, process.env.YTDLP_EXTRA.split(/\s+/).filter(Boolean));
    args.push("https://www.youtube.com/watch?v=" + videoId);
    return args;
}
function ytdlpEnv() {
  return Object.assign({}, process.env, {
    TMPDIR: ytTmp, TEMP: ytTmp, TMP: ytTmp,
    DENO_DIR: path.join(root, ".denocache"),
  });
}
// Para Alexa: yt-dlp escribiendo el audio en su salida estándar mientras lo descarga.
function spawnYtdlpStream(videoId) {
  const c = ytdlpCommand(ytdlpArgs(videoId, "-"));
  return spawn(c.cmd, c.args, { windowsHide: true, env: ytdlpEnv() });
}
function downloadAudio(videoId) {
  return new Promise((resolve, reject) => {
    const t0 = Date.now();
    const template = path.join(cacheDir, videoId + ".%(ext)s");
    const args = ytdlpArgs(videoId, template);
    let child;
    try {
      // TMPDIR apunta a yt-tmp para que el binario de yt-dlp se extraiga en el disco
      // grande del contenedor y no sature /tmp.
      const env = Object.assign({}, process.env, {
        TMPDIR: ytTmp, TEMP: ytTmp, TMP: ytTmp,
        DENO_DIR: path.join(root, ".denocache"), // cachea el solver de Deno (no re-descargar cada vez)
      });
      const c = ytdlpCommand(args);
      child = spawn(c.cmd, c.args, { windowsHide: true, env: env });
    } catch (e) { return reject(new Error("no se pudo iniciar yt-dlp: " + e.message)); }
    let err = "";
    child.stderr.on("data", (d) => {
      err += d.toString(); if (err.length > 8000) err = err.slice(-8000);
      if (YTDLP_DEBUG) String(d).split(/\r?\n/).filter(Boolean).forEach((l) => console.log("[yt-dlp " + videoId + " +" + ((Date.now() - t0) / 1000).toFixed(1) + "s] " + l.slice(0, 220)));
    });
    child.on("error", (e) => reject(new Error(
      e.code === "ENOENT"
        ? "yt-dlp no está instalado o no se encuentra (revisa el PATH, marea/bin o YTDLP_PATH)"
        : "fallo al ejecutar yt-dlp: " + e.message
    )));
    const killer = setTimeout(() => { try { child.kill("SIGKILL"); } catch (e) {} reject(new Error("la descarga tardó demasiado")); }, 120000);
    child.on("close", (code) => {
      clearTimeout(killer);
      const file = findCached(videoId);
      if (code === 0 && file) {
        console.log("[/audio] " + videoId + " listo en " + ((Date.now() - t0) / 1000).toFixed(1) + "s");
        resolve(file); pruneCache();
      }
      else reject(new Error(lastLine(err) || ("yt-dlp terminó con código " + code)));
    });
  });
}
function lastLine(s) {
  const lines = String(s).split(/\r?\n/).map((x) => x.trim()).filter(Boolean);
  return lines.length ? lines[lines.length - 1] : "";
}

// Limitador de descargas simultáneas: resolver el reto JS con Deno consume CPU,
// así que no dejamos que se acumulen muchos yt-dlp a la vez (satura el VPS).
const MAX_CONCURRENT = parseInt(process.env.MAREA_MAX_CONCURRENT || "2", 10);
let active = 0;
const waiters = [];
function acquire() { return new Promise((res) => { if (active < MAX_CONCURRENT) { active++; res(); } else waiters.push(res); }); }
function release() { active = Math.max(0, active - 1); const next = waiters.shift(); if (next) { active++; next(); } }

const inflight = new Map(); // videoId -> Promise<rutaArchivo>
async function ensureCached(videoId) {
  const existing = findCached(videoId);
  if (existing) return existing;
  if (inflight.has(videoId)) return inflight.get(videoId);
  const p = (async () => {
    await acquire();
    try { return await downloadAudio(videoId); }
    finally { release(); }
  })().finally(() => inflight.delete(videoId));
  inflight.set(videoId, p);
  return p;
}

/* ---------- servir el audio con Range ---------- */
function serveFile(file, req, res) {
  const size = fs.statSync(file).size;
  const range = req.headers.range;
  const headers = {
    "Content-Type": CT[path.extname(file).toLowerCase()] || "audio/mp4",
    "Accept-Ranges": "bytes",
    "Access-Control-Allow-Origin": "*",
    "Cache-Control": "public, max-age=86400",
  };
  if (range) {
    const m = /bytes=(\d*)-(\d*)/.exec(range);
    let start = m && m[1] ? parseInt(m[1], 10) : 0;
    let end = m && m[2] ? parseInt(m[2], 10) : size - 1;
    if (isNaN(start) || start < 0) start = 0;
    if (isNaN(end) || end >= size) end = size - 1;
    if (start > end) { res.writeHead(416, { "Content-Range": "bytes */" + size }); return res.end(); }
    headers["Content-Range"] = "bytes " + start + "-" + end + "/" + size;
    headers["Content-Length"] = end - start + 1;
    res.writeHead(206, headers);
    fs.createReadStream(file, { start, end }).pipe(res);
  } else {
    headers["Content-Length"] = size;
    res.writeHead(200, headers);
    fs.createReadStream(file).pipe(res);
  }
}

async function handleStream(req, res, u) {
  const videoId = (u.searchParams.get("v") || "").trim();
  if (!/^[\w-]{6,20}$/.test(videoId)) {
    res.writeHead(400, { "Content-Type": "application/json; charset=utf-8", "Access-Control-Allow-Origin": "*" });
    return res.end(JSON.stringify({ error: "videoId no válido" }));
  }
  // Petición "hedged": si la vía rápida no se compromete a servir en SPEC_DELAY ms, lanza yt-dlp en
  // paralelo para que la canción clicada en frío no espere la descarga completa. Los sondeos de
  // prefetch (2 bytes) no especulan: esos ya calientan la caché por verifyOrWarm cuando dan 403.
  const isProbe = (req.headers.range || "") === "bytes=0-1";
  let specTimer = null;
  if (SPECULATIVE && !isProbe && !findCached(videoId) && !inflight.has(videoId)) {
    specTimer = setTimeout(() => {
      if (!fastServing.has(videoId) && !findCached(videoId) && !inflight.has(videoId)) {
        if (YTDLP_DEBUG) console.log("[/audio] " + videoId + " la vía rápida tarda: lanzo yt-dlp en paralelo");
        ensureCached(videoId).catch(() => {});
      }
    }, SPEC_DELAY);
  }
  try {
  // 1) Camino rápido: URL directa (se reintenta una vez con URL nueva si caducó).
  if (FAST_ENABLED && Date.now() >= fastBlockedUntil && !findCached(videoId)) {
    let failedClient = null;
    for (let attempt = 0; attempt < 2; attempt++) {
      let info = null;
      try {
        info = await resolveDirect(videoId, attempt === 1, failedClient ? [failedClient] : null);
        return await serveDirect(info, req, res, videoId);
      } catch (e) {
        urlCache.delete(videoId);
        if (info && /^googlevideo/.test(String((e && e.message) || e))) { failedClient = info.client; clientFail(info.client); }
        if (res.headersSent) { res.destroy(); return; }
        const msg = String((e && e.message) || e);
        const retry = attempt === 0 && /^googlevideo/.test(msg); // solo si la URL pudo caducar
        console.error("[/audio] " + videoId + " camino rápido falló (" + msg + ")" + (retry ? ", reintento" : ", uso yt-dlp"));
        if (!retry) break;
      }
    }
  }
  // 2) Respaldo: yt-dlp + caché en disco (comportamiento anterior).
  try {
    const file = await ensureCached(videoId);
    serveFile(file, req, res);
  } catch (e) {
    const msg = String((e && e.message) || e);
    console.error("[/audio] " + videoId + " -> " + msg); // visible en la consola de Pterodactyl
    if (!res.headersSent) {
      res.writeHead(502, { "Content-Type": "application/json; charset=utf-8", "Access-Control-Allow-Origin": "*" });
      res.end(JSON.stringify({ error: msg }));
    }
  }
  } finally {
    if (specTimer) clearTimeout(specTimer);
  }
}

/* =========================================================================
   Login admin + códigos de activación de Premium
   - El admin inicia sesión con ADMIN_USER / ADMIN_PASSWORD (en marea.env) y recibe una
     cookie firmada. Desde /admin genera códigos.
   - El usuario canjea un código en la app: /api/redeem ata el código a su dispositivo y
     devuelve un "grant" firmado (HMAC). La app lo guarda y lo revalida con /api/verify.
   - Todo se guarda en data/codes.json; el secreto de firma en data/secret (no se sirven).
   ========================================================================= */
const crypto = require("crypto");
const dataDir = path.join(root, "data");
try { fs.mkdirSync(dataDir, { recursive: true }); } catch (e) {}
let SECRET = process.env.MAREA_SECRET || "";
if (!SECRET) {
  const sf = path.join(dataDir, "secret");
  try { SECRET = fs.readFileSync(sf, "utf8").trim(); } catch (e) {}
  if (!SECRET) { SECRET = crypto.randomBytes(32).toString("hex"); try { fs.writeFileSync(sf, SECRET); } catch (e) {} }
}
const ADMIN_USER = process.env.ADMIN_USER || "admin";
const ADMIN_PASSWORD = process.env.ADMIN_PASSWORD || ""; // vacío = panel admin deshabilitado
const PLANS = ["individual", "duo", "familiar"];
const codesFile = path.join(dataDir, "codes.json");
let codes = [];
try { const j = JSON.parse(fs.readFileSync(codesFile, "utf8")); if (Array.isArray(j)) codes = j; } catch (e) {}
function saveCodes() { try { fs.writeFileSync(codesFile, JSON.stringify(codes)); } catch (e) {} }

// Config editable desde el panel (precios, moneda). El admin maneja los precios aquí.
const EXTRA_SLOTS = { individual: 0, duo: 1, familiar: 5 }; // correos extra que admite cada plan
const configFile = path.join(dataDir, "config.json");
let config = { prices: { individual: 5.99, duo: 7.99, familiar: 9.99 }, currency: "USD" };
try { const j = JSON.parse(fs.readFileSync(configFile, "utf8")); if (j && typeof j === "object") config = Object.assign(config, j); } catch (e) {}
function saveConfig() { try { fs.writeFileSync(configFile, JSON.stringify(config)); } catch (e) {} }
function cleanEmails(arr, max) {
  if (!Array.isArray(arr)) return [];
  const re = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
  const seen = new Set(), out = [];
  for (const e of arr) { const v = String(e || "").trim().toLowerCase(); if (v && re.test(v) && !seen.has(v)) { seen.add(v); out.push(v); if (out.length >= max) break; } }
  return out;
}

function hmac(s) { return crypto.createHmac("sha256", SECRET).update(s).digest("base64url"); }
function safeEq(a, b) { const A = Buffer.from(String(a)), B = Buffer.from(String(b)); return A.length === B.length && crypto.timingSafeEqual(A, B); }
function sign(obj) { const p = Buffer.from(JSON.stringify(obj)).toString("base64url"); return p + "." + hmac(p); }
function verifySig(tok) {
  if (!tok || typeof tok !== "string" || tok.indexOf(".") < 0) return null;
  const i = tok.lastIndexOf("."), p = tok.slice(0, i), sig = tok.slice(i + 1);
  if (!p || !sig || !safeEq(hmac(p), sig)) return null;
  try { return JSON.parse(Buffer.from(p, "base64url").toString("utf8")); } catch (e) { return null; }
}
function cookiesOf(req) { const o = {}; (req.headers.cookie || "").split(";").forEach((c) => { const i = c.indexOf("="); if (i > 0) o[c.slice(0, i).trim()] = c.slice(i + 1).trim(); }); return o; }
function isAdmin(req) { const d = verifySig(cookiesOf(req).marea_admin); return !!(d && d.admin && d.exp > Date.now()); }
function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const parts = []; let len = 0;
    req.on("data", (c) => { len += c.length; if (len > (limit || 65536)) { req.destroy(); reject(new Error("cuerpo demasiado grande")); } else parts.push(c); });
    req.on("end", () => { try { resolve(parts.length ? JSON.parse(Buffer.concat(parts).toString("utf8")) : {}); } catch (e) { reject(new Error("JSON no válido")); } });
    req.on("error", reject);
  });
}
function sendJson(res, code, obj, extra) {
  res.writeHead(code, Object.assign({ "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", "Access-Control-Allow-Origin": "*" }, extra || {}));
  res.end(JSON.stringify(obj));
}
function genCode() { const a = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; let s = ""; for (let i = 0; i < 12; i++) { if (i === 4 || i === 8) s += "-"; s += a[crypto.randomInt(a.length)]; } return s; }

async function handleApi(req, res, u) {
  const p = u.pathname;
  try {
    if (p === "/api/ads") {
      let ads = [];
      try { ads = fs.readdirSync(path.join(root, "ads")).filter((n) => /\.(mp3|m4a|ogg|webm)$/i.test(n)).sort(); } catch (e) {}
      return sendJson(res, 200, { ads });
    }
    if (p === "/api/prices") return sendJson(res, 200, { prices: config.prices, currency: config.currency });
    if (p === "/api/share") {
      if (req.method !== "POST") return sendJson(res, 405, { error: "método no permitido" });
      const b = await readBody(req);
      const d = verifySig(b.grant);
      if (!d || !d.until || d.until < Date.now()) return sendJson(res, 401, { error: "Premium no válido o vencido." });
      const row = codes.find((x) => x.code === d.code);
      if (!row || !row.redeemed || row.device !== d.device) return sendJson(res, 404, { error: "No encontramos tu suscripción." });
      const max = EXTRA_SLOTS[row.plan] || 0;
      if (!max) return sendJson(res, 400, { error: "Tu plan no permite compartir." });
      row.shared = cleanEmails(b.emails, max);
      saveCodes();
      return sendJson(res, 200, { ok: true, shared: row.shared, max });
    }
    if (p === "/api/admin/session") return sendJson(res, 200, { admin: isAdmin(req), enabled: !!ADMIN_PASSWORD, user: ADMIN_USER });
    if (p === "/api/admin/prices") {
      if (!isAdmin(req)) return sendJson(res, 401, { error: "no autorizado" });
      if (req.method === "GET") return sendJson(res, 200, { prices: config.prices, currency: config.currency });
      if (req.method === "POST") {
        const b = await readBody(req);
        for (const k of PLANS) { const v = parseFloat(b[k]); if (!isNaN(v) && v >= 0) config.prices[k] = Math.round(v * 100) / 100; }
        if (typeof b.currency === "string" && b.currency.trim()) config.currency = b.currency.trim().slice(0, 8);
        saveConfig();
        return sendJson(res, 200, { ok: true, prices: config.prices, currency: config.currency });
      }
      return sendJson(res, 405, { error: "método no permitido" });
    }
    if (p === "/api/admin/login") {
      if (req.method !== "POST") return sendJson(res, 405, { error: "método no permitido" });
      if (!ADMIN_PASSWORD) return sendJson(res, 403, { error: "El panel admin no está configurado. Define ADMIN_PASSWORD en marea.env." });
      const b = await readBody(req);
      if (!(typeof b.user === "string" && typeof b.password === "string" && safeEq(b.user, ADMIN_USER) && safeEq(b.password, ADMIN_PASSWORD)))
        return sendJson(res, 401, { error: "Usuario o contraseña incorrectos." });
      const token = sign({ admin: true, exp: Date.now() + 7 * 864e5 });
      return sendJson(res, 200, { ok: true }, { "Set-Cookie": "marea_admin=" + token + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" + 7 * 86400 });
    }
    if (p === "/api/admin/logout") return sendJson(res, 200, { ok: true }, { "Set-Cookie": "marea_admin=; Path=/; HttpOnly; Max-Age=0" });
    if (p === "/api/admin/codes") {
      if (!isAdmin(req)) return sendJson(res, 401, { error: "no autorizado" });
      if (req.method === "GET") return sendJson(res, 200, { codes: codes.slice().reverse() });
      if (req.method === "POST") {
        const b = await readBody(req);
        const plan = PLANS.includes(b.plan) ? b.plan : "individual";
        const days = Math.max(1, Math.min(3650, parseInt(b.days, 10) || 30));
        const count = Math.max(1, Math.min(100, parseInt(b.count, 10) || 1));
        const made = [];
        for (let i = 0; i < count; i++) { let c; do { c = genCode(); } while (codes.some((x) => x.code === c)); const row = { code: c, plan, days, created: Date.now(), redeemed: false }; codes.push(row); made.push(row); }
        saveCodes();
        return sendJson(res, 200, { ok: true, codes: made });
      }
      return sendJson(res, 405, { error: "método no permitido" });
    }
    if (p === "/api/admin/codes/revoke") {
      if (!isAdmin(req)) return sendJson(res, 401, { error: "no autorizado" });
      if (req.method !== "POST") return sendJson(res, 405, { error: "método no permitido" });
      const b = await readBody(req);
      const idx = codes.findIndex((x) => x.code === String(b.code || "").toUpperCase());
      if (idx < 0) return sendJson(res, 404, { error: "código no encontrado" });
      codes.splice(idx, 1); saveCodes();
      return sendJson(res, 200, { ok: true });
    }
    if (p === "/api/redeem") {
      if (req.method !== "POST") return sendJson(res, 405, { error: "método no permitido" });
      const b = await readBody(req);
      const code = String(b.code || "").trim().toUpperCase();
      const device = String(b.device || "").slice(0, 64);
      if (!device) return sendJson(res, 400, { error: "falta identificar el dispositivo" });
      const row = codes.find((x) => x.code === code);
      if (!row) return sendJson(res, 404, { error: "Código inválido." });
      if (row.redeemed && row.device !== device) return sendJson(res, 409, { error: "Este código ya fue usado en otro dispositivo." });
      if (!row.redeemed) { row.redeemed = true; row.redeemedAt = Date.now(); row.device = device; row.until = Date.now() + row.days * 864e5; saveCodes(); }
      const grant = sign({ tier: row.plan, until: row.until, code: row.code, device });
      return sendJson(res, 200, { ok: true, tier: row.plan, until: row.until, grant, slots: EXTRA_SLOTS[row.plan] || 0, shared: row.shared || [] });
    }
    if (p === "/api/verify") {
      if (req.method !== "POST") return sendJson(res, 405, { error: "método no permitido" });
      const b = await readBody(req);
      const d = verifySig(b.grant);
      if (!d || !d.until || d.until < Date.now()) return sendJson(res, 200, { ok: false });
      const row = codes.find((x) => x.code === d.code);
      if (!row || !row.redeemed || row.device !== d.device) return sendJson(res, 200, { ok: false });
      return sendJson(res, 200, { ok: true, tier: d.tier, until: d.until });
    }
    return sendJson(res, 404, { error: "no encontrado" });
  } catch (e) {
    return sendJson(res, 400, { error: String((e && e.message) || e) });
  }
}

/* ---------- Alexa ---------- */
const alexa = require("./alexa")({ postJSON, port, dataDir, spawnYtdlpStream });

/* ---------- servidor ---------- */
http
  .createServer((req, res) => {
    const u = new URL(req.url, "http://localhost");
    if (u.pathname === "/audio" || u.pathname === "/api/stream") return handleStream(req, res, u);
    if (u.pathname.startsWith("/api/")) return handleApi(req, res, u);
    if (u.pathname === "/alexa") return alexa.handleRequest(req, res);
    if (u.pathname === "/alexa/audio") return alexa.handleAudio(req, res, u);
    if (u.pathname.startsWith("/alexa/ad/")) return alexa.handleAd(req, res, u);

    let p = decodeURIComponent(u.pathname);
    if (p === "/") p = "/index.html";
    if (p === "/admin" || p === "/admin/") p = "/admin.html";
    const file = path.normalize(path.join(root, p));
    const rel = path.relative(root, file).split(path.sep)[0];
    if (!file.startsWith(root) || ["server.js", "index.js", "cookies.txt", "audio-cache", "yt-tmp", ".ytcache", ".denocache", "bin", "bgutil", "yt-dlp-plugins", "setup-pot.js", "marea.env", "package.json", "data", "alexa.js", "alexa"].includes(rel)) {
      res.writeHead(403);
      return res.end();
    }
    fs.readFile(file, (err, data) => {
      if (err) {
        res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
        return res.end("No encontrado");
      }
      res.writeHead(200, {
        "Content-Type": types[path.extname(file)] || "application/octet-stream",
        "Cache-Control": "no-store",
      });
      res.end(data);
    });
  })
  .listen(port, host, () => {
    startPot();
    setTimeout(() => pingPot(0), 6000); // damos margen a que el servidor bgutil arranque
    console.log("Marea escuchando en " + host + ":" + port);
    console.log("yt-dlp: " + (YTDLP_PYZ ? (PYTHON + " " + YTDLP_PYZ + "  (zipapp, arranque rápido)") : YTDLP));
    console.log("proxy: " + (PROXY ? PROXY.raw + "  (camino rápido y yt-dlp salen por aquí)" : "(ninguno)"));
    console.log("cookies: " + (COOKIES || "(ninguna — en un VPS YouTube puede pedir verificación)"));
    console.log("motor JS: " + JS_RUNTIME + (JS_RUNTIME.startsWith("node:") ? "  (recomendado instalar Deno)" : ""));
  });
