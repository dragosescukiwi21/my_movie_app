// Runs in the server's page (any frame for now). Reports the page's <video> to the app and obeys the remote.
// Driven by media events, never by polling the layout, so the page stays idle while the film plays.
// WebFilm.kt calls this with { sync, maxWidth, quality, start, subtitleSize, subtitleBox }.
((config = {}) => {
  if (!window.TvBridge) return;
  const bridge = window.TvBridge;
  let video = null, start = Number(config.start) || 0, drift = 0, sampled = 0, separateAudio = false, codec = '';
  let levels = [], subsList = [], pendingSubs = [];
  let fps = 0, fpsStart = null, fpsRef = null, fpsTimer = 0;

  // The app's subtitle size and box, applied to the page's own cues. CSS, so it changes without a reload.
  const applyStyle = (size, box) => {
    const css = `video::cue { color: #fff !important; font-family: sans-serif; font-size: ${((size ?? 0.053) * 100).toFixed(2)}vh !important; ` +
      `background-color: ${box ? 'rgba(0,0,0,.7)' : 'transparent'} !important; ${box ? '' : 'text-shadow: 0 0 2px #000, 0 0 2px #000 !important;'} }`;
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
      'div[class*="from-black/70"], div[class*="from-black/80"] { display: none !important; }';
    const put = () => {
      let el = document.getElementById('tv-hide-legacy');
      if (!el) { el = document.createElement('style'); el.id = 'tv-hide-legacy'; (document.head || document.documentElement).appendChild(el); }
      el.textContent = css;
    };
    if (document.head || document.documentElement) put(); else document.addEventListener('DOMContentLoaded', put, { once: true });
  };
  hideLegacy();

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
      // Sound before 0 is cut off, so a range from the very start still starts there.
      const at = (t) => (t < 0.1 ? t : t + by(b));
      return { length: r.length, start: (i) => at(r.start(i)), end: (i) => r.end(i) + by(b) };
    });
    SourceBuffer.prototype.remove = function (from, to) {
      // Keep the last 30 s of sound and picture in memory, so a short jump back plays from the buffer.
      if (video && Number.isFinite(video.currentTime)) {
        const keep = video.currentTime - 30;
        if (to <= keep) return;
        if (from < keep) from = keep;
        if (to <= from + 0.05) return;
      }
      const shift = by(this), f = Math.max(0, from - shift);
      return remove.call(this, f, shift ? Math.max(f + 0.001, to - shift) : to);
    };
    MediaSource.prototype.addSourceBuffer = function (type) {
      const b = add.call(this, type);
      if (/^video\//i.test(type)) codec = /codecs="?([^"]*)/i.exec(type)?.[1] ?? type;
      if (/^audio\//i.test(type)) { separateAudio = true; audio.add(b); if (config.sync) b.timestampOffset = 0; }
      return b;
    };
  }

  // The page's own subtitle list is JSON. Add its files as real <track>s, converting SRT to VTT.
  const toVtt = (text) => {
    if (/^\uFEFF?WEBVTT/i.test(text)) return text;
    // SRT uses a comma before the milliseconds; VTT uses a dot.
    return 'WEBVTT\n\n' + text.replace(/\r+/g, '').replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, '$1.$2');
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
      if ([...video.textTracks].some((t) => t.label === s.label)) continue;
      const t = document.createElement('track');
      t.kind = 'subtitles'; t.label = s.label; t.srclang = String(s.lang).slice(0, 2) || 'und';
      video.appendChild(t);
      // The page's files are often SRT; the browser only renders VTT, so convert and use a Blob.
      fetch(s.url).then((r) => r.text()).then((text) => {
        t.src = URL.createObjectURL(new Blob([toVtt(text)], { type: 'text/vtt' }));
      }).catch(() => { t.src = s.url; });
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

  const report = () => {
    const q = video.getVideoPlaybackQuality(), b = video.buffered;
    let end = 0;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= video.currentTime + 0.5) end = b.end(i);
    bridge.postMessage(JSON.stringify({
      pos: video.currentTime, dur: Number.isFinite(video.duration) ? video.duration : 0, buf: end,
      paused: video.paused, ended: video.ended, waiting: !video.paused && video.readyState < 3,
      w: video.videoWidth, h: video.videoHeight, speed: video.playbackRate, error: video.error ? video.error.code : 0,
      subs: [...video.textTracks].map((t) => ({ label: t.label, lang: t.language, on: t.mode === 'showing' })),
      levels, full: !!document.fullscreenElement, dropped: q.droppedVideoFrames, total: q.totalVideoFrames, fps: Math.round(fps * 1000) / 1000,
      drift: Math.round(drift * 1000), separateAudio, codec,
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
    if (e.type === 'loadedmetadata' && e.target !== video) {
      video = e.target;
      video.controls = false;
      if (subsList.length) addSubs(subsList); else if (pendingSubs.length) { addSubs(pendingSubs); pendingSubs = []; }
      if (start > 0) video.currentTime = start;
      video.play().catch(() => {});
      sampleFps();
    }
    if (e.target !== video) return;
    if (video.controls) video.controls = false;
    if (e.type === 'seeking' || e.type === 'seeked') fpsStart = null;
    sample();
    report();
  };
  for (const n of ['loadedmetadata', 'play', 'playing', 'pause', 'waiting', 'seeked', 'timeupdate', 'ratechange', 'ended', 'error']) addEventListener(n, onMedia, true);

  // Browsers only allow fullscreen after a real tap. The app sends one; the page itself never sees a click,
  // so its own player can't toggle play/pause behind the app's controls.
  for (const n of ['pointerdown', 'pointerup', 'mousedown', 'mouseup', 'touchstart', 'touchend', 'click']) addEventListener(n, (e) => {
    if (!video) return;
    e.stopImmediatePropagation();
    if (n === 'click') { e.preventDefault(); if (!document.fullscreenElement) video.requestFullscreen().then(report, () => {}); }
  }, true);

  bridge.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.cmd === 'style') { applyStyle(m.size, m.box); return; }
    if (m.cmd === 'start') { start = m.to; return; }
    if (!video) return;
    if (m.cmd === 'toggle') { if (video.paused) video.play().catch(() => {}); else video.pause(); bridge.postMessage(JSON.stringify({ debug: `toggle -> paused=${video.paused}` })); }
    if (m.cmd === 'pause') video.pause();
    if (m.cmd === 'seek') video.currentTime = m.to;
    if (m.cmd === 'speed') video.playbackRate = m.to;
    if (m.cmd === 'subs') { [...video.textTracks].forEach((t, i) => { t.mode = i === m.to ? 'showing' : 'disabled'; }); report(); }
  };
  bridge.postMessage('{"ready":true}');
})
