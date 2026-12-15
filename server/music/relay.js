'use strict';
// "Marea Casa": una PC en tu casa se conecta a este servidor (WebSocket en /v1/relay) y le hace de
// puente hacia YouTube. Así el audio sale desde una IP de casa, que YouTube no bloquea, sin abrir
// puertos en el router. La PC solo acepta pedir cosas a YouTube/Google (lo revisa ella misma).
//
// Protocolo (varias peticiones a la vez por la misma conexión):
//   servidor → casa (texto):  {t:'req', id, url, method, headers, body?(base64)}  ·  {t:'cancel', id}
//   casa → servidor (texto):  {t:'head', id, status, headers}  ·  {t:'end', id}  ·  {t:'err', id, msg}
//   casa → servidor (binario): 4 bytes con el id + pedazo de la respuesta

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { WebSocketServer } = require('ws');

const keyFile = path.join(path.dirname(process.env.MAREA_DB || path.join(__dirname, '..', 'marea.db')), 'marea-casa.key');

function relayKey() {
  if (process.env.MAREA_RELAY_KEY) return process.env.MAREA_RELAY_KEY.trim();
  try {
    const k = fs.readFileSync(keyFile, 'utf8').trim();
    if (k) return k;
  } catch (_e) {
    /* primera vez */
  }
  const k = crypto.randomBytes(18).toString('base64url');
  try {
    fs.writeFileSync(keyFile, k, { mode: 0o600 });
  } catch (_e) {
    /* sin disco: dura lo que dure el proceso */
  }
  return k;
}

let socket = null; // la PC conectada (una a la vez)
let connectedAt = 0;
let seq = 0;
const pending = new Map(); // id -> { controller, resolveHead, rejectHead, headDone }

function connected() {
  return !!socket && socket.readyState === 1;
}

function failAll(err) {
  for (const p of pending.values()) {
    if (!p.headDone) p.rejectHead(err);
    else {
      try {
        p.controller.error(err);
      } catch (_e) {
        /* ya cerrado */
      }
    }
  }
  pending.clear();
}

function attach(server) {
  const key = relayKey();
  console.log(`Clave de Marea Casa (para la PC de tu casa): ${key}`);
  const wss = new WebSocketServer({ noServer: true, maxPayload: 8 * 1024 * 1024 });

  server.on('upgrade', (req, sock, head) => {
    const url = new URL(req.url, 'http://x');
    if (url.pathname !== '/v1/relay') return;
    const given = String(req.headers['x-marea-key'] || url.searchParams.get('key') || '');
    const ok = given.length === key.length && crypto.timingSafeEqual(Buffer.from(given), Buffer.from(key));
    if (!ok) {
      sock.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n');
      return sock.destroy();
    }
    wss.handleUpgrade(req, sock, head, (ws) => {
      if (socket) {
        try {
          socket.close(4000, 'Otra PC tomó el lugar');
        } catch (_e) {
          /* nada */
        }
      }
      socket = ws;
      connectedAt = Date.now();
      console.log('[Marea Casa] PC conectada: el audio sale por la IP de tu casa.');
      let alive = true;
      ws.on('pong', () => {
        alive = true;
      });
      const ping = setInterval(() => {
        if (!alive) return ws.terminate();
        alive = false;
        try {
          ws.ping();
        } catch (_e) {
          /* nada */
        }
      }, 20000);
      ws.on('message', (data, isBinary) => onMessage(data, isBinary));
      ws.on('close', () => {
        clearInterval(ping);
        if (socket === ws) {
          socket = null;
          console.log('[Marea Casa] PC desconectada.');
          failAll(new Error('Marea Casa se desconectó'));
        }
      });
      ws.on('error', () => {});
    });
  });
}

