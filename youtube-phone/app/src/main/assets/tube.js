// Injected at document start into m.youtube.com by MainActivity (phone sibling of TV Home's tvhome.js).
// - Ads: YouTube's data is cleaned before the page reads it (no ad breaks, no ad cards).
// - SponsorBlock: segments come from the app (TubeBridge), playback skips over them.
(() => {
  if (window.__tube || window.top !== window) return;
  const bridge = window.TubeBridge;
  const stringify = JSON.stringify;
  const parse = JSON.parse;
  const post = (msg) => { try { bridge && bridge.postMessage(stringify(msg)); } catch (e) {} };

  // ---- ads: data -------------------------------------------------------------------------------
  const AD_KEYS = ['adSlotRenderer', 'promotedVideoRenderer', 'compactPromotedVideoRenderer', 'promotedSparklesWebRenderer',
    'promotedSparklesTextSearchRenderer', 'searchPyvRenderer', 'companionAdRenderer', 'adSlotMetadata'];
  const isAd = (item) => {
    if (!item || typeof item !== 'object') return false;
    if (AD_KEYS.some((k) => k in item)) return true;
    if (item.command?.reelWatchEndpoint?.adClientParams?.isAd) return true; // Shorts
    const inner = item.richItemRenderer?.content;
    return !!inner && isAd(inner);
  };

  // Removes ad items from every list, and sections that held nothing else (they'd leave a gap).
  const strip = (node) => {
    if (!node || typeof node !== 'object') return;
    if (!Array.isArray(node)) { for (const k in node) strip(node[k]); return; }
    let out = 0;
    for (let i = 0; i < node.length; i++) {
      const item = node[i];
      if (isAd(item)) continue;
      const section = item && item.itemSectionRenderer;
      const had = Array.isArray(section?.contents) ? section.contents.length : 0;
      strip(item);
      if (had && !section.contents.length) continue;
      node[out++] = item;
    }
    node.length = out;
  };

  const cleanPlayer = (r) => {
    if (!r || typeof r !== 'object') return;
    if (r.adPlacements) r.adPlacements = [];
    if (r.adSlots) r.adSlots = [];
    if (r.playerAds) r.playerAds = [];
    if (r.adBreakHeartbeatParams) delete r.adBreakHeartbeatParams;
  };

  const PLAYER_KEYS = ['streamingData', 'videoDetails', 'playabilityStatus'];
  const clean = (r) => {
    if (!r || typeof r !== 'object') return r;
    try {
      if (Array.isArray(r)) { // get_watch: [{playerResponse}, {watchNextResponse}]
        if (r.some((e) => e && (e.playerResponse || e.watchNextResponse))) r.forEach(clean);
        return r;
      }
      cleanPlayer(r);
      if (r.playerResponse && typeof r.playerResponse === 'object') cleanPlayer(r.playerResponse);
      if (r.watchNextResponse) strip(r.watchNextResponse);
      if (r.responseContext && !PLAYER_KEYS.some((k) => k in r)) strip(r);
    } catch (e) {}
    return r;
  };

  JSON.parse = function (text, reviver) { return clean(parse.call(this, text, reviver)); };
  const json = Response.prototype.json;
  Response.prototype.json = function () { return json.call(this).then(clean); };

  // Data embedded in the first page load.
  for (const name of ['ytInitialPlayerResponse', 'ytInitialData']) {
    let value;
    try {
      Object.defineProperty(window, name, { configurable: true, get: () => value, set: (v) => { value = clean(v); } });
    } catch (e) {}
  }

  // Asking for the player the way inline previews do makes the server schedule no ads at all; without
  // it the media server holds a video back for ~10 s when its ads were stripped (see DEV-NOTES).
  JSON.stringify = function (value) {
    if (value && typeof value === 'object') {
      const req = value.videoId ? value : value.playerRequest;
      const ctx = req && req.playbackContext && req.playbackContext.contentPlaybackContext;
      if (ctx) ctx.isInlinePlaybackNoAd = true;
    }
    return stringify.apply(this, arguments);
  };

  // ---- ads: leftovers on the page --------------------------------------------------------------
  const css = `ad-slot-renderer, ytm-promoted-video-renderer, ytm-compact-promoted-video-renderer,
    ytm-promoted-sparkles-web-renderer, ytm-promoted-sparkles-text-search-renderer, ytm-companion-ad-renderer,
    ytm-companion-slot, ytm-rich-item-renderer:has(ad-slot-renderer), .ytp-ad-overlay-container { display: none !important; }`;
  const addCss = () => {
    const style = document.createElement('style');
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
  };
  if (document.documentElement) addCss(); else document.addEventListener('readystatechange', addCss, { once: true });

  // Safety net if an ad still reaches the player: jump to its end and press skip.
  const skipAd = (v) => {
    const player = v.closest('.html5-video-player');
    if (!player || !player.classList.contains('ad-showing')) return false;
    if (Number.isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.2) v.currentTime = v.duration - 0.1;
    player.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button')?.click();
    return true;
  };

  // ---- playing state: the app keeps the screen on while a video plays ----------------------------
  let last = '';
  const playState = (e) => {
    const v = e.target;
    if (!(v instanceof HTMLMediaElement)) return;
    const msg = { t: 'playing', on: !v.paused && !v.ended, portrait: v.videoHeight > v.videoWidth };
    const key = stringify(msg);
    if (key !== last) { last = key; post(msg); }
  };
  ['playing', 'pause', 'ended', 'emptied', 'resize'].forEach((n) => document.addEventListener(n, playState, true));

  // ---- SponsorBlock ----------------------------------------------------------------------------
  let videoId = null;
  let segments = [];
  let lastSkip = { start: -1, at: 0 };

  // Off the watch page the mini player may still play the same video, so keep its id.
  const onRoute = () => {
    const id = location.pathname === '/watch' ? new URLSearchParams(location.search).get('v') : null;
    if (!id || id === videoId) return;
    videoId = id;
    segments = [];
    post({ t: 'video', id });
  };
  for (const name of ['pushState', 'replaceState']) {
    const original = history[name];
    history[name] = function () { const r = original.apply(this, arguments); onRoute(); return r; };
  }
  window.addEventListener('popstate', onRoute);
  window.addEventListener('DOMContentLoaded', onRoute);

  // Media events don't bubble, but a capturing listener on document still sees them.
  document.addEventListener('timeupdate', (e) => {
    const v = e.target;
    if (!(v instanceof HTMLMediaElement) || v.paused || skipAd(v)) return;
    if (!segments.length || location.pathname.startsWith('/shorts')) return;
    const t = v.currentTime;
    for (const s of segments) {
      if (t >= s.start && t < s.end - 0.5) {
        // Seeking back into a segment right after a skip lets you watch it.
        if (lastSkip.start === s.start && Date.now() - lastSkip.at < 8000) return;
        lastSkip = { start: s.start, at: Date.now() };
        v.currentTime = Math.min(s.end, (v.duration || s.end) - 0.1);
        post({ t: 'skipped' });
        return;
      }
    }
  }, true);

  if (bridge) {
    bridge.onmessage = (e) => {
      let m;
      try { m = parse(e.data); } catch (err) { return; }
      if (m.t === 'segments' && m.id === videoId) {
        segments = m.s.map(([start, end]) => ({ start, end }));
      } else if (m.t === 'pause') {
        document.querySelectorAll('video').forEach((v) => v.pause());
      }
    };
  }

  window.__tube = true;
})();
