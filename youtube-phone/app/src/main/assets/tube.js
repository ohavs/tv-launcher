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
    /* A press darkens the card as in the app; no outline around it, nothing on the way to a scroll. */
    .ytSpecTouchFeedbackShapeStroke, .ytSpecTouchFeedbackShapeHoverEffect, .ytLightTouchFeedbackShapeHoverLight { display: none !important; }
    .ytSpecTouchFeedbackShapeDown .ytSpecTouchFeedbackShapeFill { transition: opacity 80ms linear 90ms; }
    html.tube-scrolling .ytSpecTouchFeedbackShapeFill, html.tube-scrolling .ytLightTouchFeedbackShapeHoverOverlay { opacity: 0 !important; }
    /* The title: up to two lines, each title in its own direction (Hebrew in an English page lost its beginning). */
    .ytVideoMetadataViewModelTitle { -webkit-mask: none !important; mask: none !important; white-space: normal !important; max-height: none !important; }
    .ytVideoMetadataViewModelTitle::after { display: none !important; }
    .ytVideoMetadataViewModelTitle > span { display: -webkit-box !important; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden;
      white-space: normal !important; unicode-bidi: plaintext; text-align: left; }
    [dir=rtl] .ytVideoMetadataViewModelTitle > span { text-align: right; }
    /* Searching fills the screen: a magnifier, the words, an arrow that copies them up. */
    html { --tube-page: #fff; }
    @media (prefers-color-scheme: dark) { html { --tube-page: #0f0f0f; } }
    .mobile-topbar-header[data-mode=searching] { background: var(--tube-page) !important; }
    .ytSearchboxComponentMweb .ytSearchboxComponentSuggestionsContainer { position: fixed !important; inset: 48px 0 0 !important; width: auto !important;
      margin: 0 !important; padding: 8px 0 !important; border: 0 !important; border-radius: 0 !important; box-shadow: none !important;
      background: var(--tube-page) !important; overflow-y: auto !important; overscroll-behavior: contain; }
    .ytSearchboxComponentMweb .ytSearchboxComponentSuggestionsContainer:empty { display: none !important; }
    .ytSuggestionComponentMweb { height: 48px !important; padding: 0 16px !important; border: 0 !important; justify-content: flex-start !important; }
    .ytSuggestionComponentMweb::before { content: ''; flex: none; width: 24px; height: 24px; margin-inline-end: 16px; background: currentColor;
      clip-path: path('M20.9 19.5l-5.3-5.3a7 7 0 1 0-1.4 1.4l5.3 5.3 1.4-1.4zM10 15a5 5 0 1 1 0-10 5 5 0 0 1 0 10z'); }
    .ytSuggestionComponentMweb .ytSuggestionComponentText { flex: 1 !important; min-width: 0; height: 100%; align-items: center; padding: 0 !important; }
    .ytSuggestionComponentMweb .ytSuggestionComponentQueryBuilderButton { width: 48px !important; height: 48px !important; margin-inline-end: -12px;
      justify-content: center !important; background: none !important; }
    /* Pages below a tab have a back arrow where the tabs have the logo. */
    html.tube-sub ytm-home-logo c3-icon { width: 24px !important; height: 24px !important; margin: 12px !important; padding: 0 !important; }
    html.tube-sub ytm-home-logo * { color: inherit !important; }
    html.tube-sub ytm-home-logo button { width: 48px !important; height: 48px !important; padding: 0 !important; }
    html.tube-sub ytm-home-logo c3-icon span { display: block; width: 24px !important; height: 24px !important; margin: 0 !important; }
    html.tube-sub ytm-home-logo c3-icon div { width: 24px !important; height: 24px !important; background: currentColor !important; -webkit-mask: none !important; mask: none !important;
      clip-path: path('M20 11H7.8l5.6-5.6L12 4l-8 8 8 8 1.4-1.4L7.8 13H20z'); }
    html.tube-sub ytm-home-logo c3-icon div > * { display: none !important; }
    html.tube-sub[dir=rtl] ytm-home-logo c3-icon div, html.tube-sub [dir=rtl] ytm-home-logo c3-icon div { transform: scaleX(-1); }
    /* The app has no top bar on the watch page: the video starts at the top. */
    html.tube-watch ytm-mobile-topbar-renderer, html.tube-watch ytm-header, html.tube-watch .ytp-unmute { display: none !important; }
    html.tube-watch .player-container.sticky-player { top: 0 !important; }
    html.tube-watch ytm-app { padding-top: 0 !important; }
    .tube-min { position: absolute; top: 0; left: 0; z-index: 3; width: 48px; height: 48px; padding: 12px; border: 0; background: none; color: #fff; }
    .tube-min::before { content: ''; display: block; width: 24px; height: 24px; background: currentColor; clip-path: path('M12 15.7L4.9 8.6l1.4-1.4 5.7 5.7 5.7-5.7 1.4 1.4z'); }
    :fullscreen .tube-min { display: none; }
    .tube-tap { position: fixed; inset: 0; z-index: 2147483647; }
    /* Mini player and picture-in-picture, drawn smaller by the app: only the video, no controls over it. */
    html.tube-bare * { visibility: hidden !important; }
    html.tube-bare { background: #000 !important; }
    html.tube-bare #movie_player video, html.tube-bare .caption-window, html.tube-bare .caption-window * { visibility: visible !important; }`;
  const addCss = () => {
    if (watching) document.documentElement.classList.add('tube-watch');
    const style = document.createElement('style');
    style.textContent = css;
    (document.head || document.documentElement).appendChild(style);
  };
  if (document.documentElement) addCss(); else document.addEventListener('readystatechange', addCss, { once: true });

  // ---- touch, not mouse --------------------------------------------------------------------------
  // After a tap the browser also plays out a mouse visit (over, move, down, up) that never leaves. The site takes it
  // for a pointer resting there: a preview stuck over the seek bar, a grey frame around a video card.
  let fingerAt = -1e9;
  for (const n of ['touchstart', 'touchend']) window.addEventListener(n, () => { fingerAt = performance.now(); }, { capture: true, passive: true });
  const fromFinger = (e) => (e.sourceCapabilities ? e.sourceCapabilities.firesTouchEvents : performance.now() - fingerAt < 1000);
  // Presses stay: search suggestions listen to them. The seek bar and the cards have already handled the touch itself.
  const handlesTouch = (e) => e.target instanceof Element && !!e.target.closest('yt-progress-bar, yt-lockup-view-model');
  for (const n of ['mouseover', 'mouseenter', 'mousemove', 'mouseout', 'mouseleave', 'mousedown', 'mouseup']) {
    const press = n === 'mousedown' || n === 'mouseup';
    window.addEventListener(n, (e) => { if (fromFinger(e) && (!press || handlesTouch(e))) e.stopImmediatePropagation(); }, true);
  }
  // Some phones (a stylus, a paired mouse) say they can hover; the finger still can't.
  const media = window.matchMedia;
  window.matchMedia = (query) => media.call(window, String(query).replace(/\((any-)?(hover:\s*hover|pointer:\s*fine)\)/g, '(max-width: 0px)'));
  const noHover = (rules) => {
    for (const rule of rules) {
      if (rule.selectorText?.includes(':hover')) rule.selectorText = rule.selectorText.replaceAll(':hover', ':active');
      if (rule.cssRules?.length) noHover(rule.cssRules);
    }
  };
  // Every <link> and <style> reports "load" (to the document, not to the window).
  document.addEventListener('load', (e) => { try { if (e.target.sheet) noHover(e.target.sheet.cssRules); } catch (err) {} }, true);
  // The browser takes the finger over for scrolling with a pointercancel; the site would still flash the card at the end.
  window.addEventListener('pointerdown', () => document.documentElement.classList.remove('tube-scrolling'), true);
  window.addEventListener('pointercancel', () => document.documentElement.classList.add('tube-scrolling'), true);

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

  if (!watching) window.addEventListener('click', (e) => {
    if (!(e.target instanceof Element)) return;
    const back = document.documentElement.classList.contains('tube-sub') && e.target.closest('ytm-home-logo');
    // The gear on the "You" tab opens the app's settings; the site's own are one of the rows there.
    if (!back && !e.target.closest('header a[href="/select_site"]')) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    post({ t: back ? 'back' : 'settings' });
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

  // The site drags along the seek bar with a finger, but jumps to a tapped place only for a mouse.
  if (watching) {
    let shown = false; // a tap on the bar's place while the controls are hidden only brings them up
    const onBar = (e) => e.target instanceof Element && e.target.closest('.ytPlayerProgressBarDragContainer');
    window.addEventListener('touchstart', (e) => {
      const bar = onBar(e);
      shown = !!bar && !!document.querySelector('#player-control-overlay.fadein');
      if (bar) post({ t: 'touch', bar: true }); // not the start of dragging the player down
    }, { capture: true, passive: true });
    window.addEventListener('click', (e) => {
      const bar = shown && e.pointerType !== 'mouse' && onBar(e);
      const player = api();
      if (!bar || !player?.seekTo) return;
      const line = (bar.querySelector('.ytPlayerProgressBarProgressBar') || bar).getBoundingClientRect();
      const range = player.getProgressState?.();
      const start = range?.seekableStart || 0;
      const end = range?.seekableEnd || player.getDuration?.() || 0;
      if (end > start) player.seekTo(start + Math.min(1, Math.max(0, (e.clientX - line.left) / line.width)) * (end - start), true);
    }, true);
  }

  // The arrow in the corner of the video that folds it into the mini player.
  if (watching) {
    setInterval(() => {
      const controls = document.querySelector('player-top-controls');
      if (!controls || controls.querySelector('.tube-min')) return;
      const button = document.createElement('button');
      button.className = 'tube-min';
      button.setAttribute('aria-label', document.documentElement.lang.startsWith('he') || document.documentElement.lang.startsWith('iw') ? 'מזעור' : 'Minimize');
      button.addEventListener('click', (e) => { e.stopPropagation(); post({ t: 'mini' }); });
      controls.append(button);
    }, 500);
  }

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

  // Sideways the video fills the screen, as in the app (which also leaves that when turned back). Browsers let a page do so
  // only inside the turning event or right after a tap: when the player's button wasn't there yet, the app lends a tap.
  if (watching && screen.orientation) {
    const sideways = () => screen.orientation.type.startsWith('landscape') && Math.min(screen.width, screen.height) < 600;
    let wanted = sideways();
    let tries = 0;
    let asked = -1e9;
    const button = () => (wanted && !document.fullscreenElement && !away && mainVideo()?.videoWidth && !document.documentElement.classList.contains('tube-bare')
      ? document.querySelector('#player-container-id button.fullscreen-icon') : null);
    const enter = () => { const b = button(); if (b) { asked = performance.now(); b.click(); } };
    screen.orientation.addEventListener('change', () => { wanted = sideways(); tries = 0; enter(); });
    document.addEventListener('fullscreenchange', () => { if (document.fullscreenElement) wanted = false; });
    setInterval(() => {
      if (tries >= 3 || performance.now() - asked < 2500 || !button()) return;
      tries++;
      asked = performance.now();
      const cover = document.createElement('div');
      cover.className = 'tube-tap';
      cover.addEventListener('click', (e) => { e.stopPropagation(); cover.remove(); enter(); });
      document.body.append(cover);
      setTimeout(() => cover.remove(), 1000);
      post({ t: 'gesture' });
    }, 500);
  }

  // ---- routes and SponsorBlock -----------------------------------------------------------------
  let videoId = null;
  let segments = [];
  let lastSkip = { start: -1, at: 0 };

  let routed = () => {};
  const onRoute = () => {
    if (document.documentElement) routed();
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
        // Seeking back into a segment right after a skip (the notice's "undo" does) lets you watch all of it.
        if (s.watch) return;
        if (lastSkip.start === s.start && Date.now() - lastSkip.at < 8000) { s.watch = true; return; }
        lastSkip = { start: s.start, at: Date.now() };
        v.currentTime = Math.min(s.end, (v.duration || s.end) - 0.1);
        post({ t: 'skipped', from: s.start });
        return;
      }
    }
  }, true);

  // ---- what the app needs to know about the browsed page -----------------------------------------
  if (!watching) {
    const TABS = /^\/($|shorts\b|feed\/(subscriptions|library|you)\b)/;
    const showBack = () => document.documentElement.classList.toggle('tube-sub', !TABS.test(location.pathname));
    routed = showBack;

    let sent = '';
    setInterval(() => {
      showBack();
      const bar = document.querySelector('ytm-pivot-bar-renderer');
      const msg = { t: 'route', bar: bar ? bar.offsetHeight : 0, pull: !location.pathname.startsWith('/shorts') && location.hash !== '#searching' };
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
