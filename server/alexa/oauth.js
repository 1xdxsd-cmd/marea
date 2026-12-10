// Vinculación de cuentas Marea ↔ Alexa (OAuth 2.0, "Auth Code Grant").
//
// En la app Alexa, al activar la skill, la persona entra con su correo y contraseña de Marea en
// /alexa/oauth/authorize. Amazon cambia el código por un token en /alexa/oauth/token y desde
// entonces cada petición de la skill trae ese token: el motor de audio pregunta
// /alexa/oauth/me para saber si la cuenta es Premium (sin anuncios) o Free.
//
// Configuración (alexa/marea.env o variables del servidor):
//   ALEXA_CLIENT_ID      el "Your Client ID" que pongas en la consola de Alexa → Account Linking
//   ALEXA_CLIENT_SECRET  el "Your Secret" (invéntalo largo y pégalo igual en los dos lados)
'use strict';
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

// Lee alexa/marea.env (el servidor de cuentas no lo carga por su cuenta).
function envFile() {
  const out = {};
  try {
    for (const line of fs.readFileSync(path.join(__dirname, 'marea.env'), 'utf8').split(/\r?\n/)) {
      const m = /^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*?)\s*$/.exec(line);
      if (m && !line.trim().startsWith('#')) out[m[1]] = m[2].replace(/^(["'])(.*)\1$/, '$2');
    }
  } catch (_e) {}
  return out;
}
const conf = (k) => process.env[k] || envFile()[k] || '';

// Solo Amazon puede recibir el código (las tres regiones de Alexa).
const REDIRECT_OK = /^https:\/\/(pitangui\.amazon\.com|layla\.amazon\.com|alexa\.amazon\.co\.jp)\/api\/skill\/link\/[A-Za-z0-9]+$/;
const CODE_TTL = 5 * 60 * 1000;
const ACCESS_TTL = 30 * 24 * 60 * 60 * 1000; // 30 días; Amazon lo renueva solo con el refresh token
const codes = new Map(); // código → { userId, redirectUri, exp }

const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const safeEq = (a, b) => { const A = Buffer.from(String(a)), B = Buffer.from(String(b)); return A.length === B.length && crypto.timingSafeEqual(A, B); };

function page(params, error) {
  const hidden = ['client_id', 'redirect_uri', 'state', 'response_type', 'scope']
    .map((k) => `<input type="hidden" name="${k}" value="${esc(params[k])}">`).join('');
  return `<!doctype html><html lang="es"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Vincular Marea con Alexa</title>
<style>
  *{box-sizing:border-box} body{margin:0;min-height:100vh;display:grid;place-items:center;font:16px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;background:radial-gradient(120% 90% at 50% 0%,#12406b 0%,#0b1720 60%);color:#eaf6ff;padding:24px}
  main{width:100%;max-width:380px;background:rgba(255,255,255,.07);border:1px solid rgba(255,255,255,.14);border-radius:24px;padding:28px 24px;backdrop-filter:blur(18px)}
  h1{margin:0 0 4px;font-size:24px} p{margin:0 0 20px;color:#b9d7ec;font-size:15px}
  label{display:block;font-size:14px;color:#b9d7ec;margin:14px 0 6px}
  input[type=email],input[type=password]{width:100%;height:48px;border-radius:14px;border:1px solid rgba(255,255,255,.2);background:rgba(0,0,0,.25);color:#fff;padding:0 14px;font-size:16px}
  input:focus{outline:2px solid #5cd6ff;outline-offset:1px}
  button{margin-top:22px;width:100%;height:50px;border:0;border-radius:999px;background:#1e90f0;color:#fff;font-size:17px;font-weight:600;cursor:pointer}
  button:active{transform:scale(.98)} .err{background:rgba(255,80,80,.15);border:1px solid rgba(255,120,120,.4);color:#ffd0d0;border-radius:12px;padding:10px 12px;font-size:14px;margin-bottom:6px}
  small{display:block;margin-top:18px;color:#8fb3cc;font-size:13px;text-align:center}
</style></head><body><main>
<h1>Marea Music</h1>
<p>Entra con tu cuenta de Marea para usarla en Alexa. Si tienes Premium, en Alexa tampoco escucharás anuncios.</p>
${error ? `<div class="err" role="alert">${esc(error)}</div>` : ''}
<form method="post" autocomplete="on">${hidden}
  <label for="email">Correo</label><input id="email" name="email" type="email" required autocomplete="email" value="${esc(params.email)}">
  <label for="password">Contraseña</label><input id="password" name="password" type="password" required autocomplete="current-password">
  <button type="submit">Vincular cuenta</button>
</form>
<small>¿No tienes cuenta? Créala en la app de Marea.</small>
</main></body></html>`;
}

module.exports = function mountAlexaOAuth(app, express, d, clientIp) {
  // Solo cuentan los intentos con contraseña equivocada, por persona (IP real) y correo.
  const fails = new Map();
  const failKey = (req, email) => clientIp(req) + '|' + String(email || '').trim().toLowerCase();
  const tooMany = (key) => (fails.get(key) || []).filter((t) => Date.now() - t < 15 * 60e3).length >= 10;
  const addFail = (key) => fails.set(key, (fails.get(key) || []).filter((t) => Date.now() - t < 15 * 60e3).concat(Date.now()));
  const form = express.urlencoded({ extended: false, limit: '8kb' });

  function checkClient(params) {
    const id = conf('ALEXA_CLIENT_ID');
    if (!id) throw d.httpError(503, 'La vinculación con Alexa no está configurada (falta ALEXA_CLIENT_ID).');
    if (!safeEq(params.client_id || '', id)) throw d.httpError(400, 'Cliente desconocido.');
    if (!REDIRECT_OK.test(params.redirect_uri || '')) throw d.httpError(400, 'Dirección de regreso no válida.');
    if ((params.response_type || 'code') !== 'code') throw d.httpError(400, 'Tipo de respuesta no soportado.');
  }
  const htmlHeaders = (res) => {
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('X-Frame-Options', 'DENY');
    res.setHeader('Content-Security-Policy', "default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https://pitangui.amazon.com https://layla.amazon.com https://alexa.amazon.co.jp; frame-ancestors 'none'");
  };

  app.get('/alexa/oauth/authorize', (req, res) => {
    htmlHeaders(res);
    try { checkClient(req.query); } catch (e) { return res.status(e.status || 400).type('text/plain').send(e.message); }
    res.type('html').send(page(req.query));
  });

  app.post('/alexa/oauth/authorize', form, async (req, res) => {
    htmlHeaders(res);
    const p = req.body || {};
    try { checkClient(p); } catch (e) { return res.status(e.status || 400).type('text/plain').send(e.message); }
    const key = failKey(req, p.email);
    if (tooMany(key)) return res.status(200).type('html').send(page(p, 'Demasiados intentos con contraseña equivocada. Espera 15 minutos.'));
    let user;
    try { user = await d.authenticate(p.email, p.password); }
    catch (e) {
      addFail(key);
      console.log('[alexa] vinculación: contraseña o correo incorrecto');
      return res.status(200).type('html').send(page(p, e.status ? e.message : 'No se pudo iniciar sesión.'));
    }
    fails.delete(key);
    const code = crypto.randomBytes(24).toString('base64url');
    codes.set(code, { userId: user.id, redirectUri: p.redirect_uri, exp: Date.now() + CODE_TTL });
    for (const [k, v] of codes) if (v.exp < Date.now()) codes.delete(k);
    const back = new URL(p.redirect_uri);
    back.searchParams.set('code', code);
    if (p.state) back.searchParams.set('state', p.state);
    console.log('[alexa] inicio de sesión para vincular: usuario ' + user.id + ' (falta que Amazon pida el token)');
    res.redirect(302, back.toString());
  });

  // Amazon cambia el código (o el refresh token) por tokens. Cliente por HTTP Basic o en el cuerpo.
  app.post('/alexa/oauth/token', form, (req, res) => {
    res.setHeader('Cache-Control', 'no-store');
    const fail = (status, error, desc) => {
      console.log('[alexa] token rechazado (' + ((req.body || {}).grant_type || '?') + '): ' + error + ' — ' + desc);
      return res.status(status).json({ error, error_description: desc });
    };
    let id = (req.body || {}).client_id || '', secret = (req.body || {}).client_secret || '';
    const basic = /^Basic (.+)$/.exec(req.get('authorization') || '');
    if (basic) {
      const raw = Buffer.from(basic[1], 'base64').toString('utf8');
      const i = raw.indexOf(':');
      id = decodeURIComponent(raw.slice(0, i)); secret = decodeURIComponent(raw.slice(i + 1));
    }
    const cid = conf('ALEXA_CLIENT_ID'), csec = conf('ALEXA_CLIENT_SECRET');
    if (!cid || !csec || !safeEq(id, cid) || !safeEq(secret, csec)) return fail(401, 'invalid_client', 'Cliente o secreto incorrectos.');

    const b = req.body || {};
    let userId = null;
    if (b.grant_type === 'authorization_code') {
      const c = codes.get(b.code || '');
      codes.delete(b.code || '');
      if (!c || c.exp < Date.now()) return fail(400, 'invalid_grant', 'El código venció o ya se usó.');
      if (b.redirect_uri && b.redirect_uri !== c.redirectUri) return fail(400, 'invalid_grant', 'redirect_uri distinto.');
      userId = c.userId;
    } else if (b.grant_type === 'refresh_token') {
      const u = d.sessionUser(b.refresh_token || '', 'alexa_refresh');
      if (!u) return fail(400, 'invalid_grant', 'Vuelve a vincular la cuenta.');
      userId = u.id;
    } else {
      return fail(400, 'unsupported_grant_type', 'Solo authorization_code y refresh_token.');
    }
    const access = d.createSession(userId, 'alexa', { deviceName: 'Alexa', ttlMs: ACCESS_TTL });
    const refresh = b.grant_type === 'refresh_token' ? b.refresh_token : d.createSession(userId, 'alexa_refresh', { deviceName: 'Alexa' });
    console.log('[alexa] token entregado a Amazon (' + b.grant_type + '): usuario ' + userId);
    res.json({ access_token: access, token_type: 'Bearer', expires_in: Math.floor(ACCESS_TTL / 1000), refresh_token: refresh });
  });

  // Política de privacidad (Amazon la pide para skills con vinculación de cuentas).
  app.get(['/privacidad', '/privacy'], (_req, res) => {
    res.setHeader('Cache-Control', 'public, max-age=3600');
    res.setHeader('Content-Security-Policy', "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; frame-ancestors 'none'");
    res.sendFile(path.join(__dirname, 'privacidad.html'));
  });

  // Para el motor de audio (127.0.0.1): ¿quién es y si tiene Premium activo?
  app.get('/alexa/oauth/me', (req, res) => {
    res.setHeader('Cache-Control', 'no-store');
    const m = /^Bearer (.+)$/.exec(req.get('authorization') || '');
    const user = m && d.sessionUser(m[1], 'alexa');
    if (!user) return res.status(401).json({ ok: false });
    const sub = d.subscriptionFor(user.id);
    res.json({ ok: true, name: user.name, premium: !!(sub && sub.active), plan: sub ? sub.planLabel : 'Free' });
  });
};
