#!/usr/bin/env node
// Marea Casa: deja que tu servidor de Marea saque el audio de YouTube usando el internet de tu casa.
//
// Se conecta a tu servidor (no hace falta abrir puertos en el router) y, cuando el servidor lo pide,
// trae de YouTube lo que haga falta y se lo pasa. Solo acepta pedir cosas a YouTube/Google.
//
// Uso: node marea-casa.js            (la primera vez pregunta la dirección del servidor y la clave)
// Requiere Node.js 22 o más nuevo.
'use strict';

const fs = require('fs');
const path = require('path');
const readline = require('readline');

const CONFIG = path.join(__dirname, 'marea-casa.json');
const ALLOWED = /(^|\.)(youtube\.com|youtube-nocookie\.com|googlevideo\.com|googleapis\.com|google\.com|ytimg\.com|gstatic\.com|ggpht\.com)$/i;
const DROP_REQ = new Set(['host', 'content-length', 'connection', 'accept-encoding', 'transfer-encoding', 'keep-alive']);

if (typeof WebSocket === 'undefined') {
  console.error('Marea Casa necesita Node.js 22 o más nuevo. Descárgalo en https://nodejs.org (versión LTS).');
  process.exit(1);
}

const hora = () => new Date().toLocaleTimeString('es-MX');
const log = (...a) => console.log(`[${hora()}]`, ...a);

async function ask(q) {
  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  const a = await new Promise((ok) => rl.question(q, ok));
  rl.close();
  return a.trim();
}

async function loadConfig() {
  let cfg = {};
  try {
    cfg = JSON.parse(fs.readFileSync(CONFIG, 'utf8'));
  } catch (_e) {
    /* primera vez */
  }
  if (process.argv[2]) cfg.server = process.argv[2];
  if (process.argv[3]) cfg.key = process.argv[3];
  if (!cfg.server) cfg.server = (await ask('Dirección de tu servidor (ej. https://marea.ventasthalia.com): ')) || 'https://marea.ventasthalia.com';
  if (!cfg.key) cfg.key = await ask('Clave de Marea Casa (sale en la consola del servidor): ');
  cfg.server = cfg.server.replace(/\/+$/, '');
  fs.writeFileSync(CONFIG, JSON.stringify(cfg, null, 2));
  return cfg;
}

let served = 0;
let bytes = 0;

function start(cfg) {
  const wsUrl = `${cfg.server.replace(/^http/, 'ws')}/v1/relay?key=${encodeURIComponent(cfg.key)}`;
  let retry = 2000;
  const connect = () => {
    const ws = new WebSocket(wsUrl);
    ws.binaryType = 'arraybuffer';
    const active = new Map(); // id -> AbortController
    let opened = false;

    ws.addEventListener('open', () => {
      opened = true;
      retry = 2000;
      log('Conectado a tu servidor. Deja esta ventana abierta: el audio de Marea web sale por el internet de tu casa.');
    });

    ws.addEventListener('message', async (ev) => {
      if (typeof ev.data !== 'string') return;
      let m;
      try {
        m = JSON.parse(ev.data);
      } catch (_e) {
        return;
      }
      if (m.t === 'cancel') {
        active.get(m.id)?.abort();
        active.delete(m.id);
        return;
      }
      if (m.t !== 'req') return;
      const send = (obj) => {
        if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(obj));
      };
      let host;
      try {
        const u = new URL(m.url);
        host = u.hostname;
        if (u.protocol !== 'https:' || !ALLOWED.test(host)) throw new Error('no permitido');
      } catch (_e) {
        return send({ t: 'err', id: m.id, msg: `Marea Casa no pide cosas a ${host || 'esa dirección'}` });
      }
      const ctrl = new AbortController();
      active.set(m.id, ctrl);
      try {
        const headers = {};
        for (const [k, v] of Object.entries(m.headers || {})) if (!DROP_REQ.has(k.toLowerCase())) headers[k] = v;
        const r = await fetch(m.url, {
          method: m.method || 'GET',
          headers,
          body: m.body ? Buffer.from(m.body, 'base64') : undefined,
          signal: ctrl.signal,
          redirect: 'follow',
        });
        const h = {};
        r.headers.forEach((v, k) => {
          h[k] = v;
        });
        // fetch ya descomprimió la respuesta: el tamaño y la compresión originales ya no aplican.
        if (h['content-encoding']) {
          delete h['content-encoding'];
          delete h['content-length'];
        }
        delete h['transfer-encoding'];
        send({ t: 'head', id: m.id, status: r.status, headers: h });
        if (r.body) {
          const reader = r.body.getReader();
          for (;;) {
            const { done, value } = await reader.read();
            if (done) break;
            if (ws.readyState !== WebSocket.OPEN) throw new Error('desconectado');
            // Que no se junte demasiado sin enviar.
            while (ws.bufferedAmount > 8 * 1024 * 1024) await new Promise((ok) => setTimeout(ok, 20));
            for (let off = 0; off < value.length; off += 256 * 1024) {
              const piece = value.subarray(off, Math.min(value.length, off + 256 * 1024));
              const frame = new Uint8Array(4 + piece.length);
              new DataView(frame.buffer).setUint32(0, m.id);
              frame.set(piece, 4);
              ws.send(frame);
              bytes += piece.length;
            }
          }
        }
        send({ t: 'end', id: m.id });
        served++;
        if (/googlevideo\.com$/i.test(host) && served % 20 === 0) {
          log(`Funcionando: ${served} peticiones, ${(bytes / 1048576).toFixed(0)} MB de audio enviados.`);
        }
      } catch (e) {
        if (e.name !== 'AbortError') send({ t: 'err', id: m.id, msg: String(e.message || e) });
      } finally {
        active.delete(m.id);
      }
    });

    ws.addEventListener('close', (ev) => {
      for (const c of active.values()) c.abort();
      active.clear();
      if (ev.code === 4000) log('Otra PC se conectó con la misma clave; esta se reconectará en un momento.');
      else if (!opened) log('No se pudo conectar. Revisa la dirección del servidor y la clave (o que el servidor esté prendido).');
      else log('Se perdió la conexión con el servidor.');
      log(`Reintentando en ${Math.round(retry / 1000)} s…`);
      setTimeout(connect, retry);
      retry = Math.min(60000, retry * 2);
    });
    ws.addEventListener('error', () => {});
  };
  connect();
}

loadConfig()
  .then((cfg) => {
    if (!cfg.key) {
      console.error('Falta la clave. Vuelve a abrir Marea Casa y pégala.');
      process.exit(1);
    }
    log(`Marea Casa · servidor ${cfg.server}`);
    start(cfg);
  })
  .catch((e) => {
    console.error('Error:', e.message);
    process.exit(1);
  });
