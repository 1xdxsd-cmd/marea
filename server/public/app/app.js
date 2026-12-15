/* Marea web: la app para iPhone y cualquier navegador.
   Sin dependencias ni compilación: el servidor de Marea la sirve tal cual desde /app. */
'use strict';
(() => {
  // ================= Utilidades =================
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const esc = (s) =>
    String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
  const icon = (id) => `<svg><use href="#i-${id}"/></svg>`;
  const fmt = (s) => {
    s = Math.max(0, Math.floor(s || 0));
    return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
  };
  const norm = (s) =>
    String(s || '')
      .toLowerCase()
      .normalize('NFD')
      .replace(/[̀-ͯ]/g, '')
      .replace(/[^a-z0-9]+/g, ' ')
      .trim();
  const debounce = (fn, ms) => {
    let t;
    return (...a) => {
      clearTimeout(t);
      t = setTimeout(() => fn(...a), ms);
    };
  };
  const isIOS = /iP(hone|ad|od)/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  const standalone = window.navigator.standalone === true || matchMedia('(display-mode: standalone)').matches;
  const haptic = () => navigator.vibrate?.(8);
  const plural = (n, one, many) => `${n} ${n === 1 ? one : many}`;

  const store = {
    get(k, d) {
      try {
        const v = JSON.parse(localStorage.getItem('marea:' + k));
        return v ?? d;
      } catch (_e) {
        return d;
      }
    },
    set(k, v) {
      try {
        localStorage.setItem('marea:' + k, JSON.stringify(v));
      } catch (_e) {
        /* sin espacio */
      }
    },
    del(k) {
      localStorage.removeItem('marea:' + k);
    },
  };

  let toastTimer;
  function toast(msg) {
    const t = $('#toast');
    t.textContent = msg;
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), 2400);
  }

  // ================= Estado =================
  const LIKED = 'Me gusta';
  let session = store.get('session', null); // { token, user, subscription }
  let streamKey = store.get('streamKey', null); // { key, expiresAt }
  let library = store.get('library', null) || { playlists: [] };
  let history = store.get('history', []);
  let tombstones = store.get('tombstones', {}); // { "me gusta": [ids quitados] }
  let remotePrefs = store.get('remotePrefs', {}); // ajustes de la app Android: se respetan al subir
  const settings = Object.assign({ radioPeriod: 'week', hideInstall: false, recent: [] }, store.get('settings', {}));
  const saveSettings = () => store.set('settings', settings);

  function playlistByName(name) {
    return library.playlists.find((p) => p.name.trim().toLowerCase() === name.trim().toLowerCase());
  }
  function ensureLiked() {
    let p = playlistByName(LIKED);
    if (!p) {
      p = { name: LIKED, cover: '', source: '', createdAt: Date.now(), tracks: [] };
      library.playlists.unshift(p);
    }
    return p;
  }
  ensureLiked();
  const saveLibrary = () => {
    store.set('library', library);
    store.set('tombstones', tombstones);
    schedulePush();
  };

  // Formato de canción igual al respaldo de la app Android (BackupManager.kt).
  const toBackup = (t) => ({
    id: t.id,
    title: t.title,
    cleanTitle: t.title,
    artist: t.artist,
    album: t.album || '',
    year: '',
    duration: t.duration || 0,
    thumb: t.thumb || '',
    cover: t.thumb || '',
    source: t.id ? `https://www.youtube.com/watch?v=${t.id}` : '',
  });
  const fromBackup = (o) => ({
    id: o.id,
    title: o.cleanTitle || o.title,
    artist: o.artist || '',
    album: o.album || '',
    duration: Number(o.duration) || 0,
    thumb: o.cover || o.thumb || (o.id ? `https://i.ytimg.com/vi/${o.id}/hqdefault.jpg` : ''),
  });
  const key = (t) => t.id || `${norm(t.artist)}|${norm(t.title)}`;

  // ================= API =================
  async function api(path, { method = 'GET', body, auth = true } = {}) {
    const headers = { Accept: 'application/json' };
    if (body) headers['Content-Type'] = 'application/json';
    if (auth && session?.token) headers.Authorization = `Bearer ${session.token}`;
    let r;
    try {
      r = await fetch(path, { method, headers, body: body ? JSON.stringify(body) : undefined });
    } catch (_e) {
      throw new Error('Sin conexión. Revisa tu internet.');
    }
    const data = await r.json().catch(() => ({}));
    if (r.status === 401 && auth && session) {
      signOut(true);
      throw new Error(data.error || 'Tu sesión se cerró.');
    }
    if (r.status === 402) {
      showPremiumGate();
      throw Object.assign(new Error(data.error || 'Necesitas Premium.'), { status: 402 });
    }
    if (!r.ok) throw Object.assign(new Error(data.error || 'Algo salió mal.'), { status: r.status });
    return data;
  }
  const qs = (o) =>
    Object.entries(o)
      .filter(([, v]) => v != null && v !== '')
      .map(([k, v]) => `${k}=${encodeURIComponent(v)}`)
      .join('&');

  async function ensureStreamKey() {
    if (streamKey && streamKey.expiresAt - Date.now() > 24 * 3600 * 1000) return streamKey.key;
    const r = await api('/v1/music/key');
    streamKey = { key: r.key, expiresAt: r.expiresAt };
    store.set('streamKey', streamKey);
    return streamKey.key;
  }

  // ================= Nube (mismo respaldo que la app Android) =================
  let pushTimer = null;
  let syncing = false;
  function schedulePush() {
    if (!session) return;
    clearTimeout(pushTimer);
    pushTimer = setTimeout(() => cloudSync().catch(() => {}), 4000);
  }

  function mergeRemote(data) {
    if (!data || data.app !== 'Marea') return;
    for (const rp of data.playlists || []) {
      const name = String(rp.name || '').trim();
      if (!name) continue;
      const gone = new Set(tombstones[name.toLowerCase()] || []);
      let local = playlistByName(name);
      if (!local) {
        local = { name, cover: rp.cover || '', source: rp.source || '', createdAt: rp.createdAt || Date.now(), tracks: [] };
        library.playlists.push(local);
      }
      const have = new Set(local.tracks.map((t) => t.id));
      for (const t of rp.tracks || []) {
        if (!t?.id || have.has(t.id) || gone.has(t.id)) continue;
        have.add(t.id);
        local.tracks.push(t);
      }
    }
    const byId = new Map(history.map((h) => [h.id, h]));
    for (const h of data.history || []) {
      if (!h?.id) continue;
      const mine = byId.get(h.id);
      if (!mine) {
        byId.set(h.id, h);
        continue;
      }
      const merged = { ...mine };
      merged.plays = Math.max(mine.plays || 0, h.plays || 0);
      merged.last = Math.max(mine.last || 0, h.last || 0);
      for (const [k, p] of [
        ['week', 'weekPlays'],
        ['month', 'monthPlays'],
      ]) {
        if ((h[k] || 0) > (mine[k] || 0)) {
          merged[k] = h[k];
          merged[p] = h[p];
        } else if (h[k] === mine[k]) merged[p] = Math.max(mine[p] || 0, h[p] || 0);
      }
      byId.set(h.id, merged);
    }
    history = [...byId.values()].sort((a, b) => (b.last || 0) - (a.last || 0)).slice(0, 400);
    if (data.prefs && typeof data.prefs === 'object') remotePrefs = data.prefs;
    store.set('library', library);
    store.set('history', history);
    store.set('remotePrefs', remotePrefs);
  }

  async function cloudSync() {
    if (!session || syncing) return;
    syncing = true;
    try {
      const r = await api('/v1/backup');
      mergeRemote(r.data);
      const data = {
        app: 'Marea',
        version: 1,
        createdAt: Date.now(),
        playlists: library.playlists,
        history,
        prefs: remotePrefs || {},
      };
      await api('/v1/backup', { method: 'PUT', body: { data } });
    } finally {
      syncing = false;
    }
  }

  // ================= Me gusta / playlists / historial =================
  const isLiked = (id) => !!id && ensureLiked().tracks.some((t) => t.id === id);

  function removeFrom(p, id) {
    p.tracks = p.tracks.filter((t) => t.id !== id);
    const k = p.name.toLowerCase();
    tombstones[k] = [...new Set([...(tombstones[k] || []), id])].slice(-500);
  }
  function addTo(p, track) {
    if (!track.id || p.tracks.some((t) => t.id === track.id)) return false;
    p.tracks.unshift(toBackup(track));
    const k = p.name.toLowerCase();
    if (tombstones[k]) tombstones[k] = tombstones[k].filter((x) => x !== track.id);
    return true;
  }

  async function toggleLike(track, btn) {
    if (!track) return;
    if (!track.id) {
      try {
        await ensureId(track);
      } catch (_e) {
        return toast('No encontré esta canción');
      }
    }
    const p = ensureLiked();
    const on = !isLiked(track.id);
    if (on) addTo(p, track);
    else removeFrom(p, track.id);
    saveLibrary();
    haptic();
    if (btn && on) heartBurst(btn);
    refreshLikes();
    toast(on ? 'Agregada a Me gusta' : 'Quitada de Me gusta');
  }

  function heartBurst(btn) {
    btn.classList.remove('pop');
    void btn.offsetWidth;
    btn.classList.add('pop');
    for (let i = 0; i < 8; i++) {
      const s = document.createElement('i');
      s.className = 'burst';
      s.style.setProperty('--a', `${i * 45}deg`);
      btn.appendChild(s);
      setTimeout(() => s.remove(), 750);
    }
  }

  function refreshLikes() {
    const t = player.current;
    const on = isLiked(t?.id);
    for (const b of [$('#pLike'), $('#miniLike')]) {
      b.classList.toggle('on', on);
      b.querySelector('use').setAttribute('href', on ? '#i-heart' : '#i-heart-o');
      b.setAttribute('aria-label', on ? 'Quitar de Me gusta' : 'Me gusta');
    }
  }

  // Semana y mes como los guarda la app Android (AAAASS / AAAAMM).
  function weekKey(d = new Date()) {
    const jan1 = new Date(d.getFullYear(), 0, 1);
    const offset = (jan1.getDay() + 6) % 7; // lunes = 0
    const day = Math.floor((d - jan1) / 86400000);
    return d.getFullYear() * 100 + Math.floor((day + offset) / 7) + 1;
  }
  const monthKey = (d = new Date()) => d.getFullYear() * 100 + d.getMonth() + 1;

  function recordPlay(track) {
    if (!track?.id) return;
    const wk = weekKey();
    const mk = monthKey();
    const i = history.findIndex((h) => h.id === track.id);
    const base = { ...toBackup(track) };
    delete base.year;
    if (i >= 0) {
      const h = history[i];
      history.splice(i, 1);
      history.unshift({
        ...h,
        ...base,
        plays: (h.plays || 0) + 1,
        last: Date.now(),
        week: wk,
        weekPlays: h.week === wk ? (h.weekPlays || 0) + 1 : 1,
        month: mk,
        monthPlays: h.month === mk ? (h.monthPlays || 0) + 1 : 1,
      });
    } else {
      history.unshift({ ...base, plays: 1, last: Date.now(), week: wk, weekPlays: 1, month: mk, monthPlays: 1 });
    }
    history = history.slice(0, 400);
    store.set('history', history);
    schedulePush();
  }

  /** Canciones favoritas del periodo ("week" o "month"); si hay pocas, completa con las de siempre. */
  function favorites(period, limit = 16) {
    const [k, p, now] = period === 'week' ? ['week', 'weekPlays', weekKey()] : ['month', 'monthPlays', monthKey()];
    const inPeriod = history.filter((h) => h[k] === now && h[p] > 0).sort((a, b) => b[p] - a[p]);
    const rest = history.filter((h) => !inPeriod.includes(h)).sort((a, b) => (b.plays || 0) - (a.plays || 0));
    return [...inPeriod, ...rest].slice(0, limit).map(fromBackup);
  }

  function topArtists(limit = 8) {
    const score = new Map();
    const display = new Map();
    const add = (artist, pts) => {
      const first = String(artist || '')
        .split(/\s*(?:,|&|feat\.?|ft\.?)\s*|\s+(?:x|con|y)\s+/i)[0]
        .trim();
      const k = norm(first);
      if (!k) return;
      score.set(k, (score.get(k) || 0) + pts);
      if (!display.has(k)) display.set(k, first);
    };
    for (const h of history) add(h.artist, (h.plays || 1) + (h.week === weekKey() ? 3 : 0));
    for (const t of ensureLiked().tracks) add(t.artist, 2);
    return [...score.entries()]
      .sort((a, b) => b[1] - a[1])
      .slice(0, limit)
      .map(([k]) => display.get(k));
  }

  // ================= Descargas (para escuchar sin internet) =================
  // El audio se guarda en el teléfono (Cache Storage) junto con su letra. Al reproducir una
  // canción descargada no se usa internet.
  const DL_CACHE = 'marea-audio-v1';
  let downloads = store.get('downloads', {}); // id -> canción (formato del respaldo) + size
  const dlQueue = [];
  const dlProgress = new Map(); // id -> porcentaje
  let dlBusy = false;
  const blobUrls = new Map();
  const isDownloaded = (id) => !!id && !!downloads[id];
  const mb = (bytes) => `${(bytes / 1048576).toFixed(bytes > 104857600 ? 0 : 1)} MB`;

  function paintDl(id) {
    for (const el of $$(`[data-dl="${CSS.escape(id)}"]`)) {
      const p = dlProgress.get(id);
      el.innerHTML = p != null ? `<em>${p}%</em>` : isDownloaded(id) ? icon('dl-ok') : '';
    }
  }
  const dlBadge = (t) => {
    if (!t?.id) return '';
    const p = dlProgress.get(t.id);
    return `<span class="dl" data-dl="${esc(t.id)}">${p != null ? `<em>${p}%</em>` : isDownloaded(t.id) ? icon('dl-ok') : ''}</span>`;
  };

  async function downloadTracks(tracks) {
    if (!('caches' in window)) return toast('Este navegador no permite descargas');
    if (!navigator.onLine) return toast('Necesitas internet para descargar');
    let added = 0;
    for (const t of tracks) {
      if (!t) continue;
      if (!t.id) {
        try {
          await ensureId(t);
        } catch (_e) {
          continue;
        }
      }
      if (isDownloaded(t.id) || dlProgress.has(t.id)) continue;
      dlQueue.push({ ...t });
      dlProgress.set(t.id, 0);
      paintDl(t.id);
      added++;
    }
    if (!added) return toast(tracks.length > 1 ? 'Ya están descargadas' : 'Ya está descargada');
    navigator.storage?.persist?.().catch(() => {});
    toast(added === 1 ? 'Descargando…' : `Descargando ${added} canciones…`);
    runDownloads();
  }

  async function runDownloads() {
    if (dlBusy) return;
    dlBusy = true;
    let ok = 0;
    while (dlQueue.length) {
      const t = dlQueue.shift();
      try {
        await downloadOne(t);
        ok++;
      } catch (e) {
        dlProgress.delete(t.id);
        paintDl(t.id);
        toast(`No se pudo descargar “${t.title}”`);
      }
    }
    dlBusy = false;
    if (ok) toast(ok === 1 ? 'Descarga lista: ya suena sin internet' : `${ok} canciones listas sin internet`);
    refreshTop();
  }

  async function downloadOne(t) {
    await ensureStreamKey();
    const r = await fetch(streamUrl(t.id));
    if (!r.ok || !r.body) throw new Error('descarga');
    const total = Number(r.headers.get('content-length')) || 0;
    const reader = r.body.getReader();
    const chunks = [];
    let got = 0;
    let lastPaint = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      chunks.push(value);
      got += value.length;
      if (total && Date.now() - lastPaint > 250) {
        lastPaint = Date.now();
        dlProgress.set(t.id, Math.min(99, Math.round((got / total) * 100)));
        paintDl(t.id);
      }
    }
    if (total && got !== total) throw new Error('incompleta');
    const blob = new Blob(chunks, { type: r.headers.get('content-type') || 'audio/mp4' });
    const c = await caches.open(DL_CACHE);
    await c.put(`/offline/${t.id}`, new Response(blob, { headers: { 'Content-Type': blob.type } }));
    // La letra también, para cantar sin internet.
    try {
      const l = await api(`/v1/music/lyrics?${qs({ title: t.title, artist: t.artist, duration: t.duration || 0 })}`);
      await c.put(`/offline-lyrics/${t.id}`, new Response(JSON.stringify(l.lyrics || null), { headers: { 'Content-Type': 'application/json' } }));
    } catch (_e) {
      /* sin letra */
    }
    downloads[t.id] = { ...toBackup(t), size: blob.size, at: Date.now() };
    store.set('downloads', downloads);
    dlProgress.delete(t.id);
    paintDl(t.id);
  }

  async function removeDownload(id) {
    try {
      const c = await caches.open(DL_CACHE);
      await c.delete(`/offline/${id}`);
      await c.delete(`/offline-lyrics/${id}`);
    } catch (_e) {
      /* nada */
    }
    delete downloads[id];
    store.set('downloads', downloads);
    const u = blobUrls.get(id);
    if (u && audio.src !== u) {
      URL.revokeObjectURL(u);
      blobUrls.delete(id);
    }
    paintDl(id);
  }

  async function offlineUrl(id) {
    if (blobUrls.has(id)) return blobUrls.get(id);
    try {
      const r = await (await caches.open(DL_CACHE)).match(`/offline/${id}`);
      if (!r) {
        // El sistema borró el archivo: se quita de la lista.
        delete downloads[id];
        store.set('downloads', downloads);
        return null;
      }
      const url = URL.createObjectURL(await r.blob());
      blobUrls.set(id, url);
      // Solo se guardan en memoria unas pocas a la vez.
      for (const [k, u] of blobUrls) {
        if (blobUrls.size <= 4) break;
        if (u === audio.src || k === id) continue;
        URL.revokeObjectURL(u);
        blobUrls.delete(k);
      }
      return url;
    } catch (_e) {
      return null;
    }
  }

  async function offlineLyrics(id) {
    try {
      const r = await (await caches.open(DL_CACHE)).match(`/offline-lyrics/${id}`);
      return r ? await r.json() : undefined;
    } catch (_e) {
      return undefined;
    }
  }

  addEventListener('offline', () => toast('Sin conexión: suenan tus descargas'));
  addEventListener('online', () => toast('De vuelta en línea'));

  // ================= Reproductor =================
  const audio = $('#audio');
  const player = {
    queue: [],
    index: -1,
    from: '',
    radioSeed: null, // la fila se alarga sola con canciones parecidas
    shuffle: false,
    repeat: 'off',
    get current() {
      return this.queue[this.index] || null;
    },
  };
  let loadToken = 0;
  let failures = 0;
  let countedPlay = false;

  async function ensureId(track) {
    if (track.id) return track.id;
    const r = await api(`/v1/music/resolve?${qs({ title: track.title, artist: track.artist, duration: track.duration })}`);
    track.id = r.id;
    return r.id;
  }

  const streamUrl = (id) => `/v1/music/stream/${encodeURIComponent(id)}?k=${encodeURIComponent(streamKey?.key || '')}`;

  function playList(tracks, start = 0, from = '', { radio = null, shuffle = false } = {}) {
    const list = tracks.filter(Boolean).map((t) => ({ ...t }));
    if (!list.length) return;
    if (shuffle) {
      for (let i = list.length - 1; i > 0; i--) {
        const j = Math.floor(Math.random() * (i + 1));
        [list[i], list[j]] = [list[j], list[i]];
      }
      start = 0;
    }
    player.queue = list;
    player.from = from;
    player.radioSeed = radio;
    load(start, true);
  }

  async function load(index, autoplay = true) {
    if (index < 0 || index >= player.queue.length) return;
    const token = ++loadToken;
    player.index = index;
    countedPlay = false;
    const t = player.current;
    renderNowPlaying();
    $('#pPlay').classList.add('loading');
    resumeTries = 0;
    clearTimeout(stallTimer);
    try {
      // Descargada: suena desde el teléfono, sin internet.
      if (isDownloaded(t.id)) {
        const url = await offlineUrl(t.id);
        if (token !== loadToken) return;
        if (url) {
          audio.src = url;
          if (autoplay) await audio.play().catch((e) => {
            if (e.name === 'NotAllowedError') setPaused(true);
            else throw e;
          });
          failures = 0;
          loadLyrics(t);
          prepareNext();
          return;
        }
      }
      if (!navigator.onLine) {
        const j = player.queue.findIndex((x, k) => k > index && isDownloaded(x.id));
        $('#pPlay').classList.remove('loading');
        if (j > 0) return load(j, autoplay);
        setPaused(true);
        return toast('Sin conexión: esta canción no está descargada');
      }
      // Si ya hay llave y id, el audio arranca dentro del mismo toque (iOS lo exige).
      if (!(t.id && streamKey && streamKey.expiresAt - Date.now() > 3600e3)) {
        await Promise.all([ensureId(t), ensureStreamKey()]);
      }
      if (token !== loadToken) return;
      audio.src = streamUrl(t.id);
      if (autoplay) await audio.play().catch((e) => {
        if (e.name === 'NotAllowedError') setPaused(true);
        else throw e;
      });
      failures = 0;
      loadLyrics(t);
      prepareNext();
    } catch (e) {
      if (token !== loadToken) return;
      $('#pPlay').classList.remove('loading');
      onTrackError(e.message || 'No se pudo reproducir');
    }
  }

  function onTrackError(msg) {
    failures++;
    toast(failures > 2 ? 'No se pudo reproducir. Revisa tu conexión.' : msg || 'Saltando canción que no carga…');
    if (failures <= 3 && player.index < player.queue.length - 1) setTimeout(() => next(true), 900);
  }

  /** Busca el id de la siguiente y alarga la radio cuando quedan pocas. */
  async function prepareNext() {
    const nxt = player.queue[player.index + 1];
    if (nxt && navigator.onLine) {
      (async () => {
        await ensureId(nxt);
        // El servidor la deja lista en su disco para que empiece al instante.
        if (!isDownloaded(nxt.id)) await api(`/v1/music/prefetch/${encodeURIComponent(nxt.id)}`, { method: 'POST' });
      })().catch(() => {});
    }
    if (player.queue.length - player.index <= 3) extendRadio();
  }

  let extending = false;
  async function extendRadio() {
    if (extending || player.repeat !== 'off') return;
    const seed = player.radioSeed === 'auto' || !player.radioSeed ? player.current?.id : player.radioSeed;
    if (!seed || player.radioSeed === null) return;
    extending = true;
    try {
      const r = await api(`/v1/music/radio/${encodeURIComponent(seed)}`);
      const have = new Set(player.queue.map(key));
      const add = r.tracks.filter((t) => !have.has(key(t))).slice(0, 25);
      player.queue.push(...add);
      player.radioSeed = 'auto';
      if (player.mode === 'queue') renderQueue();
    } catch (_e) {
      /* sin más */
    } finally {
      extending = false;
    }
  }

  function next(auto = false) {
    if (player.repeat === 'one' && auto) {
      audio.currentTime = 0;
      audio.play();
      return;
    }
    if (player.index < player.queue.length - 1) return animateArt('l'), load(player.index + 1, true);
    if (player.repeat === 'all') return load(0, true);
    if (player.radioSeed) {
      extendRadio().then(() => {
        if (player.index < player.queue.length - 1) load(player.index + 1, true);
      });
    }
  }
  function prev() {
    if (audio.currentTime > 4 || player.index === 0) {
      audio.currentTime = 0;
      return;
    }
    animateArt('r');
    load(player.index - 1, true);
  }
  function animateArt(dir) {
    const a = $('#pArt');
    a.classList.remove('swipe-l', 'swipe-r');
    void a.offsetWidth;
    a.classList.add(dir === 'l' ? 'swipe-l' : 'swipe-r');
  }
  function togglePlay() {
    if (!player.current) return;
    if (audio.paused) {
      if (!audio.src) return load(player.index, true);
      audio.play().catch(() => {});
    } else audio.pause();
  }
  function setPaused(p) {
    document.body.classList.toggle('paused', p);
    $('#player').classList.toggle('is-paused', p);
    const use = p ? '#i-play' : '#i-pause';
    $('#pPlay use').setAttribute('href', use);
    $('#miniPlay use').setAttribute('href', use);
    $('#pPlay').setAttribute('aria-label', p ? 'Reproducir' : 'Pausar');
    if ('mediaSession' in navigator) navigator.mediaSession.playbackState = p ? 'paused' : 'playing';
    $$('.row.playing').forEach((r) => r.classList.toggle('paused', p));
  }

  // Si la red se atora, se vuelve a pedir el audio desde el mismo segundo (sin saltar la canción).
  let stallTimer = null;
  let resumeTries = 0;
  function resumeStream() {
    const t = player.current;
    if (!t?.id || !navigator.onLine || audio.src.startsWith('blob:') || resumeTries >= 3) return false;
    resumeTries++;
    const pos = audio.currentTime;
    audio.src = `${streamUrl(t.id)}&r=${Date.now()}`;
    audio.addEventListener(
      'loadedmetadata',
      () => {
        try {
          audio.currentTime = pos;
        } catch (_e) {
          /* nada */
        }
        audio.play().catch(() => {});
      },
      { once: true }
    );
    return true;
  }
  audio.addEventListener('playing', () => {
    $('#pPlay').classList.remove('loading');
    clearTimeout(stallTimer);
    setPaused(false);
  });
  audio.addEventListener('waiting', () => {
    $('#pPlay').classList.add('loading');
    clearTimeout(stallTimer);
    stallTimer = setTimeout(() => {
      if (!audio.paused && audio.readyState < 3) resumeStream();
    }, 8000);
  });
  audio.addEventListener('pause', () => setPaused(true));
  audio.addEventListener('ended', () => next(true));
  audio.addEventListener('error', () => {
    if (!audio.src || !player.current || audio.src.startsWith('data:')) return;
    $('#pPlay').classList.remove('loading');
    // A media canción: se reanuda en el mismo punto antes de rendirse.
    if (audio.currentTime > 1 && resumeStream()) return;
    // La llave pudo vencer: se renueva una vez.
    if (streamKey && streamKey.expiresAt < Date.now() + 3600e3) {
      streamKey = null;
      return load(player.index, true);
    }
    onTrackError('Esta canción no cargó');
  });
  let lastPos = 0;
  audio.addEventListener('timeupdate', () => {
    const d = audio.duration || player.current?.duration || 0;
    const c = audio.currentTime;
    if (!scrubbing) drawProgress(c, d);
    if (!countedPlay && c > Math.min(30, d * 0.5) && d > 0) {
      countedPlay = true;
      recordPlay(player.current);
    }
    if ('mediaSession' in navigator && Math.abs(c - lastPos) > 4 && d && isFinite(d)) {
      lastPos = c;
      try {
        navigator.mediaSession.setPositionState({ duration: d, position: Math.min(c, d), playbackRate: 1 });
      } catch (_e) {
        /* nada */
      }
    }
  });
  audio.addEventListener('progress', () => {
    const d = audio.duration;
    if (!d || !audio.buffered.length) return;
    $('#scrubBuf').style.width = `${(audio.buffered.end(audio.buffered.length - 1) / d) * 100}%`;
  });

  function drawProgress(c, d) {
    const p = d ? Math.min(100, (c / d) * 100) : 0;
    $('#scrubFill').style.width = `${p}%`;
    $('#scrubKnob').style.left = `${p}%`;
    $('#miniBar').style.width = `${p}%`;
    $('#tNow').textContent = fmt(c);
    $('#tLeft').textContent = `-${fmt((d || 0) - c)}`;
  }

  // Controles en la pantalla de bloqueo y en los audífonos.
  if ('mediaSession' in navigator) {
    const ms = navigator.mediaSession;
    ms.setActionHandler('play', () => audio.play());
    ms.setActionHandler('pause', () => audio.pause());
    ms.setActionHandler('previoustrack', prev);
    ms.setActionHandler('nexttrack', () => next());
    try {
      ms.setActionHandler('seekto', (e) => {
        audio.currentTime = e.seekTime;
      });
    } catch (_e) {
      /* no soportado */
    }
  }

  // iOS solo deja sonar audio que empezó con un toque: el primer toque "desbloquea" el reproductor.
  let unlocked = false;
  const SILENCE =
    'data:audio/wav;base64,UklGRiQAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQAAAAA=';
  function unlockAudio() {
    if (unlocked) return;
    unlocked = true;
    if (audio.src) return;
    audio.src = SILENCE;
    audio.play().then(() => audio.pause()).catch(() => {});
  }
  document.addEventListener('touchend', unlockAudio, { once: true, capture: true });
  document.addEventListener('click', unlockAudio, { once: true, capture: true });

  // ---------- Pantalla de "reproduciendo" ----------
  function renderNowPlaying() {
    const t = player.current;
    if (!t) return;
    $('#mini').hidden = false;
    document.body.classList.add('has-mini');
    const big = bigCover(t.thumb);
    $('#miniArt').src = t.thumb || '';
    $('#miniTitle').textContent = t.title;
    $('#miniArtist').textContent = t.artist;
    $('#pArt').src = big;
    $('#pBg').src = t.thumb || big;
    $('#pFrom').textContent = player.from || 'Marea';
    const h2 = $('#pTitle');
    h2.querySelector('span').textContent = t.title;
    h2.classList.remove('run');
    requestAnimationFrame(() => {
      const over = h2.scrollWidth - h2.clientWidth;
      if (over > 4) {
        h2.style.setProperty('--mq', `-${over + 20}px`);
        h2.classList.add('run');
      }
    });
    $('#pArtist').textContent = t.artist;
    drawProgress(0, t.duration);
    refreshLikes();
    tintFrom(t.thumb);
    $$('.row').forEach((r) => r.classList.toggle('playing', r.dataset.key === key(t)));
    if (player.mode === 'queue') renderQueue();
    if ('mediaSession' in navigator) {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: t.title,
        artist: t.artist,
        album: t.album || player.from || 'Marea',
        artwork: [
          { src: t.thumb || '', sizes: '512x512' },
          { src: big, sizes: '1000x1000' },
        ].filter((a) => a.src),
      });
    }
  }

  function bigCover(url) {
    if (!url) return '';
    if (/i\.ytimg\.com\/vi\//.test(url)) return url.replace(/\/[a-z0-9_]+\.jpg.*$/i, '/hqdefault.jpg');
    return url;
  }

  // El color de la portada pinta el fondo, el mini reproductor y la pestaña activa.
  const tintCache = new Map();
  function tintFrom(url) {
    if (!url) return;
    const apply = ([r, g, b]) => {
      document.documentElement.style.setProperty('--tint', `${r}, ${g}, ${b}`);
      document.documentElement.style.setProperty('--tint-2', `${Math.min(255, b + 40)}, ${Math.min(255, r + 60)}, ${Math.min(255, g + 40)}`);
      $('meta[name="theme-color"]').setAttribute('content', '#0b1720');
    };
    if (tintCache.has(url)) return apply(tintCache.get(url));
    const img = new Image();
    img.crossOrigin = 'anonymous';
    img.onload = () => {
      try {
        const c = document.createElement('canvas');
        c.width = c.height = 24;
        const x = c.getContext('2d', { willReadFrequently: true });
        x.drawImage(img, 0, 0, 24, 24);
        const d = x.getImageData(0, 0, 24, 24).data;
        let best = null;
        let bestScore = -1;
        for (let i = 0; i < d.length; i += 4) {
          const [r, g, b] = [d[i], d[i + 1], d[i + 2]];
          const max = Math.max(r, g, b);
          const min = Math.min(r, g, b);
          const sat = max ? (max - min) / max : 0;
          const score = sat * 2 + max / 255 - (max > 245 ? 1 : 0);
          if (score > bestScore) {
            bestScore = score;
            best = [r, g, b];
          }
        }
        if (!best) return;
        // Que nunca quede ni muy oscuro ni gris.
        const m = Math.max(...best) || 1;
        const k = Math.max(1, 170 / m);
        const rgb = best.map((v) => Math.round(Math.min(255, v * k)));
        tintCache.set(url, rgb);
        apply(rgb);
      } catch (_e) {
        /* portada sin CORS: se queda el azul de Marea */
      }
    };
    img.src = url;
  }

  // ---------- Abrir / cerrar el reproductor (gesto hacia abajo como en iOS) ----------
  const pl = $('#player');
  function openPlayer() {
    if (!player.current) return;
    pl.classList.add('open');
    pl.setAttribute('aria-hidden', 'false');
    document.body.classList.add('player-open');
    if (player.mode === 'lyrics') startLyricsLoop();
  }
  function closePlayer() {
    pl.classList.remove('open');
    pl.style.transform = '';
    pl.setAttribute('aria-hidden', 'true');
    document.body.classList.remove('player-open');
    pl.classList.add('closing');
    setTimeout(() => pl.classList.remove('closing'), 600);
  }
  $('#miniOpen').addEventListener('click', openPlayer);
  $('#miniArt').addEventListener('click', openPlayer);
  $('#pClose').addEventListener('click', closePlayer);

  (() => {
    let y0 = null;
    let x0 = 0;
    let dy = 0;
    let dx = 0;
    let fromArt = false;
    const body = $('#pBody');
    pl.addEventListener(
      'touchstart',
      (e) => {
        const target = e.target;
        const inScroll = target.closest('.lyrics, .queue, .scrub, .controls, .player-tools, button');
        if (inScroll && !target.closest('.player-top')) return;
        y0 = e.touches[0].clientY;
        x0 = e.touches[0].clientX;
        dy = dx = 0;
        fromArt = !!target.closest('.art-wrap');
      },
      { passive: true }
    );
    pl.addEventListener(
      'touchmove',
      (e) => {
        if (y0 == null) return;
        dy = e.touches[0].clientY - y0;
        dx = e.touches[0].clientX - x0;
        if (dy > 0 && Math.abs(dy) > Math.abs(dx)) {
          pl.classList.add('dragging');
          pl.style.transform = `translate3d(0, ${dy}px, 0)`;
          pl.style.borderRadius = `${Math.min(38, dy / 4)}px`;
        }
      },
      { passive: true }
    );
    pl.addEventListener('touchend', () => {
      if (y0 == null) return;
      pl.classList.remove('dragging');
      pl.style.borderRadius = '';
      if (dy > 130 && Math.abs(dy) > Math.abs(dx)) closePlayer();
      else pl.style.transform = '';
      if (fromArt && body.dataset.mode === 'art' && Math.abs(dx) > 70 && Math.abs(dx) > Math.abs(dy) * 1.5) {
        if (dx < 0) next();
        else prev();
      }
      y0 = null;
    });
  })();

  // ---------- Barra de progreso ----------
  let scrubbing = false;
  (() => {
    const s = $('#scrub');
    const track = s.querySelector('.scrub-track');
    const pos = (e) => {
      const r = track.getBoundingClientRect();
      const x = (e.touches ? e.touches[0].clientX : e.clientX) - r.left;
      return Math.max(0, Math.min(1, x / r.width));
    };
    const move = (e) => {
      if (!scrubbing) return;
      const d = audio.duration || player.current?.duration || 0;
      drawProgress(pos(e) * d, d);
      s.dataset.p = pos(e);
    };
    const start = (e) => {
      scrubbing = true;
      s.classList.add('active');
      move(e);
    };
    const end = () => {
      if (!scrubbing) return;
      scrubbing = false;
      s.classList.remove('active');
      const d = audio.duration || 0;
      if (d && s.dataset.p) audio.currentTime = Number(s.dataset.p) * d;
    };
    s.addEventListener('touchstart', start, { passive: true });
    s.addEventListener('touchmove', move, { passive: true });
    s.addEventListener('touchend', end);
    s.addEventListener('mousedown', start);
    addEventListener('mousemove', move);
    addEventListener('mouseup', end);
  })();

  // ---------- Botones ----------
  $('#pPlay').addEventListener('click', togglePlay);
  $('#miniPlay').addEventListener('click', togglePlay);
  $('#pNext').addEventListener('click', () => next());
  $('#miniNext').addEventListener('click', () => next());
  $('#pPrev').addEventListener('click', prev);
  $('#pLike').addEventListener('click', (e) => toggleLike(player.current, e.currentTarget));
  $('#miniLike').addEventListener('click', (e) => toggleLike(player.current, e.currentTarget));
  $('#pShuffle').addEventListener('click', (e) => {
    player.shuffle = !player.shuffle;
    e.currentTarget.classList.toggle('on', player.shuffle);
    if (player.shuffle) {
      const rest = player.queue.slice(player.index + 1);
      for (let i = rest.length - 1; i > 0; i--) {
        const j = Math.floor(Math.random() * (i + 1));
        [rest[i], rest[j]] = [rest[j], rest[i]];
      }
      player.queue.splice(player.index + 1, rest.length, ...rest);
      if (player.mode === 'queue') renderQueue();
    }
    toast(player.shuffle ? 'Aleatorio activado' : 'Aleatorio desactivado');
  });
  $('#pRepeat').addEventListener('click', (e) => {
    player.repeat = { off: 'all', all: 'one', one: 'off' }[player.repeat];
    const b = e.currentTarget;
    b.classList.toggle('on', player.repeat !== 'off');
    toast({ off: 'Repetir desactivado', all: 'Repetir la fila', one: 'Repetir esta canción' }[player.repeat]);
  });
  $('#pArtist').addEventListener('click', () => {
    const t = player.current;
    if (!t) return;
    closePlayer();
    pushArtist({ name: primary(t.artist) });
  });
  $('#pMore').addEventListener('click', () => player.current && trackSheet(player.current));
  $('#pRadioBtn').addEventListener('click', () => player.current && startSongRadio(player.current));

  function setMode(mode) {
    player.mode = player.mode === mode ? 'art' : mode;
    $('#pBody').dataset.mode = player.mode;
    $('#pLyricsBtn').classList.toggle('on', player.mode === 'lyrics');
    $('#pQueueBtn').classList.toggle('on', player.mode === 'queue');
    if (player.mode === 'lyrics') {
      startLyricsLoop();
      lyricsFollow = true;
      lastActive = -2;
    }
    if (player.mode === 'queue') renderQueue();
  }
  player.mode = 'art';
  $('#pLyricsBtn').addEventListener('click', () => setMode('lyrics'));
  $('#pQueueBtn').addEventListener('click', () => setMode('queue'));

  function renderQueue() {
    const q = $('#queue');
    const upcoming = player.queue.slice(player.index + 1, player.index + 60);
    q.innerHTML =
      `<h3>Sonando</h3>${rowHtml(player.current, 'q', player.index, { noMore: true })}` +
      `<h3>${player.radioSeed ? 'A continuación · Radio infinita' : 'A continuación'}</h3>` +
      (upcoming.length ? upcoming.map((t, i) => rowHtml(t, 'q', player.index + 1 + i)).join('') : '<p class="ly-src">No hay más canciones en la fila.</p>');
  }
  $('#queue').addEventListener('click', (e) => {
    const row = e.target.closest('.row');
    if (!row) return;
    const i = Number(row.dataset.i);
    if (e.target.closest('.more')) return trackSheet(player.queue[i], { queueIndex: i });
    if (i !== player.index) load(i, true);
  });

  // ================= Letra en vivo =================
  let lyrics = null; // { kind, lines, plain, source }
  let lyricsFor = null;
  let lastActive = -2;
  let lyricsFollow = true;
  let followTimer = null;
  let rafOn = false;
  const LEAD = 120; // un pelito antes, para que la palabra se encienda al cantarla

  async function loadLyrics(t) {
    const k = key(t);
    if (lyricsFor === k) return;
    lyricsFor = k;
    lyrics = null;
    lastActive = -2;
    const box = $('#lyrics');
    box.innerHTML = '<div class="ly-msg">Buscando la letra…</div>';
    if (isDownloaded(t.id)) {
      const saved = await offlineLyrics(t.id);
      if (lyricsFor !== k) return;
      if (saved !== undefined && (saved || !navigator.onLine)) {
        lyrics = saved;
        return renderLyrics();
      }
    }
    try {
      const r = await api(`/v1/music/lyrics?${qs({ title: t.title, artist: t.artist, duration: Math.round(audio.duration || t.duration || 0) })}`);
      if (lyricsFor !== k) return;
      lyrics = r.lyrics;
    } catch (_e) {
      if (lyricsFor !== k) return;
      lyrics = null;
    }
    renderLyrics();
  }

  function renderLyrics() {
    const box = $('#lyrics');
    box.scrollTop = 0;
    if (!lyrics) {
      box.innerHTML = '<div class="ly-msg">No encontramos la letra de esta canción.</div>';
      return;
    }
    if (lyrics.kind === 'plain' || !lyrics.lines?.length) {
      box.innerHTML = `<div class="ly-plain">${esc(lyrics.plain || '')}</div><p class="ly-src">Letra sin tiempos · ${esc(lyrics.source || '')}</p>`;
      return;
    }
    const wordMode = lyrics.kind === 'word';
    box.innerHTML =
      lyrics.lines
        .map((l, i) => {
          if (!l.text) return `<button class="ly-line gap" data-i="${i}" data-t="${l.t}"><span class="dots"><i></i><i></i><i></i></span></button>`;
          // Palabra por palabra solo si la fuente lo trae; si no, se enciende la línea completa.
          if (wordMode && l.words?.length) {
            return `<button class="ly-line words" data-i="${i}" data-t="${l.t}">${l.words
              .map((w, j) => `<span class="w${w.bg ? ' bg' : ''}" data-j="${j}">${esc(w.w)}</span>`)
              .join('')}</button>`;
          }
          return `<button class="ly-line" data-i="${i}" data-t="${l.t}">${esc(l.text)}</button>`;
        })
        .join('') + `<p class="ly-src">${wordMode ? 'Letra en vivo palabra por palabra' : 'Letra en vivo'} · ${esc(lyrics.source || '')}</p>`;
    startLyricsLoop();
  }

  $('#lyrics').addEventListener('click', (e) => {
    const line = e.target.closest('.ly-line');
    if (!line) return;
    audio.currentTime = Number(line.dataset.t) / 1000 + 0.05;
    lyricsFollow = true;
    lastActive = -2;
    if (audio.paused) audio.play().catch(() => {});
  });
  // Si deslizas la letra, deja de seguir la canción unos segundos.
  const pauseFollow = () => {
    lyricsFollow = false;
    $('#lyrics').classList.add('scrolling');
    clearTimeout(followTimer);
    followTimer = setTimeout(() => {
      lyricsFollow = true;
      lastActive = -2;
      $('#lyrics').classList.remove('scrolling');
    }, 3500);
  };
  $('#lyrics').addEventListener('touchmove', pauseFollow, { passive: true });
  $('#lyrics').addEventListener('wheel', pauseFollow, { passive: true });

  function activeIndex(lines, ms) {
    let lo = 0;
    let hi = lines.length - 1;
    let ans = -1;
    while (lo <= hi) {
      const mid = (lo + hi) >> 1;
      if (lines[mid].t <= ms) {
        ans = mid;
        lo = mid + 1;
      } else hi = mid - 1;
    }
    return ans;
  }

  function startLyricsLoop() {
    if (rafOn) return;
    rafOn = true;
    requestAnimationFrame(tickLyrics);
  }
  function tickLyrics() {
    const visible = pl.classList.contains('open') && player.mode === 'lyrics';
    if (!visible || !lyrics || lyrics.kind === 'plain') {
      rafOn = false;
      return;
    }
    const ms = audio.currentTime * 1000 + LEAD;
    const lines = lyrics.lines;
    const idx = activeIndex(lines, ms);
    const els = $('#lyrics').children;
    if (idx !== lastActive) {
      for (let i = 0; i < lines.length; i++) {
        const el = els[i];
        if (!el) continue;
        el.classList.toggle('on', i === idx);
        el.classList.toggle('past', i < idx);
        el.classList.toggle('next', idx < 0 && i === 0);
      }
      if (lyricsFollow && els[Math.max(idx, 0)]) {
        const box = $('#lyrics');
        const el = els[Math.max(idx, 0)];
        const target = el.offsetTop - box.clientHeight * 0.3;
        box.scrollTo({ top: Math.max(0, target), behavior: lastActive === -2 ? 'auto' : 'smooth' });
      }
      lastActive = idx;
    }
    // Relleno de cada palabra según su tiempo.
    if (lyrics.kind === 'word' && idx >= 0) {
      const l = lines[idx];
      const el = els[idx];
      if (l.words?.length && el) {
        const spans = el.children;
        for (let j = 0; j < l.words.length; j++) {
          const w = l.words[j];
          const s = spans[j];
          if (!s) continue;
          const p = ms <= w.t ? 0 : ms >= w.e ? 100 : ((ms - w.t) / Math.max(1, w.e - w.t)) * 100;
          s.style.setProperty('--p', `${p.toFixed(1)}%`);
          s.classList.toggle('done', p >= 100);
        }
      }
    }
    requestAnimationFrame(tickLyrics);
  }

  // ================= Navegación (pila por pestaña, como iOS) =================
  const stacks = { home: [], search: [], library: [] };
  let tab = 'home';
  const stackEl = $('#stack');

  function makeView(sub = false) {
    const v = document.createElement('div');
    v.className = 'view' + (sub ? ' sub' : '');
    return v;
  }
  function mountRoot(name, render) {
    const v = makeView();
    v.dataset.tab = name;
    stacks[name] = [v];
    stackEl.appendChild(v);
    render(v);
    return v;
  }
  function showTab(name) {
    if (name === tab) {
      // Tocar la pestaña activa: vuelve al inicio de esa pila.
      const st = stacks[name];
      while (st.length > 1) popView(true);
      st[0].scrollTo({ top: 0, behavior: 'smooth' });
      if (name === 'search') $('#q', st[0])?.focus();
      return;
    }
    tab = name;
    $$('.tabs button').forEach((b, i) => {
      const on = b.dataset.tab === name;
      b.classList.toggle('on', on);
      if (on) $('#tabPill').style.transform = `translateX(${i * 92}px)`;
    });
    for (const [n, st] of Object.entries(stacks)) {
      for (const v of st) v.hidden = n !== name;
    }
    const top = stacks[name][stacks[name].length - 1];
    top.classList.add('fade-enter');
    requestAnimationFrame(() => requestAnimationFrame(() => top.classList.remove('fade-enter')));
    if (name === 'library') renderLibrary(stacks.library[0]);
    haptic();
  }
  $$('.tabs button').forEach((b) => b.addEventListener('click', () => showTab(b.dataset.tab)));

  function pushView(render, title = '') {
    const st = stacks[tab];
    const prevTop = st[st.length - 1];
    const v = makeView(true);
    v.dataset.tab = tab;
    v.innerHTML = `<div class="navbar"><button class="back">${icon('back')}<span>Atrás</span></button><div class="nav-title">${esc(title)}</div><span style="width:70px"></span></div><div class="content"></div>`;
    v.classList.add('enter');
    stackEl.appendChild(v);
    st.push(v);
    v.querySelector('.back').addEventListener('click', () => popView());
    v.addEventListener('scroll', () => v.querySelector('.navbar').classList.toggle('solid', v.scrollTop > 220), { passive: true });
    render(v.querySelector('.content'), v);
    requestAnimationFrame(() =>
      requestAnimationFrame(() => {
        v.classList.remove('enter');
        prevTop.classList.add('pushed');
      })
    );
    edgeSwipe(v);
    return v;
  }
  function popView(instant = false) {
    const st = stacks[tab];
    if (st.length < 2) return;
    const v = st.pop();
    const under = st[st.length - 1];
    under.classList.remove('pushed');
    if (instant) return v.remove();
    v.classList.add('leave');
    setTimeout(() => v.remove(), 560);
  }
  // Deslizar desde el borde izquierdo para volver.
  function edgeSwipe(v) {
    let x0 = null;
    let dx = 0;
    v.addEventListener(
      'touchstart',
      (e) => {
        const x = e.touches[0].clientX;
        x0 = x < 28 ? x : null;
        dx = 0;
      },
      { passive: true }
    );
    v.addEventListener(
      'touchmove',
      (e) => {
        if (x0 == null) return;
        dx = Math.max(0, e.touches[0].clientX - x0);
        v.style.transition = 'none';
        v.style.transform = `translate3d(${dx}px,0,0)`;
      },
      { passive: true }
    );
    v.addEventListener('touchend', () => {
      if (x0 == null) return;
      v.style.transition = '';
      v.style.transform = '';
      if (dx > innerWidth * 0.3) popView();
      x0 = null;
    });
  }

  // ================= Piezas de interfaz =================
  const lists = new Map();
  let listSeq = 0;
  function registerList(tracks, from, opts = {}) {
    const id = `L${++listSeq}`;
    lists.set(id, { tracks, from, ...opts });
    if (lists.size > 80) lists.delete(lists.keys().next().value);
    return id;
  }

  function rowHtml(t, listId, i, { numbered = false, noMore = false } = {}) {
    if (!t) return '';
    const playing = player.current && key(player.current) === key(t);
    const liked = isLiked(t.id);
    return `<div class="row press${playing ? ' playing' : ''}${playing && audio.paused ? ' paused' : ''}" role="button" tabindex="0" data-list="${listId}" data-i="${i}" data-key="${esc(key(t))}">
      ${numbered ? `<span class="num">${i + 1}</span>` : ''}
      <img class="thumb" loading="lazy" src="${esc(t.thumb)}" alt="">
      <div class="meta"><b>${esc(t.title)}</b><span>${dlBadge(t)}${liked ? `<svg class="liked-dot"><use href="#i-heart"/></svg> ` : ''}${esc(t.artist)}</span></div>
      ${playing ? '<span class="eq"><i></i><i></i><i></i></span>' : ''}
      ${noMore ? '' : `<button class="more" aria-label="Opciones">${icon('more')}</button>`}
    </div>`;
  }
  function listHtml(tracks, from, opts = {}) {
    const id = registerList(tracks, from, opts);
    return `<div class="list">${tracks.map((t, i) => rowHtml(t, id, i, opts)).join('')}</div>`;
  }
  function cardHtml(t, listId, i, wide = false) {
    return `<button class="card press${wide ? ' wide' : ''}" data-list="${listId}" data-i="${i}"><img class="cover" loading="lazy" src="${esc(t.thumb)}" alt=""><b>${esc(t.title)}</b><span>${esc(t.artist)}</span></button>`;
  }
  function artistCardHtml(a, { radio = false, sub = '' } = {}) {
    return `<button class="artist-card press${radio ? '' : ' plain'}" data-artist="${esc(a.dz || '')}" data-name="${esc(a.name)}" data-radio="${radio ? 1 : ''}">
      <div class="ring"><img loading="lazy" src="${esc(a.picture || '')}" alt="">${radio ? `<span class="badge">${icon('radio')}</span>` : ''}</div>
      <b>${esc(radio ? `Radio de ${a.name}` : a.name)}</b>${sub ? `<span>${esc(sub)}</span>` : ''}</button>`;
  }
  const skeletonRail = (n = 4, w = 150, h = 150) =>
    `<div class="rail">${Array.from({ length: n }, () => `<div class="sk" style="width:${w}px;height:${h}px;border-radius:18px"></div>`).join('')}</div>`;

  // Clics en filas, tarjetas y artistas de cualquier pantalla.
  stackEl.addEventListener('click', (e) => {
    const more = e.target.closest('.more');
    const item = e.target.closest('[data-list]');
    if (item) {
      const L = lists.get(item.dataset.list);
      if (!L) return;
      const i = Number(item.dataset.i);
      if (more) return trackSheet(L.tracks[i], { playlist: L.playlist });
      const t = L.tracks[i];
      if (player.current && key(player.current) === key(t)) return openPlayer();
      // Una canción suelta (búsqueda) arranca su radio; una lista se reproduce completa.
      if (L.single) {
        playList([t], 0, `Radio de “${t.title}”`, { radio: 'auto' });
      } else {
        playList(L.tracks, i, L.from, { radio: L.radio ?? null });
      }
      return;
    }
    const art = e.target.closest('[data-name]');
    if (art) {
      if (art.dataset.radio) return startArtistRadio({ dz: art.dataset.artist, name: art.dataset.name });
      return pushArtist({ dz: art.dataset.artist, name: art.dataset.name });
    }
  });

  // ================= Hojas de acciones =================
  function openSheet(html, onClick) {
    const sh = $('#sheet');
    const scrim = $('#scrim');
    sh.innerHTML = html;
    sh.hidden = false;
    scrim.hidden = false;
    sh.classList.remove('out');
    const close = () => {
      sh.classList.add('out');
      scrim.hidden = true;
      setTimeout(() => {
        sh.hidden = true;
      }, 280);
    };
    scrim.onclick = close;
    sh.onclick = (e) => {
      const opt = e.target.closest('[data-act]');
      if (!opt) return;
      const keep = onClick(opt.dataset.act, opt, close);
      if (keep !== true) close();
    };
    return close;
  }

  function trackSheet(t, { playlist, queueIndex } = {}) {
    if (!t) return;
    const liked = isLiked(t.id);
    const opts = [
      ['like', liked ? 'heart' : 'heart-o', liked ? 'Quitar de Me gusta' : 'Me gusta'],
      ['add', 'plus', 'Agregar a una playlist'],
      ['next', 'queue', 'Reproducir después'],
      ['radio', 'radio', 'Radio de esta canción'],
      ['aradio', 'radio', `Radio de ${primary(t.artist)}`],
      ['artist', 'user', 'Ver artista'],
      isDownloaded(t.id) ? ['undl', 'dl-ok', 'Quitar descarga'] : ['dl', 'dl', 'Descargar para escuchar sin internet'],
    ];
    if (playlist && playlist !== LIKED) opts.push(['remove', 'x', 'Quitar de esta playlist', 'danger']);
    if (queueIndex != null && queueIndex !== player.index) opts.push(['dequeue', 'x', 'Quitar de la fila', 'danger']);
    if (navigator.share && t.id) opts.push(['share', 'share', 'Compartir']);
    openSheet(
      `<div class="sheet-head"><img src="${esc(t.thumb)}" alt=""><div><b>${esc(t.title)}</b><span>${esc(t.artist)}</span></div></div>` +
        opts.map(([a, ic, label, cls]) => `<button class="opt ${cls || ''}" data-act="${a}">${icon(ic)}${esc(label)}</button>`).join(''),
      (act) => {
        if (act === 'like') toggleLike(t);
        if (act === 'add') setTimeout(() => addToPlaylistSheet(t), 300);
        if (act === 'next') {
          player.queue.splice(player.index + 1, 0, { ...t });
          if (player.index < 0) load(0, true);
          toast('Sonará después de esta');
        }
        if (act === 'radio') startSongRadio(t);
        if (act === 'aradio') startArtistRadio({ name: primary(t.artist) });
        if (act === 'dl') downloadTracks([t]);
        if (act === 'undl') {
          removeDownload(t.id).then(() => {
            toast('Descarga borrada');
            refreshTop();
          });
        }
        if (act === 'artist') {
          closePlayer();
          pushArtist({ name: primary(t.artist) });
        }
        if (act === 'remove') {
          const p = playlistByName(playlist);
          if (p) {
            removeFrom(p, t.id);
            saveLibrary();
            refreshTop();
            toast('Quitada de la playlist');
          }
        }
        if (act === 'dequeue') {
          player.queue.splice(queueIndex, 1);
          if (queueIndex < player.index) player.index--;
          renderQueue();
        }
        if (act === 'share') navigator.share({ title: t.title, text: `${t.title} · ${t.artist}`, url: `https://music.youtube.com/watch?v=${t.id}` }).catch(() => {});
      }
    );
  }

  function addToPlaylistSheet(t) {
    const own = library.playlists.filter((p) => p.name !== LIKED);
    openSheet(
      `<h3>Agregar a…</h3><button class="opt" data-act="new">${icon('plus')}Nueva playlist</button>` +
        own.map((p, i) => `<button class="opt" data-act="p${i}">${icon('library')}${esc(p.name)}</button>`).join(''),
      async (act) => {
        if (act === 'new') {
          setTimeout(() => newPlaylistSheet(t), 300);
          return;
        }
        const p = own[Number(act.slice(1))];
        try {
          await ensureId(t);
        } catch (_e) {
          return toast('No encontré esta canción');
        }
        toast(addTo(p, t) ? `Agregada a ${p.name}` : 'Ya estaba en la playlist');
        saveLibrary();
      }
    );
  }

  function newPlaylistSheet(t) {
    const close = openSheet(
      `<h3>Nueva playlist</h3><label class="field"><input id="plName" maxlength="60" placeholder="Nombre" autocomplete="off"></label>
       <div style="padding:6px 12px 8px"><button class="btn accent block" data-act="ok">Crear</button></div>`,
      async (act) => {
        if (act !== 'ok') return true;
        const name = $('#plName').value.trim();
        if (!name) return true;
        if (playlistByName(name)) {
          toast('Ya tienes una playlist con ese nombre');
          return true;
        }
        const p = { name, cover: '', source: '', createdAt: Date.now(), tracks: [] };
        library.playlists.push(p);
        if (t) {
          try {
            await ensureId(t);
            addTo(p, t);
          } catch (_e) {
            /* se crea vacía */
          }
        }
        saveLibrary();
        refreshTop();
        toast(`Playlist “${name}” creada`);
        close();
        return true;
      }
    );
    setTimeout(() => $('#plName')?.focus(), 350);
  }

  const primary = (a) =>
    String(a || '')
      .split(/\s*(?:,|&|feat\.?|ft\.?)\s*|\s+(?:x|con|y)\s+/i)[0]
      .trim();

  // ================= Radios =================
  async function startSongRadio(t) {
    toast('Preparando la radio…');
    try {
      const id = await ensureId(t);
      const r = await api(`/v1/music/radio/${encodeURIComponent(id)}`);
      const list = [t, ...r.tracks.filter((x) => key(x) !== key(t))];
      playList(list, 0, `Radio de “${t.title}”`, { radio: 'auto' });
      openPlayer();
    } catch (e) {
      toast(e.message);
    }
  }

  async function startArtistRadio({ dz, name }) {
    toast(`Sintonizando la radio de ${name}…`);
    try {
      const r = await api(`/v1/music/artist-radio?${qs({ dz, name })}`);
      if (!r.tracks.length) return toast('No encontré canciones de este artista');
      playList(r.tracks, 0, `Radio de ${r.artist.name}`, { radio: 'auto' });
      openPlayer();
    } catch (e) {
      toast(e.message);
    }
  }

  async function startMyRadio(period) {
    const favs = favorites(period, 14);
    if (!favs.length) return toast('Escucha unas canciones y tu radio se arma sola');
    const label = period === 'week' ? 'Tu radio semanal' : 'Tu radio mensual';
    toast(`Sintonizando ${label.toLowerCase()}…`);
    let mixed = [...favs];
    try {
      // Tus favoritas intercaladas con canciones parecidas a la que más escuchas.
      const seeds = favs.slice(0, 2).filter((t) => t.id);
      const radios = await Promise.all(seeds.map((s) => api(`/v1/music/radio/${encodeURIComponent(s.id)}`).catch(() => ({ tracks: [] }))));
      const have = new Set(favs.map(key));
      const fresh = radios.flatMap((r) => r.tracks).filter((t) => !have.has(key(t)) && have.add(key(t)));
      mixed = [];
      const a = [...favs].sort(() => Math.random() - 0.5);
      while (a.length || fresh.length) {
        if (a.length) mixed.push(a.shift());
        if (fresh.length) mixed.push(fresh.shift());
        if (fresh.length && mixed.length % 5 === 0) mixed.push(fresh.shift());
      }
    } catch (_e) {
      /* con tus favoritas basta */
    }
    playList(mixed.slice(0, 60), 0, label, { radio: 'auto' });
    openPlayer();
  }

  // ================= Pantalla: Inicio =================
  function greeting() {
    const h = new Date().getHours();
    return h < 6 ? 'Buenas noches' : h < 12 ? 'Buenos días' : h < 19 ? 'Buenas tardes' : 'Buenas noches';
  }

  function renderHome(v) {
    const name = (session?.user?.name || '').split(' ')[0];
    const period = settings.radioPeriod;
    const favs = favorites(period, 3);
    const recent = history.slice(0, 6).map(fromBackup);
    const recentId = registerList(recent, 'Escuchado recientemente', { radio: 'auto' });
    const installHint = isIOS && !standalone && !settings.hideInstall;
    v.innerHTML = `
      <div class="greet reveal">${esc(greeting())}${name ? `, ${esc(name)}` : ''}</div>
      <div class="top reveal" style="--i:1"><h1>Inicio</h1><button class="avatar press" id="acct" aria-label="Cuenta">${esc((name || 'M')[0].toUpperCase())}</button></div>
      ${
        installHint
          ? `<div class="install">${icon('share')}<div><b>Instala Marea en tu iPhone</b>Toca Compartir y luego “Agregar a inicio”.</div><button id="hideInstall" aria-label="Cerrar">${icon('x')}</button></div>`
          : ''
      }
      <div class="section reveal" style="--i:2">
        <div class="seg" id="periodSeg"><span class="knob"></span><button data-p="week" class="${period === 'week' ? 'on' : ''}">Semanal</button><button data-p="month" class="${period === 'month' ? 'on' : ''}">Mensual</button></div>
        <button class="radio-hero press" id="myRadio" style="display:block;width:calc(100% - 40px);text-align:left">
          <span class="go">${icon('play')}</span>
          <div class="fan">${[...favs, {}, {}, {}]
            .slice(0, 3)
            .reverse()
            .map((t) => `<img src="${esc(t.thumb || 'icons/icon-192.png')}" alt="">`)
            .join('')}</div>
          <div class="copy">
            <div class="kicker"><span class="live"></span>Radio en vivo</div>
            <h3>${period === 'week' ? 'Tu radio semanal' : 'Tu radio mensual'}</h3>
            <p>${favs.length ? `${esc(favs.map((t) => primary(t.artist)).filter((x, i, a) => a.indexOf(x) === i).slice(0, 3).join(', '))} y más` : 'Se arma con lo que más escuchas'}</p>
          </div>
        </button>
      </div>
      ${
        recent.length
          ? `<div class="section reveal" style="--i:3"><div class="quick">${recent
              .map(
                (t, i) =>
                  `<button class="press" data-list="${recentId}" data-i="${i}"><img src="${esc(t.thumb)}" alt="" loading="lazy"><b>${esc(t.title)}</b></button>`
              )
              .join('')}</div></div>`
          : ''
      }
      <div class="section reveal" style="--i:4" id="secArtists">
        <div class="section-head"><h2>Radios de artistas<small>De quienes más escuchas</small></h2></div>
        ${skeletonRail(4, 116, 150)}
      </div>
      <div class="section reveal" style="--i:5" id="secSimilar"></div>
      <div class="section reveal" style="--i:6" id="secCharts">
        <div class="section-head"><h2>Lo más sonado<small>Top México</small></h2><button id="allCharts">Ver todo</button></div>
        ${skeletonRail()}
      </div>`;

    const seg = $('#periodSeg', v);
    const knob = seg.querySelector('.knob');
    const placeKnob = () => {
      const on = seg.querySelector('button.on');
      knob.style.left = `${on.offsetLeft}px`;
      knob.style.width = `${on.offsetWidth}px`;
    };
    requestAnimationFrame(placeKnob);
    seg.addEventListener('click', (e) => {
      const b = e.target.closest('button');
      if (!b || b.dataset.p === settings.radioPeriod) return;
      settings.radioPeriod = b.dataset.p;
      saveSettings();
      haptic();
      renderHome(v);
    });
    $('#myRadio', v).addEventListener('click', () => startMyRadio(settings.radioPeriod));
    $('#acct', v).addEventListener('click', accountSheet);
    $('#hideInstall', v)?.addEventListener('click', () => {
      settings.hideInstall = true;
      saveSettings();
      v.querySelector('.install')?.remove();
    });
    loadHomeData(v);
  }

  let homeCache = null;
  async function loadHomeData(v) {
    const names = topArtists(8);
    const keyNames = names.join('|');
    try {
      if (!homeCache || homeCache.key !== keyNames || Date.now() - homeCache.at > 20 * 60e3) {
        const r = await api(`/v1/music/home?${qs({ artists: keyNames })}`);
        homeCache = { key: keyNames, at: Date.now(), ...r };
      }
    } catch (_e) {
      homeCache = homeCache || { charts: [], similar: [], mine: [] };
    }
    const { charts = [], similar = [], mine = [] } = homeCache;
    const secA = $('#secArtists', v);
    if (secA) {
      const artists = mine.length ? mine : similar.slice(0, 6);
      secA.innerHTML = artists.length
        ? `<div class="section-head"><h2>Radios de artistas<small>${mine.length ? 'De quienes más escuchas' : 'Para empezar'}</small></h2></div>
           <div class="rail">${artists.map((a) => artistCardHtml(a, { radio: true })).join('')}</div>`
        : '';
    }
    const secS = $('#secSimilar', v);
    if (secS && mine.length && similar.length) {
      secS.innerHTML = `<div class="section-head"><h2>Artistas similares<small>Parecidos a lo que más escuchas</small></h2></div>
        <div class="rail">${similar.map((a) => artistCardHtml(a, { sub: 'Artista' })).join('')}</div>`;
    }
    const secC = $('#secCharts', v);
    if (secC) {
      const id = registerList(charts, 'Lo más sonado', { radio: 'auto' });
      secC.querySelector('.rail').outerHTML = charts.length
        ? `<div class="rail">${charts.slice(0, 12).map((t, i) => cardHtml(t, id, i)).join('')}</div>`
        : '<p class="empty">No se pudo cargar. Desliza para intentar de nuevo.</p>';
      $('#allCharts', v)?.addEventListener('click', () =>
        pushView((c) => {
          c.innerHTML = `<div class="top"><h1>Lo más sonado</h1></div><div class="actions"><button class="btn primary" id="pa">${icon('play')}Reproducir</button><button class="btn" id="sh">${icon('shuffle')}Aleatorio</button></div>${listHtml(charts, 'Lo más sonado', { numbered: true, radio: 'auto' })}`;
          $('#pa', c).onclick = () => playList(charts, 0, 'Lo más sonado', { radio: 'auto' });
          $('#sh', c).onclick = () => playList(charts, 0, 'Lo más sonado', { radio: 'auto', shuffle: true });
        }, 'Lo más sonado')
      );
    }
  }

  // ================= Pantalla: Buscar =================
  const GENRES = [
    ['Corridos tumbados', '#1e90f0', '#0b4d86'],
    ['Reggaetón', '#ff4d6d', '#8a1630'],
    ['Pop en español', '#39d0d8', '#0d6a70'],
    ['Banda', '#f5a524', '#7a4a06'],
    ['Rock en español', '#7c5cff', '#33207a'],
    ['Cumbia', '#3ccf91', '#0f6a46'],
    ['Hip hop', '#ff8a3d', '#7a3510'],
    ['Baladas', '#c86bff', '#4e1b70'],
  ];

  function renderSearch(v) {
    v.innerHTML = `
      <div class="top"><h1>Buscar</h1></div>
      <div class="searchbar"><div class="searchbox">${icon('search')}<input id="q" type="search" placeholder="Canciones o artistas" autocomplete="off" autocorrect="off" enterkeyhint="search"><button class="clear" id="qClear" hidden aria-label="Borrar">${icon('x')}</button></div></div>
      <div id="sBody"></div>`;
    const q = $('#q', v);
    const body = $('#sBody', v);
    const idle = () => {
      body.innerHTML = `
        ${
          settings.recent.length
            ? `<div class="section-head"><h2>Recientes</h2><button id="clrRecent">Borrar</button></div><div class="chips">${settings.recent
                .map((r) => `<button class="chip press" data-q="${esc(r)}">${esc(r)}</button>`)
                .join('')}</div>`
            : ''
        }
        <div class="section"><div class="section-head"><h2>Explora</h2></div>
        <div class="genres">${GENRES.map(
          ([g, a, b], i) => `<button class="genre press reveal" style="--i:${i};background:linear-gradient(135deg,${a},${b})" data-q="${esc(g)}">${esc(g)}</button>`
        ).join('')}</div></div>`;
      $('#clrRecent', body)?.addEventListener('click', () => {
        settings.recent = [];
        saveSettings();
        idle();
      });
    };
    idle();

    let seq = 0; // búsquedas
    let sseq = 0; // sugerencias: una búsqueda las cancela
    const showSuggest = debounce(async (text) => {
      if (!text || document.activeElement !== q) return;
      const my = ++sseq;
      try {
        const r = await api(`/v1/music/suggest?${qs({ q: text })}`);
        if (my !== sseq || q.value.trim() !== text || document.activeElement !== q) return;
        body.innerHTML = `<div class="suggest">${r.suggestions
          .map((s) => `<button data-q="${esc(s)}">${icon('search')}${esc(s)}</button>`)
          .join('')}</div>`;
      } catch (_e) {
        /* nada */
      }
    }, 180);

    async function run(text) {
      text = text.trim();
      if (!text) return;
      q.value = text;
      q.blur();
      $('#qClear', v).hidden = false;
      settings.recent = [text, ...settings.recent.filter((r) => r.toLowerCase() !== text.toLowerCase())].slice(0, 8);
      saveSettings();
      const my = ++seq;
      sseq++;
      body.innerHTML = `<div class="list" style="padding:0 20px">${Array.from({ length: 7 }, () => '<div class="sk" style="height:56px;margin:10px 0"></div>').join('')}</div>`;
      try {
        const r = await api(`/v1/music/search?${qs({ q: text })}`);
        if (my !== seq) return;
        body.innerHTML =
          (r.artists.length
            ? `<div class="section-head"><h2>Artistas</h2></div><div class="rail">${r.artists.map((a) => artistCardHtml(a, { sub: 'Ver artista' })).join('')}</div>`
            : '') +
          `<div class="section"><div class="section-head"><h2>Canciones</h2></div>${
            r.songs.length ? listHtml(r.songs, `Búsqueda: ${text}`, { single: true }) : '<div class="empty"><b>Sin resultados</b>Prueba con otro nombre.</div>'
          }</div>`;
      } catch (e) {
        if (my !== seq) return;
        body.innerHTML = `<div class="empty"><b>No se pudo buscar</b>${esc(e.message)}</div>`;
      }
    }

    q.addEventListener('input', () => {
      const text = q.value.trim();
      $('#qClear', v).hidden = !text;
      if (!text) {
        seq++;
        sseq++;
        return idle();
      }
      showSuggest(text);
    });
    q.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') run(q.value);
    });
    $('#qClear', v).addEventListener('click', () => {
      q.value = '';
      $('#qClear', v).hidden = true;
      seq++;
      sseq++;
      idle();
      q.focus();
    });
    body.addEventListener('click', (e) => {
      const b = e.target.closest('[data-q]');
      if (b) run(b.dataset.q);
    });
  }

  // ================= Pantalla: Biblioteca =================
  function mosaic(p) {
    const covers = p.tracks.slice(0, 4).map((t) => t.cover || t.thumb);
    if (covers.length >= 4) return `<div class="mosaic" style="width:100%;height:100%">${covers.map((c) => `<img src="${esc(c)}" alt="">`).join('')}</div>`;
    if (covers.length) return `<img src="${esc(covers[0])}" alt="">`;
    return icon('library');
  }

  function renderLibrary(v) {
    const liked = ensureLiked();
    const own = library.playlists.filter((p) => p.name !== LIKED);
    v.innerHTML = `
      <div class="top"><h1>Biblioteca</h1><button class="avatar press" id="acct2">${esc(((session?.user?.name || 'M')[0] || 'M').toUpperCase())}</button></div>
      <button class="lib-tile press reveal" id="libLikes"><span class="icon likes">${icon('heart')}</span><div><b>Me gusta</b><span>${plural(liked.tracks.length, 'canción', 'canciones')}</span></div></button>
      <button class="lib-tile press reveal" style="--i:1" id="libDl"><span class="icon dls">${icon('dl')}</span><div><b>Descargas</b><span>${(() => {
        const list = Object.values(downloads);
        return list.length ? `${plural(list.length, 'canción', 'canciones')} · ${mb(list.reduce((a, x) => a + (x.size || 0), 0))} · sin internet` : 'Escucha sin internet';
      })()}</span></div></button>
      <button class="lib-tile press reveal" style="--i:1" id="libHist"><span class="icon hist">${icon('repeat')}</span><div><b>Historial</b><span>${plural(history.length, 'escuchada', 'escuchadas')}</span></div></button>
      ${own
        .map(
          (p, i) =>
            `<button class="lib-tile press reveal" style="--i:${i + 2}" data-pl="${esc(p.name)}"><span class="icon">${mosaic(p)}</span><div><b>${esc(p.name)}</b><span>Playlist · ${plural(p.tracks.length, 'canción', 'canciones')}</span></div></button>`
        )
        .join('')}
      <button class="lib-tile press reveal" style="--i:${own.length + 2}" id="libNew"><span class="icon new">${icon('plus')}</span><div><b>Nueva playlist</b><span>Junta tus canciones</span></div></button>
      <p class="note">${session ? 'Tus Me gusta y playlists se guardan en tu cuenta y se ven igual en la app de Android.' : ''}</p>`;
    $('#acct2', v).onclick = accountSheet;
    $('#libLikes', v).onclick = () => pushPlaylist(LIKED);
    $('#libHist', v).onclick = pushHistory;
    $('#libDl', v).onclick = pushDownloads;
    $('#libNew', v).onclick = () => newPlaylistSheet(null);
    $$('[data-pl]', v).forEach((b) => (b.onclick = () => pushPlaylist(b.dataset.pl)));
  }

  function refreshTop() {
    if (stacks.library[0]) renderLibrary(stacks.library[0]);
    const st = stacks[tab];
    const top = st[st.length - 1];
    top?._refresh?.();
  }

  function pushPlaylist(name) {
    const v = pushView((c) => {
      const p = playlistByName(name);
      if (!p) return;
      const tracks = p.tracks.map(fromBackup);
      const isLikes = p.name === LIKED;
      c.innerHTML = `
        <div class="pl-head reveal"><div class="pl-cover ${isLikes ? 'icon likes' : ''}" style="${isLikes ? 'background:linear-gradient(135deg,#ff4d6d,#ff8fa3 60%,#ffc2d1);color:#fff' : 'background:var(--card);overflow:hidden'}">${isLikes ? icon('heart') : mosaic(p)}</div>
        <h1>${esc(p.name)}</h1><small>${plural(tracks.length, 'canción', 'canciones')}</small></div>
        <div class="actions" style="justify-content:center">
          <button class="btn primary" id="pa">${icon('play')}Reproducir</button>
          <button class="btn" id="sh">${icon('shuffle')}Aleatorio</button>
          <button class="btn round" id="plDl" aria-label="Descargar todo">${icon(tracks.length && tracks.every((t) => isDownloaded(t.id)) ? 'dl-ok' : 'dl')}</button>
          ${isLikes ? '' : `<button class="btn round" id="plMore" aria-label="Más">${icon('more')}</button>`}
        </div>
        ${tracks.length ? listHtml(tracks, p.name, { playlist: p.name }) : `<div class="empty">${icon(isLikes ? 'heart-o' : 'library')}<b>${isLikes ? 'Todavía no hay Me gusta' : 'Playlist vacía'}</b>${isLikes ? 'Toca el corazón en cualquier canción.' : 'Agrega canciones desde el menú de cada una.'}</div>`}`;
      $('#pa', c).onclick = () => playList(tracks, 0, p.name);
      $('#sh', c).onclick = () => playList(tracks, 0, p.name, { shuffle: true });
      $('#plDl', c).onclick = () => (tracks.length ? downloadTracks(tracks) : toast('La playlist está vacía'));
      $('#plMore', c)?.addEventListener('click', () =>
        openSheet(`<h3>${esc(p.name)}</h3><button class="opt danger" data-act="del">${icon('x')}Borrar playlist</button>`, (act) => {
          if (act !== 'del') return;
          library.playlists = library.playlists.filter((x) => x !== p);
          tombstones[p.name.toLowerCase()] = p.tracks.map((t) => t.id);
          saveLibrary();
          popView();
          refreshTop();
          toast('Playlist borrada');
        })
      );
    }, name);
    v._refresh = () => {
      const c = v.querySelector('.content');
      c.innerHTML = '';
      v.remove();
      stacks[tab].pop();
      stacks[tab][stacks[tab].length - 1].classList.remove('pushed');
      pushPlaylist(name);
    };
  }

  function pushDownloads() {
    const v = pushView((c) => {
      const list = Object.values(downloads).sort((a, b) => (b.at || 0) - (a.at || 0));
      const tracks = list.map(fromBackup);
      const size = list.reduce((a, x) => a + (x.size || 0), 0);
      c.innerHTML = `
        <div class="pl-head reveal"><div class="pl-cover" style="background:linear-gradient(135deg,#3ccf91,#1e90f0);color:#06121b">${icon('dl')}</div>
        <h1>Descargas</h1><small>${plural(tracks.length, 'canción', 'canciones')} · ${mb(size)} en este teléfono</small></div>
        <div class="actions" style="justify-content:center">
          <button class="btn primary" id="pa" ${tracks.length ? '' : 'disabled'}>${icon('play')}Reproducir</button>
          <button class="btn" id="sh" ${tracks.length ? '' : 'disabled'}>${icon('shuffle')}Aleatorio</button>
          ${tracks.length ? `<button class="btn round" id="dlMore" aria-label="Más">${icon('more')}</button>` : ''}
        </div>
        ${tracks.length ? listHtml(tracks, 'Descargas') : `<div class="empty">${icon('dl')}<b>Nada descargado todavía</b>En cualquier canción toca ••• y “Descargar”, o descarga una playlist completa.</div>`}`;
      $('#pa', c).onclick = () => tracks.length && playList(tracks, 0, 'Descargas');
      $('#sh', c).onclick = () => tracks.length && playList(tracks, 0, 'Descargas', { shuffle: true });
      $('#dlMore', c)?.addEventListener('click', () =>
        openSheet(`<h3>Descargas</h3><button class="opt danger" data-act="all">${icon('x')}Borrar todas las descargas</button>`, async (act) => {
          if (act !== 'all') return;
          for (const id of Object.keys(downloads)) await removeDownload(id);
          toast('Descargas borradas');
          refreshTop();
        })
      );
    }, 'Descargas');
    v._refresh = () => {
      v.remove();
      stacks[tab].pop();
      stacks[tab][stacks[tab].length - 1].classList.remove('pushed');
      pushDownloads();
    };
  }

  function pushHistory() {
    pushView((c) => {
      const tracks = history.map(fromBackup);
      c.innerHTML = `<div class="top"><h1>Historial</h1></div>${
        tracks.length ? listHtml(tracks, 'Historial', { radio: 'auto' }) : '<div class="empty"><b>Nada por aquí</b>Lo que escuches aparecerá aquí.</div>'
      }`;
    }, 'Historial');
  }

  // ================= Pantalla: Artista =================
  function pushArtist({ dz, name }) {
    pushView(async (c, v) => {
      c.innerHTML = `<div class="hero"><div class="sk" style="position:absolute;inset:0;border-radius:0"></div><div class="hero-copy"><h1>${esc(name || '')}</h1></div></div>${skeletonRail(1, 340, 46)}`;
      try {
        const r = await api(`/v1/music/artist?${qs({ dz, name })}`);
        const a = r.artist;
        v.querySelector('.nav-title').textContent = a.name;
        const fans = a.fans ? `${new Intl.NumberFormat('es-MX', { notation: 'compact' }).format(a.fans)} fans` : 'Artista';
        c.innerHTML = `
          <div class="hero"><img src="${esc(a.picture)}" alt=""><div class="hero-copy"><small>${esc(fans)}</small><h1>${esc(a.name)}</h1></div></div>
          <div class="actions"><button class="btn accent" id="ar">${icon('radio')}Radio</button><button class="btn" id="sh">${icon('shuffle')}Aleatorio</button></div>
          <div class="section"><div class="section-head"><h2>Populares</h2></div>${listHtml(r.tracks.slice(0, 10), a.name, { numbered: true, radio: 'auto' })}</div>
          ${r.tracks.length > 10 ? `<div class="section"><div class="section-head"><h2>Más canciones</h2></div>${listHtml(r.tracks.slice(10), a.name, { radio: 'auto' })}</div>` : ''}
          ${r.similar.length ? `<div class="section"><div class="section-head"><h2>Artistas similares</h2></div><div class="rail">${r.similar.map((s) => artistCardHtml(s, { sub: 'Artista' })).join('')}</div></div>` : ''}
          ${r.similar.length ? `<div class="section"><div class="section-head"><h2>Radios parecidas</h2></div><div class="rail">${r.similar.slice(0, 8).map((s) => artistCardHtml(s, { radio: true })).join('')}</div></div>` : ''}`;
        $('#ar', c).onclick = () => startArtistRadio({ dz: a.dz, name: a.name });
        $('#sh', c).onclick = () => playList(r.tracks, 0, a.name, { radio: 'auto', shuffle: true });
        // Parallax de la foto al deslizar.
        const img = c.querySelector('.hero img');
        v.addEventListener(
          'scroll',
          () => {
            const y = v.scrollTop;
            img.style.transform = y < 0 ? `scale(${1 - y / 300})` : `translateY(${y * 0.4}px)`;
          },
          { passive: true }
        );
      } catch (e) {
        c.innerHTML = `<div class="empty" style="padding-top:120px"><b>No se pudo abrir</b>${esc(e.message)}</div>`;
      }
    }, name);
  }

  // ================= Cuenta =================
  function accountSheet() {
    const u = session?.user || {};
    const sub = session?.subscription;
    openSheet(
      `<div class="sheet-head"><span class="avatar" style="width:52px;height:52px;border-radius:50%;display:grid;place-items:center;background:linear-gradient(135deg,var(--accent),var(--aqua));color:#06121b;font-weight:800;font-size:22px">${esc((u.name || 'M')[0].toUpperCase())}</span><div><b>${esc(u.name || 'Tu cuenta')}</b><span>${esc(u.email || '')}</span></div></div>
       <div style="padding:6px 12px 10px;color:var(--muted);font-size:14px">${sub?.active ? `Plan ${esc(sub.planLabel)} · Premium` : 'Plan gratis'}</div>
       <button class="opt" data-act="sync">${icon('repeat')}Sincronizar ahora</button>
       ${isIOS && !standalone ? `<button class="opt" data-act="install">${icon('share')}Instalar en el iPhone</button>` : ''}
       <button class="opt" data-act="apk">${icon('down')}App para Android</button>
       <button class="opt danger" data-act="out">${icon('x')}Cerrar sesión</button>`,
      async (act) => {
        if (act === 'sync') {
          toast('Sincronizando…');
          try {
            await cloudSync();
            refreshTop();
            toast('Listo: todo guardado en tu cuenta');
          } catch (e) {
            toast(e.message);
          }
        }
        if (act === 'install') toast('Toca Compartir (cuadro con flecha) y luego “Agregar a inicio”');
        if (act === 'apk') location.href = '/';
        if (act === 'out') signOut();
      }
    );
  }

  // ================= Entrar / Premium =================
  function renderLogin(mode = 'login', msg = '') {
    document.body.classList.add('signed-out');
    $('#tabs').hidden = true;
    $('#mini').hidden = true;
    stackEl.innerHTML = '';
    const v = makeView();
    v.style.paddingBottom = '0';
    stackEl.appendChild(v);
    const reg = mode === 'register';
    v.innerHTML = `
      <form class="login" id="loginForm" autocomplete="on">
        <svg class="logo"><use href="#logo"/></svg>
        <h1>${reg ? 'Crea tu cuenta de <em>Marea</em>' : 'Tu música,<br><em>a tu ritmo.</em>'}</h1>
        <p class="lead">${reg ? 'La misma cuenta sirve en la app de Android y aquí.' : 'Entra con tu cuenta de Marea. Tus Me gusta y playlists te esperan.'}</p>
        ${reg ? '<label class="field"><span>Nombre</span><input name="name" autocomplete="name" required maxlength="60"></label>' : ''}
        <label class="field"><span>Correo</span><input name="email" type="email" autocomplete="email" inputmode="email" required></label>
        <label class="field"><span>Contraseña</span><input name="password" type="password" autocomplete="${reg ? 'new-password' : 'current-password'}" required minlength="6"></label>
        <div class="form-error" id="loginErr">${esc(msg)}</div>
        <button class="btn accent block" type="submit" id="loginBtn">${reg ? 'Crear cuenta' : 'Entrar'}</button>
        <button class="link" type="button" id="swap">${reg ? 'Ya tengo cuenta' : 'Crear una cuenta'}</button>
        ${isIOS && !standalone ? '<p class="note">Tip: en Safari toca Compartir → “Agregar a inicio” para tener Marea como app.</p>' : ''}
      </form>`;
    $('#swap', v).onclick = () => renderLogin(reg ? 'login' : 'register');
    $('#loginForm', v).addEventListener('submit', async (e) => {
      e.preventDefault();
      const f = new FormData(e.target);
      const btn = $('#loginBtn', v);
      btn.disabled = true;
      btn.textContent = 'Un momento…';
      try {
        const body = {
          email: f.get('email'),
          password: f.get('password'),
          name: f.get('name') || undefined,
          deviceId: deviceId(),
          deviceName: isIOS ? 'iPhone (web)' : 'Navegador',
        };
        const r = await api(reg ? '/v1/auth/register' : '/v1/auth/login', { method: 'POST', body, auth: false });
        session = { token: r.token, user: r.user, subscription: r.subscription };
        store.set('session', session);
        await start();
      } catch (err) {
        $('#loginErr', v).textContent = err.message;
        btn.disabled = false;
        btn.textContent = reg ? 'Crear cuenta' : 'Entrar';
      }
    });
  }

  function deviceId() {
    let id = store.get('deviceId', null);
    if (!id) {
      id = (crypto.randomUUID?.() || String(Math.random()).slice(2)) + '-web';
      store.set('deviceId', id);
    }
    return id;
  }

  let gateShown = false;
  function showPremiumGate() {
    if (gateShown) return;
    gateShown = true;
    audio.pause();
    $('#tabs').hidden = true;
    $('#mini').hidden = true;
    stackEl.innerHTML = '';
    const v = makeView();
    stackEl.appendChild(v);
    v.innerHTML = `
      <form class="login" id="codeForm">
        <svg class="logo"><use href="#logo"/></svg>
        <h1>Marea web es <em>Premium</em></h1>
        <p class="lead">Tu cuenta está en el plan gratis. Pon el código de invitación que te dio tu proveedor (MAREA-XXXX-XXXX) para usar Marea en el iPhone.</p>
        <label class="field"><span>Código</span><input name="code" autocomplete="off" autocapitalize="characters" required placeholder="MAREA-XXXX-XXXX"></label>
        <div class="form-error" id="codeErr"></div>
        <button class="btn accent block" type="submit">Activar Premium</button>
        <button class="link" type="button" id="outBtn">Cerrar sesión</button>
      </form>`;
    $('#outBtn', v).onclick = () => signOut();
    $('#codeForm', v).addEventListener('submit', async (e) => {
      e.preventDefault();
      try {
        const r = await api('/v1/subscription/redeem', {
          method: 'POST',
          body: { code: new FormData(e.target).get('code'), deviceId: deviceId(), deviceName: 'iPhone (web)' },
        });
        session.subscription = r.subscription;
        store.set('session', session);
        gateShown = false;
        toast('¡Listo! Ya eres Premium');
        start();
      } catch (err) {
        if (err.status !== 402) $('#codeErr', v).textContent = err.message;
      }
    });
  }

  async function signOut(expired = false) {
    try {
      if (!expired && session) await api('/v1/auth/logout', { method: 'POST' }).catch(() => {});
    } finally {
      audio.pause();
      audio.removeAttribute('src');
      session = null;
      streamKey = null;
      for (const k of ['session', 'streamKey', 'library', 'history', 'tombstones', 'remotePrefs', 'downloads']) store.del(k);
      downloads = {};
      window.caches?.delete(DL_CACHE).catch(() => {});
      library = { playlists: [] };
      history = [];
      tombstones = {};
      remotePrefs = {};
      ensureLiked();
      player.queue = [];
      player.index = -1;
      closePlayer();
      renderLogin('login', expired ? 'Tu sesión se cerró. Vuelve a entrar.' : '');
    }
  }

  // ================= Arranque =================
  async function start() {
    document.body.classList.remove('signed-out');
    gateShown = false;
    stackEl.innerHTML = '';
    $('#tabs').hidden = false;
    tab = 'home';
    $$('.tabs button').forEach((b, i) => b.classList.toggle('on', i === 0));
    $('#tabPill').style.transform = 'translateX(0)';
    // Revisa la cuenta (plan al día) y trae tu biblioteca de la nube.
    try {
      const me = await api('/v1/me');
      session.user = me.user || session.user;
      session.subscription = me.subscription ?? session.subscription;
      store.set('session', session);
    } catch (e) {
      if (!session) return;
    }
    if (!session) return;
    try {
      await ensureStreamKey();
    } catch (e) {
      if (e.status === 402) return;
    }
    if (gateShown) return;
    mountRoot('home', renderHome);
    mountRoot('search', renderSearch).hidden = true;
    mountRoot('library', renderLibrary).hidden = true;
    if (player.current) $('#mini').hidden = false;
    cloudSync()
      .then(() => {
        renderLibrary(stacks.library[0]);
        if (stacks.home.length === 1) renderHome(stacks.home[0]);
      })
      .catch(() => {});
  }

  if ('serviceWorker' in navigator) {
    navigator.serviceWorker.register('sw.js', { scope: './' }).catch(() => {});
  }
  // Al volver a la app (iOS la congela en segundo plano), sincroniza.
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible' && session) cloudSync().catch(() => {});
  });

  if (session?.token) start();
  else renderLogin();
})();
