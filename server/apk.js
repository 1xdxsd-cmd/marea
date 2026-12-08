'use strict';
// Encuentra el APK más reciente que subiste y lee su versionCode de adentro del archivo,
// para que el aviso de actualización de la app funcione sin editar config.js.
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

const VERSION_CODE_ATTR = 0x0101021b; // android:versionCode

/** Lee un archivo de dentro del APK (que es un zip). */
function readZipEntry(buf, wanted) {
  // Fin del directorio central.
  let eocd = -1;
  for (let i = buf.length - 22; i >= Math.max(0, buf.length - 65557); i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) return null;
  const count = buf.readUInt16LE(eocd + 10);
  let p = buf.readUInt32LE(eocd + 16);
  for (let n = 0; n < count && p + 46 <= buf.length; n++) {
    if (buf.readUInt32LE(p) !== 0x02014b50) return null;
    const method = buf.readUInt16LE(p + 10);
    const compSize = buf.readUInt32LE(p + 20);
    const nameLen = buf.readUInt16LE(p + 28);
    const extraLen = buf.readUInt16LE(p + 30);
    const commentLen = buf.readUInt16LE(p + 32);
    const localOffset = buf.readUInt32LE(p + 42);
    const name = buf.toString('utf8', p + 46, p + 46 + nameLen);
    if (name === wanted) {
      const lNameLen = buf.readUInt16LE(localOffset + 26);
      const lExtraLen = buf.readUInt16LE(localOffset + 28);
      const start = localOffset + 30 + lNameLen + lExtraLen;
      const data = buf.subarray(start, start + compSize);
      if (method === 0) return data;
      if (method === 8) return zlib.inflateRawSync(data);
      return null;
    }
    p += 46 + nameLen + extraLen + commentLen;
  }
  return null;
}

/** versionCode del AndroidManifest.xml binario, o null. */
function versionCodeFromManifest(axml) {
  if (!axml || axml.length < 8) return null;
  let resourceIds = [];
  let p = 8; // salta el encabezado del archivo
  while (p + 8 <= axml.length) {
    const type = axml.readUInt16LE(p);
    const headerSize = axml.readUInt16LE(p + 2);
    const size = axml.readUInt32LE(p + 4);
    if (size <= 0) break;
    if (type === 0x0180) {
      // Mapa de recursos: el id de recurso de cada nombre de atributo.
      const n = (size - headerSize) / 4;
      resourceIds = [];
      for (let i = 0; i < n; i++) resourceIds.push(axml.readUInt32LE(p + headerSize + i * 4));
    } else if (type === 0x0102) {
      // Inicio de un elemento: sus atributos.
      const attrStart = axml.readUInt16LE(p + 24);
      const attrSize = axml.readUInt16LE(p + 26);
      const attrCount = axml.readUInt16LE(p + 28);
      const base = p + 16 + attrStart;
      for (let i = 0; i < attrCount; i++) {
        const a = base + i * attrSize;
        const nameIdx = axml.readUInt32LE(a + 4);
        if (resourceIds[nameIdx] === VERSION_CODE_ATTR) {
          return axml.readUInt32LE(a + 16);
        }
      }
    }
    p += size;
  }
  return null;
}

const cache = new Map(); // ruta -> { mtimeMs, code }

/** El número de versión de un APK (de adentro del archivo; si falla, del nombre marea-1.0.N.apk). */
function apkVersionCode(file) {
  const stat = fs.statSync(file);
  const hit = cache.get(file);
  if (hit && hit.mtimeMs === stat.mtimeMs) return hit.code;
  let code = null;
  try {
    code = versionCodeFromManifest(readZipEntry(fs.readFileSync(file), 'AndroidManifest.xml'));
  } catch (_e) {
    code = null;
  }
  if (!code) {
    const m = path.basename(file).match(/(\d+)\.apk$/i);
    code = m ? Number(m[1]) : 0;
  }
  cache.set(file, { mtimeMs: stat.mtimeMs, code });
  return code;
}

/** El APK más reciente en esas carpetas: { file, name, code } o null. */
function newestApk(dirs) {
  let best = null;
  for (const dir of dirs) {
    let names = [];
    try { names = fs.readdirSync(dir); } catch (_e) { continue; }
    for (const name of names) {
      if (!name.toLowerCase().endsWith('.apk')) continue;
      const file = path.join(dir, name);
      let stat;
      try { stat = fs.statSync(file); } catch (_e) { continue; }
      if (!stat.isFile() || stat.size < 100_000) continue;
      if (!best || stat.mtimeMs > best.mtimeMs) best = { file, name, mtimeMs: stat.mtimeMs };
    }
  }
  if (!best) return null;
  return { file: best.file, name: best.name, code: apkVersionCode(best.file) };
}

module.exports = { newestApk, apkVersionCode, versionCodeFromManifest, readZipEntry };
