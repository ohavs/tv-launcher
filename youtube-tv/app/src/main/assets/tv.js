// Injected at document start into youtube.com/tv (YouTube on TV) by MainActivity. Taken from TV Home's tvhome.js, which stays as it is.
// - Ads: InnerTube responses are cleaned before the app reads them (no ad breaks, no ad tiles).
// - SponsorBlock: segments come from the app (TubeBridge), playback skips over them.
// - window.close (the app's "Exit YouTube" choice) closes the activity.
(() => {
  if (window.__tvh) return;
  const bridge = window.TubeBridge;
  const post = (msg) => { try { bridge && bridge.postMessage(JSON.stringify(msg)); } catch (e) {} };

  // ---- playing state: the app keeps the screen on (no screensaver) only while a video plays ------
  let playing = false;
  const playState = (e) => {
    const v = e.target;
    if (!(v instanceof HTMLMediaElement)) return;
    const now = !v.paused && !v.ended;
    if (now !== playing) { playing = now; post({ t: 'playing', on: now }); }
  };
  ['playing', 'pause', 'ended', 'emptied'].forEach((n) => document.addEventListener(n, playState, true));

  // ---- picture ----------------------------------------------------------------------------------
  // Android 11's WebView (90) often starts a video without ever drawing it: sound, and a black screen until something else on the page
  // changes. So for the first moments something does: a sheet nobody can see. The app redraws from its side too (MainActivity.redraw).
  let sheet = null;
  const draw = (e) => {
    if (!(e.target instanceof HTMLVideoElement) || !document.body) return;
    if (sheet) sheet.left = 30;
    else {
      const el = document.createElement('div');
      el.style.cssText = 'position:fixed;left:0;top:0;width:100%;height:100%;z-index:2147483647;pointer-events:none';
      const mine = sheet = { left: 30 };
      const timer = setInterval(() => {
        if (mine.left-- <= 0) { clearInterval(timer); el.remove(); sheet = null; return; }
        el.style.background = `rgba(0,0,0,${mine.left % 2 ? 0.004 : 0.008})`;
      }, 100);
      document.body.appendChild(el);
    }
  };
  ['playing', 'seeked'].forEach((n) => document.addEventListener(n, draw, true));

  // ---- size -------------------------------------------------------------------------------------
  // The page is laid out in rem and sets <html style="font-size: 75%"> for its window, taking for granted that 100% is 16px.
  // Where it is more, everything outgrows the screen. And in an Android WebView innerWidth, which the page goes by, grows with content
  // that sticks out. So: see what came out, and set what the page meant, but never more than 80 x 45 rem (its layout) have room for.
  const fit = () => {
    const html = document.documentElement;
    const percent = /^([\d.]+)%$/.exec(html.style.fontSize);
    if (!percent) return; // not set by the page yet, or already ours
    const room = document.compatMode === 'CSS1Compat' && Math.min(html.clientWidth / 80, html.clientHeight / 45);
    const want = Math.min(percent[1] * 0.16, room || Infinity);
    const rem = () => {
      const probe = document.createElement('div');
      probe.style.cssText = 'position:absolute;visibility:hidden;left:0;top:0;height:0;width:100rem';
      html.appendChild(probe);
      const width = probe.getBoundingClientRect().width / 100;
      probe.remove();
      return width;
    };
    const got = rem();
    post({ t: 'size', text: `${innerWidth}×${innerHeight} (${html.clientWidth}×${html.clientHeight}) ${+got.toFixed(2)} → ${+want.toFixed(2)}` });
    if (Math.abs(got / want - 1) < 0.005) return;
    html.style.fontSize = want + 'px';
    const now = rem();
    if (now && Math.abs(now / want - 1) >= 0.005) html.style.fontSize = want * want / now + 'px';
  };
  window.addEventListener('DOMContentLoaded', () => {
    new MutationObserver(fit).observe(document.documentElement, { attributes: true, attributeFilter: ['style'] });
    window.addEventListener('resize', fit);
    fit();
  });

  // ---- formats ---------------------------------------------------------------------------------
  // The browser says yes to every format, also those it can only decode in software, and to any size.
  // YouTube then picks AV1, which a simple TV's processor can't keep up with. The app knows what the
  // TV's chip decodes: { vp9: [width, height], ... }. H.264 is never refused, so something always plays.
  const chip = '__CHIP__';
  if (typeof chip === 'object') {
    const family = (type) => (/codecs="?\s*(av01|vp0?9|hev1|hvc1)/i.exec(type) || [])[1]?.toLowerCase().replace('vp09', 'vp9').replace('hvc1', 'hev1');
    const fits = (type, width, height) => {
      const f = family(type);
      if (!f) return true;
      const max = chip[f];
      if (!max) return false;
      const long = Math.max(width || 0, height || 0);
      const short = Math.min(width || long, height || long);
      return long <= Math.max(...max) && (!width || !height || short <= Math.min(...max));
    };
    const number = (type, name) => +(new RegExp(`${name}=(\\d+)`).exec(type) || [])[1] || 0;
    const supported = window.MediaSource?.isTypeSupported?.bind(MediaSource);
    if (supported) MediaSource.isTypeSupported = (type) => supported(type) && fits(String(type), number(type, 'width'), number(type, 'height'));
    const info = navigator.mediaCapabilities?.decodingInfo?.bind(navigator.mediaCapabilities);
    if (info) navigator.mediaCapabilities.decodingInfo = (q) => info(q).then((r) => (
      q?.video && !fits(String(q.video.contentType), q.video.width, q.video.height)
        ? { ...r, supported: false, smooth: false, powerEfficient: false, configuration: q, keySystemAccess: null } : r));
  }

  // ---- ads -------------------------------------------------------------------------------------
  const notAd = (item) => !(item && (item.adSlotRenderer || item.adSlot));

  const cleanShelves = (list) => {
    if (!Array.isArray(list)) return list;
    const kept = list.filter(notAd);
    for (const shelf of kept) {
      const items = shelf?.shelfRenderer?.content?.horizontalListRenderer;
      if (items && Array.isArray(items.items)) items.items = items.items.filter(notAd);
    }
    return kept;
  };

  const clean = (r) => {
    if (!r || typeof r !== 'object' || Array.isArray(r)) return;
    if (r.adPlacements) r.adPlacements = [];
    if (r.adSlots) r.adSlots = [];
    if (r.playerAds) r.playerAds = false;
    if (r.adBreakHeartbeatParams) delete r.adBreakHeartbeatParams;

    const surface = r.contents?.tvBrowseRenderer?.content?.tvSurfaceContentRenderer?.content;
    if (surface?.sectionListRenderer?.contents) {
      surface.sectionListRenderer.contents = cleanShelves(surface.sectionListRenderer.contents);
    }
    if (surface?.gridRenderer?.items) surface.gridRenderer.items = surface.gridRenderer.items.filter(notAd);

    const cont = r.continuationContents;
    if (cont?.sectionListContinuation?.contents) {
      cont.sectionListContinuation.contents = cleanShelves(cont.sectionListContinuation.contents);
    }
    if (cont?.horizontalListContinuation?.items) {
      cont.horizontalListContinuation.items = cont.horizontalListContinuation.items.filter(notAd);
    }
    if (cont?.gridContinuation?.items) cont.gridContinuation.items = cont.gridContinuation.items.filter(notAd);
    if (r.contents?.sectionListRenderer?.contents) {
      r.contents.sectionListRenderer.contents = cleanShelves(r.contents.sectionListRenderer.contents);
    }

    // Shorts feed: sponsored reels.
    if (Array.isArray(r.entries)) {
      r.entries = r.entries.filter((e) => !e?.command?.reelWatchEndpoint?.adClientParams?.isAd);
    }
  };

  // Stripping ads from the response alone isn't enough: the media server still knows the session was
  // given ads and holds the video back for ~10 s (UMP "snackbar" replies, no media). Asking for the
  // player the way inline previews do makes the server schedule no ads at all.
  const stringify = JSON.stringify;
  JSON.stringify = function (value) {
    const ctx = value && typeof value === 'object' && value.videoId && value.playbackContext?.contentPlaybackContext;
    if (ctx) ctx.isInlinePlaybackNoAd = true;
    return stringify.apply(this, arguments);
  };

  const parse = JSON.parse;
  JSON.parse = function (text, reviver) {
    const r = parse.call(this, text, reviver);
    try { clean(r); } catch (e) {}
    return r;
  };
  const json = Response.prototype.json;
  Response.prototype.json = function () {
    return json.call(this).then((r) => { try { clean(r); } catch (e) {} return r; });
  };

  // ---- DRM -------------------------------------------------------------------------------------
  // Many videos are Widevine-wrapped for TV clients. The TV player asks for Cobalt-only options
  // (extra MIME parameters, hardware-secure decode) that a WebView rejects. Retry with what a
  // WebView supports (software crypto, hardware decode) and report back the configuration the
  // player asked for, otherwise it refuses the formats ("This video format is not supported").
  const requestAccess = navigator.requestMediaKeySystemAccess?.bind(navigator);
  if (requestAccess) {
    const plainType = (t) => t && t.split(';').filter((p, i) => i === 0 || /^\s*codecs=/i.test(p)).join(';');
    const supported = (c) => ({ ...c, contentType: plainType(c.contentType), robustness: c.robustness ? 'SW_SECURE_CRYPTO' : '' });
    navigator.requestMediaKeySystemAccess = (keySystem, configs) => requestAccess(keySystem, configs).catch((err) => {
      if (keySystem !== 'com.widevine.alpha' || !Array.isArray(configs) || !configs.length) throw err;
      const fixed = configs.map((c) => ({
        ...c,
        videoCapabilities: (c.videoCapabilities || []).map(supported),
        audioCapabilities: (c.audioCapabilities || []).map(supported),
      }));
      return requestAccess(keySystem, fixed).then((access) => {
        const conf = { ...access.getConfiguration(), videoCapabilities: configs[0].videoCapabilities, audioCapabilities: configs[0].audioCapabilities };
        return { keySystem: access.keySystem, getConfiguration: () => conf, createMediaKeys: () => access.createMediaKeys() };
      });
    });
  }

  // ---- SponsorBlock ----------------------------------------------------------------------------
  let videoId = null;
  let segments = [];
  let lastSkip = { start: -1, at: 0 };

  const currentId = () => {
    const m = /[?&]v=([\w-]{11})/.exec(location.hash);
    return m ? m[1] : null;
  };

  const onRoute = () => {
    const id = currentId();
    if (id === videoId) return;
    videoId = id;
    segments = [];
    if (id) post({ t: 'video', id });
  };
  window.addEventListener('hashchange', onRoute);
  window.addEventListener('DOMContentLoaded', onRoute);

  // Media events don't bubble, but a capturing listener on document still sees them.
  document.addEventListener('timeupdate', (e) => {
    const v = e.target;
    if (!segments.length || !(v instanceof HTMLMediaElement) || v.paused) return;
    if (currentId() !== videoId) onRoute();
    const t = v.currentTime;
    for (const s of segments) {
      if (t >= s.start && t < s.end - 0.5) {
        // A user seeking back into a segment right after a skip gets to watch it.
        if (lastSkip.start === s.start && Date.now() - lastSkip.at < 8000) return;
        lastSkip = { start: s.start, at: Date.now() };
        v.currentTime = Math.min(s.end, (v.duration || s.end) - 0.1);
        post({ t: 'skipped', c: s.category });
        return;
      }
    }
  }, true);

  if (bridge) {
    bridge.onmessage = (e) => {
      let m;
      try { m = JSON.parse(e.data); } catch (err) { return; }
      if (m.t === 'segments' && m.id === videoId) {
        segments = m.s.map(([start, end, category]) => ({ start, end, category }));
      } else if (m.t === 'pause') {
        document.querySelectorAll('video').forEach((v) => v.pause());
      }
    };
  }

  // ---- exit ------------------------------------------------------------------------------------
  window.close = () => post({ t: 'exit' });

  window.__tvh = { post };
})();
