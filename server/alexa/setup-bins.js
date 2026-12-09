// Descarga yt-dlp y ffmpeg para Linux en alexa/bin si faltan (una vez). Nunca rompe el arranque.
"use strict";
const fs = require("fs");
const path = require("path");
const https = require("https");
const { execFileSync } = require("child_process");

const bin = path.join(__dirname, "bin");
const YTDLP_URL = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux";
const FFMPEG_URL = "https://johnvansickle.com/ffmpeg/releases/ffmpeg-release-amd64-static.tar.xz";

function download(url, dest, hops) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { "User-Agent": "marea-setup" } }, (r) => {
      if (r.statusCode >= 300 && r.statusCode < 400 && r.headers.location && (hops || 0) < 8) {
        r.resume(); return resolve(download(new URL(r.headers.location, url).toString(), dest, (hops || 0) + 1));
      }
      if (r.statusCode !== 200) { r.resume(); return reject(new Error("HTTP " + r.statusCode + " en " + url)); }
      const tmp = dest + ".part", out = fs.createWriteStream(tmp);
      r.pipe(out);
      out.on("finish", () => out.close(() => { fs.renameSync(tmp, dest); resolve(); }));
      out.on("error", reject);
    }).on("error", reject);
  });
}

async function main() {
  if (process.platform !== "linux") return console.log("[alexa] setup-bins: no es Linux, uso yt-dlp/ffmpeg del sistema");
  fs.mkdirSync(bin, { recursive: true });
  const ytdlp = path.join(bin, "yt-dlp");
  if (!fs.existsSync(ytdlp) && !fs.existsSync(path.join(bin, "yt-dlp.pyz"))) {
    try {
      console.log("[alexa] descargando yt-dlp…");
      await download(YTDLP_URL, ytdlp); fs.chmodSync(ytdlp, 0o755);
      console.log("[alexa] yt-dlp listo");
    } catch (e) { console.error("[alexa] no pude bajar yt-dlp: " + e.message + " (súbelo a alexa/bin/yt-dlp)"); }
  }
  const ffmpeg = path.join(bin, "ffmpeg");
  if (!fs.existsSync(ffmpeg)) {
    const tar = path.join(bin, "ffmpeg.tar.xz");
    try {
      console.log("[alexa] descargando ffmpeg (~40 MB)…");
      await download(FFMPEG_URL, tar);
      execFileSync("tar", ["-xJf", tar, "-C", bin, "--wildcards", "--strip-components=1", "*/ffmpeg"], { stdio: "inherit" });
      fs.chmodSync(ffmpeg, 0o755);
      console.log("[alexa] ffmpeg listo");
    } catch (e) {
      console.error("[alexa] no pude preparar ffmpeg: " + e.message + " (súbelo a alexa/bin/ffmpeg; sin él se manda m4a)");
    } finally { try { fs.unlinkSync(tar); } catch (e) {} }
  }
}
main().catch((e) => console.error("[alexa] setup-bins: " + e.message));
