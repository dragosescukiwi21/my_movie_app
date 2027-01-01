// Runs in the server's page (any frame for now). Reports the page's <video> to the app and obeys the remote.
// Driven by media events, never by polling the layout, so the page stays idle while the film plays.
// WebFilm.kt calls this with { sync, maxWidth, quality, start, subtitleSize, subtitleBox, subtitleDelay }.
((config = {}) => {
  if (!window.TvBridge) return;
  const bridge = window.TvBridge;
  let video = null, start = Number(config.start) || 0, speed = 1, drift = 0, sampled = 0, codec = '';
  let levels = [], subsList = [], pendingSubs = [];
  let fps = 0, fpsStart = null, fpsRef = null, fpsTimer = 0;

  // The app's subtitle size and box, applied to the page's own cues. CSS, so it changes without a reload.
  const applyStyle = (size, box) => {
    const css = `video::cue { color: #fff !important; font-family: sans-serif; font-size: ${((size ?? 0.053) * 100).toFixed(2)}vh !important; ` +
      `background-color: ${box ? 'rgba(0,0,0,.7)' : 'transparent'} !important; ${box ? '' : 'text-shadow: 0 0 2px #000, 0 0 2px #000 !important;'} } ` +
      // Keep the subtitles a little way off the bottom edge of the screen.
      `video::-webkit-media-text-track-container { transform: translateY(-10vh) !important; }`;
    const put = () => {
      let el = document.getElementById('tv-cue-style');
      if (!el) { el = document.createElement('style'); el.id = 'tv-cue-style'; (document.head || document.documentElement).appendChild(el); }
      el.textContent = css;
    };
    if (document.head || document.documentElement) put(); else document.addEventListener('DOMContentLoaded', put, { once: true });
  };
  applyStyle(config.subtitleSize, config.subtitleBox);

  // The app draws the only controls; hide the page's own bars, buttons and gradients, plus the
  // browser's native video controls (their big play button also toggles play/pause behind the app).
  const hideLegacy = () => {
    const css = '.vp-controls, .vp-controls * { display: none !important; } ' +
      'video::-webkit-media-controls, video::-webkit-media-controls-enclosure, video::-webkit-media-controls-panel, ' +
      'video::-webkit-media-controls-play-button, video::-webkit-media-controls-start-playback-button { display: none !important; } ' +
      'div[class*="from-black/70"], div[class*="from-black/80"] { display: none !important; } ' +
      // The page's own custom subtitle layer and its "Playback failed" overlay; the app draws both.
      'div[class*="z-40"][class*="pointer-events-none"][class*="inset-x-0"] { display: none !important; } ' +
      'div[class*="z-30"][class*="bg-black/90"] { display: none !important; }';
    const put = () => {
      let el = document.getElementById('tv-hide-legacy');
      if (!el) { el = document.createElement('style'); el.id = 'tv-hide-legacy'; (document.head || document.documentElement).appendChild(el); }
      el.textContent = css;
    };
    if (document.head || document.documentElement) put(); else document.addEventListener('DOMContentLoaded', put, { once: true });
  };
  hideLegacy();

  // Count downloaded bytes so the app can show live network speed in its stats overlay.
  let netBytes = 0;
  try {
    const xOpen = XMLHttpRequest.prototype.open, xSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (method, url) { this._tvUrl = String(url); return xOpen.apply(this, arguments); };
    XMLHttpRequest.prototype.send = function () {
      let got = 0;
      this.addEventListener('progress', (e) => {
        if (e.loaded > got) { netBytes += e.loaded - got; got = e.loaded; }
      });
      this.addEventListener('load', () => {
        const r = this.response;
        const n = r && typeof r === 'object' && 'byteLength' in r ? r.byteLength : (typeof r === 'string' ? r.length : 0);
        if (n > got) { netBytes += n - got; got = n; }
      });
      return xSend.apply(this, arguments);
    };
  } catch (e) {}
  try {
    const f0 = window.fetch;
    if (f0) window.fetch = function (input, init) {
      return f0.apply(this, arguments).then((res) => {
        const len = Number(res.headers && res.headers.get('content-length')) || 0;
        if (len > 0) netBytes += len;
        return res;
      });
    };
  } catch (e) {}
  const netSamples = [];
  const netMbps = () => {
    const t = performance.now();
    netSamples.push([t, netBytes]);
    while (netSamples.length > 1 && t - netSamples[0][0] > 4000) netSamples.shift();
    const dt = (t - netSamples[0][0]) / 1000;
    return dt >= 0.4 ? Math.max(0, netBytes - netSamples[0][1]) * 8 / dt / 1e6 : 0;
  };

  // The page keeps its own progress and player preferences in localStorage. It only posts the documented
  // MEDIA_DATA/PLAYER_EVENT messages to a parent frame, and the app loads the page top-level, so read the
  // storage directly and watch every write instead.
  const PROGRESS_KEY = 'atlantic:progress', OLD_PROGRESS_KEY = 'vidoraProgress', SETTINGS_KEY = 'atlantic:playback-settings';
  const mediaId = Number(config.id) || 0, mediaKey = mediaId ? `movie:${mediaId}` : '';
  const readJson = (key) => {
    try { const raw = localStorage.getItem(key); return raw ? JSON.parse(raw) : null; } catch (e) { return null; }
  };
  const readProgress = () => {
    const found = [];
    const stored = readJson(PROGRESS_KEY);
    const items = stored?.state?.items ?? stored?.items ?? {};
    const item = mediaKey ? items[mediaKey] : null;
    if (item?.progress) found.push({
      watched: Number(item.progress.watched) || 0, duration: Number(item.progress.duration) || 0,
      updatedAt: Number(item.updatedAt) || 0,
    });
    if (mediaId) {
      const old = readJson(OLD_PROGRESS_KEY)?.[String(mediaId)];
      if (old?.progress) found.push({
        watched: Number(old.progress.watched) || 0, duration: Number(old.progress.duration) || 0,
        updatedAt: Number(old.last_updated) || 0,
      });
    }
    found.sort((a, b) => b.updatedAt - a.updatedAt || b.watched - a.watched);
    return found[0] ?? { watched: 0, duration: 0, updatedAt: 0 };
  };
  const sendProgress = () => {
    if (!mediaId) return;
    const p = readProgress();
    bridge.postMessage(JSON.stringify({ kind: 'progress', watched: p.watched, duration: p.duration, updatedAt: p.updatedAt }));
  };
  const sendSettings = () => {
    const stored = readJson(SETTINGS_KEY);
    const s = stored?.state ?? stored;
    if (!s || typeof s !== 'object') return;
    const order = Array.isArray(s.sourceOrder) ? s.sourceOrder.filter((x) => typeof x === 'string') : [];
    const last = mediaKey && s.lastWorkingSources ? s.lastWorkingSources[mediaKey] : '';
    bridge.postMessage(JSON.stringify({
      kind: 'settings', sourceOrder: order, source: typeof last === 'string' ? last : '',
      seekSeconds: Number(s.seekSeconds) || 10, autoEnableSubtitles: !!s.autoEnableSubtitles,
      useNativeSubtitles: !!s.useNativeSubtitles, autoNextEpisode: !!s.autoNextEpisode,
      useLastWorkingSource: !!s.useLastWorkingSource,
    }));
  };
  let progressTimer = 0, settingsTimer = 0;
  const noteStorage = (key) => {
    if (key === PROGRESS_KEY || key === OLD_PROGRESS_KEY) {
      if (!progressTimer) progressTimer = setTimeout(() => { progressTimer = 0; sendProgress(); }, 150);
    } else if (key === SETTINGS_KEY) {
      if (!settingsTimer) settingsTimer = setTimeout(() => { settingsTimer = 0; sendSettings(); }, 150);
    }
  };
  try {
    const setItem = Storage.prototype.setItem, removeItem = Storage.prototype.removeItem, clear = Storage.prototype.clear;
    Storage.prototype.setItem = function (k, v) {
      const r = setItem.call(this, k, v);
      try { if (this === window.localStorage) noteStorage(String(k)); } catch (e) {}
      return r;
    };
    Storage.prototype.removeItem = function (k) {
      const r = removeItem.call(this, k);
      try { if (this === window.localStorage) noteStorage(String(k)); } catch (e) {}
      return r;
    };
    Storage.prototype.clear = function () {
      const r = clear.call(this);
      try { if (this === window.localStorage) { noteStorage(PROGRESS_KEY); noteStorage(SETTINGS_KEY); } } catch (e) {}
      return r;
    };
    sendProgress();
    sendSettings();
  } catch (e) {}
  try {
    // Kept for when the page is loaded in a frame: the documented events arrive here.
    addEventListener('message', (e) => {
      if (e.origin !== 'https://vidora.ac' && e.origin !== location.origin) return;
      const d = e.data;
      if (!d || typeof d !== 'object') return;
      if (d.type === 'PLAYER_EVENT' && d.data) {
        const p = d.data;
        if (p.event === 'timeupdate') return;
        bridge.postMessage(JSON.stringify({ kind: 'event', event: String(p.event || ''), pos: Number(p.currentTime) || 0, dur: Number(p.duration) || 0, id: Number(p.tmdbId) || 0, media: String(p.mediaType || '') }));
      } else if (d.type === 'MEDIA_DATA' && d.data && mediaId) {
        const item = d.data[String(mediaId)];
        if (item?.progress) bridge.postMessage(JSON.stringify({
          kind: 'progress', watched: Number(item.progress.watched) || 0,
          duration: Number(item.progress.duration) || 0, updatedAt: Number(item.last_updated) || 0,
        }));
      }
    });
  } catch (e) {}

  // Only the remote ends a pause. The page's own player can start the film again by itself, and opening its hidden
  // settings (below) can count as a click on its picture, so what the page asks for is ignored at those times.
  let held = false, resumes = 0; // resumes: how often the page tried, for the live stats
  const realPlay = HTMLMediaElement.prototype.play, realPause = HTMLMediaElement.prototype.pause;
  HTMLMediaElement.prototype.play = function () {
    if (this !== video || !(held || internalClick)) return realPlay.call(this);
    resumes++;
    return Promise.resolve();
  };
  HTMLMediaElement.prototype.pause = function () { if (this !== video || !internalClick) realPause.call(this); };
  const hold = (on) => {
    held = on;
    if (on) realPause.call(video); else realPlay.call(video).catch(() => {});
  };

  // The app hides the page's menus, so drive the page's player choices from its own React props: open its
  // (hidden) settings popup once and read the source/audio lists and callbacks from that component's fiber.
  let popupEl = null, popupClicked = false, internalClick = false;
  const fiberOf = (el) => {
    const key = Object.keys(el).find((k) => k.startsWith('__reactFiber$') || k.startsWith('__reactInternalInstance$'));
    return key ? el[key] : null;
  };
  const propsFrom = (start) => {
    for (let f = start, n = 0; f && n < 80; f = f.return, n++) {
      const p = f.memoizedProps;
      if (p && typeof p === 'object' && Array.isArray(p.sources) && typeof p.onSelectSource === 'function') return p;
    }
    return null;
  };
  const playerProps = () => {
    if (popupEl && !popupEl.isConnected) { popupEl = null; popupClicked = false; }
    if (popupEl) {
      const f = fiberOf(popupEl);
      const p = (f && (propsFrom(f) || (f.alternate && propsFrom(f.alternate)))) || null;
      if (p) return p;
    }
    const btn = document.querySelector('.vp-controls button[aria-label="Settings"]');
    if (!btn) return null;
    if (!popupClicked) {
      popupClicked = true;
      try { internalClick = true; btn.click(); } catch (e) {} finally { setTimeout(() => { internalClick = false; }); }
    }
    const found = [];
    const wrapper = btn.parentElement;
    if (wrapper) for (const c of wrapper.children) if (c !== btn && c.nodeType === 1) found.push(c);
    for (const c of document.querySelectorAll('.vp-controls *')) if (found.indexOf(c) < 0 && c !== btn) found.push(c);
    for (const c of found) {
      const f = fiberOf(c);
      if (!f) continue;
      const p = propsFrom(f) || (f.alternate && propsFrom(f.alternate));
      if (p) { popupEl = c; return p; }
    }
    return null;
  };
  // Looking through the page is slow, so while the film plays do it once a second, or less if nothing was found.
  let lastChoices = null, choicesAt = -Infinity;
  const choices = (fresh) => {
    if (!fresh && performance.now() - choicesAt < (lastChoices ? 1000 : 3000)) return lastChoices;
    choicesAt = performance.now();
    return (lastChoices = readChoices());
  };
  const readChoices = () => {
    const p = playerProps();
    if (!p) return null;
    const srcs = (p.sources || []).map((x, i) => (typeof x === 'string' && x ? x : `Source ${i + 1}`));
    const bad = p.unsupportedSources || [];
    return {
      srcs, srcBad: srcs.map((_, i) => !!bad[i]),
      src: Number.isInteger(p.selectedSourceIndex) ? p.selectedSourceIndex : -1,
    };
  };

  // All sources failed: the page shows its own "Playback failed." overlay. Tell the app once, so it can show
  // its own message instead of an empty screen.
  let failedSent = false;
  const checkFailed = () => {
    if (failedSent) return;
    for (const el of document.querySelectorAll('div[class*="z-30"][class*="bg-black/90"]')) {
      if (/Playback failed\./.test(el.textContent || '')) {
        failedSent = true;
        clearInterval(failureCheck);
        bridge.postMessage(JSON.stringify({ kind: 'failed', reason: String(el.textContent || '').trim().slice(0, 120) }));
        return;
      }
    }
  };
  // A look every 2 s costs far less than watching every change the page makes while the film plays.
  const failureCheck = setInterval(checkFailed, 2000);

  const wrap = (proto, name, get, set) => {
    const d = Object.getOwnPropertyDescriptor(proto, name);
    Object.defineProperty(proto, name, { ...d, get() { return get(d.get.call(this), this); }, ...(set && { set(v) { d.set.call(this, set(v, this)); } }) });
  };

  // WebView can't see the delay the TV adds to sound, so the picture runs ahead. The app's delay places the sound
  // earlier (or later) in the video's buffer, and can change while the film plays:
  // - each piece of MP4 sound gets a new start time as the page adds it, also when it shares a buffer with the picture;
  // - a small copy of the buffered sound is kept, and added again over the old one when the delay changes.
  // The page is always shown the times it expects.
  let sync = Number(config.sync) || 0, setSync = (v) => { sync = v; };
  let audioKind = ''; // 'separate', 'muxed' (one buffer with the picture), or '' when the sound can't be moved
  if (window.MediaSource) {
    const SB = SourceBuffer.prototype, MS = MediaSource.prototype;
    const real = {}; // the browser's own versions
    for (const n of ['updating', 'timestampOffset', 'buffered']) real[n] = Object.getOwnPropertyDescriptor(SB, n);
    for (const n of ['appendBuffer', 'remove', 'abort', 'changeType']) real[n] = SB[n];
    const add = MS.addSourceBuffer, endOfStream = MS.endOfStream, duration = Object.getOwnPropertyDescriptor(MS, 'duration');
    const states = new WeakMap(), live = new Set();
    const updating = (st) => real.updating.get.call(st.b);
    const MOVED = 0.0005;

    // MP4 boxes. Positions are from the start of the added data.
    const typeAt = (d, p) => String.fromCharCode(d.getUint8(p + 4), d.getUint8(p + 5), d.getUint8(p + 6), d.getUint8(p + 7));
    const boxes = (d, from, to) => {
      const out = [];
      for (let p = from; p + 8 <= to;) {
        let size = d.getUint32(p), head = 8;
        if (size === 1 && p + 16 <= to) { size = Number(d.getBigUint64(p + 8)); head = 16; } else if (size === 0) size = to - p;
        if (size < head) break;
        out.push({ type: typeAt(d, p), at: p, body: p + head, end: p + size });
        p += size;
      }
      return out;
    };
    const find = (d, box, ...path) => path.reduce((b, t) => b && boxes(d, b.body, b.end).find((x) => x.type === t), box);

    /** The sound tracks a film header describes, by track number. */
    const readInit = (d, moov) => {
      const tracks = new Map();
      let picture = false;
      for (const trak of boxes(d, moov.body, moov.end).filter((x) => x.type === 'trak')) {
        const tkhd = find(d, trak, 'tkhd'), mdhd = find(d, trak, 'mdia', 'mdhd'), hdlr = find(d, trak, 'mdia', 'hdlr'), stsd = find(d, trak, 'mdia', 'minf', 'stbl', 'stsd');
        if (!tkhd || !mdhd || !hdlr) continue;
        const kind = typeAt(d, hdlr.body + 4);
        if (kind === 'vide') picture = true;
        if (kind !== 'soun') continue;
        tracks.set(d.getUint32(tkhd.body + (d.getUint8(tkhd.body) ? 20 : 12)), {
          scale: d.getUint32(mdhd.body + (d.getUint8(mdhd.body) ? 20 : 12)),
          locked: !stsd || typeAt(d, stsd.body + 8) === 'enca', dur: 0, size: 0,
        });
      }
      for (const x of boxes(d, moov.body, moov.end).filter((b) => b.type === 'mvex').flatMap((b) => boxes(d, b.body, b.end))) {
        const t = x.type === 'trex' && tracks.get(d.getUint32(x.body + 4));
        if (t) { t.dur = d.getUint32(x.body + 12); t.size = d.getUint32(x.body + 16); }
      }
      return { tracks, picture };
    };

    /** One track's sound in a fragment: its start time, and a copy of its samples when they can be read. */
    const readSound = (d, u8, moof, traf, init) => {
      const parts = boxes(d, traf.body, traf.end), tfhd = parts.find((x) => x.type === 'tfhd'), tfdt = parts.find((x) => x.type === 'tfdt');
      const track = tfhd && init.tracks.get(d.getUint32(tfhd.body + 4));
      if (!track || !tfdt) return null;
      const long = d.getUint8(tfdt.body) === 1;
      const s = { id: d.getUint32(tfhd.body + 4), scale: track.scale, tfdt: tfdt.body + 4, long, t: long ? Number(d.getBigUint64(tfdt.body + 4)) : d.getUint32(tfdt.body + 4), durs: [], sizes: [], ticks: 0, init };
      const f = d.getUint32(tfhd.body) & 0xffffff;
      let p = tfhd.body + 8, dur = track.dur, size = track.size;
      if (f & 1) p += 8;
      if (f & 2) p += 4;
      if (f & 8) { dur = d.getUint32(p); p += 4; }
      if (f & 16) size = d.getUint32(p);
      const pieces = [];
      let at = -1, ok = !track.locked && !(f & 1);
      for (const trun of parts.filter((x) => x.type === 'trun')) {
        const g = d.getUint32(trun.body) & 0xffffff, n = d.getUint32(trun.body + 4);
        let q = trun.body + 8, bytes = 0;
        if (g & 1) { at = moof.at + d.getInt32(q); q += 4; }
        if (g & 4) q += 4;
        for (let i = 0; i < n; i++) {
          const sd = g & 0x100 ? d.getUint32(q) : dur; if (g & 0x100) q += 4;
          const ss = g & 0x200 ? d.getUint32(q) : size; if (g & 0x200) q += 4;
          if (g & 0x400) q += 4;
          if (g & 0x800) q += 4;
          s.durs.push(sd); s.sizes.push(ss); s.ticks += sd; bytes += ss;
        }
        if (at < 0 || at + bytes > u8.length) ok = false; else pieces.push(u8.subarray(at, at + bytes));
        at += bytes;
      }
      if (ok && s.durs.length) s.data = join(pieces);
      return s;
    };
    const join = (list) => {
      const out = new Uint8Array(list.reduce((n, x) => n + x.length, 0));
      let p = 0;
      for (const x of list) { out.set(x, p); p += x.length; }
      return out;
    };

    /** A fragment with only this sound, starting at [t]. What would fall before 0 is left out. */
    const soundFragment = (s, t) => {
      let from = 0, skip = 0;
      while (from < s.durs.length && t < 0) { t += s.durs[from]; skip += s.sizes[from++]; }
      const n = s.durs.length - from;
      if (!n) return new Uint8Array(0);
      const data = s.data.subarray(skip), traf = 8 + 20 + 20 + 20 + n * 8, moof = 8 + 16 + traf;
      const out = new Uint8Array(moof + 8 + data.length), d = new DataView(out.buffer);
      let p = 0;
      const u32 = (...v) => { for (const x of v) { d.setUint32(p, x); p += 4; } };
      const box = (size, name) => { u32(size); for (const c of name) out[p++] = c.charCodeAt(0); };
      box(moof, 'moof'); box(16, 'mfhd'); u32(0, 1);
      box(traf, 'traf');
      box(20, 'tfhd'); u32(0x020020, s.id, 0x02000000);
      box(20, 'tfdt'); u32(0x01000000); d.setBigUint64(p, BigInt(t)); p += 8;
      box(20 + n * 8, 'trun'); u32(0x000301, n, moof + 8);
      for (let i = from; i < s.durs.length; i++) u32(s.durs[i], s.sizes[i]);
      box(8 + data.length, 'mdat');
      out.set(data, p);
      return out;
    };

    /** Adds the page's data with its sound moved. The page's own bytes are put back after, as it may add them again. */
    const append = (st, data) => {
      if (!st.mp4 || st.b.mode === 'sequence') return real.appendBuffer.call(st.b, data);
      const u8 = ArrayBuffer.isView(data) ? new Uint8Array(data.buffer, data.byteOffset, data.byteLength) : new Uint8Array(data);
      const d = new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
      const undo = [], extra = [], sounds = [];
      const put = (at, bytes) => { undo.push([at, u8.slice(at, at + bytes.length)]); u8.set(bytes, at); };
      const FREE = [0x66, 0x72, 0x65, 0x65];
      let init = st.init, next = 0, head = 0;
      try {
        const top = st.next < u8.length ? boxes(d, st.next, u8.length) : [];
        next = Math.max(0, (top.length ? top[top.length - 1].end : st.next) - u8.length);
        top.forEach((x, i) => {
          if (x.end > u8.length) return;
          if (x.type === 'ftyp') head = x.at;
          if (x.type === 'moov') { init = readInit(d, x); init.bytes = u8.slice(head, x.end); head = x.end; }
          if (x.type !== 'moof' || !init) return;
          const trafs = boxes(d, x.body, x.end).filter((t) => t.type === 'traf');
          let gone = 0;
          for (const traf of trafs) {
            const s = readSound(d, u8, x, traf, init);
            if (!s) continue;
            s.off = st.off;
            if (s.data) sounds.push(s);
            const t = s.t - Math.round(sync * s.scale);
            if (t === s.t) continue;
            if (t < 0 && s.data) {
              // Times can't be negative, so add the sound on its own, without what falls before 0.
              put(traf.at + 4, FREE); extra.push(soundFragment(s, t)); gone++;
            } else {
              const b = new DataView(new ArrayBuffer(s.long ? 8 : 4));
              if (s.long) b.setBigUint64(0, BigInt(Math.max(0, t))); else b.setUint32(0, Math.max(0, t));
              put(s.tfdt, new Uint8Array(b.buffer));
            }
          }
          if (gone && gone === trafs.length) {
            put(x.at + 4, FREE);
            if (top[i + 1]?.type === 'mdat') put(top[i + 1].at + 4, FREE);
          }
        });
      } catch (e) {
        // Not laid out as expected: add it untouched.
        for (const [at, bytes] of undo.reverse()) u8.set(bytes, at);
        undo.length = extra.length = sounds.length = 0;
      }
      try {
        real.appendBuffer.call(st.b, extra.length && !next ? join([u8, ...extra]) : data);
      } finally {
        for (const [at, bytes] of undo.reverse()) u8.set(bytes, at);
      }
      st.next = next;
      if (init !== st.init) { st.init = init; noteKind(st); }
      for (const s of sounds) keep(st, s);
      if (extra.length && next) st.dirty = true;
    };
    const startOf = (s) => s.t / s.scale + s.off, endOf = (s) => (s.t + s.ticks) / s.scale + s.off;
    const keep = (st, s) => {
      const from = startOf(s), to = endOf(s), old = video ? video.currentTime - 35 : -Infinity;
      st.sounds = st.sounds.filter((x) => endOf(x) > old && !(x.id === s.id && startOf(x) >= from - 0.01 && endOf(x) <= to + 0.01));
      st.sounds.push(s);
    };
    const noteKind = (st) => {
      if (st.sep) audioKind = 'separate';
      else if (st.init?.tracks.size) { st.muxed = true; audioKind = 'muxed'; }
    };

    /** Adds the kept sound again at the current delay, over what is there. The page doesn't see this happen. */
    const resend = (st) => {
      st.dirty = false;
      if (!st.sounds.length || st.ms.readyState === 'closed') return;
      const off = real.timestampOffset.get.call(st.b), parts = [];
      let init = st.init;
      for (const s of st.sounds) {
        if (s.init !== init) parts.push((init = s.init).bytes);
        parts.push(soundFragment(s, s.t + Math.round((s.off - off - sync) * s.scale)));
      }
      if (init !== st.init) parts.push(st.init.bytes);
      st.ended = st.ms.readyState === 'ended';
      st.busy = true;
      try { real.appendBuffer.call(st.b, join(parts)); } catch (e) { st.busy = false; }
    };
    const retime = (st) => {
      if (!st.mp4) real.timestampOffset.set.call(st.b, st.off - (st.sep ? sync : 0));
      else if (updating(st) || st.next) st.dirty = true;
      else resend(st);
    };
    setSync = (v) => {
      if (Math.abs(v - sync) < MOVED) return;
      sync = v;
      for (const st of live) {
        if (![...st.ms.sourceBuffers].includes(st.b)) live.delete(st);
        else if (st.sep || st.muxed) try { retime(st); } catch (e) {}
      }
    };

    /** Runs a page's call now, or right after the sound has been added again. */
    const call = (st, run, waits) => {
      if (!st.busy) return run();
      st.queue.push(run);
      if (waits) st.waiting = true;
    };
    const tell = (b, names) => { for (const n of names) b.dispatchEvent(new Event(n)); };
    const done = (st) => {
      st.busy = false;
      if (st.ended) { st.ended = false; try { endOfStream.call(st.ms); } catch (e) {} }
      if (st.dirty) { resend(st); if (st.busy) return; }
      const waited = st.waiting, queue = st.queue;
      st.queue = []; st.waiting = false;
      try { for (const run of queue) run(); } catch (e) { if (waited && !updating(st)) setTimeout(() => tell(st.b, ['error', 'updateend'])); }
      if (![...live].some((x) => x.ms === st.ms && x.busy)) for (const run of st.ms._tvLater?.splice(0) ?? []) try { run(); } catch (e) {}
    };
    const watch = (st) => {
      for (const n of ['updatestart', 'update', 'updateend', 'error', 'abort']) st.b.addEventListener(n, (e) => {
        if (!e.isTrusted) return;
        if (st.busy) { e.stopImmediatePropagation(); if (n === 'updateend') done(st); }
        else if (n === 'updateend' && st.dirty && !st.next) resend(st);
      }, true);
    };
    const later = (ms, run) => {
      if (![...live].some((st) => st.ms === ms && st.busy)) return run();
      (ms._tvLater ??= []).push(run);
    };

    MS.addSourceBuffer = function (type) {
      const b = add.call(this, type);
      for (const x of live) if (x.ms.readyState === 'closed') live.delete(x);
      const st = { b, ms: this, sep: /^audio\//i.test(type), mp4: /^(audio|video)\/mp4/i.test(type), off: 0, next: 0, sounds: [], queue: [] };
      states.set(b, st); live.add(st); watch(st);
      if (this.sourceBuffers.length === 1) audioKind = '';
      if (/^video\//i.test(type)) codec = /codecs="?([^"]*)/i.exec(type)?.[1] ?? type;
      noteKind(st);
      if (st.sep && !st.mp4) real.timestampOffset.set.call(b, -sync);
      return b;
    };
    MS.endOfStream = function (...a) { return later(this, () => endOfStream.apply(this, a)); };
    Object.defineProperty(MS, 'duration', { ...duration, set(v) { later(this, () => duration.set.call(this, v)); } });
    SB.appendBuffer = function (data) {
      const st = states.get(this);
      return st ? call(st, () => append(st, data), true) : real.appendBuffer.call(this, data);
    };
    SB.changeType = function (type) {
      const st = states.get(this);
      if (!st) return real.changeType.call(this, type);
      call(st, () => { real.changeType.call(this, type); st.mp4 = /\/mp4/i.test(type); st.sounds = []; st.init = null; st.next = 0; });
    };
    SB.abort = function () {
      const st = states.get(this);
      if (st) { st.next = 0; st.queue = []; if (st.waiting) { st.waiting = false; setTimeout(() => tell(this, ['abort', 'updateend'])); } }
      return st?.busy ? undefined : real.abort.call(this);
    };
    Object.defineProperty(SB, 'updating', { ...real.updating, get() { const st = states.get(this); return st?.busy ? !!st.waiting : real.updating.get.call(this); } });
    Object.defineProperty(SB, 'timestampOffset', {
      ...real.timestampOffset,
      get() { return states.get(this)?.off ?? real.timestampOffset.get.call(this); },
      set(v) {
        const st = states.get(this);
        if (!st) return real.timestampOffset.set.call(this, v);
        call(st, () => { real.timestampOffset.set.call(this, st.sep && !st.mp4 ? v - sync : v); st.off = Number(v); });
      },
    });
    Object.defineProperty(SB, 'buffered', {
      ...real.buffered,
      get() {
        const st = states.get(this), r = real.buffered.get.call(this);
        if (!st || !sync || !(st.sep || st.muxed)) return r;
        // Sound moved before 0 is cut off, so a range from the very start still starts there. A shared buffer
        // counts only where it has both, so the end (or start) that the sound left short is given back.
        const first = st.sep ? sync : Math.min(0, sync), last = st.sep ? sync : Math.max(0, sync), max = duration.get.call(st.ms);
        const start = (i) => (r.start(i) < 0.1 && sync > 0 ? r.start(i) : Math.max(0, r.start(i) + first));
        const end = (i) => (st.sep || !(max > 0) ? r.end(i) + last : Math.max(r.end(i), Math.min(max, r.end(i) + last)));
        return { length: r.length, start, end };
      },
    });
    SB.remove = function (from, to) {
      const st = states.get(this);
      // When the page clears what was already played, keep the last 30 s so a short jump back plays from the buffer.
      if (video && to <= video.currentTime) {
        to = Math.min(to, video.currentTime - 30);
        if (to <= from) {
          // Nothing to clear, but the page waits for these events before it adds any more video.
          setTimeout(() => tell(this, ['updatestart', 'update', 'updateend']));
          return;
        }
      }
      if (!st) return real.remove.call(this, from, to);
      call(st, () => {
        const shift = st.sep ? sync : 0, f = Math.max(0, from - shift);
        real.remove.call(this, f, shift ? Math.max(f + 0.001, to - shift) : to);
        st.sounds = st.sounds.filter((s) => startOf(s) < from - 0.01 || endOf(s) > to + 0.01);
        // In a shared buffer this also cut a little of the moved sound after the gap; put it back.
        if (st.muxed && sync && video && to > video.currentTime && to < duration.get.call(st.ms)) st.dirty = true;
      }, true);
    };
  }

  // The page's own subtitle list is JSON. Add its files as real <track>s, converting SRT to VTT.
  const toVtt = (text) => {
    if (/^\uFEFF?WEBVTT/i.test(text)) return text;
    // SRT uses a comma before the milliseconds; VTT uses a dot.
    return 'WEBVTT\n\n' + text.replace(/\r+/g, '').replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, '$1.$2');
  };
  const subFiles = new Map(); // each added TextTrack, with its file, <track> and the delay its lines have now
  let subDelay = Number(config.subtitleDelay) || 0;
  /** Moves a loaded track's lines to the current subtitle delay. Positive shows them later. */
  const shiftSub = (track) => {
    const s = subFiles.get(track), by = subDelay - s.shift;
    if (!by || !track.cues?.length) return;
    s.shift = subDelay;
    for (const c of [...track.cues]) { c.startTime += by; c.endTime += by; }
  };
  const addSubs = (list) => {
    const items = (Array.isArray(list) ? list : []).map((s) => ({
      label: s.label || s.language || s.lang || 'Subtitles',
      url: s.file || s.url,
      lang: s.lang || s.language || '',
    })).filter((s) => s.url);
    if (!items.length) return;
    subsList = items;
    if (!video) { pendingSubs = items; return; }
    for (const s of items) {
      if ([...video.textTracks].some((t) => subFiles.has(t) && t.label === s.label)) continue;
      const t = document.createElement('track');
      t.kind = 'subtitles'; t.label = s.label; t.srclang = String(s.lang).slice(0, 2) || 'und';
      video.appendChild(t);
      t.track.mode = 'disabled';
      subFiles.set(t.track, { url: s.url, el: t, shift: 0 });
      t.addEventListener('load', () => shiftSub(t.track));
    }
    if (subPick !== null) setSub(subPick);
  };
  // Loaded only when picked: a film can list dozens of files, which would compete with the start of the video.
  const loadSub = (track) => {
    const s = subFiles.get(track);
    if (!s || s.loaded) return;
    s.loaded = true;
    // The page's files are often SRT; the browser only renders VTT, so convert and use a Blob.
    fetch(s.url).then((r) => { if (!r.ok) throw r.status; return r.text(); }).then((text) => {
      s.el.src = URL.createObjectURL(new Blob([toVtt(text)], { type: 'text/vtt' }));
    }).catch(() => { s.el.src = s.url; });
  };

  // Only the tracks this app added are offered; the page/hls.js may add their own labelled tracks too.
  // The app owns subtitle display, so exactly one of its tracks can be on at once and foreign ones stay off.
  let subPick = null;
  const ourSubs = () => (video ? [...video.textTracks].filter((t) => subFiles.has(t)) : []);
  const setSub = (n) => {
    if (!video) return;
    const ours = ourSubs();
    subPick = n >= 0 && n < ours.length ? n : -1;
    const pick = subPick >= 0 ? ours[subPick] : null;
    if (pick) loadSub(pick);
    for (const t of [...video.textTracks]) {
      if (subFiles.has(t)) t.mode = t === pick ? 'showing' : 'disabled';
      else if (t.kind !== 'metadata' && t.kind !== 'chapters') t.mode = 'disabled';
    }
  };
  const enforceSubs = () => {
    if (!video) return;
    const ours = ourSubs();
    const pick = subPick !== null && subPick >= 0 ? ours[subPick] : null;
    for (const t of ours) {
      if (t !== pick && t.mode !== 'disabled') t.mode = 'disabled';
    }
    if (pick && pick.mode !== 'showing') pick.mode = 'showing';
    if (pick) shiftSub(pick);
    for (const t of [...video.textTracks]) {
      if (!subFiles.has(t) && t.kind !== 'metadata' && t.kind !== 'chapters' && t.mode === 'showing') t.mode = 'disabled';
    }
  };
  const maybeSubs = (v) => {
    if (!v) return;
    if (Array.isArray(v)) { addSubs(v); return; }
    if (Array.isArray(v.subtitles)) addSubs(v.subtitles);
  };

  // Reads the HLS master: reports the real levels and keeps only the one the app asked for.
  const limit = (text) => {
    if (typeof text !== 'string') { maybeSubs(text); return text; }
    if (text.includes('"file"') || text.includes('"subtitles"')) { try { maybeSubs(JSON.parse(text)); } catch (e) {} }
    if (!text.includes('#EXT-X-STREAM-INF')) return text;
    const lines = text.split(/\r?\n/);
    const variants = [];
    for (let i = 0; i < lines.length; i++) {
      if (!lines[i].startsWith('#EXT-X-STREAM-INF')) continue;
      const m = /RESOLUTION=(\d+)x(\d+)/i.exec(lines[i]);
      let j = i + 1;
      while (j < lines.length && (!lines[j] || lines[j].startsWith('#'))) j++;
      if (j >= lines.length) continue;
      variants.push({ i, j, w: m ? +m[1] : 0, h: m ? +m[2] : 0 });
    }
    if (!variants.length) return text;
    levels = [...new Map(variants.filter((v) => v.h > 0).map((v) => [v.h, { w: v.w, h: v.h }])).values()];
    let keep = variants;
    if (config.quality > 0) {
      const exact = variants.filter((v) => v.h === config.quality);
      keep = exact.length ? exact : variants.filter((v) => v.h > 0 && v.h <= config.quality).sort((a, b) => b.h - a.h).slice(0, 1);
      if (!keep.length) keep = variants;
    } else if (config.maxWidth > 0) {
      const under = variants.filter((v) => v.w > 0 && v.w <= config.maxWidth);
      if (under.length) keep = under;
    }
    const keepSet = new Set(keep.map((v) => v.i));
    const drop = new Set();
    for (const v of variants) if (!keepSet.has(v.i)) { drop.add(v.i); drop.add(v.j); }
    return lines.filter((_, i) => !drop.has(i)).join('\n');
  };
  wrap(XMLHttpRequest.prototype, 'responseText', limit);
  wrap(XMLHttpRequest.prototype, 'response', limit);
  const read = Response.prototype.text;
  Response.prototype.text = function () { return read.call(this).then(limit); };
  const json = Response.prototype.json;
  Response.prototype.json = function () { return json.call(this).then((v) => { maybeSubs(v); return v; }); };

  // Measure the film's real frame rate from presented frames and media time, so seeks and stalls can't skew it.
  const sampleFps = () => {
    clearTimeout(fpsTimer);
    if (!video) return;
    if (video.requestVideoFrameCallback) {
      video.requestVideoFrameCallback((now, f) => {
        if (video.seeking) fpsStart = null;
        else if (!fpsStart) fpsStart = { t: f.mediaTime, n: f.presentedFrames };
        else if (f.mediaTime - fpsStart.t >= 1) {
          const rate = (f.presentedFrames - fpsStart.n) / (f.mediaTime - fpsStart.t);
          if (rate > 10 && rate < 70) fps = rate;
          fpsStart = { t: f.mediaTime, n: f.presentedFrames };
        }
        fpsTimer = setTimeout(sampleFps, 800);
      });
    } else {
      // Older WebView: count frames against playback time.
      const q = video.getVideoPlaybackQuality();
      if (!video.paused && !video.seeking) {
        if (!fpsRef || video.currentTime < fpsRef.pos) fpsRef = { pos: video.currentTime, frames: q.totalVideoFrames };
        else if (video.currentTime - fpsRef.pos >= 2) {
          const rate = (q.totalVideoFrames - fpsRef.frames) / (video.currentTime - fpsRef.pos);
          if (rate > 10 && rate < 70) fps = rate;
          fpsRef = { pos: video.currentTime, frames: q.totalVideoFrames };
        }
      }
      fpsTimer = setTimeout(sampleFps, 500);
    }
  };

  // The lists rarely change, so they are looked at once a second and sent only when they differ; WebFilm.kt keeps the last ones.
  let sentLists = '', listsAt = -Infinity;
  const changedLists = (fresh) => {
    if (!fresh && performance.now() - listsAt < 1000) return null;
    listsAt = performance.now();
    enforceSubs();
    // Only the tracks the app added; the page may add its own tracks as well.
    const lists = { subs: ourSubs().map((t) => ({ label: t.label, lang: t.language, on: t.mode === 'showing' })), levels, ...choices(fresh) };
    const text = JSON.stringify(lists);
    return text === sentLists ? null : ((sentLists = text), lists);
  };

  const report = (fresh = true) => {
    const q = video.getVideoPlaybackQuality(), b = video.buffered;
    let end = 0;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= video.currentTime + 0.5) end = b.end(i);
    bridge.postMessage(JSON.stringify({
      pos: video.currentTime, dur: Number.isFinite(video.duration) ? video.duration : 0, buf: end,
      paused: video.paused, ended: video.ended, waiting: !video.paused && video.readyState < 3,
      w: video.videoWidth, h: video.videoHeight, speed: video.playbackRate, error: video.error ? video.error.code : 0,
      full: !!document.fullscreenElement, dropped: q.droppedVideoFrames, total: q.totalVideoFrames, fps: Math.round(fps * 1000) / 1000,
      drift: Math.round(drift * 1000), audio: audioKind, codec, resumes, bytes: netBytes, mbps: Math.round(netMbps() * 10) / 10,
      ...changedLists(fresh),
    }));
  };

  // How far the picture is from the browser's audio clock, checked on one frame every 5 s. Delay added by the TV doesn't show here.
  const sample = () => {
    if (!video.requestVideoFrameCallback || performance.now() - sampled < 5000) return;
    sampled = performance.now();
    video.requestVideoFrameCallback((now, f) => { drift = f.mediaTime - video.currentTime - (f.expectedDisplayTime - now) / 1000 * video.playbackRate; });
  };

  const onMedia = (e) => {
    if (!(e.target instanceof HTMLVideoElement)) return;
    if (e.type === 'loadedmetadata') {
      const isNew = e.target !== video;
      if (isNew) {
        video = e.target;
        video.controls = false;
        if (subsList.length) addSubs(subsList); else if (pendingSubs.length) { addSubs(pendingSubs); pendingSubs = []; }
        if (subPick !== null) setSub(subPick);
      }
      // Another source starts at normal speed.
      if (speed !== 1) video.playbackRate = speed;
      // The page resumes from its own saved place on loadedmetadata; the app's place must win. Apply ours
      // now and again just after the page's own handler has run.
      const seekStart = () => {
        const dur = video?.duration;
        if (!(start >= 0) || !Number.isFinite(dur) || start >= dur - 5) return;
        if (Math.abs(video.currentTime - start) > 0.5) video.currentTime = start;
      };
      seekStart();
      setTimeout(seekStart, 0);
      if (isNew) { hold(held); sampleFps(); }
    }
    if (e.target !== video) return;
    if (e.type === 'play' && held) { resumes++; realPause.call(video); return; }
    // Remember the place, so switching source or recovering continues here and not where the film was opened.
    if ((e.type === 'timeupdate' || e.type === 'seeked') && video.readyState >= 2 && !video.seeking) start = video.currentTime;
    // Downloads only matter here while nothing else reports: paused or waiting for data.
    if (e.type === 'progress' && !video.paused && video.readyState >= 3) return;
    if (video.controls) video.controls = false;
    if (e.type === 'seeking' || e.type === 'seeked') fpsStart = null;
    sample();
    report(e.type !== 'timeupdate' && e.type !== 'progress');
  };
  for (const n of ['loadedmetadata', 'play', 'playing', 'pause', 'waiting', 'seeked', 'timeupdate', 'progress', 'ratechange', 'ended', 'error']) addEventListener(n, onMedia, true);

  // Browsers only allow fullscreen after a real tap. The app sends one; the page itself never sees a click,
  // so its own player can't toggle play/pause behind the app's controls.
  for (const n of ['pointerdown', 'pointerup', 'mousedown', 'mouseup', 'touchstart', 'touchend', 'click']) addEventListener(n, (e) => {
    if (!video || internalClick) return;
    e.stopImmediatePropagation();
    if (n === 'click') { e.preventDefault(); if (!document.fullscreenElement) video.requestFullscreen().then(() => report(), () => {}); }
  }, true);

  bridge.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.cmd === 'style') { applyStyle(m.size, m.box); return; }
    if (m.cmd === 'start') { start = m.to; return; }
    if (m.cmd === 'sync') { setSync(m.to / 1000); return; }
    if (m.cmd === 'subDelay') { subDelay = m.to / 1000; enforceSubs(); return; }
    if (m.cmd === 'source') {
      held = false; // a new source should start playing
      const p = playerProps();
      if (p && Number.isInteger(m.to) && m.to >= 0 && m.to < p.sources.length && m.to !== p.selectedSourceIndex) p.onSelectSource(m.to);
      if (video) report();
      return;
    }
    if (!video) return;
    if (m.cmd === 'toggle') { hold(!video.paused); bridge.postMessage(JSON.stringify({ debug: `toggle -> paused=${video.paused}` })); }
    if (m.cmd === 'pause') hold(true);
    if (m.cmd === 'seek') video.currentTime = m.to;
    if (m.cmd === 'speed') video.playbackRate = speed = m.to;
    if (m.cmd === 'subs') { setSub(m.to); report(); }
  };
  bridge.postMessage('{"ready":true}');
})
