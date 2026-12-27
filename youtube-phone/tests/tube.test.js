// Runs tube.js at document start in a phone-sized Chromium against a stand-in for m.youtube.com.
// node tests/tube.test.js   (needs playwright)
const { chromium } = require('playwright');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const script = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/tube.js'), 'utf8');
const player = { responseContext: {}, videoDetails: { videoId: 'aaaaaaaaaaa' }, streamingData: { formats: [1] }, adPlacements: [1], adSlots: [1], playerAds: [1] };
const feed = { responseContext: {}, contents: { list: [
  { richItemRenderer: { content: { videoWithContextRenderer: { id: 1 } } } },
  { richItemRenderer: { content: { adSlotRenderer: {} } } },
  { itemSectionRenderer: { contents: [{ adSlotRenderer: {} }] } },
  { itemSectionRenderer: { contents: [{ adSlotRenderer: {} }, { videoWithContextRenderer: { id: 2 } }] } },
  { itemSectionRenderer: { contents: [] } },
] }, entries: [{ command: { reelWatchEndpoint: { adClientParams: { isAd: true } } } }, { command: { reelWatchEndpoint: { videoId: 'x' } } }] };
const html = `<!doctype html><head><style>.card:hover .in { color: red } @media all { .x:hover, .y { color: blue } }</style></head><body style="margin:0">
<div id="header-bar"><header><ytm-home-logo style="display:block"><button>logo</button></ytm-home-logo><a id="gear" href="/select_site">gear</a></header></div>
<yt-lockup-view-model id="card" style="display:block;height:40px">card</yt-lockup-view-model><div id="suggestion" style="height:40px">suggestion</div>
<div id="player-control-overlay"><player-top-controls style="display:block;position:relative;height:48px"></player-top-controls>
<yt-progress-bar style="display:block"><div class="ytPlayerProgressBarDragContainer" style="height:44px;padding:0 20px"><div class="ytPlayerProgressBarProgressBar" style="height:44px">bar</div></div></yt-progress-bar></div><ad-slot-renderer>AD</ad-slot-renderer>
<div style="transform:scale(.5);opacity:.99"><div id="movie_player" style="position:relative;height:200px"><video style="height:200px"></video></div></div>
<a id="v" href="/watch?v=ccccccccccc"><b>video</b></a> <a id="c" href="/@chan">chan</a>
<script>var ytInitialPlayerResponse = ${JSON.stringify(player)}; var ytInitialData = ${JSON.stringify(feed)};</script></body>`;

