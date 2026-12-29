// Runs in the server's page (any frame for now). Reports the page's <video> to the app and obeys the remote.
// Driven by media events, never by polling the layout, so the page stays idle while the film plays.
// WebFilm.kt calls this with { sync: seconds to play the sound earlier, maxWidth: widest picture to offer, 0 for any,
// hardware: { codec: [fastest frame rate the TV's chip decodes at 1080p, at 4K] } }.
((config = {}) => {
  if (!window.TvBridge) return;
  const bridge = window.TvBridge;
  let video = null, start = Number(config.start) || 0, drift = 0, sampled = 0, separateAudio = false, codec = '';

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
      const f = Math.max(0, from - by(this));
      return remove.call(this, f, by(this) ? Math.max(f + 0.001, to - by(this)) : to);
    };
    MediaSource.prototype.addSourceBuffer = function (type) {
      const b = add.call(this, type);
      if (/^video\//i.test(type)) codec = /codecs="?([^"]*)/i.exec(type)?.[1] ?? type;
      if (/^audio\//i.test(type)) { separateAudio = true; audio.add(b); if (config.sync) b.timestampOffset = 0; }
      return b;
    };
  }

  // Drops the HLS versions wider than the limit, then those the TV's video chip can't decode (the CPU would, and the whole
  // TV slows down). Each rule is ignored when it would leave nothing to play.
  const CODECS = { avc: /avc[13]\./i, hevc: /(hvc1|hev1|dvh1|dvhe)\./i, vp9: /vp0?9/i, av1: /av01\./i };
  const width = (l) => +(/RESOLUTION=(\d+)x/i.exec(l)?.[1] ?? 0);
  const tooWide = (l) => config.maxWidth > 0 && width(l) > config.maxWidth;
  const tooHard = (l) => {
    const codec = Object.keys(CODECS).find((c) => CODECS[c].test(/CODECS="([^"]*)"/i.exec(l)?.[1] ?? '')), chip = config.hardware?.[codec];
    return !!chip && +(/FRAME-RATE=([\d.]+)/i.exec(l)?.[1] ?? 1) > chip[width(l) > 1920 ? 1 : 0];
  };
  const drop = (text, unwanted) => {
    const lines = text.split(/\r?\n/), version = (l) => l.startsWith('#EXT-X-STREAM-INF');
    if (!lines.some((l) => version(l) && width(l) > 0 && !unwanted(l))) return text;
    let skip = false;
    return lines.filter((l) => {
      if (version(l) && unwanted(l)) { skip = true; return false; }
      if (skip && l && !l.startsWith('#')) { skip = false; return false; }
      return true;
    }).join('\n');
  };
  const limit = (text) => (typeof text === 'string' && text.includes('#EXT-X-STREAM-INF') ? [tooWide, tooHard].reduce(drop, text) : text);
  if (config.maxWidth || config.hardware) {
    wrap(XMLHttpRequest.prototype, 'responseText', limit);
    wrap(XMLHttpRequest.prototype, 'response', limit);
    const read = Response.prototype.text;
    Response.prototype.text = function () { return read.call(this).then(limit); };
  }

  const report = () => {
    const q = video.getVideoPlaybackQuality(), b = video.buffered;
    let end = 0;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= video.currentTime + 0.5) end = b.end(i);
    bridge.postMessage(JSON.stringify({
      pos: video.currentTime, dur: Number.isFinite(video.duration) ? video.duration : 0, buf: end,
      paused: video.paused, ended: video.ended, waiting: !video.paused && video.readyState < 3,
      w: video.videoWidth, h: video.videoHeight, speed: video.playbackRate, error: video.error ? video.error.code : 0,
      subs: [...video.textTracks].map((t) => ({ label: t.label, lang: t.language, on: t.mode === 'showing' })),
      full: !!document.fullscreenElement, dropped: q.droppedVideoFrames, total: q.totalVideoFrames, drift: Math.round(drift * 1000), separateAudio, codec,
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
      if (start > 0) video.currentTime = start;
      video.play().catch(() => {});
    }
    if (e.target !== video) return;
    sample();
    report();
  };
  for (const n of ['loadedmetadata', 'play', 'playing', 'pause', 'waiting', 'seeked', 'timeupdate', 'ratechange', 'ended', 'error']) addEventListener(n, onMedia, true);

  // Browsers only allow fullscreen after a real tap. The app sends one; the page itself never sees it.
  for (const n of ['pointerdown', 'pointerup', 'mousedown', 'mouseup', 'touchstart', 'touchend', 'click']) addEventListener(n, (e) => {
    if (!video || document.fullscreenElement) return;
    e.stopImmediatePropagation();
    if (n === 'click') { e.preventDefault(); video.requestFullscreen().then(report, () => {}); }
  }, true);

  bridge.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.cmd === 'style') { applyStyle(m.size, m.box); return; }
    if (m.cmd === 'start') { start = m.to; return; }
    if (!video) return;
    if (m.cmd === 'toggle') { if (video.paused) video.play().catch(() => {}); else video.pause(); }
    if (m.cmd === 'pause') video.pause();
    if (m.cmd === 'seek') video.currentTime = m.to;
    if (m.cmd === 'speed') video.playbackRate = m.to;
    if (m.cmd === 'subs') { [...video.textTracks].forEach((t, i) => { t.mode = i === m.to ? 'showing' : 'disabled'; }); report(); }
  };
  bridge.postMessage('{"ready":true}');
})
