// Runs in the server's page (any frame for now). Reports the page's <video> to the app and obeys the remote.
// Driven by media events, never by polling the layout, so the page stays idle while the film plays.
// WebFilm.kt calls this with { sync, maxWidth, quality, start, subtitleSize, subtitleBox }.
((config = {}) => {
  if (!window.TvBridge) return;
  const bridge = window.TvBridge;
  let video = null, start = Number(config.start) || 0, speed = 1, drift = 0, sampled = 0, separateAudio = false, codec = '';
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
      try { internalClick = true; btn.click(); } catch (e) {} finally { internalClick = false; }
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
  let failedSent = false, failedTimer = 0, failureWatcher = null;
  const checkFailed = () => {
    if (failedSent) return;
    for (const el of document.querySelectorAll('div[class*="z-30"][class*="bg-black/90"]')) {
      if (/Playback failed\./.test(el.textContent || '')) {
        failedSent = true;
        try { failureWatcher && failureWatcher.disconnect(); } catch (e) {}
        bridge.postMessage(JSON.stringify({ kind: 'failed', reason: String(el.textContent || '').trim().slice(0, 120) }));
        return;
      }
    }
  };
  const watchFailure = () => {
    try {
      failureWatcher = new MutationObserver(() => {
        if (failedTimer) return;
        failedTimer = setTimeout(() => { failedTimer = 0; checkFailed(); }, 1000);
      });
      failureWatcher.observe(document.documentElement || document, { childList: true, subtree: true });
      checkFailed();
    } catch (e) {}
  };
  if (document.documentElement) watchFailure(); else addEventListener('DOMContentLoaded', watchFailure, { once: true });

  const wrap = (proto, name, get, set) => {
    const d = Object.getOwnPropertyDescriptor(proto, name);
    Object.defineProperty(proto, name, { ...d, get() { return get(d.get.call(this), this); }, ...(set && { set(v) { d.set.call(this, set(v, this)); } }) });
  };

  // WebView can't see the delay the TV adds to sound, so the picture runs ahead. Streaming players feed sound and
  // picture separately, so the sound can be placed earlier. The player is shown the times it expects.
  if (window.MediaSource) {
    const audio = new WeakSet(), by = (b) => (audio.has(b) ? config.sync : 0);
    const add = MediaSource.prototype.addSourceBuffer, remove = SourceBuffer.prototype.remove;
    wrap(SourceBuffer.prototype, 'timestampOffset', (v, b) => v + by(b), (v, b) => v - by(b));
    wrap(SourceBuffer.prototype, 'buffered', (r, b) => {
      if (!by(b)) return r;
      // Sound shifted before 0 is cut off, so a range from the very start still starts there.
      const at = (t) => (by(b) > 0 && t < 0.1 ? t : t + by(b));
      return { length: r.length, start: (i) => at(r.start(i)), end: (i) => r.end(i) + by(b) };
    });
    SourceBuffer.prototype.remove = function (from, to) {
      // When the page clears what was already played, keep the last 30 s so a short jump back plays from the buffer.
      if (video && to <= video.currentTime) {
        to = Math.min(to, video.currentTime - 30);
        if (to <= from) {
          // Nothing to clear, but the page waits for these events before it adds any more video.
          setTimeout(() => { for (const n of ['updatestart', 'update', 'updateend']) this.dispatchEvent(new Event(n)); });
          return;
        }
      }
      const shift = by(this), f = Math.max(0, from - shift);
      return remove.call(this, f, shift ? Math.max(f + 0.001, to - shift) : to);
    };
    MediaSource.prototype.addSourceBuffer = function (type) {
      const b = add.call(this, type);
      if (/^video\//i.test(type)) codec = /codecs="?([^"]*)/i.exec(type)?.[1] ?? type;
      if (/^audio\//i.test(type)) { audio.add(b); if (config.sync) b.timestampOffset = 0; }
      separateAudio = [...this.sourceBuffers].some((x) => audio.has(x));
      return b;
    };
  }

  // The page's own subtitle list is JSON. Add its files as real <track>s, converting SRT to VTT.
  const toVtt = (text) => {
    if (/^\uFEFF?WEBVTT/i.test(text)) return text;
    // SRT uses a comma before the milliseconds; VTT uses a dot.
    return 'WEBVTT\n\n' + text.replace(/\r+/g, '').replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, '$1.$2');
  };
  const subFiles = new Map(); // each added TextTrack, with its file and <track>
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
      subFiles.set(t.track, { url: s.url, el: t });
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

  const report = (fresh = true) => {
    enforceSubs();
    const q = video.getVideoPlaybackQuality(), b = video.buffered;
    let end = 0;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= video.currentTime + 0.5) end = b.end(i);
    const state = {
      pos: video.currentTime, dur: Number.isFinite(video.duration) ? video.duration : 0, buf: end,
      paused: video.paused, ended: video.ended, waiting: !video.paused && video.readyState < 3,
      w: video.videoWidth, h: video.videoHeight, speed: video.playbackRate, error: video.error ? video.error.code : 0,
      // Only the tracks the app added; the page may add its own tracks as well.
      subs: ourSubs().map((t) => ({ label: t.label, lang: t.language, on: t.mode === 'showing' })),
      levels, full: !!document.fullscreenElement, dropped: q.droppedVideoFrames, total: q.totalVideoFrames, fps: Math.round(fps * 1000) / 1000,
      drift: Math.round(drift * 1000), separateAudio, codec, bytes: netBytes, mbps: Math.round(netMbps() * 10) / 10,
    };
    const ch = choices(fresh);
    if (ch) Object.assign(state, ch);
    bridge.postMessage(JSON.stringify(state));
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
      if (isNew) { video.play().catch(() => {}); sampleFps(); }
    }
    if (e.target !== video) return;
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
    if (m.cmd === 'source') {
      const p = playerProps();
      if (p && Number.isInteger(m.to) && m.to >= 0 && m.to < p.sources.length && m.to !== p.selectedSourceIndex) p.onSelectSource(m.to);
      if (video) report();
      return;
    }
    if (!video) return;
    if (m.cmd === 'toggle') { if (video.paused) video.play().catch(() => {}); else video.pause(); bridge.postMessage(JSON.stringify({ debug: `toggle -> paused=${video.paused}` })); }
    if (m.cmd === 'pause') video.pause();
    if (m.cmd === 'seek') video.currentTime = m.to;
    if (m.cmd === 'speed') video.playbackRate = speed = m.to;
    if (m.cmd === 'subs') { setSub(m.to); report(); }
  };
  bridge.postMessage('{"ready":true}');
})