function onMessage(data, isBinary) {
  if (isBinary) {
    const buf = Buffer.isBuffer(data) ? data : Buffer.from(data);
    if (buf.length < 4) return;
    const p = pending.get(buf.readUInt32BE(0));
    if (p && p.headDone) {
      try {
        p.controller.enqueue(new Uint8Array(buf.subarray(4)));
      } catch (_e) {
        /* cancelado */
      }
    }
    return;
  }
  let m;
  try {
    m = JSON.parse(String(data));
  } catch (_e) {
    return;
  }
  const p = pending.get(m.id);
  if (!p) return;
  if (m.t === 'head') {
    p.headDone = true;
    p.resolveHead(m);
  } else if (m.t === 'end') {
    pending.delete(m.id);
    try {
      p.controller.close();
    } catch (_e) {
      /* nada */
    }
  } else if (m.t === 'err') {
    pending.delete(m.id);
    const err = new Error(m.msg || 'Error en Marea Casa');
    if (!p.headDone) p.rejectHead(err);
    else {
      try {
        p.controller.error(err);
      } catch (_e) {
        /* nada */
      }
    }
  }
}

/** fetch() que sale por la PC de casa. Devuelve un Response normal. */
async function relayFetch(input, init = {}) {
  if (!connected()) throw new Error('Marea Casa no está conectada');
  let url = input;
  let method = init.method || 'GET';
  let headers = init.headers;
  let body = init.body;
  if (input && typeof input === 'object' && !(input instanceof URL) && 'url' in input) {
    url = input.url;
    method = init.method || input.method || 'GET';
    headers = init.headers || input.headers;
    if (body == null && method !== 'GET' && method !== 'HEAD') body = await input.arrayBuffer();
  }
  const h = {};
  new Headers(headers || {}).forEach((v, k) => {
    h[k] = v;
  });
  let b64;
  if (body != null) {
    if (typeof body === 'string') b64 = Buffer.from(body).toString('base64');
    else if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) b64 = Buffer.from(body.buffer ? body.buffer.slice(body.byteOffset, body.byteOffset + body.byteLength) : body).toString('base64');
    else if (body instanceof URLSearchParams) b64 = Buffer.from(body.toString()).toString('base64');
    else b64 = Buffer.from(await new Response(body).arrayBuffer()).toString('base64');
  }

  const id = (seq = (seq + 1) % 0xffffffff);
  let controller;
  const stream = new ReadableStream({
    start(c) {
      controller = c;
    },
    cancel() {
      pending.delete(id);
      try {
        socket?.send(JSON.stringify({ t: 'cancel', id }));
      } catch (_e) {
        /* nada */
      }
    },
  });
  const head = new Promise((resolveHead, rejectHead) => {
    pending.set(id, { controller, resolveHead, rejectHead, headDone: false });
  });
  const signal = init.signal;
  if (signal) {
    const onAbort = () => {
      const p = pending.get(id);
      pending.delete(id);
      try {
        socket?.send(JSON.stringify({ t: 'cancel', id }));
      } catch (_e) {
        /* nada */
      }
      const err = Object.assign(new Error('Cancelado'), { name: 'AbortError' });
      if (p && !p.headDone) p.rejectHead(err);
      else if (p) {
        try {
          p.controller.error(err);
        } catch (_e) {
          /* nada */
        }
      }
    };
    if (signal.aborted) onAbort();
    else signal.addEventListener('abort', onAbort, { once: true });
  }
  socket.send(JSON.stringify({ t: 'req', id, url: String(url), method, headers: h, body: b64 }));
  const timer = setTimeout(() => {
    const p = pending.get(id);
    if (p && !p.headDone) {
      pending.delete(id);
      p.rejectHead(new Error('Marea Casa tardó demasiado'));
    }
  }, 20000);
  const m = await head.finally(() => clearTimeout(timer));
  const noBody = method === 'HEAD' || m.status === 204 || m.status === 304;
  return new Response(noBody ? null : stream, { status: m.status, headers: m.headers || {} });
}

function status() {
  return { connected: connected(), since: connected() ? new Date(connectedAt).toISOString() : null };
}

module.exports = { attach, relayFetch, connected, status };
