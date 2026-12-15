'use strict';
// Caché de audio en el disco del servidor.
//
// Antes el audio se pedía a YouTube en trozos mientras sonaba: si un trozo tardaba, la canción se
// cortaba. Ahora, al pedir una canción, el servidor la baja completa a su disco con varias
// descargas en paralelo (unos segundos) y la entrega desde ahí; lo que ya bajó se puede escuchar
// de inmediato. La siguiente canción de la fila se baja por adelantado. Las canciones guardadas
// se reutilizan y las más viejas se borran al pasar del límite (MAREA_AUDIO_CACHE_MB, 1500 MB).

const fs = require('fs');
const fsp = fs.promises;
const path = require('path');

const PIECE = 512 * 1024; // tamaño de cada pedazo que se pide a YouTube
const PARALLEL = 4; // pedazos al mismo tiempo
const WAIT_MS = 25000; // cuánto espera una petición a que llegue su parte

module.exports = function createAudioCache({ streamFor, ytFetch, lengthOf, dir, limitMb }) {
  const root = dir;
  const limit = Math.max(100, Number(limitMb) || 1500) * 1024 * 1024;
  fs.mkdirSync(root, { recursive: true });

  const live = new Map(); // id -> Job (descargando)
  const fileOf = (id) => path.join(root, `${id}.m4a`);
  const metaOf = (id) => path.join(root, `${id}.json`);

  // Limpia restos de descargas que se quedaron a medias (el servidor se reinició).
  for (const f of fs.readdirSync(root)) {
    if (f.endsWith('.part')) fs.rm(path.join(root, f), () => {});
  }

  class Job {
    constructor(id) {
      this.id = id;
      this.total = 0;
      this.mime = 'audio/mp4';
      this.pieces = []; // true cuando el pedazo i ya está en disco
      this.contig = 0; // bytes seguidos desde el inicio que ya están en disco
      this.done = false;
      this.error = null;
      this.waiters = new Set();
      this.ready = this.run();
      this.ready.catch(() => {});
    }

    notify() {
      for (const w of this.waiters) w();
    }

    /** Espera hasta que el byte `pos` esté en disco (o termine/falle la descarga). */
    waitFor(pos) {
      return new Promise((resolve, reject) => {
        const check = () => {
          if (this.error) return finish(reject, this.error);
          if (this.done || this.has(pos)) return finish(resolve);
        };
        const timer = setTimeout(() => finish(reject, new Error('La descarga tardó demasiado')), WAIT_MS);
        const finish = (fn, arg) => {
          clearTimeout(timer);
          this.waiters.delete(check);
          fn(arg);
        };
        this.waiters.add(check);
        check();
      });
    }

    has(pos) {
      return !!this.pieces[Math.floor(pos / PIECE)];
    }

    /** Hasta qué byte hay datos seguidos a partir de `pos`. */
    availableFrom(pos) {
      if (this.done) return this.total;
      let i = Math.floor(pos / PIECE);
      while (this.pieces[i]) i++;
      return Math.min(this.total, i * PIECE);
    }

    async run() {
      let s = await streamFor(this.id);
      this.total = await lengthOf(s);
      this.mime = s.mime || 'audio/mp4';
      if (!this.total) throw new Error('Audio sin tamaño');
      const count = Math.ceil(this.total / PIECE);
      this.pieces = new Array(count).fill(false);
      const part = `${fileOf(this.id)}.part`;
      const fh = await fsp.open(part, 'w');
      try {
        let next = 0;
        let refreshed = false;
        const worker = async () => {
          while (next < count && !this.error) {
            const i = next++;
            const from = i * PIECE;
            const to = Math.min(this.total, from + PIECE) - 1;
            for (let attempt = 0; ; attempt++) {
              let r;
              try {
                r = await ytFetch(s.url, { headers: { Range: `bytes=${from}-${to}` } });
              } catch (e) {
                if (attempt >= 3) throw e;
                await new Promise((ok) => setTimeout(ok, 400 * (attempt + 1)));
                continue;
              }
              if (r.status === 403 && !refreshed) {
                // El enlace venció: se pide otro una sola vez para toda la descarga.
                refreshed = true;
                try {
                  await r.body?.cancel();
                } catch (_e) {
                  /* nada */
                }
                s = await streamFor(this.id, { fresh: true });
                continue;
              }
              if (r.status !== 206 && r.status !== 200) {
                try {
                  await r.body?.cancel();
                } catch (_e) {
                  /* nada */
                }
                if (attempt >= 3) throw new Error(`YouTube respondió ${r.status}`);
                await new Promise((ok) => setTimeout(ok, 400 * (attempt + 1)));
                continue;
              }
              const buf = Buffer.from(await r.arrayBuffer());
              if (buf.length !== to - from + 1) {
                if (attempt >= 3) throw new Error('Pedazo incompleto');
                continue;
              }
              await fh.write(buf, 0, buf.length, from);
              this.pieces[i] = true;
              while (this.pieces[Math.floor(this.contig / PIECE)] && this.contig < this.total) {
                this.contig = Math.min(this.total, (Math.floor(this.contig / PIECE) + 1) * PIECE);
              }
              this.notify();
              break;
            }
          }
        };
        await Promise.all(Array.from({ length: PARALLEL }, worker));
      } catch (e) {
        this.error = e;
        this.notify();
        await fh.close().catch(() => {});
        await fsp.rm(part, { force: true });
        live.delete(this.id);
        throw e;
      }
      await fh.close();
      await fsp.rename(part, fileOf(this.id));
      await fsp.writeFile(metaOf(this.id), JSON.stringify({ total: this.total, mime: this.mime }));
      this.done = true;
      this.notify();
      live.delete(this.id);
      evict().catch(() => {});
    }
  }

  async function readMeta(id) {
    try {
      const meta = JSON.parse(await fsp.readFile(metaOf(id), 'utf8'));
      const st = await fsp.stat(fileOf(id));
      if (st.size !== meta.total) return null;
      // Marca de uso para borrar primero las que nadie escucha.
      const now = new Date();
      fsp.utimes(fileOf(id), now, now).catch(() => {});
      return meta;
    } catch (_e) {
      return null;
    }
  }

  /** Empieza a bajar la canción si no está (para la siguiente de la fila). */
  async function prefetch(id) {
    if (live.has(id) || (await readMeta(id))) return;
    live.set(id, new Job(id));
  }

  let evicting = false;
  async function evict() {
    if (evicting) return;
    evicting = true;
    try {
      const files = [];
      let total = 0;
      for (const f of await fsp.readdir(root)) {
        if (!f.endsWith('.m4a')) continue;
        const st = await fsp.stat(path.join(root, f)).catch(() => null);
        if (!st) continue;
        files.push({ f, size: st.size, t: st.mtimeMs });
        total += st.size;
      }
      files.sort((a, b) => a.t - b.t);
      while (total > limit && files.length) {
        const { f, size } = files.shift();
        const id = f.replace(/\.m4a$/, '');
        if (live.has(id)) continue;
        await fsp.rm(path.join(root, f), { force: true });
        await fsp.rm(metaOf(id), { force: true });
        total -= size;
      }
    } finally {
      evicting = false;
    }
  }

  /** Entrega el audio (con Range, como lo pide Safari) desde el disco. */
  async function serve(id, req, res) {
    let meta = await readMeta(id);
    let job = null;
    if (!meta) {
      job = live.get(id);
      if (!job) {
        job = new Job(id);
        live.set(id, job);
      }
      // Hace falta saber el tamaño para responder.
      while (!job.total && !job.error && !job.done) {
        await new Promise((ok) => setTimeout(ok, 50));
      }
      if (job.error) throw job.error;
      meta = { total: job.total, mime: job.mime };
    }
    const total = meta.total;

    let start = 0;
    let end = total - 1;
    const range = /^bytes=(\d*)-(\d*)$/.exec(req.get('range') || '');
    if (range) {
      if (range[1] === '' && range[2] !== '') start = Math.max(0, total - Number(range[2]));
      else {
        start = Number(range[1] || 0);
        if (range[2] !== '') end = Math.min(total - 1, Number(range[2]));
      }
      if (start >= total || start > end) {
        res.status(416).setHeader('Content-Range', `bytes */${total}`);
        return res.end();
      }
    }
    res.status(range ? 206 : 200);
    res.setHeader('Content-Type', meta.mime || 'audio/mp4');
    res.setHeader('Accept-Ranges', 'bytes');
    res.setHeader('Content-Length', String(end - start + 1));
    res.setHeader('Cache-Control', 'private, max-age=86400');
    if (range) res.setHeader('Content-Range', `bytes ${start}-${end}/${total}`);
    if (req.method === 'HEAD') return res.end();

    // Ya completa: directo del disco.
    if (!job || job.done) {
      const stream = fs.createReadStream(fileOf(id), { start, end });
      req.on('close', () => stream.destroy());
      return new Promise((ok) => {
        stream.on('error', () => {
          res.end();
          ok();
        });
        stream.on('end', ok);
        stream.pipe(res);
      });
    }

    // Todavía bajando: se manda lo que ya está y se espera lo demás.
    let closed = false;
    req.on('close', () => {
      closed = true;
    });
    const part = `${fileOf(id)}.part`;
    let fh = null;
    try {
      let pos = start;
      while (pos <= end && !closed) {
        if (job.done) {
          // Terminó mientras tanto: el resto sale del archivo final.
          if (fh) await fh.close();
          fh = null;
          const stream = fs.createReadStream(fileOf(id), { start: pos, end });
          req.on('close', () => stream.destroy());
          await new Promise((ok) => {
            stream.on('error', ok);
            stream.on('end', ok);
            stream.pipe(res, { end: false });
          });
          break;
        }
        await job.waitFor(pos);
        if (job.done) continue;
        const upto = Math.min(end + 1, job.availableFrom(pos));
        if (upto <= pos) continue;
        if (!fh) {
          try {
            fh = await fsp.open(part, 'r');
          } catch (_e) {
            // Justo terminó y el archivo cambió de nombre.
            await job.ready.catch(() => {});
            if (job.error) throw job.error;
            continue;
          }
        }
        const len = Math.min(upto - pos, 256 * 1024);
        const buf = Buffer.alloc(len);
        const { bytesRead } = await fh.read(buf, 0, len, pos);
        if (!bytesRead) continue;
        pos += bytesRead;
        if (!res.write(buf.subarray(0, bytesRead))) await new Promise((ok) => res.once('drain', ok));
      }
    } finally {
      if (fh) await fh.close().catch(() => {});
      res.end();
    }
  }

  return { serve, prefetch, evict };
};
