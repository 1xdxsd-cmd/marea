'use strict';
const path = require('path');
const crypto = require('crypto');
const express = require('express');
const readline = require('readline');
const d = require('./db');
const { run, tokenize } = require('./cli');

const app = express();
app.disable('x-powered-by');
app.set('trust proxy', 1); // detrás de nginx/Caddy
// Skill de Alexa: el motor de audio corre aparte (alexa/audio-server.js en 127.0.0.1) y aquí
// solo se reenvía. Va antes de express.json() porque Amazon firma el cuerpo tal cual llega.
const alexaEngine = require('./alexa/engine');
app.use(alexaEngine.proxy);
// El respaldo en la nube puede pesar más (historial y playlists); el resto, poco.
const smallJson = express.json({ limit: '8kb' });
const backupJson = express.json({ limit: '4mb' });
app.use((req, res, next) => (req.path === '/v1/backup' ? backupJson : smallJson)(req, res, next));

// ---------- Utilidades ----------

// IP real de la persona. Detrás del Worker de Cloudflare req.ip es la misma para todos,
// así que se usa la cabecera que pone Cloudflare (CF-Connecting-IP).
const clientIp = (req) => String(req.get('cf-connecting-ip') || (req.get('x-forwarded-for') || '').split(',')[0] || req.ip || '').trim();

// Límite simple de intentos por IP y por grupo de rutas.
function rateLimit(name, max, windowMs) {
  const hits = new Map();
  setInterval(() => {
    const t = Date.now();
    for (const [ip, list] of hits) {
      const fresh = list.filter((x) => t - x < windowMs);
      if (fresh.length) hits.set(ip, fresh);
      else hits.delete(ip);
    }
  }, 5 * 60 * 1000).unref();
  return (req, res, next) => {
    const t = Date.now();
    const ip = clientIp(req);
    const list = (hits.get(ip) || []).filter((x) => t - x < windowMs);
    if (list.length >= max) {
      return res.status(429).json({ error: 'Demasiados intentos. Prueba en unos minutos.' });
    }
    list.push(t);
    hits.set(ip, list);
    next();
  };
}
const limitRedeem = rateLimit('redeem', 10, 15 * 60 * 1000);
const limitAuth = rateLimit('auth', 20, 15 * 60 * 1000);
// Vincular la cuenta de Marea con Alexa (OAuth) y decirle al motor si es Premium.
require('./alexa/oauth')(app, express, d, clientIp);

// Envuelve un handler y convierte errores con .status en respuestas JSON.
const handle = (fn) => async (req, res) => {
  try {
    await fn(req, res);
  } catch (e) {
    if (!e.status) console.error(e);
    res.status(e.status || 500).json({ error: e.status ? e.message : 'Error interno' });
  }
};

const bearer = (req) => {
  const header = req.get('authorization') || '';
  return header.startsWith('Bearer ') ? header.slice(7) : '';
};

const meResponse = (user) => {
  const subscription = d.subscriptionFor(user.id);
  if (subscription) subscription.details = d.familyDetailsFor(user.id);
  return { ok: true, user: d.publicUser(user), subscription };
};

const appUser = (req) => {
  const user = d.sessionUser(bearer(req), 'app');
  if (!user) throw d.httpError(401, 'Tu sesión se cerró. Vuelve a iniciar sesión.');
  return user;
};

app.get('/healthz', (_req, res) => res.json({ ok: true }));

