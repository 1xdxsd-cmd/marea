// Arranca el motor de audio (audio-server.js) en 127.0.0.1 y reenvía /alexa y /alexa/audio hacia él.
// Se usa desde ../server.js ANTES de express.json(), para no tocar el cuerpo (Amazon lo firma).
"use strict";
const fs = require("fs");
const path = require("path");
const http = require("http");
const { spawn } = require("child_process");

const ENGINE = path.join(__dirname, "audio-server.js");
const PORT = parseInt(process.env.ALEXA_ENGINE_PORT || "5181", 10);
const enabled = fs.existsSync(ENGINE) && process.env.ALEXA_DISABLE !== "1";
let child = null, fails = 0, stopping = false, accountsPort = 0;

function launch() {
  if (stopping) return;
  const env = Object.assign({}, process.env, { PORT: String(PORT), HOST: "127.0.0.1", ACCOUNTS_PORT: String(accountsPort || "") });
  delete env.SERVER_PORT;
  child = spawn(process.execPath, [ENGINE], { cwd: __dirname, env, windowsHide: true, stdio: ["ignore", "inherit", "inherit"] });
  const t0 = Date.now();
  child.on("exit", (code) => {
    child = null;
    if (stopping) return;
    fails = Date.now() - t0 > 60000 ? 0 : fails + 1;
    if (fails >= 5) return console.error("[alexa] el motor de audio se cayó 5 veces seguidas; no lo reinicio más");
    console.error("[alexa] el motor de audio salió (" + code + "); reinicio en 5 s");
    setTimeout(launch, 5000);
  });
}

function start(port) {
  if (!enabled) return;
  accountsPort = port || 0;
  // Primero los binarios (si faltan); el motor arranca igual cuando termine.
  const setup = spawn(process.execPath, [path.join(__dirname, "setup-bins.js")], { cwd: __dirname, windowsHide: true, stdio: "inherit" });
  setup.on("exit", launch);
  setup.on("error", launch);
  const stop = () => { stopping = true; try { if (child) child.kill(); } catch (e) {} };
  process.on("exit", stop);
  for (const sig of ["SIGINT", "SIGTERM"]) process.once(sig, () => { stop(); process.exit(0); });
}

function proxy(req, res, next) {
  const p = req.originalUrl.split("?")[0];
  if (p !== "/alexa" && p !== "/alexa/audio" && !p.startsWith("/alexa/ad/")) return next();
  if (!enabled) return res.status(404).end();
  const headers = Object.assign({}, req.headers, { "x-forwarded-host": req.headers["x-forwarded-host"] || req.headers.host });
  const up = http.request({ host: "127.0.0.1", port: PORT, method: req.method, path: req.originalUrl, headers }, (r) => {
    res.writeHead(r.statusCode, r.headers);
    r.pipe(res);
  });
  up.on("error", () => { if (!res.headersSent) res.status(503).json({ error: "el motor de audio está arrancando" }); else res.end(); });
  res.on("close", () => up.destroy());
  req.pipe(up);
}

module.exports = { start, proxy, enabled };
