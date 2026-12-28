// Injected at document start into m.youtube.com by MainActivity (phone sibling of TV Home's tvhome.js), once per
// WebView: role "browse" (home, Shorts, search, channels) or "watch" (the player layer).
// - Ads: YouTube's data is cleaned before the page reads it (no ad breaks, no ad cards).
// - SponsorBlock: segments come from the app (TubeBridge), playback skips over them.
// - App behaviour: links go to the right layer, playback is reported and controlled, web-only parts are hidden.
// - The app's look: tabs above the feed, a bottom bar of icons, cards with like / comments / save under them.
(() => {
  if (window.__tube || window.top !== window) return;
  const role = '__ROLE__';
  const watching = role === 'watch';
  const bridge = window.TubeBridge;
  const stringify = JSON.stringify;
  const parse = JSON.parse;
  const post = (msg) => { try { bridge && bridge.postMessage(stringify(msg)); } catch (e) {} };
  const html = () => document.documentElement;
  const cfg = (key) => window.ytcfg?.get?.(key);
  const signedIn = () => !!(cfg('LOGGED_IN') || cfg('ID_TOKEN'));
  const hebrew = () => /^(he|iw)/.test(html()?.lang || '');

  // What the user chose in the app; MainActivity writes it here and sends changes.
  const chosen = '__SETTINGS__';
  const settings = { shortsTab: true, shortsFeed: true };
  const follow = (values) => {
    if (values && typeof values === 'object') Object.assign(settings, values);
    html()?.classList.toggle('tube-no-shorts-tab', !settings.shortsTab);
    // Not where Shorts are what one came for: a channel's own list, the history.
    html()?.classList.toggle('tube-no-shorts', !settings.shortsFeed && /^\/($|watch|results|feed\/subscriptions|gaming|channel\/UC-9-kyTW8|channel\/UC4R8DWoMoI)/.test(location.pathname));
  };

  // ---- ads: data -------------------------------------------------------------------------------
  const AD_KEYS = ['adSlotRenderer', 'promotedVideoRenderer', 'compactPromotedVideoRenderer', 'promotedSparklesWebRenderer',
    'promotedSparklesTextSearchRenderer', 'searchPyvRenderer', 'companionAdRenderer', 'adSlotMetadata'];
  const isAd = (item) => {
    if (!item || typeof item !== 'object') return false;
    if (AD_KEYS.some((k) => k in item)) return true;
    if (item.command?.reelWatchEndpoint?.adClientParams?.isAd) return true; // Shorts
    if (item.showDialogCommand?.panelLoadingStrategy?.inlineContent?.dialogViewModel?.customContent?.bkaEnforcementMessageViewModel) return true; // "Watch in YouTube app"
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
      if (r.responseContext && !PLAYER_KEYS.some((k) => k in r)) { strip(r); if (!watching) { takeBars(r); learnPlaces(r); } }
    } catch (e) {}
    return r;
  };

  // ---- where a video was left ---------------------------------------------------------------------
  // The place behind a card's red line is in the card's data, not in its address, and an address is all the player layer gets.
  const each = (node, key, found = []) => {
    if (node && typeof node === 'object') for (const k in node) { if (k === key) found.push(node[k]); else each(node[k], key, found); }
    return found;
  };
  const words = (t) => t?.simpleText || t?.content || (t?.runs || []).map((run) => run.text).join('');
  const left = new Map(); // video → seconds; the latest word wins, the page's or the app's
  const FINISHED = 0.98; // from here on it starts over
  const clock = (text) => (/^\s*\d+(:\d\d)+\s*$/.test(text) ? text.split(':').reduce((sum, n) => sum * 60 + Number(n), 0) : 0);
  const learnPlaces = (node) => {
    if (!node || typeof node !== 'object') return;
    const id = node.videoId || node.contentId;
    if (!id || !(node.thumbnailOverlays || node.contentImage)) { for (const k in node) learnPlaces(node[k]); return; }
    const part = Number(each(node, 'percentDurationWatched')[0] ?? each(node.contentImage, 'startPercent')[0]) / 100;
    if (!part) return;
    const length = Number(node.lengthSeconds) || clock(words(node.lengthText))
      || [...each(node.thumbnailOverlays, 'thumbnailOverlayTimeStatusRenderer').map((b) => words(b.text)), ...each(node, 'thumbnailBadgeViewModel').map((b) => b.text)].map(clock).find(Boolean) || 0;
    const at = Number(each(node.navigationEndpoint || node.rendererContext, 'startTimeSeconds')[0]) || part * length;
    if (at) left.set(id, part >= FINISHED ? 0 : Math.floor(at));
  };
  /** The address of a video, from where it was left unless it names a place itself. */
  const resumed = (href) => {
    const url = new URL(href, location.href);
    const at = isWatch(url) && !url.searchParams.has('t') && left.get(url.searchParams.get('v'));
    if (at > 4) url.search += `&t=${at}s`;
    return url.href;
  };

  // ---- places and actions: carried out by the site's own code -------------------------------------
  // Places the app's tabs and menus lead to are added to the data of the site's bottom bar as items nobody sees:
  // clicking one moves there without loading the page anew. [browse id, address, page type, log id, params]
  const PLACES = {
    history: ['FEhistory', '/feed/history', 'BROWSE', 6827],
    subs: ['FEsubscriptions', '/feed/subscriptions', 'BROWSE', 96368],
    music: ['UC-9-kyTW8ZkZNDHQJ6FgpwQ', '/channel/UC-9-kyTW8ZkZNDHQJ6FgpwQ', 'CHANNEL', 3611],
    live: ['UC4R8DWoMoI7CAwX8_LjQHig', '/channel/UC4R8DWoMoI7CAwX8_LjQHig', 'CHANNEL', 3611],
    podcasts: ['FEpodcasts_destination', '/podcasts', 'BROWSE', 6827, 'qgcCCAE%3D'],
    movies: ['FEstorefront', '/feed/storefront', 'BROWSE', 6827],
    sports: ['UCEgdi0XIXXZ-qJOFPf4JSKw', '/channel/UCEgdi0XIXXZ-qJOFPf4JSKw', 'CHANNEL', 3611],
    gaming: ['UCOpNcN46UbXVtpKMrmU4Abg', '/gaming', 'CHANNEL', 3611],
    news: ['UCYfdidRxbB8Qhf0Nx7ioOYw', '/channel/UCYfdidRxbB8Qhf0Nx7ioOYw', 'CHANNEL', 3611],
    playables: ['FEmini_app_destination', '/playables', 'BROWSE', 204572],
  };
  const PRIVATE = ['history', 'subs']; // nothing there when signed out
  const microphones = [];
  const takeBars = (r) => {
    const item = (name, label, [id, url, type, rootVe, params]) => ({
      pivotBarItemRenderer: {
        pivotIdentifier: name === 'create' ? 'tube-create' : id,
        targetId: 'tube-' + name,
        icon: { iconType: 'TAB_HOME_CAIRO' },
        title: { runs: [{ text: label }] },
        accessibility: { accessibilityData: { label } },
        navigationEndpoint: {
          commandMetadata: { webCommandMetadata: { url, webPageType: 'WEB_PAGE_TYPE_' + type, rootVe, apiUrl: '/youtubei/v1/browse' } },
          browseEndpoint: params ? { browseId: id, params } : { browseId: id },
        },
      },
    });
    for (const section of Array.isArray(r.items) ? r.items : []) {
      const items = section?.pivotBarRenderer?.items;
      if (!items) continue;
      const at = (id) => items.findIndex((i) => i.pivotBarItemRenderer?.pivotIdentifier === id);
      if (at('tube-create') >= 0) continue;
      for (const [name, place] of Object.entries(PLACES)) {
        if (at(place[0]) >= 0) items[at(place[0])].pivotBarItemRenderer.targetId = 'tube-' + name;
        else if (!PRIVATE.includes(name) || signedIn()) items.push(item(name, name, place));
      }
      items.splice(at('FEshorts') + 1 || 1, 0, item('create', hebrew() ? 'יצירה' : 'Create', ['FEwhat_to_watch', '/', 'BROWSE', 3854]));
    }
    const microphone = r.topbar?.mobileTopbarRenderer?.voiceSearchButton?.buttonRenderer?.serviceEndpoint;
    if (microphone) { microphones.push(microphone); if (microphones.length > 20) microphones.shift(); }
  };
  const go = (name) => {
    const tab = document.querySelector(name === 'home' ? '.pivot-bar-item-tab.pivot-w2w' : name === 'you' ? '.pivot-bar-item-tab.pivot-you' : `.pivot-bar-item-tab.tube-${name}`);
    if (tab) tab.click(); else location.href = name === 'home' ? '/' : name === 'you' ? '/feed/library' : PLACES[name][1];
  };

  // The site's button for voice search (the app has its own, so nobody presses it) runs whatever command its data holds.
  // Liking and saving go through it: the site sends them, signed in as it is.
  const MICROPHONE = '.ytSearchboxComponentVoiceSearchWrapper button';
  let waiting = null;
  let lent = false;
  const ask = (path, command) => new Promise((done) => {
    const button = document.querySelector(MICROPHONE);
    if (waiting) { done(false); return; }
    // No such button on this page: ask in the site's name, as it would itself.
    if (!button || !microphones.length) { youtube(path, command.likeEndpoint ? { target: command.likeEndpoint.target } : command.playlistEditEndpoint).then(() => done(true), () => done(false)); return; }
    waiting = { path, done };
    setTimeout(() => { if (waiting?.done === done) { waiting = null; done(false); } }, 8000);
    for (const data of microphones) {
      for (const key of Object.keys(data)) delete data[key];
      Object.assign(data, parse(stringify({ commandMetadata: { webCommandMetadata: { sendPost: true, apiUrl: '/youtubei/v1/' + path } }, ...command })));
    }
    lent = true;
    try { button.click(); } finally { lent = false; }
  });
  const askLike = (id, on) => ask(on ? 'like/like' : 'like/removelike', { likeEndpoint: { status: on ? 'LIKE' : 'INDIFFERENT', target: { videoId: id } } });
  const askSave = (id, on) => ask('browse/edit_playlist', {
    playlistEditEndpoint: { playlistId: 'WL', actions: [on ? { action: 'ACTION_ADD_VIDEO', addedVideoId: id } : { action: 'ACTION_REMOVE_VIDEO_BY_VIDEO_ID', removedVideoId: id }] },
  });

  // Learns how such a request ended, and which headers the site's own requests carry (the list of notifications needs them).
  const nativeFetch = window.fetch;
  let siteHeaders = null;
  window.fetch = function (input, init) {
    const answer = nativeFetch.apply(this, arguments);
    try {
      const url = String(input?.url || input);
      if (waiting && url.includes('/youtubei/v1/' + waiting.path)) {
        const { done } = waiting;
        waiting = null;
        answer.then((r) => done(r.ok), () => done(false));
      } else if (!watching && url.includes('/youtubei/v1/')) {
        const headers = new Headers(init?.headers || input?.headers);
        if (headers.has('authorization')) { for (const n of ['content-encoding', 'content-type']) headers.delete(n); siteHeaders = Object.fromEntries(headers); }
      }
    } catch (e) {}
    return answer;
  };

  const youtube = async (path, more) => {
    if (!siteHeaders) throw new Error('signed out');
    const r = await nativeFetch(`/youtubei/v1/${path}?prettyPrint=false`, {
      method: 'POST', headers: { ...siteHeaders, 'content-type': 'application/json' }, body: stringify({ context: cfg('INNERTUBE_CONTEXT'), ...more }),
    });
    if (!r.ok) throw new Error(path + ' ' + r.status);
    return json.call(r);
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
    html { --tube-page: #fff; --tube-text: #0f0f0f; --tube-dim: #606060; --tube-card: #f2f2f2; --tube-glass: rgba(0,0,0,.07); --tube-rim: rgba(0,0,0,.06); }
    @media (prefers-color-scheme: dark) { html { --tube-page: #0f0f0f; --tube-text: #f1f1f1; --tube-dim: #aaa; --tube-card: #212121;
      --tube-glass: rgba(255,255,255,.12); --tube-rim: rgba(255,255,255,.1); } }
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
    /* Home, Subs, Music... above the feed; they and the logo leave while scrolling down and come back on the way up. */
    html.tube-tabbed ytm-app { padding-top: 96px !important; }
    html.tube-tabbed ytm-mobile-topbar-renderer { transition: top 180ms ease-out; border: 0 !important; box-shadow: none !important; }
    html.tube-tabbed.tube-up ytm-mobile-topbar-renderer { top: -48px !important; }
    html.tube-tabbed .mobile-topbar-title, html.tube-tabbed:not(.tube-past) .topbar-button-search-button ~ button { display: none !important; }
    .tube-tabs { display: none; position: fixed; top: 48px; left: 0; right: 0; z-index: 3; height: 48px; box-sizing: border-box; padding: 6px; align-items: center;
      background: var(--tube-page); overflow-x: auto; overscroll-behavior-x: contain; scrollbar-width: none; transition: top 180ms ease-out; }
    html.tube-tabbed .tube-tabs { display: flex; }
    html.tube-tabbed.tube-up .tube-tabs { top: -48px; }
    .tube-tabs button { position: relative; flex: none; height: 48px; padding: 0 10px; border: 0; background: none; color: var(--tube-text); font: 500 14px/36px Roboto, Arial, sans-serif; white-space: nowrap; }
    .tube-tabs button::before { content: ''; position: absolute; inset: 6px 0; border-radius: 18px; }
    .tube-tabs button[aria-selected=true]::before { background: var(--tube-glass); box-shadow: inset 0 0 0 1px var(--tube-rim); }
    .tube-tabs button:active::before { background: var(--tube-glass); }
    html.tube-topic yt-page-header-renderer, html.tube-topic yt-page-header-portal, html.tube-topic .single-column-browse-results-tab-bar, html.tube-topic ytm-carousel-header-renderer { display: none !important; }
    html.tube-topic ytm-shelf-renderer { border: 0 !important; }
    .tube-logo + c3-icon { display: none !important; }
    .tube-bell { display: none; position: relative; width: 48px; height: 48px; padding: 12px; border: 0; background: none; color: inherit; }
    html.tube-tabbed .tube-bell { display: block; }
    .tube-bell span { position: absolute; top: 7px; inset-inline-end: 6px; min-width: 16px; height: 16px; box-sizing: border-box; padding: 0 4px; border-radius: 8px; background: #e1002d; color: #fff; font: 500 10px/16px Roboto, Arial, sans-serif; }
    .tube-bell span:empty { display: none; }
    /* The bottom bar: icons only. The items with a name of ours lead to places, for the tabs above; only "create" shows. */
    ytm-pivot-bar-item-renderer:has(> [class*="tube-"]):not(:has(> .tube-create)) { display: none !important; }
    ytm-pivot-bar-renderer { border-top: 0 !important; }
    .pivot-bar-item-title { position: absolute; width: 1px; height: 1px; padding: 0 !important; opacity: 0; }
    .pivot-bar-item-tab c3-icon { width: 24px; height: 24px; }
    .tube-create c3-icon > * { display: none !important; }
    .tube-create c3-icon::before { content: ''; display: block; width: 24px; height: 24px; background: currentColor;
      clip-path: path(evenodd, 'M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zM12 3.8a8.2 8.2 0 1 1 0 16.4a8.2 8.2 0 1 1 0-16.4zM11.1 7.5h1.8v3.6h3.6v1.8h-3.6v3.6h-1.8v-3.6H7.5v-1.8h3.6z'); }
    html.tube-tabbed .pivot-w2w c3-icon[icon-state-filled] { display: block !important; }
    html.tube-tabbed .pivot-w2w c3-icon[icon-state-outline] { display: none !important; }
    html.tube-face .pivot-you c3-icon > * { display: none !important; }
    html.tube-face .pivot-you c3-icon::before { content: ''; display: block; width: 24px; height: 24px; border-radius: 50%; background: var(--tube-face) center / cover; }
    html.tube-face .pivot-you[aria-selected=true] c3-icon::before { box-shadow: 0 0 0 2px var(--tube-page), 0 0 0 3.5px var(--tube-text); }
    html.tube-no-shorts-tab ytm-pivot-bar-item-renderer:has(> .pivot-shorts) { display: none !important; }
    html.tube-no-shorts :is(ytm-rich-section-renderer, ytm-reel-shelf-renderer, grid-shelf-view-model, ytm-shelf-renderer):has(ytm-shorts-lockup-view-model, ytm-shorts-lockup-view-model-v2, ytm-reel-item-renderer),
    html.tube-no-shorts :is(ytm-rich-item-renderer, ytm-video-with-context-renderer, yt-lockup-view-model):has(a[href^="/shorts/"]) { display: none !important; }
    /* Under a video: a small play sign instead of the word "views", no dots between the parts, a lying "more" button. */
    .tube-views::before { content: ''; display: inline-block; width: 11px; height: 11px; margin-inline-end: 3px; vertical-align: -1px; background: currentColor;
      clip-path: path(evenodd, 'M1.6 1.3Q1.6 0.2 2.6 0.7L10 4.9Q11 5.5 10 6.1L2.6 10.3Q1.6 10.8 1.6 9.7zM2.7 2v7L8.9 5.5z'); }
    .ytmBadgeAndBylineRendererSeparator, .ytContentMetadataViewModelDelimiter { display: inline-block; width: 9px; overflow: hidden; visibility: hidden; margin: 0 !important; white-space: pre; }
    .media-item-menu c3-icon, .YtmCompactMediaItemMenu c3-icon, .ytLockupMetadataViewModelMenuButton c3-icon { transform: rotate(90deg); }
    :is(.videoThumbnailGroupTimeStatus, yt-thumbnail-badge-view-model) .ytBadgeShapeThumbnailDefault { border-radius: 10px !important; padding: 2px 7px !important; background: rgba(0,0,0,.6) !important; }
    .ytBadgeShapeThumbnailLive { border-radius: 10px !important; padding: 2px 7px !important; }
    /* Signed out: the strip above the picture is white on white. */
    .sign-in-header { display: none !important; }
    ytm-sign-in-promo-with-background-renderer, ytm-sign-in-promo-with-background-renderer ytm-promo { background: none !important; }
    /* The feed on Home: cards from edge to edge, the title above the channel, and like / comments / save beside it. */
    html.tube-home :is(ytm-feed-filter-chip-bar-renderer, chip-bar-view-model, .rich-grid-sticky-header) { display: none !important; }
    html.tube-home ytm-rich-section-renderer { display: block; margin-bottom: 16px; }
    .tube-card { display: block; margin: 0 0 16px !important; padding: 0 !important; border-radius: 0 0 12px 12px; background: var(--tube-card); overflow: hidden; }
    .tube-card :is(ytm-media-item, .feed-item, yt-lockup-view-model, .ytLockupViewModelHost, .ytLockupViewModelMetadata, .ytLockupViewModelContentImage) { margin: 0 !important; padding: 0 !important; }
    .tube-card .ytLockupViewModelMetadata > * { flex: 1; }
    .tube-card :is(ytm-thumbnail-cover, yt-thumbnail-view-model, .ytThumbnailViewModelHost) { border-radius: 0 !important; }
    .tube-card .tube-info { display: grid !important; grid-template-columns: 36px minmax(0, 1fr) auto auto; align-items: center; column-gap: 8px; margin: 0 !important; padding: 12px 6px 12px 16px !important; }
    [dir=rtl] .tube-card .tube-info { padding: 12px 16px 12px 6px !important; }
    .tube-card :is(.media-item-info, .media-item-metadata, .media-item-metadata > a, .ytLockupMetadataViewModelTextContainer) { display: contents !important; }
    .tube-card :is(h3.media-item-headline, h3.ytLockupMetadataViewModelHeadingReset) { grid-area: 1 / 1 / 2 / -1; margin: 0 10px 10px 0 !important; padding: 0 !important; max-height: none !important; }
    [dir=rtl] .tube-card :is(h3.media-item-headline, h3.ytLockupMetadataViewModelHeadingReset) { margin: 0 0 10px 10px !important; }
    .tube-card h3 span.ytAttributedStringHost { display: -webkit-box !important; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; color: var(--tube-text); font: 500 14px/19px Roboto, Arial, sans-serif; unicode-bidi: plaintext; text-align: start; }
    [dir=ltr] .tube-card h3 span.ytAttributedStringHost { text-align: left; }
    [dir=rtl] .tube-card h3 span.ytAttributedStringHost { text-align: right; }
    .tube-card :is(.media-channel, .ytLockupMetadataViewModelAvatar) { grid-area: 2 / 1; width: 36px; height: 36px; margin: 0 !important; padding: 0 !important; }
    .tube-card :is(.media-channel, .ytLockupMetadataViewModelAvatar) :is(ytm-profile-icon, img, .ytSpecAvatarShapeAvatarSizeMedium, .ytSpecAvatarShapeButtonMedium) { width: 36px !important; height: 36px !important; margin: 0 !important; }
    .tube-card :is(.media-item-metadata > a > div, .ytLockupMetadataViewModelMetadata) { grid-area: 2 / 2; display: block !important; min-width: 0; max-height: none !important; margin: 0 !important; text-align: start !important; color: var(--tube-dim); font: 400 12px/16px Roboto, Arial, sans-serif !important; }
    .tube-card :is(.ytmBadgeAndBylineRendererItemByline, .ytContentMetadataViewModelMetadataRow) { font: inherit !important; text-align: left !important; }
    [dir=rtl] .tube-card :is(.ytmBadgeAndBylineRendererItemByline, .ytContentMetadataViewModelMetadataRow) { text-align: right !important; }
    .tube-card :is(ytm-badge-and-byline-renderer, .ytLockupMetadataViewModelMetadata) :is(span, a) { color: var(--tube-dim) !important; opacity: 1 !important; }
    .tube-card ytm-badge-and-byline-renderer { display: block !important; max-height: none !important; overflow: hidden; white-space: nowrap; font: inherit !important; }
    .tube-card .ytmBadgeAndBylineRendererItemBadge { display: none !important; }
    .tube-card .ytmBadgeAndBylineRendererItemByline:first-child, .tube-card .ytContentMetadataViewModelMetadataRow { display: block !important; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
    .tube-card .ytmBadgeAndBylineRendererItemByline:first-child + .ytmBadgeAndBylineRendererSeparator { display: none; }
    .tube-card .ytContentMetadataViewModelMetadataRow span { font: inherit !important; white-space: nowrap !important; }
    .tube-card :is(.media-item-menu, .ytLockupMetadataViewModelMenuButton) { grid-area: 2 / 4; width: 40px; height: 40px; margin: 0 !important; padding: 0 !important; position: static !important; }
    .tube-card :is(.media-item-menu, .ytLockupMetadataViewModelMenuButton) button { width: 40px !important; height: 40px !important; padding: 8px !important; }
    .tube-acts { grid-area: 2 / 3; display: flex; margin-inline-end: -8px; }
    .tube-acts button { width: 40px; height: 40px; padding: 8px; border: 0; border-radius: 20px; background: none; color: var(--tube-text); }
    .tube-acts button:active { background: var(--tube-glass); }
    .tube-icon { display: block; width: 24px; height: 24px; fill: none; stroke: currentColor; stroke-width: 1.7; stroke-linecap: round; stroke-linejoin: round; }
    [aria-pressed=true] > .tube-icon .tube-fill { fill: currentColor; }
    /* The app has no top bar on the watch page: the video starts at the top. */
    html.tube-watch ytm-mobile-topbar-renderer, html.tube-watch ytm-header, html.tube-watch .ytp-unmute { display: none !important; }
    html.tube-watch .player-container { top: 0 !important; }
    html.tube-watch ytm-app { padding-top: 0 !important; }
    .tube-min { position: absolute; top: 0; left: 0; z-index: 3; width: 48px; height: 48px; padding: 12px; border: 0; background: none; color: #fff; }
    .tube-min::before { content: ''; display: block; width: 24px; height: 24px; background: currentColor; clip-path: path('M12 15.7L4.9 8.6l1.4-1.4 5.7 5.7 5.7-5.7 1.4 1.4z'); }
    :fullscreen .tube-min { display: none; }
    .tube-tap { position: fixed; inset: 0; z-index: 2147483647; }
    /* Mini player and picture-in-picture, drawn smaller by the app: only the video, no controls over it. */
    html.tube-bare * { visibility: hidden !important; }
    html.tube-bare { background: #000 !important; }
    /* The site may let its player scroll away, or cut a tall video to a lower player: here all of it is in view. */
    html.tube-watch.tube-bare .player-container { position: fixed !important; top: var(--tube-top, 0px) !important; overflow: visible !important; }
    html.tube-watch.tube-bare .player-container :has(video) { overflow: visible !important; }
    html.tube-bare #movie_player video, html.tube-bare .caption-window, html.tube-bare .caption-window * { visibility: visible !important; }`;
  const addCss = () => {
    if (watching) document.documentElement.classList.add('tube-watch');
    follow(chosen);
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
    post({ t: 'open', url: resumed(url) });
  }, true);

  if (!watching) window.addEventListener('click', (e) => {
    if (!(e.target instanceof Element)) return;
    const back = document.documentElement.classList.contains('tube-sub') && e.target.closest('ytm-home-logo');
    const create = e.target.closest('.pivot-bar-item-tab.tube-create');
    // The gear on the "You" tab opens the app's settings; the site's own are one of the rows there.
    if (!back && !create && !e.target.closest('header a[href="/select_site"]')) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    post({ t: back ? 'back' : create ? 'create' : 'settings' });
  }, true);

  // Voice search with Android's own speech dialog; WebView has none.
  window.addEventListener('click', (e) => {
    if (lent || !(e.target instanceof Element && e.target.closest(MICROPHONE))) return;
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
      if (shown) post({ t: 'touch', bar: true }); // not the start of dragging the player down or up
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

  // Where the picture is. Until it starts, the site keeps the video above its player.
  const place = (v) => {
    const at = v.getBoundingClientRect();
    const p = api()?.getBoundingClientRect();
    return p && p.height > 0 && (at.bottom <= p.top || at.top >= p.bottom) ? p : at;
  };
  const hold = (v) => {
    const holder = v.closest('.player-container');
    const root = document.documentElement;
    if (!watching || !holder || document.fullscreenElement) return;
    if (root.classList.contains('tube-bare')) {
      root.style.setProperty('--tube-top', `${Math.round(holder.getBoundingClientRect().top - place(v).top)}px`);
    } else if (!holder.classList.contains('sticky-player') && holder.offsetHeight > 0 && holder.offsetHeight < innerHeight * 0.6) {
      // The site's own rule, which it forgets until the next scroll after the page was lower for a moment (keyboard, rotation).
      holder.classList.add('sticky-player');
      root.classList.add('sticky-player');
    }
  };
  const boxOf = (v) => { const at = place(v); return [at.left, at.top, at.right, at.bottom].map(Math.round); };
  let boxTold = '';
  // The app cuts the small window out of the page by the video's place, and nothing tells when only that changes.
  const watchPlace = () => {
    const v = mainVideo();
    if (!v || !(watching || playing)) return;
    hold(v);
    if (boxOf(v).join() !== boxTold) report();
  };
  setInterval(watchPlace, 250);

  let playing = false; // the browsed page: what the app was last told
  const report = () => {
    const v = mainVideo();
    if (!v) { if (playing) { playing = false; post({ t: 'state', on: false }); } return; }
    const on = !v.paused && !v.ended;
    hold(v);
    const box = boxOf(v);
    boxTold = box.join();
    if (!watching) {
      playing = on;
      const sound = on && !v.muted && v.volume > 0;
      // The feed's silent previews are not something to take along in a floating window.
      post({ t: 'state', on, sound, float: sound || (on && location.pathname.startsWith('/shorts')), w: v.videoWidth, h: v.videoHeight, box });
      return;
    }
    const data = api()?.getVideoData?.() || {};
    watchSize(v);
    post({
      t: 'state', on, id: currentId(), title: data.title || document.title.replace(/ - YouTube$/, ''), channel: data.author || '',
      pos: v.currentTime, dur: Number.isFinite(v.duration) ? v.duration : 0, rate: v.playbackRate,
      w: v.videoWidth, h: v.videoHeight, box,
    });
  };

  // The site starts videos muted, as browsers demand; the app starts them with sound.
  let soundOnFor = null;
  const soundOn = () => {
    const id = currentId();
    if (!watching || !id || id === soundOnFor) return;
    const player = api();
    const v = mainVideo();
    if (player?.isMuted?.()) player.unMute();
    if (v && v.muted) v.muted = false;
    // The player may still be on the video before, or mute this one once more while it starts: done when it has run with sound.
    if (v && !v.muted && v.currentTime > 1 && player?.getVideoData?.().video_id === id && !player.isMuted?.()) soundOnFor = id;
  };

  const onMedia = (e) => {
    if (!(e.target instanceof HTMLMediaElement)) return;
    if (e.type === 'playing') soundOn();
    report();
  };
  ['playing', 'pause', 'ended', 'emptied', 'seeked', 'ratechange', 'durationchange', 'resize', ...(watching ? [] : ['volumechange'])]
    .forEach((n) => document.addEventListener(n, onMedia, true));

  const commands = {
    play: () => { const p = api(); if (p?.playVideo) p.playVideo(); else mainVideo()?.play(); },
    pause: () => document.querySelectorAll('video').forEach((v) => v.pause()),
    next: () => api()?.nextVideo?.(),
    prev: () => { const v = mainVideo(); if (v && v.currentTime > 3) v.currentTime = 0; else api()?.previousVideo?.(); },
    seek: (m) => { const v = mainVideo(); if (v) v.currentTime = m.pos; },
  };

  // Comments were asked for along with the video: open them once the page has drawn the way in.
  if (watching) {
    commands.comments = () => {
      let tries = 0;
      const timer = setInterval(() => {
        const entry = document.querySelector('comments-entry-point-teaser-view-model, yt-video-metadata-carousel-view-model yt-carousel-item-view-model, ytm-comments-entry-point-header-renderer');
        if (entry || ++tries > 40) clearInterval(timer);
        entry?.click();
      }, 300);
    };
  }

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
    const borrowTap = () => {
      tries++;
      asked = performance.now();
      const cover = document.createElement('div');
      cover.className = 'tube-tap';
      cover.addEventListener('click', (e) => { e.stopPropagation(); cover.remove(); enter(); });
      document.body.append(cover);
      setTimeout(() => cover.remove(), 1000);
      post({ t: 'gesture' });
    };
    // Swiped up on the video. One that is still loading gets a few seconds to follow.
    let swipe = 0;
    commands.fullscreen = () => {
      wanted = true;
      tries = 0;
      clearTimeout(swipe);
      swipe = setTimeout(() => { wanted = wanted && sideways(); }, 8000);
      if (button()) borrowTap(); else asked = -1e9;
    };
    // Turned by filling the screen (button, swipe): nothing more is wanted, or leaving would lead straight back in.
    screen.orientation.addEventListener('change', () => { wanted = sideways() && !document.fullscreenElement; tries = 0; enter(); });
    document.addEventListener('fullscreenchange', () => { if (document.fullscreenElement) wanted = false; });
    setInterval(() => {
      if (tries < 3 && performance.now() - asked > 2500 && button()) borrowTap();
    }, 500);
  }

  // ---- routes and SponsorBlock -----------------------------------------------------------------
  let videoId = null;
  let segments = [];
  let lastSkip = { start: -1, at: 0 };

  let routed = () => {};
  const onRoute = () => {
    if (document.documentElement) { follow(); routed(); }
    if (location.host === 'm.youtube.com' && !belongsHere(location) && history.length > 1) {
      // The site moved by itself to a page of the other layer.
      post({ t: 'open', url: resumed(location) });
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
      if (id !== videoId || ++checks > 40) { clearInterval(timer); return; }
      // Allowed, and still "An error occurred" in place of the picture.
      const broken = status === 'OK' && player.querySelector('.ytp-error')?.offsetWidth > 0;
      if (status !== 'UNPLAYABLE' && status !== 'ERROR' && !broken) return;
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
    soundOn();
    const t = v.currentTime;
    for (const s of segments) {
      if (t >= s.start && t < s.end - 0.5) {
        // Seeking back into a segment right after a skip (the notice's "undo" does) lets you watch all of it.
        if (s.watch) return;
        if (lastSkip.start === s.start && Date.now() - lastSkip.at < 8000) { s.watch = true; return; }
        lastSkip = { start: s.start, at: Date.now() };
        v.currentTime = Math.min(s.end, (v.duration || s.end) - 0.1);
        post({ t: 'skipped', from: s.start, category: s.category });
        return;
      }
    }
  }, true);

  // ---- small changes to what the site draws -------------------------------------------------------
  const make = (tag, className, ...children) => { const e = document.createElement(tag); if (className) e.className = className; e.append(...children); return e; };
  const icon = (...paths) => {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', 'tube-icon');
    svg.setAttribute('viewBox', '0 0 24 24');
    for (const [d, className] of paths) {
      const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      path.setAttribute('d', d);
      if (className) path.setAttribute('class', className);
      svg.append(path);
    }
    return svg;
  };

  // "609K views • 3 days ago" → "▷ 609K  3d ago", as the app writes it
  const UNITS = { second: ' sec', minute: ' min', hour: ' hr', day: 'd', week: ' wk', month: ' mo', year: ' yr' };
  const shorten = (text) => {
    const views = /^(\D{0,2}\d[\d.,]*\s?(?:[KMB]|אלף|מיליון|מיליארד)?)(?: (?:views?|צפיות)|( (?:watching|צופים).*))$/i.exec(text.trim());
    if (views) return [views[1] + (views[2] || ''), true];
    return [text.replace(/(\d+) (second|minute|hour|day|week|month|year)s? ago$/, (_, n, unit) => n + UNITS[unit] + ' ago'), false];
  };
  const tidied = new WeakMap();
  const tidy = () => {
    for (const e of document.querySelectorAll('.ytmBadgeAndBylineRendererItemByline > .ytAttributedStringHost, .ytContentMetadataViewModelMetadataText')) {
      const node = e.firstChild;
      if (node?.nodeType !== Node.TEXT_NODE || e.childNodes.length > 1 || tidied.get(e) === node.data) continue;
      const [text, views] = shorten(node.data);
      if (text !== node.data) node.data = text;
      e.classList.toggle('tube-views', views);
      tidied.set(e, node.data);
    }
  };

  // "19M likes  1.8B views" under the video gets the number of dislikes too, which YouTube keeps to itself.
  let disliked = null;
  const showDislikes = () => {
    const old = document.querySelector('.tube-dislikes');
    const now = disliked && disliked.id === currentId() ? disliked.count : null;
    if (now === null) { old?.remove(); return; }
    const row = document.querySelector('yt-video-subtitle-view-model .ytVideoSubtitleViewModelSubtitleContent');
    const parts = row ? [...row.querySelectorAll(':scope > .ytAttributedStringHost')] : [];
    const after = parts.find((e) => /like|לייק/i.test(e.getAttribute('aria-label') || e.textContent)) || parts[0];
    if (!after) return;
    const number = new Intl.NumberFormat(html().lang || 'en', { notation: 'compact' }).format(now);
    const text = hebrew() ? `${number} דיסלייקים` : `${number} dislikes`;
    if (old && old.textContent === text && old.previousElementSibling === after) return;
    old?.remove();
    const mine = make('span', after.className + ' tube-dislikes', text);
    after.after(' ', mine);
  };

  // Comments and the description open as a panel that the browser's history knows nothing of: "back" has to close it.
  let panel = false;
  const PANEL = 'panel-container';
  const watchPanel = () => {
    const now = !!document.querySelector(PANEL)?.lastElementChild;
    if (now !== panel) { panel = now; post({ t: 'panel', open: now }); }
  };
  commands.closePanel = () => {
    const last = document.querySelector(PANEL)?.lastElementChild;
    const button = last?.querySelector('.close-button button, button.close-button, .close-button, [aria-label="Close"], [aria-label="סגירה"]')
      || [...(last?.querySelectorAll('.engagement-panel-section-list-header button') || [])].pop();
    button?.click();
  };

  let dress = () => { tidy(); showDislikes(); watchPanel(); };
  let dressing = false;
  const observeLook = () => new MutationObserver(() => {
    if (dressing) return;
    dressing = true;
    requestAnimationFrame(() => { dressing = false; try { dress(); } catch (e) { console.warn('tube', e); } });
  }).observe(document.documentElement, { childList: true, characterData: true, subtree: true });
  if (document.documentElement) observeLook(); else document.addEventListener('readystatechange', observeLook, { once: true });

  // ---- the browsed page: tabs, cards, and what the app needs to know about it ----------------------
  if (!watching) {
    const WORDS = {
      home: ['Home', 'דף הבית'], history: ['History', 'היסטוריה'], subs: ['Subs', 'מינויים'], music: ['Music', 'מוזיקה'], live: ['Live', 'שידור חי'], podcasts: ['Podcasts', 'פודקאסטים'], more: ['More', 'עוד'],
      like: ['Like', 'לייק'], comments: ['Comments', 'תגובות'], save: ['Save to Watch later', 'שמירה לצפייה בהמשך'], bell: ['Notifications', 'התראות'],
    };
    const say = (key) => WORDS[key][hebrew() ? 1 : 0];
    const tabNow = () => (location.pathname === '/' ? 'home' : ['history', 'subs', 'music', 'live', 'podcasts'].find((name) => PLACES[name][1] === location.pathname));

    const showTabs = () => {
      const now = tabNow();
      const { classList } = document.documentElement;
      classList.toggle('tube-tabbed', !!now);
      classList.toggle('tube-home', now === 'home');
      classList.toggle('tube-past', now === 'history'); // keeps the site's menu: clearing and pausing the history
      classList.toggle('tube-topic', !!now && now !== 'home' && !PRIVATE.includes(now));
      if (!now || !document.body || !document.querySelector('ytm-pivot-bar-renderer')) return;
      let bar = document.querySelector('.tube-tabs');
      const names = ['home', 'history', 'subs', 'music', 'live', 'podcasts', 'more'].filter((name) => !PRIVATE.includes(name) || signedIn());
      const key = names.join() + hebrew();
      if (bar?.dataset.key !== key) {
        bar?.remove();
        bar = make('div', 'tube-tabs', ...names.map((name) => {
          const tab = make('button', '', make('span', '', say(name)));
          tab.dataset.name = name;
          tab.setAttribute('role', 'tab');
          tab.addEventListener('click', () => { if (name === 'more') post({ t: 'more' }); else go(name); });
          return tab;
        }));
        bar.dataset.key = key;
        bar.setAttribute('role', 'tablist');
        document.body.append(bar);
      }
      for (const tab of bar.children) {
        const on = tab.dataset.name === now;
        if (tab.getAttribute('aria-selected') === String(on)) continue;
        tab.setAttribute('aria-selected', on);
        if (on) tab.scrollIntoView({ block: 'nearest', inline: 'center' });
      }
    };

    let lastY = 0;
    window.addEventListener('scroll', () => {
      const y = window.scrollY;
      if (Math.abs(y - lastY) < 6) return;
      document.documentElement.classList.toggle('tube-up', y > lastY && y > 96);
      lastY = y;
    }, { passive: true });

    // ---- cards
    const ICONS = {
      like: [['M7.2 10.8v9.4H4.7a1.6 1.6 0 0 1-1.6-1.6v-6.2a1.6 1.6 0 0 1 1.6-1.6z', 'tube-fill'],
        ['M7.2 10.8l3.9-7.1a1.9 1.9 0 0 1 3.5 1.3l-.9 4h4.6a2.4 2.4 0 0 1 2.3 3l-1.5 6.1a2.8 2.8 0 0 1-2.7 2.1H7.2z', 'tube-fill']],
      comments: [['M5.6 3.9h12.8a2.5 2.5 0 0 1 2.5 2.5v8.2a2.5 2.5 0 0 1-2.5 2.5h-5.2l-3.9 3.2v-3.2H5.6a2.5 2.5 0 0 1-2.5-2.5V6.4a2.5 2.5 0 0 1 2.5-2.5z'], ['M7.4 8.7h9.2M7.4 12.3h6']],
      save: [['M6.6 3.4h10.8a1 1 0 0 1 1 1v16.2L12 16.4l-6.4 4.2V4.4a1 1 0 0 1 1-1z', 'tube-fill']],
      bell: [['M12 3.2a5.6 5.6 0 0 0-5.6 5.6v4.1l-1.9 3.6a.6.6 0 0 0 .5.9h14a.6.6 0 0 0 .5-.9l-1.9-3.6V8.8A5.6 5.6 0 0 0 12 3.2z'], ['M9.7 20.2a2.5 2.5 0 0 0 4.6 0']],
    };
    const marked = { like: new Set(), save: new Set() };
    const mark = (kind, id, on) => { if (on) marked[kind].add(id); else marked[kind].delete(id); dress(); };
    const notice = (what, id) => post({ t: 'notice', what, id });
    const change = async (kind, id, on) => {
      mark(kind, id, on);
      const done = await (kind === 'like' ? askLike : askSave)(id, on);
      if (!done) mark(kind, id, !on);
      // The site may have said something about it itself.
      setTimeout(() => {
        if (document.querySelector('snackbar-container')?.innerText.trim()) return;
        if (!done) notice('failed'); else if (kind === 'save') notice(on ? 'saved' : 'unsaved', id);
      }, 300);
    };
    commands.unsave = (m) => { change('save', m.id, false); };
    commands.go = (m) => { if (m.to === 'you' || Object.hasOwn(PLACES, m.to)) go(m.to); };

    const cardId = (card) => {
      const link = card.querySelector('a[href*="/watch?"]');
      // A mix or a playlist has no single video to like.
      return link && !card.querySelector('yt-collection-thumbnail-view-model, yt-collections-stack') ? new URL(link.href, location.href).searchParams.get('v') : null;
    };
    const actions = () => {
      const row = make('div', 'tube-acts', ...['like', 'comments', 'save'].map((kind) => {
        const button = make('button', '', icon(...ICONS[kind]));
        button.dataset.kind = kind;
        button.setAttribute('aria-label', say(kind));
        return button;
      }));
      // The card opens the video on any touch; these buttons are not part of it.
      for (const n of ['touchstart', 'touchend', 'pointerdown', 'pointerup', 'mousedown', 'mouseup']) row.addEventListener(n, (e) => e.stopPropagation(), { passive: true });
      row.addEventListener('click', (e) => {
        e.stopPropagation();
        e.preventDefault();
        const button = e.target.closest('button');
        const { id } = row.dataset;
        if (!button || !id) return;
        const { kind } = button.dataset;
        if (kind === 'comments') post({ t: 'open', url: resumed('/watch?v=' + id), comments: true });
        else if (!signedIn()) notice('signin');
        else change(kind, id, !marked[kind].has(id));
      });
      return row;
    };
    const showCards = () => {
      const home = location.pathname === '/';
      for (const card of document.querySelectorAll('ytm-rich-item-renderer')) {
        const info = home && !card.closest('ytm-rich-section-renderer') && card.querySelector('.media-item-details, .ytLockupMetadataViewModelHost');
        card.classList.toggle('tube-card', !!info);
        if (!info) continue;
        info.classList.add('tube-info');
        const id = cardId(card);
        let row = info.querySelector('.tube-acts');
        if (!id) { row?.remove(); continue; }
        if (!row) { row = actions(); info.append(row); }
        row.dataset.id = id;
        for (const button of row.children) {
          const { kind } = button.dataset;
          if (marked[kind]) button.setAttribute('aria-pressed', marked[kind].has(id));
        }
      }
    };

    // ---- notifications: the mobile site has no page for them, so the app shows the list. The bell appears once YouTube answers.
    let unseen = null;
    const inbox = (data) => each(data, 'notificationRenderer').map((n) => {
      const to = n.navigationEndpoint || {};
      const id = to.watchEndpoint?.videoId || each(to, 'videoId')[0];
      const url = to.commandMetadata?.webCommandMetadata?.url || (id ? '/watch?v=' + id : '');
      return {
        text: words(n.shortMessage), time: words(n.sentTimeText), fresh: n.read === false,
        face: n.thumbnail?.thumbnails?.at(-1)?.url || '', still: n.videoThumbnail?.thumbnails?.at(-1)?.url || '', url: url ? new URL(url, location.href).href : '',
      };
    }).filter((n) => n.text);
    const askUnseen = async () => {
      try { unseen = Number(each(await youtube('notification/get_unseen_count'), 'unseenCount')[0] || 0); dress(); } catch (e) {}
    };
    // The account's picture stands for "You" in the bottom bar.
    const askFace = async () => {
      try {
        const face = each(await youtube('account/account_menu'), 'accountPhoto')[0]?.thumbnails?.at(-1)?.url;
        if (!/^https:\/\/[\w.-]+\/[^"'()\\\s]+$/.test(face || '')) return;
        const picture = new Image();
        picture.onload = () => { html().style.setProperty('--tube-face', `url("${face}")`); html().classList.add('tube-face'); };
        picture.src = face;
      } catch (e) {}
    };
    const wait = setInterval(() => { if (siteHeaders && signedIn()) { clearInterval(wait); askUnseen(); askFace(); } }, 1000);
    const openInbox = async () => {
      try {
        const data = await youtube('notification/get_notification_menu', { notificationsMenuRequestType: 'NOTIFICATIONS_MENU_REQUEST_TYPE_INBOX' });
        post({ t: 'inbox', items: inbox(data) });
        unseen = 0;
      } catch (e) {
        // No list for this account: better no bell than a dead one.
        unseen = null;
        notice('failed');
      }
      dress();
    };
    const showBell = () => {
      const search = document.querySelector('.topbar-button-search-button');
      let bell = document.querySelector('.tube-bell');
      if (unseen === null || !search) { bell?.remove(); return; }
      if (!bell) {
        bell = make('button', 'tube-bell', icon(...ICONS.bell), make('span'));
        bell.setAttribute('aria-label', say('bell'));
        bell.addEventListener('click', openInbox);
        search.before(bell);
      }
      const count = unseen > 9 ? '9+' : unseen ? String(unseen) : '';
      if (bell.lastChild.textContent !== count) bell.lastChild.textContent = count;
    };

    // On a channel's page the site shows the logo without its name; the tabs are not channels.
    const showLogo = () => {
      const logo = document.querySelector('ytm-home-logo c3-icon:not(.tube-logo)');
      const mine = document.querySelector('.tube-logo');
      const topic = document.documentElement.classList.contains('tube-topic');
      if (location.pathname === '/' && logo?.querySelector('svg')) wordmark = logo;
      if (!topic || !wordmark || !logo) { mine?.remove(); return; }
      if (mine) return;
      const copy = wordmark.cloneNode(true);
      copy.classList.add('tube-logo');
      logo.before(copy);
    };
    let wordmark = null;

    dress = () => { tidy(); showTabs(); showCards(); showBell(); showLogo(); watchPanel(); };

    const TABS = /^\/($|shorts\b|feed\/(subscriptions|library|you)\b)/;
    const showBack = () => { document.documentElement.classList.toggle('tube-sub', !TABS.test(location.pathname) && !tabNow()); showTabs(); };
    let path = location.pathname;
    routed = () => {
      if (path !== location.pathname) { path = location.pathname; document.documentElement.classList.remove('tube-up'); }
      showBack();
    };

    let sent = '';
    setInterval(() => {
      showBack();
      if (playing && mainVideo()?.paused !== false) report(); // a video taken off the page says nothing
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
      if (m.t === 'segments' && m.id === videoId) segments = m.s.map(([start, end, category]) => ({ start, end, category }));
      else if (m.t === 'bare') { document.documentElement?.classList.toggle('tube-bare', m.on); report(); }
      else if (m.t === 'dislikes') { if (m.id === currentId()) { disliked = m; dress(); } }
      else if (m.t === 'left') (window.__left = window.__left || []).push(m), left.set(m.id, m.at < m.dur * FINISHED ? Math.floor(m.at) : 0);
      else if (m.t === 'away') commands.away?.(m.on);
      else if (m.t === 'settings') follow(m.values);
      else if (m.t === 'do' && Object.hasOwn(commands, m.c)) commands[m.c](m);
    };
  }

  window.__tube = role;
  post({ t: 'ready' });
})();
