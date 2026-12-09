// Instala el proveedor de PO tokens (bgutil) y su plugin de yt-dlp.
// Se ejecuta solo tras "npm install" (postinstall). Es idempotente y NUNCA rompe el arranque:
// si algo falla, avisa y Marea sigue funcionando con yt-dlp normal.
// Manual:  npm run setup-pot      Forzar reinstalación:  POT_FORCE=1 npm run setup-pot
const { execSync } = require("child_process");
const fs = require("fs");
const os = require("os");
const path = require("path");
const https = require("https");

const root = __dirname;
const dir = path.join(root, "bgutil");
const server = path.join(dir, "server");
const mainJs = path.join(server, "build", "main.js");
const REPO = "https://github.com/Brainicism/bgutil-ytdlp-pot-provider.git";
const TARBALL = "https://api.github.com/repos/Brainicism/bgutil-ytdlp-pot-provider/tarball";
const ZIP = "https://github.com/Brainicism/bgutil-ytdlp-pot-provider/releases/latest/download/bgutil-ytdlp-pot-provider.zip";
const pluginTargets = [
  path.join(root, "bin", "yt-dlp-plugins"),
  path.join(process.env.XDG_CONFIG_HOME || path.join(os.homedir(), ".config"), "yt-dlp", "plugins"),
];
const pluginFile = "bgutil-ytdlp-pot-provider.zip";
const run = (cmd, cwd) => { console.log("[setup-pot] > " + cmd); execSync(cmd, { cwd: cwd || root, stdio: "inherit" }); };
const has = (cmd) => { try { execSync(cmd + " --version", { stdio: "ignore" }); return true; } catch (e) { return false; } };

function download(url, dest, hops) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { "User-Agent": "marea-setup" } }, (r) => {
      if (r.statusCode >= 300 && r.statusCode < 400 && r.headers.location && (hops || 0) < 6)
        return resolve(download(r.headers.location, dest, (hops || 0) + 1));
      if (r.statusCode !== 200) return reject(new Error("HTTP " + r.statusCode + " al bajar " + url));
      const f = fs.createWriteStream(dest);
      r.pipe(f);
      f.on("finish", () => f.close(resolve));
      f.on("error", reject);
    }).on("error", reject);
  });
}

async function main() {
  const force = process.env.POT_FORCE === "1";
  const pluginOk = pluginTargets.some((t) => fs.existsSync(path.join(t, pluginFile)));
  if (!force && fs.existsSync(mainJs) && pluginOk) { console.log("[setup-pot] ya instalado, nada que hacer"); return; }
  if (process.env.POT_DISABLE === "1") { console.log("[setup-pot] desactivado (POT_DISABLE=1)"); return; }

  // 1) servidor de tokens
  if (force || !fs.existsSync(mainJs)) {
    if (!has("npm")) throw new Error("npm no está disponible");
    fs.rmSync(dir, { recursive: true, force: true });
    if (has("git")) {
      run("git clone --depth 1 " + REPO + " bgutil");
    } else {
      console.log("[setup-pot] git no está disponible: bajo el código como tarball");
      fs.mkdirSync(dir, { recursive: true });
      const tgz = path.join(os.tmpdir(), "bgutil-src.tar.gz");
      await download(TARBALL, tgz);
      run('tar -xzf "' + tgz + '" -C "' + dir + '" --strip-components=1');
    }
    run("npm ci", server);
    run("npx tsc", server);
    if (!fs.existsSync(mainJs)) throw new Error("no se generó server/build/main.js");
  }

  // 2) plugin de yt-dlp: junto al ejecutable (bin/) y en ~/.config/yt-dlp/plugins
  if (force || !pluginOk) {
    const tmp = path.join(os.tmpdir(), pluginFile);
    await download(ZIP, tmp);
    let copied = 0;
    for (const t of pluginTargets) {
      try { fs.mkdirSync(t, { recursive: true }); fs.copyFileSync(tmp, path.join(t, pluginFile)); copied++; console.log("[setup-pot] plugin copiado en " + t); }
      catch (e) { console.log("[setup-pot] no se pudo copiar a " + t + ": " + e.message); }
    }
    if (!copied) throw new Error("no se pudo copiar el plugin a ninguna carpeta");
  }
  console.log("[setup-pot] listo. Al arrancar Marea verás: [pot] servidor de PO tokens en 127.0.0.1:4416");
}

main().catch((e) => {
  console.error("[setup-pot] no se pudo instalar (" + e.message + "). Marea seguirá con yt-dlp normal; puedes reintentar con: npm run setup-pot");
  // Código 0 siempre: un fallo aquí no debe impedir "npm install" ni el arranque.
});
