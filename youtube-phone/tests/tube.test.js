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
const html = `<!doctype html><head></head><body><ad-slot-renderer>AD</ad-slot-renderer><video></video>
<script>var ytInitialPlayerResponse = ${JSON.stringify(player)}; var ytInitialData = ${JSON.stringify(feed)};</script></body>`;

(async () => {
  const browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 400, height: 850 } });
  const errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.route('**/*', (r) => (r.request().url().includes('/youtubei/')
    ? r.fulfill({ json: r.request().url().includes('get_watch') ? [{ playerResponse: player }, { watchNextResponse: feed }] : player })
    : r.fulfill({ contentType: 'text/html', body: html })));
  await page.addInitScript(() => { window.sent = []; window.TubeBridge = { postMessage: (m) => window.sent.push(m) }; });
  await page.addInitScript(script);
  await page.goto('https://m.youtube.com/');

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
  assert.deepEqual(errors, []);
  await browser.close();
  console.log('ok');
})().catch((e) => { console.error(e); process.exit(1); });