// Versión más reciente del APK, para el aviso de actualización dentro de la app.
// Se detecta sola: el APK más nuevo que subas (a public/downloads, public o la carpeta principal)
// y su versionCode leído de adentro del archivo. config.js solo aporta las notas (y, si pones un
// versionCode mayor que 0, manda ese).
const apk = require('./apk');
const apkDirs = () => [
  process.env.MAREA_DOWNLOADS || path.join(__dirname, 'public', 'downloads'),
  path.join(__dirname, 'public'),
  __dirname,
];
app.get('/v1/app-version', (_req, res) => {
  try {
    let text = '';
    try {
      text = require('fs').readFileSync(path.join(__dirname, 'public', 'site', 'config.js'), 'utf8');
    } catch (_e) {}
    const pick = (key) => {
      const m = text.match(new RegExp('\\b' + key + '\\s*:\\s*(?:\'([^\']*)\'|"([^"]*)"|(\\d+))'));
      return m ? (m[1] ?? m[2] ?? m[3]) : null;
    };
    const newest = apk.newestApk(apkDirs());
    const configCode = Number(pick('versionCode') || 0);
    const versionCode = configCode > 0 ? configCode : newest ? newest.code : 0;
    res.setHeader('Cache-Control', 'no-cache');
    res.json({
      ok: true,
      // Desde la 71 (Marea sobre la base de Square) las versiones son 2.0.N.
      version: configCode > 0 ? pick('version') || '' : versionCode ? `${versionCode > 70 ? '2.0' : '1.0'}.${versionCode}` : '',
      versionCode,
      apkUrl: newest ? '/downloads/latest.apk' : pick('apkUrl') || '/downloads/marea.apk',
      notes: pick('notes') || '',
    });
  } catch (_e) {
    res.json({ ok: false });
  }
});

// /downloads/latest.apk (y /downloads/marea.apk si no existe tal cual): el APK más reciente.
app.get(['/downloads/latest.apk', '/downloads/marea.apk'], (req, res, next) => {
  const exact = path.join(process.env.MAREA_DOWNLOADS || path.join(__dirname, 'public', 'downloads'), 'marea.apk');
  if (req.path.endsWith('/marea.apk') && require('fs').existsSync(exact)) return next();
  const newest = apk.newestApk(apkDirs());
  if (!newest) return next();
  res.setHeader('Content-Type', 'application/vnd.android.package-archive');
  res.setHeader('Content-Disposition', 'attachment; filename="marea.apk"');
  res.setHeader('Cache-Control', 'no-cache');
  res.sendFile(newest.file);
});

// Planes disponibles con precio (los muestra la app en el plan gratis).
// ---------- Respaldo en la nube (por cuenta) ----------

app.get(
  '/v1/backup',
  handle(async (req, res) => {
    const user = appUser(req);
    const backup = d.getBackup(user.id);
    res.setHeader('Cache-Control', 'no-store');
    if (!backup) return res.json({ ok: true, data: null, updatedAt: 0 });
    let data = null;
    try { data = JSON.parse(backup.data); } catch (_e) { data = null; }
    res.json({ ok: true, data, updatedAt: backup.updatedAt });
  })
);

app.put(
  '/v1/backup',
  handle(async (req, res) => {
    const user = appUser(req);
    const data = req.body && req.body.data;
    if (!data || typeof data !== 'object' || data.app !== 'Marea') {
      throw d.httpError(400, 'Respaldo no válido.');
    }
    const updatedAt = d.saveBackup(user.id, data);
    res.json({ ok: true, updatedAt });
  })
);

// ---------- Comentarios desde la app ----------

app.post(
  '/v1/feedback',
  handle(async (req, res) => {
    const user = appUser(req);
    const { kind, message, appVersion, device } = req.body || {};
    d.addFeedback(user.id, kind, message, appVersion, device);
    res.json({ ok: true });
  })
);

app.get('/v1/plans', (_req, res) => res.json({ ok: true, plans: d.publicPlans() }));

// ---------- API de la app ----------

app.post(
  '/v1/auth/register',
  limitAuth,
  handle(async (req, res) => {
    const { email, password, name, deviceId, deviceName, legacyToken } = req.body || {};
    const user = await d.registerUser({ email, password, name });
    d.claimLegacyMember(user.id, legacyToken);
    d.claimEmailInvite(user);
    const token = d.createSession(user.id, 'app', { deviceId, deviceName });
    res.json({ ...meResponse(user), token });
  })
);

app.post(
  '/v1/auth/login',
  limitAuth,
  handle(async (req, res) => {
    const { email, password, deviceId, deviceName, legacyToken } = req.body || {};
    const user = await d.authenticate(email, password);
    d.claimLegacyMember(user.id, legacyToken);
    d.claimEmailInvite(user);
    const token = d.createSession(user.id, 'app', { deviceId, deviceName });
    res.json({ ...meResponse(user), token });
  })
);

app.post(
  '/v1/auth/logout',
  handle(async (req, res) => {
    const token = bearer(req);
    if (token) d.deleteSession(token);
    res.json({ ok: true });
  })
);

