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
const html = `<!doctype html><head></head><body><div id="header-bar"><header></header></div><ad-slot-renderer>AD</ad-slot-renderer>
<div style="transform:scale(.5);opacity:.99"><div id="movie_player" style="position:relative;height:200px"><video style="height:200px"></video></div></div>
<a id="v" href="/watch?v=ccccccccccc"><b>video</b></a> <a id="c" href="/@chan">chan</a>
<script>var ytInitialPlayerResponse = ${JSON.stringify(player)}; var ytInitialData = ${JSON.stringify(feed)};</script></body>`;

(async () => {
  const browser = await chromium.launch();
  const errors = [];
  const open = async (role, url) => {
  const page = await browser.newPage({ viewport: { width: 400, height: 850 } });
  page.on('pageerror', (e) => errors.push(e.message));
  await page.route('**/*', (r) => (r.request().url().includes('/youtubei/')
    ? r.fulfill({ json: r.request().url().includes('get_watch') ? [{ playerResponse: player }, { watchNextResponse: feed }] : player })
    : r.fulfill({ contentType: 'text/html', body: html })));
  await page.addInitScript(() => { window.sent = []; window.TubeBridge = { postMessage: (m) => window.sent.push(m) }; });
  await page.addInitScript(script.replace("'__ROLE__'", `'${role}'`));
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
    return [first, now];
  });
  assert.deepEqual(at, [20, 12]);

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
    Object.assign(p, { playVideo: () => log.push('play'), nextVideo: () => log.push('next'), getVideoData: () => ({ video_id: 'bbbbbbbbbbb', title: 'T', author: 'A' }), isMuted: () => true, unMute: () => log.push('unmute') });
    for (const c of ['play', 'next', 'constructor']) TubeBridge.onmessage({ data: JSON.stringify({ t: 'do', c }) });
    document.querySelector('video').dispatchEvent(new Event('playing'));
    document.querySelector('video').dispatchEvent(new Event('playing'));
    return log;
  });
  assert.deepEqual(calls, ['play', 'next', 'unmute']);
  const state = (await sent(page)).filter((m) => m.t === 'state').pop();
  assert.equal(state.box.length, 4);
  assert.deepEqual([state.on, state.id, state.title, state.channel, state.dur], [true, 'bbbbbbbbbbb', 'T', 'A', 100]);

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

  // Links go to the layer they belong to.
  await page.click('#c');
  assert.deepEqual((await sent(page)).pop(), { t: 'open', url: 'https://m.youtube.com/@chan' });
  assert(page.url().includes('/watch'));
  const home = await open('browse', 'https://m.youtube.com/feed/library');
  await home.click('#v b');
  assert.deepEqual((await sent(home)).pop(), { t: 'open', url: 'https://m.youtube.com/watch?v=ccccccccccc' });
  assert(home.url().endsWith('/feed/library'));
  await home.click('.tube-settings');
  assert.deepEqual((await sent(home)).pop(), { t: 'settings' });
  assert((await sent(home)).some((m) => m.t === 'route' && m.pull === true));
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('ok');
})().catch((e) => { console.error(e); process.exit(1); });