(async () => {
  const browser = await chromium.launch();
  const errors = [];
  const open = async (role, url, viewport = { width: 400, height: 850 }, { body = html, settings, answer = () => 200, replies = {} } = {}) => {
  const page = await browser.newPage({ viewport, hasTouch: true, isMobile: true });
  page.setDefaultTimeout(8000);
  page.on('pageerror', (e) => errors.push(e.message));
  const reply = (url) => Object.entries(replies).find(([path]) => url.includes(path))?.[1];
  await page.route('**/*', (r) => reply(r.request().url()) ? r.fulfill({ json: reply(r.request().url()) }) : (/like\/|edit_playlist/.test(r.request().url()) ? r.fulfill({ status: answer(r.request().url()), json: {} }) : r.request().url().includes('/youtubei/')
    ? r.fulfill({ json: r.request().url().includes('get_watch') ? [{ playerResponse: player }, { watchNextResponse: feed }] : player })
    : r.fulfill({ contentType: 'text/html', body })));
  await page.addInitScript(() => { window.sent = []; window.TubeBridge = { postMessage: (m) => window.sent.push(m) }; });
  await page.addInitScript(script.replace("'__ROLE__'", `'${role}'`).replace("'__SETTINGS__'", settings ? JSON.stringify(settings) : "'__SETTINGS__'"));
  await page.goto(url);
  return page;
  };
  const page = await open('watch', 'https://m.youtube.com/watch?v=aaaaaaaaaaa');
  const sent = (p) => p.evaluate(() => window.sent.map((m) => JSON.parse(m)));
  const tell = (p, m) => p.evaluate((d) => TubeBridge.onmessage({ data: JSON.stringify(d) }), m);

  const okPlayer = (p) => { assert.deepEqual([p.adPlacements, p.adSlots, p.playerAds], [[], [], []]); assert.deepEqual(p.streamingData.formats, [1]); };
  const okFeed = (f) => {
    assert.equal(f.contents.list.length, 3);
    assert.equal(f.contents.list[1].itemSectionRenderer.contents.length, 1);
    assert.equal(f.entries.length, 1);
  };
  okPlayer(await page.evaluate(() => window.ytInitialPlayerResponse));
  okFeed(await page.evaluate(() => window.ytInitialData));
  okPlayer(await page.evaluate(() => fetch('/youtubei/v1/player').then((r) => r.json())));
  okPlayer(await page.evaluate(() => fetch('/youtubei/v1/player').then((r) => r.text()).then((t) => JSON.parse(t))));
  const watch = await page.evaluate(() => fetch('/youtubei/v1/get_watch').then((r) => r.json()));
  okPlayer(watch[0].playerResponse); okFeed(watch[1].watchNextResponse);

  const noAd = (req) => page.evaluate((r) => JSON.stringify(r).includes('"isInlinePlaybackNoAd":true'), req);
  assert(await noAd({ videoId: 'a', playbackContext: { contentPlaybackContext: {} } }));
  assert(await noAd({ playerRequest: { videoId: 'a', playbackContext: { contentPlaybackContext: {} } } }));
  assert(!(await noAd({ videoId: 'a' })));
  assert.equal(await page.evaluate(() => getComputedStyle(document.querySelector('ad-slot-renderer')).display), 'none');

  // SponsorBlock: id is announced on in-page navigation, a segment is skipped, seeking back is allowed.
  await page.evaluate(() => history.pushState({}, '', '/watch?v=bbbbbbbbbbb'));
  assert((await page.evaluate(() => window.sent)).includes('{"t":"video","id":"bbbbbbbbbbb"}'));
  const at = await page.evaluate(() => {
    TubeBridge.onmessage({ data: '{"t":"segments","id":"bbbbbbbbbbb","s":[[10,20,"sponsor"]]}' });
    const v = document.querySelector('video');
    let now = 12;
    Object.defineProperties(v, { paused: { value: false }, duration: { value: 100 }, currentTime: { get: () => now, set: (t) => { now = t; } } });
    v.dispatchEvent(new Event('timeupdate')); const first = now;
    now = 12; v.dispatchEvent(new Event('timeupdate'));
    const later = Date.now() + 9000; const real = Date.now; Date.now = () => later; // and stays allowed until its end
    now = 19; v.dispatchEvent(new Event('timeupdate')); Date.now = real;
    return [first, now];
  });
  assert.deepEqual(at, [20, 19]);
  assert((await sent(page)).some((m) => m.t === 'skipped' && m.from === 10 && m.category === 'sponsor'));

  // A finger is not a mouse: no hover, and only the seek bar and the cards are spared the emulated press.
  const heard = async (p, selector) => {
    await p.evaluate((q) => { window.heard = []; const n = document.querySelector(q);
      for (const e of ['mouseover', 'mouseenter', 'mousemove', 'mousedown', 'mouseup', 'mouseleave', 'click']) n.addEventListener(e, () => window.heard.push(e)); }, selector);
    await p.tap(selector);
    return p.evaluate(() => window.heard);
  };
  assert.deepEqual(await heard(page, '#card'), ['click']);
  assert.deepEqual(await heard(page, '#suggestion'), ['mousedown', 'mouseup', 'click']);
  assert.deepEqual(await page.evaluate(() => [matchMedia('(hover: hover)').matches, matchMedia('(any-pointer:fine)').matches, matchMedia('(min-width: 1px)').matches]), [false, false, true]);
  assert.equal(await page.evaluate(() => { const all = (rules) => [...rules].map((x) => (x.selectorText || '') + (x.cssRules ? all(x.cssRules) : '')).join(' ');
    return [...document.styleSheets].map((x) => all(x.cssRules)).join(' ').includes(':hover'); }), false);
  const scrolling = (type) => page.evaluate((t) => { document.body.dispatchEvent(new PointerEvent(t, { bubbles: true })); return document.documentElement.classList.contains('tube-scrolling'); }, type);
  assert.deepEqual([await scrolling('pointercancel'), await scrolling('pointerdown')], [true, false]);

  // Tapping the seek bar jumps there, but only once the controls are on screen.
  const jump = async (shown) => {
    await page.evaluate((on) => { window.jumps = []; document.querySelector('#player-control-overlay').classList.toggle('fadein', on);
      Object.assign(document.querySelector('#movie_player'), { seekTo: (t) => window.jumps.push(Math.round(t)), getProgressState: () => ({ seekableStart: 0, seekableEnd: 200 }) }); }, shown);
    const b = await page.locator('.ytPlayerProgressBarProgressBar').boundingBox();
    await page.touchscreen.tap(b.x + b.width * 0.75, b.y + b.height / 2);
    return page.evaluate(() => window.jumps);
  };
  assert.deepEqual([await jump(false), await jump(true)], [[], [150]]);
  assert((await sent(page)).some((m) => m.t === 'touch' && m.bar));
  await page.tap('.tube-min');
  assert.deepEqual((await sent(page)).pop(), { t: 'mini' });

  // Mini player / picture-in-picture: nothing but the video is drawn, and nothing in the page moves.
  const look = () => page.evaluate(() => { const v = document.querySelector('video'); return [JSON.stringify(v.getBoundingClientRect()), getComputedStyle(v).visibility, getComputedStyle(document.querySelector('#v')).visibility]; });
  const [place] = await look();
  await tell(page, { t: 'bare', on: true });
  assert.deepEqual(await look(), [place, 'visible', 'hidden']);
  await tell(page, { t: 'bare', on: false });
  assert.equal(await page.evaluate(() => getComputedStyle(document.querySelector('#v')).visibility), 'visible');

  // In the background the page still believes it is seen, and its frame callbacks still run.
  const seen = await page.evaluate(async () => {
    let told = 0; document.addEventListener('visibilitychange', () => { told++; });
    document.dispatchEvent(new Event('visibilitychange', { bubbles: true }));
    TubeBridge.onmessage({ data: '{"t":"away","on":true}' });
    const cancelled = requestAnimationFrame(() => { told += 100; }); cancelAnimationFrame(cancelled);
    await new Promise((r) => requestAnimationFrame(r));
    return [document.hidden, document.visibilityState, told];
  });
  assert.deepEqual(seen, [false, 'visible', 0]);

  // Controls from the notification reach the site's player, and playback is reported.
  const calls = await page.evaluate(() => {
    const log = []; const p = document.querySelector('#movie_player');
    Object.assign(p, { playVideo: () => log.push('play'), nextVideo: () => log.push('next'), getVideoData: () => ({ video_id: 'bbbbbbbbbbb', title: 'T', author: 'A' }), isMuted: () => !!p.silent, unMute: () => { p.silent = false; log.push('unmute'); } });
    p.silent = true;
    for (const c of ['play', 'next', 'constructor']) TubeBridge.onmessage({ data: JSON.stringify({ t: 'do', c }) });
    document.querySelector('video').dispatchEvent(new Event('playing'));
    document.querySelector('video').dispatchEvent(new Event('playing'));
    return log;
  });
  assert.deepEqual(calls, ['play', 'next', 'unmute']);
  const state = (await sent(page)).filter((m) => m.t === 'state').pop();
  assert.equal(state.box.length, 4);
  assert.deepEqual([state.on, state.id, state.title, state.channel, state.dur], [true, 'bbbbbbbbbbb', 'T', 'A', 100]);

  // The next video is muted again by the site just after it began: sound comes back; later mutes are left alone.
  assert.deepEqual(await page.evaluate(() => {
    const p = document.querySelector('#movie_player'), v = document.querySelector('video'), out = [];
    const tick = (silent) => { p.silent = silent; v.dispatchEvent(new Event('timeupdate')); out.push(p.silent); };
    v.currentTime = 50;
    history.pushState({}, '', '/watch?v=fffffffffff');
    p.getVideoData = () => ({ video_id: 'aaaaaaaaaaa' }); tick(true); tick(true); // still the video before
    p.getVideoData = () => ({ video_id: 'fffffffffff' }); tick(true); tick(true);
    return out;
  }), [false, false, false, true]);

  // Opened sideways: the app is asked for a tap, and that tap (not the page's own doing) presses the fullscreen button. Once.
  const wide = await open('watch', 'https://m.youtube.com/watch?v=aaaaaaaaaaa', { width: 850, height: 400 });
  await wide.evaluate(() => {
    window.pressed = 0;
    Object.defineProperty(document.querySelector('video'), 'videoWidth', { value: 640 });
    const holder = document.createElement('div'); holder.id = 'player-container-id';
    const button = document.createElement('button'); button.className = 'fullscreen-icon'; holder.append(button); document.body.append(holder);
    button.addEventListener('click', () => { window.pressed++; document.documentElement.requestFullscreen(); });
  });
  await wide.waitForFunction(() => window.sent.includes('{"t":"gesture"}'), null, { timeout: 5000 });
  assert.equal(await wide.evaluate(() => window.pressed), 0);
  await wide.touchscreen.tap(425, 200);
  await wide.waitForFunction(() => document.fullscreenElement && window.pressed === 1, null, { timeout: 3000 });
  await wide.evaluate(() => document.exitFullscreen());
  await wide.waitForTimeout(3500);
  assert.deepEqual(await wide.evaluate(() => [window.pressed, window.sent.filter((m) => m.includes('gesture')).length, document.querySelectorAll('.tube-tap').length]), [1, 1, 0]);
  await wide.close();
  assert(!(await sent(page)).some((m) => m.t === 'gesture'));

  // Swiped up on an upright phone: the same, at once; out of it, it stays out. While the video is still loading it follows a little later.
  const upright = await open('watch', 'https://m.youtube.com/watch?v=aaaaaaaaaaa');
  const gestures = () => upright.evaluate(() => window.sent.filter((m) => m.includes('gesture')).length);
  await tell(upright, { t: 'do', c: 'fullscreen' });
  assert.equal(await gestures(), 0);
  await upright.evaluate(() => {
    window.pressed = 0;
    Object.defineProperty(document.querySelector('video'), 'videoWidth', { value: 640 });
    const holder = document.createElement('div'); holder.id = 'player-container-id';
    const button = document.createElement('button'); button.className = 'fullscreen-icon'; holder.append(button); document.body.append(holder);
    button.addEventListener('click', () => { window.pressed++; document.documentElement.requestFullscreen(); });
  });
  await upright.waitForFunction(() => window.sent.includes('{"t":"gesture"}'), null, { timeout: 2000 });
  await upright.waitForFunction(() => !document.querySelector('.tube-tap')); // nobody tapped
  await tell(upright, { t: 'do', c: 'fullscreen' });
  assert.equal(await gestures(), 2);
  await upright.touchscreen.tap(200, 400);
  await upright.waitForFunction(() => document.fullscreenElement && window.pressed === 1, null, { timeout: 3000 });
  const turn = await upright.context().newCDPSession(upright); // the app turns the screen for it
  await turn.send('Emulation.setDeviceMetricsOverride', { width: 850, height: 400, screenWidth: 850, screenHeight: 400, deviceScaleFactor: 1, mobile: true, screenOrientation: { type: 'landscapePrimary', angle: 90 } });
  await upright.waitForFunction(() => screen.orientation.type.startsWith('landscape') && document.fullscreenElement);
  await upright.evaluate(() => document.exitFullscreen());
  await upright.waitForTimeout(3000);
  assert.deepEqual([await gestures(), await upright.evaluate(() => window.pressed)], [2, 1]);
  await upright.close();

  // A video refused inside the page is loaded afresh, once.
  const refused = () => page.evaluate(() => {
    Object.assign(document.querySelector('#movie_player'), { getVideoData: () => ({ video_id: 'ddddddddddd' }), getPlayerResponse: () => ({ playabilityStatus: { status: 'UNPLAYABLE' } }) });
    history.pushState({}, '', '/watch?v=ddddddddddd');
  });
  let loads = 0; page.on('load', () => { loads++; });
  await refused(); await page.waitForEvent('load', { timeout: 5000 });
  await page.evaluate(() => history.pushState({}, '', '/watch?v=eeeeeeeeeee'));
  await refused(); await page.waitForTimeout(1500);
  assert.equal(loads, 1);
  // So is one that is allowed but shows the player's error screen.
  await page.evaluate(() => {
    const p = document.querySelector('#movie_player'), e = document.createElement('div'); e.className = 'ytp-error'; e.textContent = 'An error occurred'; p.append(e);
    Object.assign(p, { getVideoData: () => ({ video_id: 'ggggggggggg' }), getPlayerResponse: () => ({ playabilityStatus: { status: 'OK' } }) });
    history.pushState({}, '', '/watch?v=ggggggggggg');
  });
  await page.waitForEvent('load', { timeout: 5000 });

  // The site lets go of its player now and then, and it scrolls away with the page; the small window must still get the whole picture.
  const loose = await open('watch', 'https://m.youtube.com/watch?v=aaaaaaaaaaa', undefined, { body: `<!doctype html><body style="margin:0;height:3000px">
    <style>.player-container{position:absolute;top:48px;left:0;width:400px;overflow:hidden}.player-container.sticky-player{position:fixed;top:48px}.player-size{position:relative;height:225px;overflow:hidden}
    #movie_player,.html5-video-container{position:absolute;left:0;right:0;top:0;bottom:0;overflow:hidden}video{position:absolute;left:0;top:0;width:400px;height:225px}</style>
    <div id="player-container-id" class="player-container"><div class="player-size"><div id="movie_player"><div class="html5-video-container"><video></video></div></div></div></div></body>` });
  const real = () => loose.evaluate(() => { const r = document.querySelector('video').getBoundingClientRect(); return [r.left, r.top, r.right, r.bottom]; });
  const boxTold = async () => (await sent(loose)).filter((m) => m.t === 'state').pop()?.box;
  const same = async (what) => { await loose.waitForTimeout(700); assert.deepEqual(await boxTold(), await real(), what); };
  await loose.evaluate(() => document.querySelector('video').dispatchEvent(new Event('playing')));
  await same('at rest');
  assert.deepEqual(await real(), [0, 0, 400, 225]);
  await loose.evaluate(() => scrollTo(0, 150)); await same('scrolled');
  assert.deepEqual(await real(), [0, 0, 400, 225], 'held at the top, as in the app');
  // A tall player is not held by the site. In the small window it is whole and in view all the same.
  await loose.evaluate(() => {
    document.querySelector('.player-size').style.height = '600px'; document.querySelector('video').style.height = '700px';
    document.querySelector('.html5-video-container').style.top = '-60px'; document.querySelector('.player-container').classList.remove('sticky-player');
  });
  await same('tall');
  await tell(loose, { t: 'bare', on: true }); await same('small');
  assert.deepEqual(await real(), [0, 0, 400, 700]);
  assert.deepEqual(await loose.evaluate(() => [...document.querySelectorAll('.player-container, .player-container :not(video)')].map((e) => getComputedStyle(e).overflow)), ['visible', 'visible', 'visible', 'visible']);
  await loose.evaluate(() => scrollTo(0, 400)); await same('small, scrolled');
  assert.deepEqual(await real(), [0, 0, 400, 700]);
  await tell(loose, { t: 'bare', on: false }); await same('large again');
  // Before it starts, the site keeps the video above its player: the player's place counts.
  await loose.evaluate(() => { scrollTo(0, 0); document.querySelector('.player-size').style.height = '225px'; document.querySelector('.html5-video-container').style.top = ''; Object.assign(document.querySelector('video').style, { height: '225px', top: '-225px' }); });
  await loose.waitForTimeout(700);
  assert.deepEqual(await boxTold(), [0, 0, 400, 225]);
  await loose.close();

  // Links go to the layer they belong to.
  await page.click('#c');
  assert.deepEqual((await sent(page)).pop(), { t: 'open', url: 'https://m.youtube.com/@chan' });
  assert(page.url().includes('/watch'));
  const home = await open('browse', 'https://m.youtube.com/feed/library');
  await home.click('#v b');
  assert.deepEqual((await sent(home)).pop(), { t: 'open', url: 'https://m.youtube.com/watch?v=ccccccccccc' });
  assert(home.url().endsWith('/feed/library'));
  await home.tap('#gear');
  assert.deepEqual((await sent(home)).pop(), { t: 'settings' });
  // The logo is a back arrow on pages below the tabs, and only there.
  await home.tap('ytm-home-logo');
  assert(!(await sent(home)).some((m) => m.t === 'back'));
  await home.evaluate(() => history.pushState({}, '', '/@chan'));
  await home.tap('ytm-home-logo');
  assert.deepEqual((await sent(home)).filter((m) => m.t !== 'route').pop(), { t: 'back' });
  await home.waitForFunction(() => window.sent.some((m) => { const x = JSON.parse(m); return x.t === 'route' && x.pull === true; }), null, { timeout: 5000 });

  // The app's look around the feed. This stand-in has the site's bar, microphone button and one card of each kind.
  // Videos already begun, as the site's two kinds of cards tell it; the last one has a place of its own in its address.
  const overlay = (percent, length) => [{ thumbnailOverlayTimeStatusRenderer: { text: { runs: [{ text: length }] } } }, { thumbnailOverlayResumePlaybackRenderer: { percentDurationWatched: percent } }];
  const begun = { responseContext: {}, contents: [
    { videoWithContextRenderer: { videoId: 'exact123456', thumbnailOverlays: overlay(50, '10:00'), navigationEndpoint: { watchEndpoint: { videoId: 'exact123456', startTimeSeconds: 303 } } } },
    { compactVideoRenderer: { videoId: 'percent1234', lengthText: { simpleText: '1:00:00' }, thumbnailOverlays: overlay(25, '1:00:00'), navigationEndpoint: { watchEndpoint: { videoId: 'percent1234' } } } },
    { lockupViewModel: { contentId: 'lockup12345', contentImage: { thumbnailViewModel: { overlays: [{ thumbnailBottomOverlayViewModel: { progressBar: { thumbnailOverlayProgressBarViewModel: { startPercent: 10 } }, badges: [{ thumbnailBadgeViewModel: { text: '20:00' } }] } }] } },
      rendererContext: { commandContext: { onTap: { innertubeCommand: { watchEndpoint: { videoId: 'lockup12345' } } } } } } },
    { videoWithContextRenderer: { videoId: 'finished123', thumbnailOverlays: overlay(100, '10:00'), navigationEndpoint: { watchEndpoint: { videoId: 'finished123' } } } },
    // A chapter of a video never opened: a start, but no red line.
    { videoWithContextRenderer: { videoId: 'chapter1234', thumbnailOverlays: overlay(undefined, '10:00'), moments: [{ watchEndpoint: { videoId: 'chapter1234', startTimeSeconds: 77 } }], navigationEndpoint: { watchEndpoint: { videoId: 'chapter1234' } } } },
  ] };
  const bar = { responseContext: {}, items: [{ pivotBarRenderer: { items: ['FEwhat_to_watch', 'FEshorts', 'FElibrary'].map((id) => ({ pivotBarItemRenderer: { pivotIdentifier: id, targetId: 'x' } })) } }] };
  const card = (id, more = '') => `<ytm-rich-item-renderer><ytm-video-with-context-renderer><ytm-media-item><a href="/watch?v=${id}">still</a>${more}<div class="media-item-details"><div class="media-channel">face</div>
    <div class="media-item-info"><div class="media-item-metadata"><a href="/watch?v=${id}"><h3 class="media-item-headline"><span class="ytAttributedStringHost">Title</span></h3><div><ytm-badge-and-byline-renderer>${
    ['Channel', '1.2M views', '3 days ago'].map((t) => `<span class="ytmBadgeAndBylineRendererItemByline"><span class="ytAttributedStringHost">${t}</span></span>`).join('')}</ytm-badge-and-byline-renderer></div></a></div></div></div></ytm-media-item></ytm-video-with-context-renderer></ytm-rich-item-renderer>`;
  const front = `<!doctype html><html lang="en"><body><ytm-app style="display:block"><ytm-mobile-topbar-renderer style="position:fixed;top:0;height:48px"><header><button class="topbar-button-search-button">s</button></header>
    <div class="ytSearchboxComponentVoiceSearchWrapper"><button id="mic">mic</button></div></ytm-mobile-topbar-renderer>
    ${card('aaaaaaaaaaa')}${card('bbbbbbbbbbb')}${card('ccccccccccc', '<yt-collections-stack></yt-collections-stack>')}
    <ytm-rich-section-renderer id="shelf"><ytm-shorts-lockup-view-model>short</ytm-shorts-lockup-view-model></ytm-rich-section-renderer>
    <ytm-pivot-bar-renderer style="position:fixed;bottom:0;height:48px;display:flex"></ytm-pivot-bar-renderer></ytm-app><script>
    window.ytcfg = { get: (k) => k === 'LOGGED_IN' };
    const data = JSON.parse(${JSON.stringify(JSON.stringify(bar))}); window.places = data.items[0].pivotBarRenderer.items.map((i) => i.pivotBarItemRenderer);
    for (const p of places) { const i = document.createElement('ytm-pivot-bar-item-renderer'), t = document.createElement('div');
      t.className = 'pivot-bar-item-tab ' + ({ FEshorts: 'pivot-shorts', FEwhat_to_watch: 'pivot-w2w' }[p.pivotIdentifier] || p.targetId); t.textContent = p.targetId; i.append(t); i.style.width = '40px';
      t.addEventListener('click', () => history.pushState({}, '', p.navigationEndpoint?.commandMetadata.webCommandMetadata.url || '/')); document.querySelector('ytm-pivot-bar-renderer').append(i); }
    const top_ = JSON.parse('{"responseContext":{},"topbar":{"mobileTopbarRenderer":{"voiceSearchButton":{"buttonRenderer":{"serviceEndpoint":{"voice":1}}}}}}');
    const command = top_.topbar.mobileTopbarRenderer.voiceSearchButton.buttonRenderer.serviceEndpoint;
    window.commands = []; document.querySelector('#mic').addEventListener('click', () => { commands.push(JSON.stringify(command)); fetch(command.commandMetadata.webCommandMetadata.apiUrl, { method: 'POST' }); });
    </script></body></html>`;
  let status = 200;
  const feedPage = await open('browse', 'https://m.youtube.com/', undefined, { body: front, answer: () => status });
  await feedPage.waitForSelector('.tube-tabs button');
  const shown = (selector) => feedPage.evaluate((q) => [...document.querySelectorAll(q)].filter((e) => e.getClientRects().length).map((e) => e.textContent), selector);
  assert.deepEqual(await shown('.tube-tabs button'), ['Home', 'History', 'Subs', 'Music', 'Live', 'Podcasts', 'More']);
  assert.deepEqual((await feedPage.evaluate(() => places.map((p) => p.pivotIdentifier))).slice(0, 6), ['FEwhat_to_watch', 'FEshorts', 'tube-create', 'FElibrary', 'FEhistory', 'FEsubscriptions']);
  assert.equal((await shown('.pivot-bar-item-tab')).length, 4);
  assert.deepEqual((await shown('.media-item-details .ytAttributedStringHost')).slice(0, 4), ['Title', 'Channel', '1.2M', '3d ago']);
  assert.equal(await feedPage.locator('.tube-acts').count(), 2); // a mix has nothing to like
  await feedPage.tap('.tube-tabs [data-name=music]');
  await feedPage.waitForFunction(() => location.pathname.startsWith('/channel/') && document.querySelector('.tube-tabs [data-name=music]').getAttribute('aria-selected') === 'true');
  assert.equal(await feedPage.evaluate(() => document.documentElement.classList.contains('tube-sub')), false);
  await feedPage.tap('.tube-tabs [data-name=history]');
  await feedPage.waitForFunction(() => location.pathname === '/feed/history' && document.querySelector('.tube-tabs [data-name=history]').getAttribute('aria-selected') === 'true');
  assert.deepEqual(await feedPage.evaluate(() => ['tube-sub', 'tube-topic', 'tube-past'].map((c) => document.documentElement.classList.contains(c))), [false, false, true]);

  // A video already begun opens from where it was left; the app's word, coming later, counts more than the card's.
  const opened = async (address) => {
    await feedPage.evaluate((a) => { const link = document.createElement('a'); link.href = a; link.id = 'begun'; link.textContent = 'begun'; link.style.cssText = 'position:fixed;top:300px;left:0;z-index:99'; document.body.append(link); }, address);
    await feedPage.tap('#begun');
    await feedPage.evaluate(() => document.querySelector('#begun').remove());
    return (await sent(feedPage)).filter((m) => m.t === 'open').pop().url.split('.com')[1];
  };
  await feedPage.evaluate((data) => JSON.parse(data), JSON.stringify(begun));
  assert.equal(await opened('/watch?v=exact123456&pp=a%3D%3D'), '/watch?v=exact123456&pp=a%3D%3D&t=303s');
  assert.equal(await opened('/watch?v=percent1234'), '/watch?v=percent1234&t=900s');
  assert.equal(await opened('/watch?v=lockup12345'), '/watch?v=lockup12345&t=120s');
  for (const url of ['/watch?v=finished123', '/watch?v=chapter1234', '/watch?v=never123456', '/watch?v=exact123456&t=5s']) assert.equal(await opened(url), url);
  await tell(feedPage, { t: 'left', id: 'exact123456', at: 480.7, dur: 600 });
  assert.equal(await opened('/watch?v=exact123456'), '/watch?v=exact123456&t=480s');
  await tell(feedPage, { t: 'left', id: 'exact123456', at: 599, dur: 600 });
  assert.equal(await opened('/watch?v=exact123456'), '/watch?v=exact123456');
  await feedPage.evaluate(() => { window.sent = window.sent.filter((m) => !m.includes('"open"')); });

  await feedPage.tap('.tube-tabs [data-name=home]');
  await feedPage.waitForFunction(() => location.pathname === '/');
  await feedPage.tap('.tube-tabs [data-name=more]');
  assert.deepEqual((await sent(feedPage)).filter((m) => m.t !== 'touch').pop(), { t: 'more' });
  await feedPage.tap('.tube-create');
  assert.deepEqual((await sent(feedPage)).filter((m) => m.t !== 'touch').pop(), { t: 'create' });

  // Like and save are sent by the site's own button; a refusal takes the mark back; the video doesn't open.
  const pressed = (kind) => feedPage.evaluate((k) => document.querySelector(`.tube-acts [data-kind=${k}]`).getAttribute('aria-pressed'), kind);
  await feedPage.tap('.tube-acts [data-kind=like]');
  await feedPage.waitForTimeout(500);
  assert.equal(await pressed('like'), 'true');
  assert.deepEqual(JSON.parse(await feedPage.evaluate(() => commands.pop())).likeEndpoint, { status: 'LIKE', target: { videoId: 'aaaaaaaaaaa' } });
  await feedPage.tap('.tube-acts [data-kind=save]');
  await feedPage.waitForFunction(() => window.sent.includes('{"t":"notice","what":"saved","id":"aaaaaaaaaaa"}'));
  status = 401;
  await feedPage.tap('.tube-acts [data-kind=like]');
  await feedPage.waitForFunction(() => window.sent.includes('{"t":"notice","what":"failed"}'));
  assert.equal(await pressed('like'), 'true');
  assert(!(await sent(feedPage)).some((m) => m.t === 'open' || m.t === 'voice'));
  await feedPage.tap('.tube-acts [data-kind=comments]');
  assert.deepEqual((await sent(feedPage)).filter((m) => m.t !== 'touch').pop(), { t: 'open', url: 'https://m.youtube.com/watch?v=aaaaaaaaaaa', comments: true });
  await feedPage.tap('#mic');
  assert.deepEqual((await sent(feedPage)).filter((m) => m.t !== 'touch').pop(), { t: 'voice' });

  // A Short that plays may float; one taken off the page no longer plays.
  await feedPage.evaluate(() => {
    const v = document.createElement('video'); v.className = 'fake'; document.body.append(v);
    Object.defineProperties(v, { paused: { value: false }, muted: { value: false }, videoWidth: { value: 360 }, videoHeight: { value: 640 } });
    v.dispatchEvent(new Event('playing'));
  });
  const last = (await sent(feedPage)).filter((m) => m.t === 'state').pop();
  assert.deepEqual([last.on, last.sound, last.float, last.w, last.h], [true, true, true, 360, 640]);
  await feedPage.evaluate(() => document.querySelector('.fake').remove());
  await feedPage.waitForFunction(() => window.sent.filter((m) => m.includes('"state"')).pop() === '{"t":"state","on":false}');

  // Shorts: the tab and the shelves are hidden each by its own switch, at once.
  const shorts = async () => [(await shown('.pivot-shorts')).length, (await shown('#shelf')).length];
  assert.deepEqual(await shorts(), [1, 1]);
  await tell(feedPage, { t: 'settings', values: { shortsTab: false, shortsFeed: true } });
  assert.deepEqual(await shorts(), [0, 1]);
  await tell(feedPage, { t: 'settings', values: { shortsTab: true, shortsFeed: false } });
  assert.deepEqual(await shorts(), [1, 0]);
  await feedPage.evaluate(() => history.pushState({}, '', '/@chan/shorts'));
  assert.deepEqual(await shorts(), [1, 1]);
  const without = await open('browse', 'https://m.youtube.com/', undefined, { body: front, settings: { shortsTab: false, shortsFeed: false } });
  assert.deepEqual(await without.evaluate(() => ['.pivot-shorts', '#shelf'].map((q) => document.querySelector(q).getClientRects().length)), [0, 0]);
  assert.equal(await without.evaluate(() => JSON.parse('{"responseContext":{},"a":[{"showDialogCommand":{"panelLoadingStrategy":{"inlineContent":{"dialogViewModel":{"customContent":{"bkaEnforcementMessageViewModel":{}}}}}}},{"b":1}]}').a.length), 1);

  // The bell comes once YouTube answers for this account, and hands the app what is behind it.
  assert.equal(await feedPage.locator('.tube-bell').count(), 0);
  const told = await open('browse', 'https://m.youtube.com/', undefined, { body: front, replies: {
    get_unseen_count: { actions: [{ updateNotificationsUnseenCountAction: { unseenCount: 12 } }] },
    get_notification_menu: { x: [{ notificationRenderer: { shortMessage: { simpleText: 'New video' }, sentTimeText: { simpleText: '2 hours ago' }, read: false, thumbnail: { thumbnails: [{ url: 'https://yt3.ggpht.com/a' }] },
      navigationEndpoint: { commandMetadata: { webCommandMetadata: { url: '/watch?v=ddddddddddd' } } } } }] },
  } });
  await told.evaluate(() => fetch('/youtubei/v1/browse', { method: 'POST', headers: { Authorization: 'x' } }).then(() => 1));
  await told.waitForSelector('.tube-bell');
  assert.equal(await told.textContent('.tube-bell'), '9+');
  await told.tap('.tube-bell');
  await told.waitForFunction(() => document.querySelector('.tube-bell').textContent === '');
  await told.evaluate(() => document.querySelector('#mic').remove()); // liking works without the site's button too
  const [direct] = await Promise.all([told.waitForRequest(/like\/like/), told.tap('.tube-acts [data-kind=like]')]);
  assert.deepEqual([direct.postDataJSON().target, direct.headers().authorization], [{ videoId: 'aaaaaaaaaaa' }, 'x']);
  assert.deepEqual((await sent(told)).find((m) => m.t === 'inbox').items, [{ text: 'New video', time: '2 hours ago', fresh: true, face: 'https://yt3.ggpht.com/a', still: '', url: 'https://m.youtube.com/watch?v=ddddddddddd' }]);

  // Dislikes stand after the likes, for the video on screen only; comments open once they are there.
  const under = `<!doctype html><html lang="en"><body><yt-video-subtitle-view-model><span class="ytVideoSubtitleViewModelSubtitleContent"><span class="ytAttributedStringHost">@chan</span> <span class="ytAttributedStringHost" aria-label="19 million likes">19M likes</span> <span class="ytAttributedStringHost">1.8B views</span></span></yt-video-subtitle-view-model></body></html>`;
  const below = await open('watch', 'https://m.youtube.com/watch?v=aaaaaaaaaaa', undefined, { body: under });
  await tell(below, { t: 'dislikes', id: 'bbbbbbbbbbb', count: 5 });
  await tell(below, { t: 'dislikes', id: 'aaaaaaaaaaa', count: 612345 });
  assert.equal(await below.evaluate(() => document.querySelector('.ytVideoSubtitleViewModelSubtitleContent').textContent), '@chan 19M likes 612K dislikes 1.8B views');
  await tell(below, { t: 'do', c: 'comments' });
  await below.evaluate(() => { const e = document.createElement('comments-entry-point-teaser-view-model'); e.textContent = 'c'; e.addEventListener('click', () => { window.openedComments = (window.openedComments || 0) + 1; }); document.body.append(e); });
  await below.waitForTimeout(900);
  assert.equal(await below.evaluate(() => window.openedComments), 1);
  await below.evaluate(() => { const p = document.createElement('panel-container'), e = document.createElement('div'), x = document.createElement('button'); x.className = 'close-button'; x.addEventListener('click', () => e.remove()); e.append(x); p.append(e); document.body.append(p); });
  await below.waitForFunction(() => window.sent.includes('{"t":"panel","open":true}'));
  await tell(below, { t: 'do', c: 'closePanel' });
  await below.waitForFunction(() => window.sent.includes('{"t":"panel","open":false}'));

  assert.deepEqual(errors, []);
  await browser.close();
  console.log('ok');
})().catch((e) => { console.error(e); process.exit(1); });