app.get(
  '/v1/me',
  handle(async (req, res) => {
    const token = bearer(req);
    const user = d.sessionUser(token, 'app');
    if (user) return res.json(meResponse(user));

    // Versiones anteriores de la app (entraban solo con código).
    const member = d.verifyToken(token);
    if (member) {
      return res.json({
        ok: true,
        plan: member.plan,
        planLabel: d.PLANS[member.plan]?.label ?? member.plan,
        family: member.family,
        label: member.label,
      });
    }
    res.status(401).json({ error: 'Tu sesión se cerró. Vuelve a iniciar sesión.' });
  })
);

app.post(
  '/v1/subscription/redeem',
  limitRedeem,
  handle(async (req, res) => {
    const user = d.sessionUser(bearer(req), 'app');
    if (!user) return res.status(401).json({ error: 'Tu sesión se cerró. Vuelve a iniciar sesión.' });
    const { code, deviceId, deviceName } = req.body || {};
    d.redeemForUser(user.id, code, { deviceId, deviceName });
    res.json(meResponse(user));
  })
);

// Dúo / Familiar: el dueño del plan suma o quita personas por correo.
app.post(
  '/v1/family/members',
  limitRedeem,
  handle(async (req, res) => {
    const user = appUser(req);
    const r = d.addFamilyEmail(user.id, (req.body || {}).email);
    res.json({ ...meResponse(user), added: r.added });
  })
);

app.delete(
  '/v1/family/members/:id',
  handle(async (req, res) => {
    const user = appUser(req);
    d.removeFamilyMember(user.id, Number(req.params.id));
    res.json(meResponse(user));
  })
);

app.delete(
  '/v1/family/pending/:id',
  handle(async (req, res) => {
    const user = appUser(req);
    d.removeFamilyEmail(user.id, Number(req.params.id));
    res.json(meResponse(user));
  })
);

// Un solo dispositivo reproduciendo a la vez por cuenta.
app.post(
  '/v1/playback/heartbeat',
  handle(async (req, res) => {
    const user = appUser(req);
    const { deviceId, claim } = req.body || {};
    res.json(d.playbackHeartbeat(user.id, deviceId, !!claim));
  })
);

// Canje sin cuenta: lo usan las versiones anteriores de la app.
app.post(
  '/v1/redeem',
  limitRedeem,
  handle(async (req, res) => {
    const { code, deviceId, deviceName } = req.body || {};
    const r = d.redeem({ code, deviceId, deviceName });
    res.json({
      ok: true,
      token: r.token,
      plan: r.plan,
      planLabel: d.PLANS[r.plan].label,
      family: r.family,
      label: r.label,
    });
  })
);

// ---------- Web de administración ----------

const ADMIN_COOKIE = 'marea_admin';
const ADMIN_TTL_MS = 7 * 24 * 60 * 60 * 1000;

// Código de un solo uso para crear el primer administrador desde la web.
let setupCode = null;
function ensureSetupCode() {
  if (d.adminCount() > 0) {
    setupCode = null;
    return null;
  }
  if (!setupCode) setupCode = crypto.randomInt(100000, 1000000).toString();
  return setupCode;
}

function readCookie(req, name) {
  const raw = req.get('cookie') || '';
  for (const part of raw.split(';')) {
    const [k, ...v] = part.trim().split('=');
    if (k === name) return decodeURIComponent(v.join('='));
  }
  return '';
}

function setAdminCookie(req, res, token, maxAgeMs) {
  const attrs = [
    `${ADMIN_COOKIE}=${encodeURIComponent(token)}`,
    'Path=/admin',
    'HttpOnly',
    'SameSite=Strict',
    `Max-Age=${Math.floor(maxAgeMs / 1000)}`,
  ];
  if (req.secure) attrs.push('Secure');
  res.setHeader('Set-Cookie', attrs.join('; '));
}

const admin = express.Router();

// Las peticiones que cambian algo deben venir de la propia web (protección CSRF).
admin.use((req, res, next) => {
  res.setHeader('Cache-Control', 'no-store');
  if (req.method !== 'GET' && req.get('x-marea-admin') !== '1') {
    return res.status(403).json({ error: 'Petición no permitida' });
  }
  next();
});

function requireAdmin(req, res, next) {
  const user = d.sessionUser(readCookie(req, ADMIN_COOKIE), 'admin');
  if (!user || !user.is_admin) return res.status(401).json({ error: 'Inicia sesión' });
  req.user = user;
  next();
}

