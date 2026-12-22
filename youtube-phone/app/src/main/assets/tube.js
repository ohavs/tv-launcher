// Injected at document start into m.youtube.com by MainActivity (phone sibling of TV Home's tvhome.js), once per
// WebView: role "browse" (home, Shorts, search, channels) or "watch" (the player layer).
// - Ads: YouTube's data is cleaned before the page reads it (no ad breaks, no ad cards).
// - SponsorBlock: segments come from the app (TubeBridge), playback skips over them.
// - App behaviour: links go to the right layer, playback is reported and controlled, web-only parts are hidden.
(() => {
  if (window.__tube || window.top !== window) return;
  const role = '__ROLE__';
  const watching = role === 'watch';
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

  // ---- look -------------------------------------------------------------------------------------
  const css = `
    ad-slot-renderer, ytm-promoted-video-renderer, ytm-compact-promoted-video-renderer,
    ytm-promoted-sparkles-web-renderer, ytm-promoted-sparkles-text-search-renderer, ytm-companion-ad-renderer,
    ytm-companion-slot, ytm-rich-item-renderer:has(ad-slot-renderer), .ytp-ad-overlay-container { display: none !important; }
    html { -webkit-tap-highlight-color: transparent; -webkit-touch-callout: none; }
    body *:not(input):not(textarea):not([contenteditable]) { -webkit-user-select: none; user-select: none; }
    .tube-settings { flex: none; width: 48px; height: 48px; padding: 12px; border: 0; background: none; color: inherit; }
    .tube-settings svg { width: 24px; height: 24px; display: block; fill: currentColor; }
    /* The app has no top bar on the watch page: the video starts at the top. */
    html.tube-watch ytm-mobile-topbar-renderer, html.tube-watch ytm-header, html.tube-watch .ytp-unmute { display: none !important; }
    html.tube-watch .player-container.sticky-player { top: 0 !important; }
    html.tube-watch ytm-app { padding-top: 0 !important; }
    /* Mini player and picture-in-picture, drawn smaller by the app: only the video, no controls over it. */
    html.tube-bare * { visibility: hidden !important; }
    html.tube-bare #movie_player video, html.tube-bare .caption-window, html.tube-bare .caption-window * { visibility: visible !important; }`;
  const addCss = () => {
    if (watching) document.documentElement.classList.add('tube-watch');
    const style = document.createElement('style');
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
  };
  if (document.documentElement) addCss(); else document.addEventListener('readystatechange', addCss, { once: true });

  // ---- layers: videos open in the player layer, everything else in the browsed page ---------------
  const isWatch = (url) => url.pathname === '/watch';
  const belongsHere = (url) => isWatch(url) === watching;
  window.addEventListener('click', (e) => {
    const link = e.target instanceof Element && e.target.closest('a[href]');
    if (!link) return;
    let url;
    try { url = new URL(link.getAttribute('href'), location.href); } catch (err) { return; }
    if (url.host !== 'm.youtube.com' || url.pathname === '/redirect' || belongsHere(url)) return;
    if (url.pathname === location.pathname && url.hash) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    post({ t: 'open', url: url.href });
  }, true);

  // Voice search with Android's own speech dialog; WebView has none.
  window.addEventListener('click', (e) => {
    if (!(e.target instanceof Element && e.target.closest('.ytSearchboxComponentVoiceSearchWrapper button'))) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    post({ t: 'voice' });
  }, true);

  // Android's share sheet; WebView has no navigator.share.
  if (!navigator.share) {
    navigator.canShare = () => true;
    navigator.share = async (d) => post({ t: 'share', title: String(d?.title || ''), text: [d?.text, d?.url].filter(Boolean).join('\n') });
  }

  // ---- player ----------------------------------------------------------------------------------
  const api = () => document.querySelector('#movie_player');
  const mainVideo = () => document.querySelector('#movie_player video') || document.querySelector('video');

  // Safety net if an ad still reaches the player: jump to its end and press skip.
  const skipAd = (v) => {
    const player = v.closest('.html5-video-player');
    if (!player || !player.classList.contains('ad-showing')) return false;
    if (Number.isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.2) v.currentTime = v.duration - 0.1;
    player.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button')?.click();
    return true;
  };

  const currentId = () => {
    const id = isWatch(location) ? new URLSearchParams(location.search).get('v') : null;
    return id || api()?.getVideoData?.().video_id || null;
  };

  let watched = null;
  const sizes = new ResizeObserver(() => report());
  const watchSize = (v) => { if (v !== watched) { sizes.disconnect(); sizes.observe(v); watched = v; } };

  const report = () => {
    const v = mainVideo();
    if (!v) return;
    const on = !v.paused && !v.ended;
    if (!watching) { post({ t: 'state', on, sound: on && !v.muted && v.volume > 0 }); return; }
    const data = api()?.getVideoData?.() || {};
    const box = v.getBoundingClientRect();
    watchSize(v);
    post({
      t: 'state', on, id: currentId(), title: data.title || document.title.replace(/ - YouTube$/, ''), channel: data.author || '',
      pos: v.currentTime, dur: Number.isFinite(v.duration) ? v.duration : 0, rate: v.playbackRate,
      w: v.videoWidth, h: v.videoHeight, box: [box.left, box.top, box.right, box.bottom].map(Math.round),
    });
  };

  // The site starts videos muted, as browsers demand; the app starts them with sound.
  let soundOnFor = null;
  const soundOn = () => {
    const id = currentId();
    if (!watching || !id || id === soundOnFor) return;
    soundOnFor = id;
    const player = api();
    if (player?.isMuted?.()) player.unMute();
    const v = mainVideo();
    if (v && v.muted) v.muted = false;
  };

  const onMedia = (e) => {
    if (!(e.target instanceof HTMLMediaElement)) return;
    if (e.type === 'playing') soundOn();
    report();
  };
  ['playing', 'pause', 'ended', 'emptied', 'seeked', 'ratechange', 'durationchange', 'resize']
    .forEach((n) => document.addEventListener(n, onMedia, true));

  const commands = {
    play: () => { const p = api(); if (p?.playVideo) p.playVideo(); else mainVideo()?.play(); },
    pause: () => document.querySelectorAll('video').forEach((v) => v.pause()),
    next: () => api()?.nextVideo?.(),
    prev: () => { const v = mainVideo(); if (v && v.currentTime > 3) v.currentTime = 0; else api()?.previousVideo?.(); },
    seek: (m) => { const v = mainVideo(); if (v) v.currentTime = m.pos; },
  };

  // ---- background ------------------------------------------------------------------------------
  let away = false;
  if (watching) {
    // The site stops when it thinks nobody is looking.
    Object.defineProperty(Document.prototype, 'hidden', { configurable: true, get: () => false });
    Object.defineProperty(Document.prototype, 'visibilityState', { configurable: true, get: () => 'visible' });
    for (const n of ['visibilitychange', 'webkitvisibilitychange', 'freeze']) {
      window.addEventListener(n, (e) => e.stopImmediatePropagation(), true);
    }
    // Nothing is drawn behind other apps, so frames never come; the site needs them to move to the next video.
    const nativeFrame = window.requestAnimationFrame.bind(window);
    const cancelNative = window.cancelAnimationFrame.bind(window);
    const waiting = new Map();
    let next = 1;
    const fire = (id) => { const f = waiting.get(id); if (f) { waiting.delete(id); cancelNative(f.frame); f.run(performance.now()); } };
    window.requestAnimationFrame = (run) => {
      const id = next++;
      waiting.set(id, { run, frame: away ? 0 : nativeFrame(() => fire(id)) });
      if (away) setTimeout(() => fire(id), 50);
      return id;
    };
    window.cancelAnimationFrame = (id) => { const f = waiting.get(id); if (f) { cancelNative(f.frame); waiting.delete(id); } };
    commands.away = (on) => { away = on; if (on) for (const id of [...waiting.keys()]) setTimeout(() => fire(id), 50); };
  }

  // Turning the phone sideways opens the video in fullscreen, as in the app (the app leaves it when turned back).
  // Browsers allow entering fullscreen without a tap only inside this event.
  if (watching && screen.orientation) {
    screen.orientation.addEventListener('change', () => {
      const v = mainVideo();
      if (!screen.orientation.type.startsWith('landscape') || document.fullscreenElement || !v || !v.videoWidth) return;
      if (document.documentElement.classList.contains('tube-bare') || away) return;
      const button = document.querySelector('#player-container-id button.fullscreen-icon, .ytp-fullscreen-button');
      if (button) button.click(); else api()?.toggleFullscreen?.();
    });
  }

  // ---- routes and SponsorBlock -----------------------------------------------------------------
  let videoId = null;
  let segments = [];
  let lastSkip = { start: -1, at: 0 };

  const onRoute = () => {
    if (location.host === 'm.youtube.com' && !belongsHere(location) && history.length > 1) {
      // The site moved by itself to a page of the other layer.
      post({ t: 'open', url: location.href });
      setTimeout(() => history.back(), 0);
      return;
    }
    const id = watching ? currentId() : null;
    if (!id || id === videoId) return;
    videoId = id;
    segments = [];
    post({ t: 'video', id });
    if (document.readyState === 'complete') rescue(id);
  };
  // YouTube sometimes refuses a video when moving to it inside the page, yet plays it on a fresh load: try that once.
  const rescue = (id) => {
    let checks = 0;
    const timer = setInterval(() => {
      const player = api();
      const status = player?.getVideoData?.().video_id === id && player.getPlayerResponse?.()?.playabilityStatus?.status;
      if (id !== videoId || status === 'OK' || ++checks > 40) { clearInterval(timer); return; }
      if (status !== 'UNPLAYABLE' && status !== 'ERROR') return;
      clearInterval(timer);
      if (sessionStorage.getItem('tube-rescued') === id) return;
      sessionStorage.setItem('tube-rescued', id);
      location.reload();
    }, 500);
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
    if (!(v instanceof HTMLMediaElement) || v.paused || skipAd(v) || !watching) return;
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

  // ---- what the app needs to know about the browsed page -----------------------------------------
  if (!watching) {
    // On the "You" tab, next to the site's own gear: opens this app's settings.
    const addSettings = () => {
      const header = document.querySelector('#header-bar header');
      const wanted = /^\/(feed\/(library|you)|account)\b/.test(location.pathname);
      const shown = header?.querySelector('.tube-settings');
      if (!header || wanted === !!shown) return;
      if (shown) { shown.remove(); return; }
      const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      path.setAttribute('d', 'M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z');
      svg.append(path);
      const button = document.createElement('button');
      button.className = 'tube-settings';
      button.setAttribute('aria-label', document.documentElement.lang.startsWith('he') || document.documentElement.lang.startsWith('iw') ? 'הגדרות Tube' : 'Tube settings');
      button.addEventListener('click', () => post({ t: 'settings' }));
      button.append(svg);
      header.append(button);
    };

    let sent = '';
    setInterval(() => {
      addSettings();
      const bar = document.querySelector('ytm-pivot-bar-renderer');
      const msg = { t: 'route', bar: bar ? bar.offsetHeight : 0, pull: !location.pathname.startsWith('/shorts') };
      const key = stringify(msg);
      if (key !== sent) { sent = key; post(msg); }
    }, 500);
    // Pulling down refreshes only when nothing under the finger can scroll up itself.
    let scrolls = false;
    window.addEventListener('touchstart', (e) => {
      let now = false;
      for (let n = e.target; n instanceof Element && n !== document.body && n !== document.documentElement; n = n.parentElement) {
        if (n.scrollTop > 0 || (n.scrollHeight > n.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(n).overflowY))) { now = true; break; }
      }
      if (now !== scrolls) { scrolls = now; post({ t: 'touch', scrolls }); }
    }, { capture: true, passive: true });
  }

  if (bridge) {
    bridge.onmessage = (e) => {
      let m;
      try { m = parse(e.data); } catch (err) { return; }
      if (m.t === 'segments' && m.id === videoId) segments = m.s.map(([start, end]) => ({ start, end }));
      else if (m.t === 'bare') document.documentElement?.classList.toggle('tube-bare', m.on);
      else if (m.t === 'away') commands.away?.(m.on);
      else if (m.t === 'do' && Object.hasOwn(commands, m.c)) commands[m.c](m);
    };
  }

  window.__tube = role;
  post({ t: 'ready' });
})();
