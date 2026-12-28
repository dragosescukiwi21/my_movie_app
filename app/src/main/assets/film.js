// Runs in the server's own page, top frame only. Reports the page's <video> to the app and obeys the remote.
// Driven by media events, never by polling the layout, so the page stays idle while the film plays.
(() => {
  if (window !== window.top || !window.TvBridge) return;
  const bridge = window.TvBridge;
  let video = null, start = 0, drift = 0, sampled = 0;

  const report = () => {
    const q = video.getVideoPlaybackQuality(), b = video.buffered;
    let end = 0;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= video.currentTime + 0.5) end = b.end(i);
    bridge.postMessage(JSON.stringify({
      pos: video.currentTime, dur: Number.isFinite(video.duration) ? video.duration : 0, buf: end,
      paused: video.paused, ended: video.ended, waiting: !video.paused && video.readyState < 3,
      w: video.videoWidth, h: video.videoHeight, speed: video.playbackRate, error: video.error ? video.error.code : 0,
      subs: [...video.textTracks].map((t) => ({ label: t.label, lang: t.language, on: t.mode === 'showing' })),
      full: !!document.fullscreenElement, dropped: q.droppedVideoFrames, total: q.totalVideoFrames, drift: Math.round(drift * 1000),
    }));
  };

  // How far the picture is from the sound, checked on one frame every 5 s. currentTime follows the audio clock.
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
    if (m.cmd === 'start') { start = m.to; return; }
    if (!video) return;
    if (m.cmd === 'toggle') { if (video.paused) video.play().catch(() => {}); else video.pause(); }
    if (m.cmd === 'pause') video.pause();
    if (m.cmd === 'seek') video.currentTime = m.to;
    if (m.cmd === 'speed') video.playbackRate = m.to;
    if (m.cmd === 'subs') { [...video.textTracks].forEach((t, i) => { t.mode = i === m.to ? 'showing' : 'disabled'; }); report(); }
  };
  bridge.postMessage('{"ready":true}');
})();