admin.get(
  '/session',
  handle(async (req, res) => {
    const user = d.sessionUser(readCookie(req, ADMIN_COOKIE), 'admin');
    res.json({
      user: user && user.is_admin ? d.publicUser(user) : null,
      setupNeeded: !!ensureSetupCode(),
    });
  })
);

admin.post(
  '/login',
  limitAuth,
  handle(async (req, res) => {
    const { email, password } = req.body || {};
    const user = await d.authenticate(email, password);
    if (!user.is_admin) throw d.httpError(403, 'Esta cuenta no es de administrador');
    const token = d.createSession(user.id, 'admin', { ttlMs: ADMIN_TTL_MS, deviceName: req.get('user-agent') });
    setAdminCookie(req, res, token, ADMIN_TTL_MS);
    res.json({ ok: true, user: d.publicUser(user) });
  })
);

admin.post(
  '/setup',
  limitAuth,
  handle(async (req, res) => {
    const expected = ensureSetupCode();
    if (!expected) throw d.httpError(409, 'Ya hay un administrador. Inicia sesión.');
    const { code, email, name, password } = req.body || {};
    const given = Buffer.from(String(code || '').trim());
    const want = Buffer.from(expected);
    if (given.length !== want.length || !crypto.timingSafeEqual(given, want)) {
      throw d.httpError(403, 'Código de configuración incorrecto (míralo en la consola del servidor)');
    }
    // Si la cuenta ya existe (creada en la app) se usa esa, con su contraseña.
    let user;
    try {
      user = await d.registerUser({ email, password, name: name || email });
    } catch (e) {
      if (e.status !== 409) throw e;
      user = await d.authenticate(email, password);
    }
    d.setAdmin(user.email, true);
    setupCode = null;
    const token = d.createSession(user.id, 'admin', { ttlMs: ADMIN_TTL_MS, deviceName: req.get('user-agent') });
    setAdminCookie(req, res, token, ADMIN_TTL_MS);
    console.log(`Administrador creado: ${user.email}`);
    res.json({ ok: true, user: d.publicUser({ ...user, is_admin: 1 }) });
  })
);

admin.post(
  '/logout',
  handle(async (req, res) => {
    const token = readCookie(req, ADMIN_COOKIE);
    if (token) d.deleteSession(token);
    setAdminCookie(req, res, '', 0);
    res.json({ ok: true });
  })
);

admin.get(
  '/state',
  requireAdmin,
  handle(async (_req, res) => {
    res.json({
      plans: d.publicPlans(),
      families: d.listAll(),
      users: d.listUsers(),
    });
  })
);

admin.post(
  '/families',
  requireAdmin,
  handle(async (req, res) => {
    const { name, plan, days } = req.body || {};
    const id = d.createFamily(name, plan, days === undefined ? undefined : Number(days) || null);
    res.json({ ok: true, id });
  })
);

admin.patch(
  '/families/:id',
  requireAdmin,
  handle(async (req, res) => {
    const id = Number(req.params.id);
    const { plan, active, expiresAt, renewDays } = req.body || {};
    if (plan !== undefined) d.setPlan(id, plan);
    if (active !== undefined) d.setFamilyActive(id, !!active);
    if (expiresAt !== undefined) d.setExpiry(id, expiresAt);
    if (renewDays !== undefined) d.renewFamily(id, Number(renewDays));
    res.json({ ok: true });
  })
);

admin.post(
  '/families/:id/invites',
  requireAdmin,
  handle(async (req, res) => {
    const { label, days } = req.body || {};
    const code = d.createInvite(Number(req.params.id), label, days ?? 7);
    res.json({ ok: true, code });
  })
);

admin.delete(
  '/email-invites/:id',
  requireAdmin,
  handle(async (req, res) => {
    if (!d.deleteEmailInvite(Number(req.params.id))) throw d.httpError(404, 'Invitación no encontrada');
    res.json({ ok: true });
  })
);

admin.delete(
  '/invites/:code',
  requireAdmin,
  handle(async (req, res) => {
    if (!d.deleteInvite(req.params.code)) throw d.httpError(404, 'Invitación no encontrada');
    res.json({ ok: true });
  })
);

