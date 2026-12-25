// Runs assets/tv.js at document start in Chromium against a stand-in for youtube.com/tv.
// node tests/tv.test.js   (needs playwright)
const { chromium } = require('playwright');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const script = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/tv.js'), 'utf8');
const kotlin = fs.readFileSync(path.join(__dirname, '../app/src/main/java/com/ohav/tubetv/MainActivity.kt'), 'utf8');
const ad = { adSlotRenderer: {} };
const video = { tileRenderer: { contentId: 'x' } };
const home = { contents: { tvBrowseRenderer: { content: { tvSurfaceContentRenderer: { content: { sectionListRenderer: { contents: [
  ad, { shelfRenderer: { content: { horizontalListRenderer: { items: [ad, video] } } } },
] } } } } } } };
const player = { adPlacements: [1], adSlots: [1], playerAds: [1], adBreakHeartbeatParams: 'x', streamingData: { formats: [1] } };

(async () => {
  const browser = await chromium.launch();
  const open = async (chip) => {
    const page = await browser.newPage({ viewport: { width: 960, height: 540 } });
    page.on('pageerror', (e) => { throw e; });
    await page.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: '<!doctype html><body><video></video></body>' }));
    await page.addInitScript(() => {
      window.sent = []; window.TubeBridge = { postMessage: (m) => window.sent.push(JSON.parse(m)) };
      MediaSource.isTypeSupported = (t) => !/av99/.test(t);
      navigator.mediaCapabilities.decodingInfo = async () => ({ supported: true, smooth: true, powerEfficient: true });
    });
    await page.addInitScript(chip === undefined ? script : script.replace("'__CHIP__'", JSON.stringify(chip)));
    await page.goto('https://www.youtube.com/tv');
    return page;
  };
  assert(kotlin.includes(`replace("'__CHIP__'"`) && script.includes("'__CHIP__'") && kotlin.includes('"TubeBridge"') && script.includes('window.TubeBridge'));

  // Ads leave the data, everything else stays.
  const page = await open({ vp9: [1920, 1088] });
  const [h, p] = await page.evaluate(([a, b]) => [JSON.parse(a), JSON.parse(b)], [JSON.stringify(home), JSON.stringify(player)]);
  const list = h.contents.tvBrowseRenderer.content.tvSurfaceContentRenderer.content.sectionListRenderer.contents;
  assert.equal(list.length, 1);
  assert.deepEqual(list[0].shelfRenderer.content.horizontalListRenderer.items, [video]);
  assert.deepEqual(p, { adPlacements: [], adSlots: [], playerAds: false, streamingData: { formats: [1] } });
  assert(await page.evaluate(() => JSON.stringify({ videoId: 'a', playbackContext: { contentPlaybackContext: {} } }).includes('"isInlinePlaybackNoAd":true')));

  // Formats: only what the chip decodes, never without H.264.
  const can = (pg, types) => pg.evaluate((t) => t.map((x) => MediaSource.isTypeSupported(x)), types);
  const smooth = (pg, contentType, width, height) => pg.evaluate((v) => navigator.mediaCapabilities.decodingInfo({ type: 'media-source', video: v }).then((r) => r.supported), { contentType, width, height, bitrate: 1, framerate: 30 });
  const AV1 = 'video/mp4; codecs="av01.0.12M.08"; enableflushduringseek=true', VP9 = 'video/webm; codecs="vp9"', LONG = 'video/webm; codecs="vp09.00.51.08.01.01.01.01.00"', H264 = 'video/mp4; codecs="avc1.640028"';
  assert.deepEqual(await can(page, [AV1, 'video/mp4; codecs=av01.0.05M.08', VP9, LONG, H264, 'audio/webm; codecs="opus"', 'audio/mp4; codecs="mp4a.40.2"']), [false, false, true, true, true, true, true]);
  assert.deepEqual(await can(page, [`${VP9}; width=1920; height=1080`, `${VP9}; width=1080; height=1920`, `${VP9}; width=3840; height=2160`, `${VP9}; width=99999`, `${VP9}; height=99999`, `${H264}; width=3840; height=2160`]), [true, true, false, false, false, true]);
  assert.deepEqual([await smooth(page, AV1, 1920, 1080), await smooth(page, VP9, 1920, 1080), await smooth(page, VP9, 3840, 2160), await smooth(page, H264, 1920, 1080)], [false, true, false, true]);
  const strong = await open({ vp9: [4096, 2176], av01: [4096, 2176], hev1: [4096, 2176] });
  assert.deepEqual(await can(strong, [AV1, VP9, `${AV1}; width=3840; height=2160`, 'video/mp4; codecs=av99.0.05M.08']), [true, true, true, false]);
  const bare = await open({});
  assert.deepEqual(await can(bare, [AV1, VP9, LONG, H264]), [false, false, false, true]);

  // Picture: the sheet that makes the browser draw comes with a playing video, lets clicks through and goes away.
  {
    const p = await browser.newPage();
    await p.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: '<!doctype html><body><video></video>' }));
    await p.addInitScript(script);
    await p.goto('https://www.youtube.com/tv');
    const sheets = () => p.evaluate(() => [...document.querySelectorAll('body > div')].filter((e) => e.style.position === 'fixed' && e.style.pointerEvents === 'none').length);
    const say = (n) => p.evaluate((n) => { document.querySelector('video').dispatchEvent(new Event(n)); }, n);
    assert.equal(await sheets(), 0);
    await say('playing');
    await say('seeked');
    await p.waitForTimeout(500);
    assert.equal(await sheets(), 1);
    await p.waitForTimeout(3500);
    assert.equal(await sheets(), 0);
    await say('playing');
    assert.equal(await sheets(), 1);
    await p.close();
  }

  // Size: what the page means by 75% comes out as that, whatever the browser's own text size is, also after the window changes.
  for (const standard of [16, 19, 20, 24]) {
    const sized = await browser.newPage({ viewport: { width: 960, height: 540 } });
    const cdp = await sized.context().newCDPSession(sized);
    await cdp.send('Page.enable');
    await cdp.send('Page.setFontSizes', { fontSizes: { standard, fixed: 13 } });
    await sized.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: `<!doctype html><body style="margin:0"><div style="width:80rem;height:45rem"></div>
      <script>const size = () => { document.documentElement.style.fontSize = innerWidth / 12.8 + '%'; }; addEventListener('resize', size); setTimeout(size, 200);</script>` }));
    await sized.addInitScript(script);
    await sized.goto('https://www.youtube.com/tv');
    const width = async () => { await sized.waitForTimeout(400); return Math.round(await sized.evaluate(() => document.querySelector('div').getBoundingClientRect().width)); };
    assert.equal(await width(), 960, `text size ${standard}`);
    await sized.setViewportSize({ width: 1280, height: 720 });
    assert.equal(await width(), 1280, `text size ${standard}, resized`);
    await sized.close();
  }

  // The same as on Android, where innerWidth grows with what sticks out; and a page that takes the window for 1.2 times as large.
  for (const [standard, wrong] of [[16, 1], [19, 1], [16, 1.2], [19, 1.2]]) {
    const context = await browser.newContext({ viewport: { width: 960, height: 540 }, deviceScaleFactor: 2, isMobile: true });
    const sized = await context.newPage();
    const cdp = await context.newCDPSession(sized);
    await cdp.send('Page.enable');
    await sized.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: `<!doctype html><meta name="viewport" content="width=device-width"><body style="margin:0"><div style="width:80rem;height:45rem"></div>
      <script>const size = () => { document.documentElement.style.fontSize = Math.min(innerWidth / 12.8, innerHeight / 7.2) * ${wrong} + '%'; }; addEventListener('resize', size); setTimeout(size, 200);</script>` }));
    await sized.addInitScript(script);
    await sized.goto('https://www.youtube.com/tv');
    const width = async () => { await sized.waitForTimeout(500); return Math.round(await sized.evaluate(() => document.querySelector('div').getBoundingClientRect().width)); };
    assert.equal(await width(), 960, `Android, text size 16, window x${wrong}`);
    await cdp.send('Page.setFontSizes', { fontSizes: { standard, fixed: 13 } });
    await sized.evaluate(() => { document.documentElement.style.fontSize = '75.01%'; });
    assert.equal(await width(), 960, `Android, text size ${standard}, window x${wrong}`);
    await context.close();
  }

  // Sponsored parts: jumped over once; coming back to one shows it; none when the app sends an empty list.
  await page.evaluate(() => { location.hash = '#/watch?v=aaaaaaaaaaa'; });
  await page.waitForFunction(() => window.sent.some((m) => m.t === 'video' && m.id === 'aaaaaaaaaaa'));
  const run = (from, segments) => page.evaluate(([t, s]) => {
    const v = document.querySelector('video');
    if (!v.mine) { v.mine = true; Object.defineProperties(v, { paused: { value: false }, duration: { value: 300 }, currentTime: { writable: true, value: 0 } }); }
    if (s) TubeBridge.onmessage({ data: JSON.stringify({ t: 'segments', id: 'aaaaaaaaaaa', s }) });
    v.currentTime = t; v.dispatchEvent(new Event('timeupdate')); return v.currentTime;
  }, [from, segments]);
  assert.equal(await run(12, [[10, 30, 'sponsor']]), 30);
  assert.equal(await run(12), 12);
  assert.equal(await run(12, []), 12);
  assert((await page.evaluate(() => window.sent)).some((m) => m.t === 'skipped' && m.c === 'sponsor'));
  await page.evaluate(() => window.close());
  assert((await page.evaluate(() => window.sent)).some((m) => m.t === 'exit'));
  await browser.close();
  console.log('ok');
})().catch((e) => { console.error(e); process.exit(1); });