admin.post(
  '/members/:id/revoke',
  requireAdmin,
  handle(async (req, res) => {
    if (!d.revokeMember(Number(req.params.id))) throw d.httpError(404, 'Miembro no encontrado');
    res.json({ ok: true });
  })
);

admin.get(
  '/feedback',
  requireAdmin,
  handle(async (_req, res) => res.json({ ok: true, feedback: d.listFeedback() }))
);

admin.post(
  '/feedback/:id/read',
  requireAdmin,
  handle(async (req, res) => {
    d.markFeedbackRead(Number(req.params.id));
    res.json({ ok: true });
  })
);

app.use('/admin/api', admin);
const adminDir = path.join(__dirname, 'public', 'admin');
function adminHeaders(res) {
  res.setHeader('X-Frame-Options', 'DENY');
  res.setHeader(
    'Content-Security-Policy',
    "default-src 'self'; style-src 'self' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; img-src 'self' data:; frame-ancestors 'none'"
  );
}
// "/admin" y "/admin/" muestran el panel directamente, sin redirección (algunos proxys la rompen).
app.get(['/admin', '/admin/'], (_req, res) => {
  adminHeaders(res);
  res.sendFile(path.join(adminDir, 'index.html'));
});
app.use(
  '/admin',
  express.static(adminDir, {
    redirect: false,
    setHeaders: (res) => {
      res.setHeader('X-Frame-Options', 'DENY');
      res.setHeader(
        'Content-Security-Policy',
        "default-src 'self'; style-src 'self' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; img-src 'self' data:; frame-ancestors 'none'"
      );
    },
  })
);
// ---------- Web pública ----------

// APK y otros archivos para descargar: sube marea.apk a public/downloads/ (o define MAREA_DOWNLOADS).
const downloadsDir = process.env.MAREA_DOWNLOADS || path.join(__dirname, 'public', 'downloads');
app.use(
  '/downloads',
  express.static(downloadsDir, {
    dotfiles: 'ignore',
    index: false,
    setHeaders: (res, filePath) => {
      if (filePath.endsWith('.apk')) {
        res.setHeader('Content-Type', 'application/vnd.android.package-archive');
        res.setHeader('Content-Disposition', `attachment; filename="${path.basename(filePath)}"`);
      }
      res.setHeader('Cache-Control', 'no-cache');
    },
  })
);

// Landing de Marea en la raíz del dominio.
app.use(
  '/',
  express.static(path.join(__dirname, 'public', 'site'), {
    setHeaders: (res) => {
      res.setHeader('X-Frame-Options', 'DENY');
      res.setHeader('X-Content-Type-Options', 'nosniff');
      res.setHeader(
        'Content-Security-Policy',
        "default-src 'self'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; img-src 'self' data:; frame-ancestors 'none'"
      );
    },
  })
);

// ---------- Arranque ----------

// Pterodactyl define SERVER_PORT y necesita escuchar en 0.0.0.0.
const port = Number(process.env.SERVER_PORT || process.env.PORT || 1753);
const host = process.env.HOST || (process.env.SERVER_PORT ? '0.0.0.0' : '127.0.0.1');
if (!require('fs').existsSync(path.join(adminDir, 'index.html'))) {
  console.error(`AVISO: falta ${path.join(adminDir, 'index.html')}. Sube la carpeta public/ completa junto a server.js.`);
}
app.listen(port, host, () => {
  alexaEngine.start(port);
  console.log(`Servidor de acceso de Marea en http://${host}:${port}`);
  console.log(`Web de administración: /admin`);
  const code = ensureSetupCode();
  if (code) {
    console.log(`Todavía no hay administrador. Abre /admin y usa este código de configuración: ${code}`);
  }
  console.log('Escribe "help" en esta consola para ver los comandos de administración.');
});

// La consola sigue funcionando: invite 1 "Mamá", list, revoke 2...
const rl = readline.createInterface({ input: process.stdin });
rl.on('line', (line) => {
  const parts = tokenize(line.trim());
  if (!parts.length) return;
  if (parts[0] === 'admin:setup') {
    const code = ensureSetupCode();
    console.log(code ? `Código de configuración: ${code}` : 'Ya hay un administrador.');
    return;
  }
  try {
    run(parts[0], parts.slice(1), console.log);
  } catch (e) {
    console.log('Error:', e.message);
  }
});
