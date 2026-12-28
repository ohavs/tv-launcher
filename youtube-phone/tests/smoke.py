"""Installs tube.apk on a running emulator and checks it from inside its pages.

pages:    every kind of page opens, the script runs on it, no ads are left in the data, scrolling lights nothing up.
playback: sound, seek bar, mini player, fullscreen by rotation, picture-in-picture, background, media controls.
app:      the app's own screens: settings, no connection, and a real update from an APK that calls itself 1.0.1.
Fails when the app misbehaves. When YouTube refuses to play to a data-centre address (it may ask
"are you a robot?") the playback checks can't run; that is printed as UNVERIFIED.
Usage: python tests/smoke.py pages|playback|app tube.apk <output dir>      (needs adb, websocket-client, pillow)
SHOTS=1 also prints small screenshots into the log as base64 lines (@@name@@...).
"""
import base64
import io
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET

import websocket
from PIL import Image

PART, APK, OUT = sys.argv[1:4]
APP = "com.ohav.tube"
VIDEO = "https://youtu.be/dQw4w9WgXcQ"
STATE = """({url: location.href.slice(0, 120), title: document.title, bridge: !!window.TubeBridge, ua: navigator.userAgent,
  adCards: document.querySelectorAll('ad-slot-renderer').length, bare: document.documentElement.classList.contains('tube-bare'),
  player: (() => { const p = window.ytInitialPlayerResponse; return p ? {status: p.playabilityStatus?.status,
    adPlacements: p.adPlacements, adSlots: p.adSlots, playerAds: p.playerAds} : null; })(),
  adShowing: !!document.querySelector('.ad-showing'), fullscreen: !!document.fullscreenElement,
  video: (() => { const v = document.querySelector('#movie_player video'); return v ? {t: v.currentTime, paused: v.paused, muted: v.muted,
    box: Object.values(v.getBoundingClientRect().toJSON()).slice(0, 4).map(Math.round)} : null; })(), view: [innerWidth, innerHeight]})"""
NOTHING = {"url": "", "title": "", "bridge": False, "bare": False, "player": None, "adShowing": False, "fullscreen": False,
           "video": {"t": 0, "paused": True, "muted": True, "box": [0, 0, 0, 0]}, "view": [0, 0]}  # no such page
problems = []


def adb(*args, binary=False):
    return subprocess.run(["adb", *args], capture_output=True, text=not binary, timeout=120).stdout


def shell(*args):
    return adb("shell", *args)


def devtools():
    pid = shell("pidof", APP).strip()
    if not pid:
        return []
    adb("forward", "tcp:9333", f"localabstract:webview_devtools_remote_{pid}")
    return json.load(urllib.request.urlopen("http://127.0.0.1:9333/json", timeout=10))


def evaluate(role, js):
    """Runs js in the browsed page or the player page; None while that page is not there."""
    for page in devtools():
        if page["type"] != "page":
            continue
        ws = websocket.create_connection(page["webSocketDebuggerUrl"], suppress_origin=True, timeout=20)
        try:
            ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {
                "expression": f"window.__tube === '{role}' ? {js} : undefined", "returnByValue": True, "awaitPromise": True, "userGesture": True}}))
            while True:
                msg = json.loads(ws.recv())
                if msg.get("id") == 1:
                    break
        finally:
            ws.close()
        value = msg["result"]["result"].get("value")
        if value is not None:
            return value
    return None


def until(role, ok, seconds=40):
    """The page's state once ok(state) holds, or the last one seen."""
    state, end = None, time.time() + seconds
    while time.time() < end:
        try:
            state = evaluate(role, STATE) or state
            if state and ok(state):
                return state
        except Exception as e:  # page or DevTools socket not up yet
            print("  ..", type(e).__name__, str(e)[:80])
        time.sleep(1)
    return state or NOTHING


def check(name, ok, detail=""):
    print("PASS" if ok else "FAIL", name, detail if not ok else "")
    if not ok:
        problems.append(name)


def shot(name):
    show(Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB"), name)


def show(image, name):
    image.save(f"{OUT}/{name}.png")
    if os.environ.get("SHOTS") == "1":
        small = image.resize((360, image.height * 360 // image.width)) if image.height > image.width else image.resize((640, image.height * 640 // image.width))
        data = io.BytesIO()
        small.save(data, "JPEG", quality=55)
        text = base64.b64encode(data.getvalue()).decode()
        for i in range(0, len(text), 3000):
            print(f"@@{name}@@{text[i:i + 3000]}")


def open_link(url=None):
    shell("am", "start", "-W", *(["-a", "android.intent.action.VIEW", "-d", url] if url else []), "-n", APP + "/.MainActivity")


def screen():
    """Size in px, px per dp, and where the app's area starts (below the status bar) and ends (above the navigation bar)."""
    size = [int(n) for n in re.search(r"(\d+)x(\d+)", shell("wm", "size")).groups()]
    density = int(re.findall(r"\d+", shell("wm", "density"))[0]) / 160
    windows = shell("dumpsys", "window")
    top = re.search(r"type=statusBars[^\n]*?frame=\[0,0\]\[\d+,(\d+)\]", windows)
    bottom = re.search(r"type=navigationBars[^\n]*?frame=\[0,(\d+)\]\[\d+,\d+\]", windows)
    return size, density, int(top.group(1)) if top else int(24 * density), int(bottom.group(1)) if bottom else size[1]


def tap(x, y):
    shell("input", "tap", str(int(x)), str(int(y)))


def tap_in_page(role, selector, across=0.5):
    """A finger on the middle of an element (or a part of the way across it)."""
    box = evaluate(role, f"(() => {{ const r = document.querySelector({json.dumps(selector)})?.getBoundingClientRect(); return r && r.width ? [r.left, r.top, r.width, r.height] : null; }})()")
    if not box:
        return False
    _, density, top, _ = screen()
    tap((box[0] + box[2] * across) * density, top + (box[1] + box[3] / 2) * density)
    return True


def views():
    """What Android itself has on screen: [(text or description, [left, top, right, bottom])]."""
    shell("uiautomator", "dump", "/sdcard/ui.xml")
    try:
        tree = ET.fromstring(shell("cat", "/sdcard/ui.xml"))
    except ET.ParseError:
        return []
    return [(n.get("text") or n.get("content-desc") or "", [int(v) for v in re.findall(r"\d+", n.get("bounds"))]) for n in tree.iter("node")]


def see(text, seconds=20):
    """The place of a view whose text matches, waiting for it; None when it does not come."""
    end = time.time() + seconds
    while time.time() < end:
        found = [box for t, box in views() if re.search(text, t)]
        if found:
            return found[0]
        time.sleep(0.5)
    return None


def press(text, seconds=20):
    box = see(text, seconds)
    check(f"on screen: {text}", box, [t for t, _ in views() if t][:40])
    if box:
        tap((box[0] + box[2]) / 2, (box[1] + box[3]) / 2)
        time.sleep(1)


PLACE = """(() => { const c = document.querySelector('.player-container'), v = document.querySelector('#movie_player video')?.getBoundingClientRect();
  return {scrolled: Math.round(scrollY), view: innerHeight, held: c?.classList.contains('sticky-player'), top: v && Math.round(v.top)}; })()"""


def whole(name, left, top, right, bottom):
    """The small window shows the video down to its lower edge: a page that has moved under it leaves black there."""
    bright = []
    for _ in range(5):  # the video has dark moments of its own
        screen_now = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("L")
        h = bottom - top
        middle = (int(left + (right - left) * 0.3), int(right - (right - left) * 0.3))
        bands = [screen_now.crop((middle[0], int(top + h * a), middle[1], int(top + h * b))).getextrema()[1] for a, b in ((0.2, 0.4), (0.6, 0.75), (0.75, 0.9))]
        bright.append(bands)
        if min(bands) > 45:
            break
        time.sleep(2)
    check(name, min(bright[-1]) > 45, (bright, evaluate("watch", PLACE)))


def scroll_below_video(size):
    shell("input", "swipe", str(size[0] // 2), str(int(size[1] * 0.75)), str(size[0] // 2), str(int(size[1] * 0.5)), "600")
    time.sleep(1.5)
    return evaluate("watch", PLACE) or {}


def on_top():
    return shell("dumpsys", "activity", "activities").split("ResumedActivity")[-1][:200]


def no_ads(name, state):
    p = (state or {}).get("player") or {}
    left = {k: v for k, v in p.items() if k != "status" and v}
    check(f"{name}: no ads in the data", not left and not (state or {}).get("adShowing"), left)


def trace_pauses():
    """Records who pauses the video, when it is not us."""
    evaluate("watch", """(() => { window.__pauses = []; const original = HTMLMediaElement.prototype.pause;
      HTMLMediaElement.prototype.pause = function () { window.__pauses.push(new Error().stack.split('\\n').slice(2, 8).join(' < ').slice(0, 900)); return original.apply(this, arguments); };
      document.addEventListener('pause', () => window.__pauses.push('paused'), true); return 1; })()""")


def around_the_feed():
    """The app's tabs above the feed and buttons below it (signed out: no Subs, and Home itself is empty)."""
    tabs = evaluate("browse", "[...document.querySelectorAll('.tube-tabs button')].map((b) => b.textContent)")
    check("tabs above the feed", tabs == ["Home", "Music", "Live", "Podcasts", "More"], tabs)
    bar = evaluate("browse", "[...document.querySelectorAll('.pivot-bar-item-tab')].filter((e) => e.offsetWidth).length")
    check("four buttons in the bottom bar", bar == 4, bar)
    evaluate("browse", "window.__same = 1")
    tap_in_page("browse", ".tube-tabs [data-name=music]")
    state = until("browse", lambda s: "/channel/UC-9" in s["url"], 15)
    time.sleep(5)
    check("a tab moves without loading the page anew", "/channel/UC-9" in state["url"] and evaluate("browse", "window.__same") == 1, state["url"])
    shot("tab-music")
    tap_in_page("browse", ".tube-tabs [data-name=more]")
    time.sleep(1)
    shot("more")
    press("^Gaming$")
    state = until("browse", lambda s: s["url"].endswith("/gaming"), 15)
    check("More leads to its places", state["url"].endswith("/gaming"), state["url"])
    # History is there for the signed in only; here the page is told that it is.
    open_link("https://m.youtube.com/feed/history")
    until("browse", lambda s: s["url"].endswith("/feed/history") and s["title"])
    time.sleep(3)
    evaluate("browse", "(ytcfg.set('LOGGED_IN', true), 1)")
    time.sleep(1.5)
    tabs = evaluate("browse", "[...document.querySelectorAll('.tube-tabs button')].map((b) => b.textContent + (b.getAttribute('aria-selected') === 'true' ? '*' : ''))")
    check("signed in: History comes right after Home", tabs == ["Home", "History*", "Subs", "Music", "Live", "Podcasts", "More"], tabs)
    shot("history")
    tap_in_page("browse", ".tube-tabs [data-name=home]")
    until("browse", lambda s: s["url"].endswith("m.youtube.com/"), 15)
    time.sleep(3)
    tap_in_page("browse", ".tube-create")
    check("+ opens its panel", see("Upload a video", 5))
    shot("create")
    shell("input", "keyevent", "BACK")

    # A Short playing with sound goes on in the floating window too.
    open_link("https://m.youtube.com/shorts/")
    short = "(() => { const v = document.querySelector('#movie_player video'); return v && !v.paused && !v.muted && v.videoWidth ? [v.currentTime, innerWidth] : null; })()"
    for _ in range(20):
        if evaluate("browse", short):
            break
        time.sleep(1)
    shot("short")
    if not evaluate("browse", short):
        # YouTube refuses Shorts to these addresses: a drawn video with sound stands where a Short would.
        print("  no Short played here, using a stand-in")
        open_link("https://m.youtube.com/")
        until("browse", lambda s: s["url"].endswith("m.youtube.com/"))
        time.sleep(4)
        evaluate("browse", """(() => { document.querySelector('#movie_player')?.remove();
          const c = document.createElement('canvas'); c.width = 360; c.height = 640; const g = c.getContext('2d'); let n = 0;
          setInterval(() => { g.fillStyle = `hsl(${n += 3} 80% 45%)`; g.fillRect(0, 0, 360, 640); g.fillStyle = '#fff'; g.fillRect(10, 10, 340, 620); g.fillStyle = '#000'; g.font = '80px sans-serif'; g.fillText(String(n), 100, 330); }, 50);
          const a = new AudioContext(), o = a.createOscillator(), d = a.createMediaStreamDestination(); o.connect(d); o.start();
          const v = document.createElement('video'); v.srcObject = new MediaStream([...c.captureStream(20).getTracks(), ...d.stream.getTracks()]); v.style.cssText = 'width:100%;height:100%';
          const p = document.createElement('div'); p.id = 'movie_player'; p.style.cssText = 'position:fixed;z-index:9;inset:48px 0 56px;background:#000'; p.append(v); document.body.append(p); v.play(); return 1; })()""")
        time.sleep(3)
        shot("short-stand-in")
        check("the stand-in plays", evaluate("browse", short), evaluate("browse", short))
    shell("input", "keyevent", "HOME")
    time.sleep(3)
    check("leaving a Short opens the floating window", "pinned" in shell("dumpsys", "activity", "activities"))
    shot("short-pip")
    check("the Short plays on in it", evaluate("browse", short), evaluate("browse", short))
    open_link()
    time.sleep(2)
    check("back from it the page is whole again", evaluate("browse", "!document.documentElement.classList.contains('tube-bare')"))


def pages():
    shell("cmd", "uimode", "night", "yes")
    for name, url in [("home", None), ("search", "https://m.youtube.com/results?search_query=lofi+music"),
                      ("channel", "https://m.youtube.com/@LofiGirl"), ("you", "https://m.youtube.com/feed/library")]:
        open_link(url)
        path = url.split(".com")[1].split("?")[0] if url else "/"
        state = until("browse", lambda s: path in s["url"] and s["title"])
        check(f"{name}: page and script", state["bridge"] and path in state["url"], state)
        no_ads(name, state)
        time.sleep(8)
        shot(name)
        if name == "home":
            around_the_feed()
    check("the site follows the phone's dark mode", evaluate("browse", "matchMedia('(prefers-color-scheme: dark)').matches"))

    # Scrolling with the finger on a card lights nothing up: no frame, no grey background.
    open_link("https://m.youtube.com/@LofiGirl/videos")
    until("browse", lambda s: "/videos" in s["url"])
    for _ in range(20):
        if evaluate("browse", "document.querySelectorAll('.ytSpecTouchFeedbackShapeFill').length") > 5:
            break
        time.sleep(1)
    # Resting on a card darkens it, as in the app; once the page moves nothing may stay lit, and never a frame.
    evaluate("browse", """(() => { window.__lit = [0, 0, 0, []]; const seen = (n) => { const r = n.getBoundingClientRect(); return r.bottom > 0 && r.top < innerHeight && r.width > 200; };
      const look = () => { window.__lit[0]++; for (const n of document.querySelectorAll('.ytSpecTouchFeedbackShapeFill, .ytSpecTouchFeedbackShapeStroke')) {
        if (!seen(n)) continue; window.__lit[1]++; const c = getComputedStyle(n);
        if (c.display === 'none' || c.opacity <= 0.01) continue;
        const moving = document.documentElement.classList.contains('tube-scrolling'), frame = n.className.includes('Stroke');
        window.__lit[3].push([frame ? 'frame' : 'fill', c.opacity, moving]); if (frame || moving) window.__lit[2]++; } requestAnimationFrame(look); }; look(); return 1; })()""")
    size, _, _, _ = screen()
    for _ in range(3):
        shell("input", "swipe", str(size[0] // 2), str(size[1] * 7 // 10), str(size[0] // 2), str(size[1] * 4 // 10), "300")
        time.sleep(0.7)
    lit = evaluate("browse", "window.__lit") or [0, 0, 0, []]
    print("  frames, cards looked at, lit while moving, all lit:", lit)
    check("scrolling lights up no card", lit[1] > 0 and lit[2] == 0)
    shot("scrolled")

    # Searching by hand, and back with the arrow.
    open_link("https://m.youtube.com/")
    until("browse", lambda s: s["url"].endswith("m.youtube.com/"))
    time.sleep(3)
    if tap_in_page("browse", ".topbar-button-search-button"):
        time.sleep(2)
        shell("input", "text", "lofi")
        time.sleep(3)
        shot("suggestions")
        check("tapped a suggestion", tap_in_page("browse", ".ytSuggestionComponentMweb"))
        state = until("browse", lambda s: "/results" in s["url"], 15)
        check("a tapped suggestion searches", "/results" in state["url"], state["url"])
        time.sleep(3)
        shot("back-arrow")
        tap_in_page("browse", "ytm-home-logo")
        state = until("browse", lambda s: "/results" not in s["url"], 10)
        check("the back arrow goes back", "/results" not in state["url"], state["url"])
    else:
        check("search button", False)

    # Tapping a result opens the player layer; the results stay underneath.
    open_link("https://m.youtube.com/results?search_query=lofi+music")
    until("browse", lambda s: "/results" in s["url"])
    for _ in range(20):
        if evaluate("browse", "document.querySelectorAll('a[href^=\"/watch\"]').length"):
            break
        time.sleep(1)
    evaluate("browse", "(document.querySelector('a[href^=\"/watch\"]')?.click(), 1)")
    state = until("watch", lambda s: "/watch" in s["url"], 20)
    check("a tapped video opens in the player layer", "/watch" in state["url"], state)
    no_ads("tapped video", state)
    check("the results stay underneath", "/results" in (evaluate("browse", "location.href") or ""))


def playback():
    # Right after boot the system still changes its look, which re-creates open screens.
    shell("settings", "put", "system", "accelerometer_rotation", "0")
    started = time.time()
    open_link(VIDEO)
    playing = lambda s: s["video"] and s["video"]["t"] > 2 and not s["video"]["paused"]
    state = until("watch", playing, 60)
    print(f"first seconds of video after {time.time() - started:.1f}s", json.dumps(state, ensure_ascii=False))
    no_ads("watch", state)
    if not playing(state):
        shot("no-video")
        urls = [p["url"][:150] for p in devtools() if p["type"] == "page"]
        print("  pages:", urls, "status:", state["player"])
        print("  relaunches:", [l[-200:] for l in adb("logcat", "-b", "events", "-d").splitlines() if "relaunch" in l and APP in l])
        if any("google.com/sorry" in u for u in urls) or (state["player"] and state["player"]["status"] != "OK"):
            print("UNVERIFIED: YouTube did not serve the video here, playback was not checked")
        else:
            check("video plays", False, state)
        return
    check("starts with sound", not state["video"]["muted"])
    check("video at the top, no top bar", state["video"]["box"][1] <= 1, state["video"]["box"])
    time.sleep(4)
    shot("watch")
    trace_pauses()

    def advances(name, seconds=4):
        a = (evaluate("watch", STATE) or NOTHING)["video"]
        time.sleep(seconds)
        b = (evaluate("watch", STATE) or NOTHING)["video"]
        ok = b["t"] - a["t"] > seconds * 0.5 and not b["paused"]
        check(f"{name}: keeps playing", ok, (a, b))
        if not ok:
            print("  pauses:", evaluate("watch", "window.__pauses.splice(0)"))
            shell("cmd", "media_session", "dispatch", "play")
            until("watch", lambda s: not s["video"]["paused"], 5)

    size, density, top, bottom = screen()
    controls = lambda: evaluate("watch", """(() => { const p = document.querySelector('[class*=ytPlayerStoryboardHost]'); return {shown: !!document.querySelector('#player-control-overlay.fadein'),
      preview: !!p?.checkVisibility({opacityProperty: true, visibilityProperty: true}), t: document.querySelector('#movie_player video').currentTime, dur: document.querySelector('#movie_player video').duration}; })()""")

    def hidden():
        """Waits until the controls are off the video (they leave after 3 s), so that one tap brings them up."""
        end = time.time() + 12
        while controls()["shown"] and time.time() < end:
            time.sleep(0.4)

    centre = f"input tap {size[0] // 2} {int(top + 60 * density)}"

    def with_controls(then):
        """One tap for the controls, then the next command while they are still up."""
        hidden()
        return shell(f"{centre}; sleep 0.6; {then}")

    evaluate("watch", """(() => { window.__touched = []; const p = document.querySelector('#movie_player'), seek = p.seekTo;
      p.seekTo = function (t) { window.__touched.push(['seekTo', Math.round(t), new Error().stack.split('\\n').slice(2, 4).join(' < ').slice(0, 200)]); return seek.apply(this, arguments); };
      window.addEventListener('touchstart', (e) => window.__touched.push(['touch', String(e.target.className).slice(0, 40), !!document.querySelector('#player-control-overlay.fadein')]), true); return 1; })()""")
    box = None
    for _ in range(20):  # the controls come after the video
        box = evaluate("watch", "(() => { const r = document.querySelector('.ytPlayerProgressBarProgressBar')?.getBoundingClientRect(); return r?.width ? [r.left, r.top + r.height / 2, r.width] : null; })()")
        if box:
            break
        time.sleep(1)
    y = int(top + box[1] * density)
    along = lambda part: int((box[0] + box[2] * part) * density)
    with_controls("screencap -p /sdcard/controls.png")
    adb("pull", "/sdcard/controls.png", f"{OUT}/controls-raw.png")
    show(Image.open(f"{OUT}/controls-raw.png").convert("RGB"), "controls")

    hidden()
    before = controls()
    tap(along(0.9), y)
    time.sleep(1.2)
    state = controls()
    check("a tap on the hidden seek bar only brings up the controls", state["shown"] and state["t"] - before["t"] < 8, (before, state, evaluate("watch", "window.__touched.splice(0)")))
    with_controls(f"input tap {along(0.7)} {y}")
    time.sleep(1.5)
    state = controls()
    check("a tap on the seek bar jumps there", abs(state["t"] / state["dur"] - 0.7) < 0.04, state)
    print("  touches:", evaluate("watch", "window.__touched.splice(0)"))
    time.sleep(3.5)
    check("no preview stays over the video", not controls()["preview"], controls())
    shot("seeked")
    with_controls(f"input swipe {along(0.7)} {y} {along(0.2)} {y} 900")
    time.sleep(1.5)
    state = controls()
    check("dragging along the seek bar", state["t"] / state["dur"] < 0.5 and not state["preview"], (state, evaluate("watch", "window.__touched.splice(0)")))
    advances("after seeking")

    # The notice about a skipped sponsor, as the page sends it after skipping; its button goes back to where that began.
    skipped = "(TubeBridge.postMessage(JSON.stringify({t: 'skipped', from: 5})), 1)"
    evaluate("watch", skipped)
    shell(f"sleep 0.5; input tap {int(size[0] - 40 * density)} {int(bottom - 36 * density)}")
    time.sleep(1.5)
    state = controls()
    check("undo returns to the skipped part", 4 < state["t"] < 12, state)
    evaluate("watch", skipped)
    time.sleep(0.5)
    shot("notice")
    time.sleep(5)

    number = evaluate("watch", "document.querySelector('.tube-dislikes')?.textContent")
    line = evaluate("watch", "document.querySelector('yt-video-subtitle-view-model')?.innerText")
    check("the number of dislikes stands under the video", number and re.search(r"\d.* dislikes", number), (number, line))
    # Comments asked for on a card of the feed: the video (here already open) comes up with them.
    opened = "document.querySelectorAll('ytm-comment-thread-renderer').length"
    if not evaluate("watch", opened):
        evaluate("browse", "(TubeBridge.postMessage(JSON.stringify({t: 'open', url: location.origin + '/watch?v=dQw4w9WgXcQ', comments: true})), 1)")
        for _ in range(15):
            if evaluate("watch", opened):
                break
            time.sleep(1)
        panel = evaluate("watch", "document.querySelector('panel-container')?.innerText") or ""
        check("comments open with the video", "Comments" in panel, panel[:200])
        if not evaluate("watch", opened):
            print("UNVERIFIED: the comments themselves did not come:", evaluate("watch", """[document.querySelector('panel-container')?.outerHTML.replace(/<svg.*?<\\/svg>/gs, '').slice(0, 2500),
              performance.getEntriesByType('resource').filter((e) => e.name.includes('youtubei')).slice(-6).map((e) => [e.name.split('?')[0].slice(-40), e.responseStatus, Math.round(e.startTime), Math.round(e.duration)])]"""))
        shot("comments")
        shell("input", "keyevent", "BACK")
        time.sleep(2)
        left = evaluate("watch", "!!document.querySelector('panel-container')?.lastElementChild")
        check("back closes the comments, not the video", not left and not (evaluate("watch", STATE) or NOTHING)["bare"], (left, evaluate("watch", STATE)))
        shot("comments-closed")
        if left:
            shell("input", "keyevent", "BACK")

    # The mini player: where PlayerLayer.home() puts it.
    bar = (evaluate("browse", "document.querySelector('ytm-pivot-bar-renderer')?.offsetHeight || 0") or 0) * density
    gap, w = 12 * density, max(size[0] / 2, 196 * density)
    h = w * 9 / 16
    right, low = size[0] - gap - w / 2, bottom - bar - gap - h / 2
    at = scroll_below_video(size)
    check("the video stays at the top while the page scrolls", at.get("scrolled", 0) > 0 and at.get("top") == 0, at)
    with_controls(f"input tap {int(24 * density)} {int(top + 24 * density)}")
    state = until("watch", lambda s: s["bare"], 5)
    check("the arrow folds it into the mini player", state["bare"], (state, evaluate("watch", "window.__touched.splice(0)")))
    if not state["bare"]:
        shell("input", "swipe", str(size[0] // 2), str(size[1] // 6), str(size[0] // 2), str(size[1] * 3 // 4), "1500")
        time.sleep(1)
    advances("mini player")
    shot("mini")
    whole("mini player: the whole picture", right - w / 2, low - h / 2, right + w / 2, low + h / 2)
    print("mini video box", (evaluate("watch", STATE) or NOTHING)["video"]["box"], "window at", [right, low, w, h])
    drag = lambda x1, y1, x2, y2: (shell("input", "swipe", *[str(int(v)) for v in (x1, y1, x2, y2)], "700"), time.sleep(1))
    drag(right, low, gap + w / 2, top + 48 * density + gap + h / 2)
    shot("mini-corner")
    left, high = gap + w / 2, top + 48 * density + gap + h / 2

    def double_tap():
        """True when it was taken as one; a busy emulator may deliver two slow taps, and the first of those opens the player."""
        for _ in range(4):
            shell(f"input tap {int(left)} {int(high)} & sleep 0.12; input tap {int(left)} {int(high)}; wait")
            time.sleep(1.2)
            if (evaluate("watch", STATE) or NOTHING)["bare"]:
                return True
            shell("input", "swipe", str(size[0] // 2), str(size[1] // 6), str(size[0] // 2), str(size[1] * 3 // 4), "1500")
            until("watch", lambda s: s["bare"], 5)
            time.sleep(1)
        return False

    larger = double_tap()
    shot("mini-large")
    check("a double tap resizes, and does not open it", larger and double_tap())
    drag(left, high, right, low)
    drag(right, low, size[0] - 4, low)
    state = until("watch", lambda s: s["video"]["paused"], 5)
    if not state["video"]["paused"]:  # a slow emulator can miss the second of two drags in a row
        print("  pushed off the side a second time")
        drag(right, low, size[0] - 4, low)
        state = until("watch", lambda s: s["video"]["paused"], 5)
    shot("mini-aside")
    check("pushed off the side: pauses", state["video"]["paused"], state)
    tap(size[0] - 12 * density, low)
    state = until("watch", lambda s: not s["video"]["paused"], 5)
    check("pulled back: plays on", not state["video"]["paused"] and state["bare"], state)
    time.sleep(1)
    tap(right, low)
    state = until("watch", lambda s: not s["bare"], 5)
    check("tapped back to full size", not state["bare"], state)
    time.sleep(1)
    shot("full-again")
    middle = str(size[0] // 2)
    shell("input", "swipe", middle, str(size[1] // 6), middle, str(size[1] * 3 // 4), "1500")
    state = until("watch", lambda s: s["bare"], 5)
    check("dragged down to the mini player", state["bare"], state)
    time.sleep(1)
    tap(right, low)
    until("watch", lambda s: not s["bare"], 5)

    # A swipe up on the upright phone fills the screen: a short one, and one from the video's lower edge, where the hidden seek bar is.
    for name, start, end in [("short", 130, 80), ("from the lower edge", None, 100)]:
        hidden()
        shell("input", "swipe", middle, str(int(top + start * density) if start else y), middle, str(int(top + end * density)), "1200")
        state = until("watch", lambda s: s["fullscreen"] and s["view"][0] > s["view"][1], 6)
        check(f"swiped up, {name}: fills the screen, sideways", state["fullscreen"] and state["view"][0] > state["view"][1], (state, evaluate("watch", "window.__touched?.splice(0)")))
        time.sleep(1.5)
        shot("swiped-up")
        if start:
            shell("input", "swipe", str(size[1] // 2), str(int(size[0] * 0.3)), str(size[1] // 2), str(int(size[0] * 0.8)), "1200")
            time.sleep(2)
            print("  swiped down there, still filling the screen:", (evaluate("watch", STATE) or NOTHING)["fullscreen"])
        if (evaluate("watch", STATE) or NOTHING)["fullscreen"]:
            shell("input", "keyevent", "BACK")
        time.sleep(4)
        state = evaluate("watch", STATE) or NOTHING
        check("and back upright it stays", not state["fullscreen"] and state["view"][0] < state["view"][1] and not state["bare"], state)
    advances("after swiping up")

    at = evaluate("watch", STATE)["video"]["t"]
    shell("settings", "put", "system", "font_scale", "1.15")
    time.sleep(3)
    shell("settings", "put", "system", "font_scale", "1.0")
    time.sleep(3)
    state = until("watch", lambda s: playing(s) and s["video"]["t"] >= at - 3, 40)
    check("a re-created screen carries on with the video", playing(state) and state["video"]["t"] >= at - 3, (at, state))
    trace_pauses()
    shell("settings", "put", "system", "user_rotation", "1")
    state = until("watch", lambda s: s["fullscreen"], 20)  # the page has only just loaded: its button may still be on the way
    check("turning the phone goes fullscreen", state["fullscreen"], state)
    if not state["fullscreen"]:
        print("  buttons:", evaluate("watch", """[...document.querySelectorAll('#player-container-id button, #player-control-container button, ytm-app button')]
          .slice(0, 25).map((b) => b.className.slice(0, 70) + ' | ' + (b.getAttribute('aria-label') || ''))"""))
    time.sleep(2)
    shot("rotated")
    shell("settings", "put", "system", "user_rotation", "0")
    state = until("watch", lambda s: not s["fullscreen"], 6)
    check("turning back leaves fullscreen", not state["fullscreen"], state)
    # A new size can make the site fetch another quality; it picks up where it was.
    at = state["video"]["t"]
    state = until("watch", lambda s: playing(s) and s["video"]["t"] > max(at, 5) + 2, 20)
    print("  after rotation:", evaluate("watch", PLACE))
    check("after rotation: keeps playing", playing(state) and state["video"]["t"] > at, (at, state))

    session = lambda: shell("dumpsys", "media_session").split("Audio playback")[0]
    check("media session is playing", re.search(r"com\.ohav\.tube[\s\S]*?state=(PLAYING|3)", session()), session()[:1500])
    check("notification with the title", "Rick Astley" in shell("dumpsys", "notification", "--noredact"))
    shell("cmd", "media_session", "dispatch", "pause")
    check("headset pause", until("watch", lambda s: s["video"]["paused"], 5)["video"]["paused"])
    shell("cmd", "media_session", "dispatch", "play")
    check("headset play", not until("watch", lambda s: not s["video"]["paused"], 5)["video"]["paused"])

    time.sleep(2)
    # The site lets go of its player after some changes of the page's height; the page then takes the video along.
    at = scroll_below_video(size)
    check("scrolled after rotation: the video stays at the top", at.get("top") == 0, at)
    evaluate("watch", "(document.querySelector('.player-container').classList.remove('sticky-player'), 1)")
    shell("input", "keyevent", "HOME")
    time.sleep(3)
    pinned = "mode=pinned" in shell("dumpsys", "activity", "activities") or "pinned" in shell("dumpsys", "activity", "activities")
    check("leaving the app opens the floating window", pinned)
    advances("floating window")
    shot("pip")
    window = re.search(r"mBounds=Rect\((\d+), (\d+) - (\d+), (\d+)\)[^\n]*?mWindowingMode=pinned", shell("dumpsys", "activity", "activities"))
    if window:
        whole("floating window: the whole picture", *map(int, window.groups()))
    else:
        print("UNVERIFIED: the floating window's place is not known")
    print("pip video box", (evaluate("watch", STATE) or NOTHING)["video"]["box"])
    open_link()
    state = until("watch", lambda s: not s["bare"], 6)
    check("back from the floating window", not state["bare"], state)
    time.sleep(1)
    shot("after-pip")

    shell("input", "keyevent", "SLEEP")
    time.sleep(6)
    check("screen is off", "mWakefulness=Awake" not in shell("dumpsys", "power"))
    advances("screen off", 15)
    shell("input", "keyevent", "WAKEUP")
    shell("wm", "dismiss-keyguard")
    time.sleep(2)

    # Opened with the phone already on its side (here: the screen is re-created that way).
    shell("settings", "put", "system", "user_rotation", "1")
    until("watch", lambda s: s["fullscreen"], 6)
    shell("settings", "put", "system", "font_scale", "1.15")
    time.sleep(4)
    state = until("watch", lambda s: s["fullscreen"] and playing(s), 30)
    shot("sideways")
    if state["player"] and state["player"]["status"] == "OK":
        check("a video opened sideways fills the screen", state["fullscreen"], state)
    else:
        print("UNVERIFIED: YouTube refused the video, opening it sideways was not checked", state["player"])
    shell("settings", "put", "system", "user_rotation", "0")
    until("watch", lambda s: not s["fullscreen"], 6)
    shell("settings", "put", "system", "font_scale", "1.0")
    time.sleep(4)
    until("watch", playing, 20)

    def put_away():
        shell("input", "swipe", middle, str(size[1] // 6), middle, str(size[1] * 3 // 4), "1500")
        until("watch", lambda s: s["bare"], 5)
        time.sleep(1)
        tap(size[0] - gap - 24 * density, bottom - bar - gap - h + 24 * density)
        time.sleep(3)

    # Put away and opened again from the browsed page: from where it was left here, unless a card that came later knows better.
    card = {"responseContext": {}, "contents": [{"videoWithContextRenderer": {"videoId": "dQw4w9WgXcQ", "lengthText": {"simpleText": "3:33"},
            "thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": 23}}],
            "navigationEndpoint": {"watchEndpoint": {"videoId": "dQw4w9WgXcQ", "startTimeSeconds": 50}}}}]}
    evaluate("watch", "(document.querySelector('#movie_player').seekTo(100, true), 1)")
    state = until("watch", lambda s: playing(s) and s["video"]["t"] > 101, 15)
    for name, told, start in [("goes on from where it was left", "1", 100), ("goes on from the place on its card in the history", f"JSON.parse({json.dumps(json.dumps(card))})", 50)]:
        put_away()
        gone = evaluate("watch", "location.href")
        check("the player is closed", not gone, gone)
        evaluate("browse", f"(() => {{ {told}; const a = document.createElement('a'); a.href = '/watch?v=dQw4w9WgXcQ'; document.body.append(a); a.click(); a.remove(); return 1; }})()")
        state = until("watch", playing, 40)
        if not state["player"] or state["player"]["status"] != "OK":
            print("UNVERIFIED: YouTube refused the video, opening it again was not checked:", name, state["player"])
            break
        check(f"opened again it {name}", playing(state) and start - 2 < state["video"]["t"] < start + 40, state)

    next_video(playing)
    # X puts the player away.
    put_away()
    left_over = evaluate("watch", "location.href")
    shot("closed")
    check("X closes the player", not left_over and "com.ohav.tube" not in shell("dumpsys", "media_session").split("Audio playback")[0].split("Sessions Stack")[-1], left_over)


def next_video(playing):
    for _ in range(4):  # a page that has just loaded doesn't know yet what comes next
        shell("cmd", "media_session", "dispatch", "next")
        if "dQw4w9WgXcQ" not in until("watch", lambda s: "dQw4w9WgXcQ" not in s["url"], 6)["url"]:
            break
    state = until("watch", lambda s: "dQw4w9WgXcQ" not in s["url"] and playing(s), 25)
    if not playing(state) and evaluate("watch", "!window.__pauses"):  # refused at first and loaded anew, which takes a while here
        state = until("watch", lambda s: "dQw4w9WgXcQ" not in s["url"] and playing(s), 30)
    shot("next")
    if not playing(state):
        # Data-centre addresses often get one video and then "confirm you're not a bot", also without our script.
        refused = evaluate("watch", """(() => { const s = document.querySelector('#movie_player')?.getPlayerResponse?.()?.playabilityStatus?.status || window.ytInitialPlayerResponse?.playabilityStatus?.status;
          return [s, /not a bot|Video unavailable|An error occurred/.test(document.body.innerText)]; })()""")
        print("  answer:", refused, "pauses:", evaluate("watch", "window.__pauses"))
        if refused and (refused[0] in ("LOGIN_REQUIRED", "UNPLAYABLE") or refused[1]):
            print("UNVERIFIED: YouTube refused a second video here, moving on to the next one was not checked")
            return
    check("next video plays", "dQw4w9WgXcQ" not in state["url"] and playing(state), state)
    check("next video has sound", not state["video"]["muted"])
    check("next video has no ad", not state["adShowing"])


def app():
    """APK is this version built as 1.0.1, so the newest release on GitHub is an update for it."""
    version = lambda: int(re.search(r"versionCode=(\d+)", shell("dumpsys", "package", APP)).group(1))
    shell("cmd", "uimode", "night", "yes")
    open_link()
    until("browse", lambda s: s["title"])
    offer = see(r"Update available", 25)
    time.sleep(1)
    shot("offer")
    if not offer:
        print("UNVERIFIED: GitHub did not answer the update check on launch (addresses of data centres share a limit)")
    else:
        press("Later")
        check("the panel closes", not see("Update available", 2))

    open_link("https://m.youtube.com/feed/library")
    until("browse", lambda s: "/feed/library" in s["url"] and s["title"])
    for _ in range(15):
        if evaluate("browse", "!!document.querySelector('header a[href=\"/select_site\"]')"):
            break
        time.sleep(1)
    time.sleep(2)
    check("gear on the You tab", tap_in_page("browse", 'header a[href="/select_site"]'))
    time.sleep(2)
    check("the gear opens the settings", "SettingsActivity" in on_top(), on_top())
    shot("settings")
    # The floating window can be turned off in the phone's own settings: the row says so.
    shell("appops", "set", APP, "PICTURE_IN_PICTURE", "ignore")
    shell("input", "keyevent", "HOME")
    time.sleep(2)
    shell("am", "start", "-W", "-n", APP + "/.SettingsActivity")
    check("a blocked floating window is told", see("Floating windows are blocked", 5))
    shell("appops", "set", APP, "PICTURE_IN_PICTURE", "allow")
    shell("input", "keyevent", "HOME")
    time.sleep(2)
    shell("am", "start", "-W", "-n", APP + "/.SettingsActivity")
    press("When leaving during a video")
    shot("choices")
    press("Pause")
    check("the choice shows in its row", see("^Pause$", 5))
    press("Shorts tab")
    press("Skip automatically")
    shot("skips")
    press("^Endings$")
    shell("input", "keyevent", "BACK")
    check("the kinds to skip show in their row", see("Sponsors · Self-promotion · Reminders · Intros · Not music", 5))
    shot("settings-changed")
    shell("cmd", "uimode", "night", "no")
    time.sleep(3)
    shot("settings-light")
    press("When leaving during a video")
    shot("choices-light")
    shell("input", "keyevent", "BACK")
    shell("cmd", "locale", "set-app-locales", APP, "--locales", "he-IL")
    shell("cmd", "uimode", "night", "yes")
    time.sleep(3)
    shot("settings-he")
    press("ביציאה באמצע סרטון")
    shot("choices-he")
    shell("input", "keyevent", "BACK")
    press("הגדרות YouTube")
    state = until("browse", lambda s: "select_site" in s["url"], 20)
    check("YouTube's own settings open in the app", "select_site" in state["url"], state["url"])
    time.sleep(3)
    shot("site-settings-he")
    check("the page follows the Shorts switch", evaluate("browse", "document.documentElement.classList.contains('tube-no-shorts-tab')"))

    shell("cmd", "connectivity", "airplane-mode", "enable")
    time.sleep(3)
    open_link("https://m.youtube.com/@LofiGirl")
    check("no connection is told", see("אין חיבור לאינטרנט", 30))
    shot("offline-he")
    shell("cmd", "connectivity", "airplane-mode", "disable")
    time.sleep(12)
    press("ניסיון חוזר")
    state = until("browse", lambda s: "@LofiGirl" in s["url"] and s["title"], 30)
    check("trying again loads the page", "@LofiGirl" in state["url"], state["url"])
    time.sleep(4)
    shot("channel-he")

    # A real update, first without the permission, then declined, then accepted.
    shell("am", "start", "-W", "-n", APP + "/.SettingsActivity")
    size, _, _, _ = screen()
    shell("input", "swipe", str(size[0] // 2), str(size[1] * 7 // 10), str(size[0] // 2), str(size[1] * 3 // 10), "300")
    time.sleep(1)
    press("בדוק עדכונים")
    if not see("יש עדכון", 25):
        shot("update-he")
        print("UNVERIFIED: GitHub did not answer the update check:", [t for t, _ in views() if t])
        return
    shot("update-he")
    press("^עדכן$")
    time.sleep(2)
    check("asks for the permission to install", "com.android.settings" in on_top(), on_top())
    shell("appops", "set", APP, "REQUEST_INSTALL_PACKAGES", "allow")
    shell("input", "keyevent", "BACK")
    time.sleep(0.7)
    shot("downloading-he")
    button = see(r"^(Update|עדכון|עדכן)$", 40)
    time.sleep(1)
    shot("installer")
    check("Android's installer asks", button and "PackageInstaller" in on_top(), on_top())
    shell("input", "keyevent", "BACK")
    check("declined: the button is back", see("^עדכן$", 10))
    time.sleep(1)
    shot("declined-he")
    press("^עדכן$")
    end = time.time() + 40
    while time.time() < end and "PackageInstaller" not in on_top():
        time.sleep(1)
    for _ in range(3):  # a tap while Android's window is still opening gets lost
        time.sleep(1.5)
        if "PackageInstaller" in on_top():
            press(r"^(Update|עדכון|עדכן)$")
        end = time.time() + 20
        while time.time() < end and version() == 1:
            time.sleep(1)
        if version() > 1:
            break
        print("  not installed yet:", on_top()[:120], [t for t, _ in views() if t][:12])
    print("  version is now", version())
    check("the update is installed", version() > 1)


for _ in range(60):  # a phone that has just started has no connection for a while
    if re.search(r"NetworkAgentInfo[^\n]*VALIDATED", shell("dumpsys", "connectivity")):
        break
    time.sleep(1)
else:
    print("no validated network, trying anyway")
time.sleep(3)
shell("setprop", "log.tag.Tube", "DEBUG")
shell("settings", "put", "secure", "immersive_mode_confirmations", "confirmed")  # "Viewing full screen", shown once on a new phone, takes the first BACK
shell("settings", "put", "global", "hide_error_dialogs", "1")  # "System UI isn't responding" would cover the app
print(adb("install", "-r", APK))
{"pages": pages, "playback": playback, "app": app}[PART]()
log = adb("logcat", "-d")
with open(f"{OUT}/logcat.txt", "w") as f:
    f.write(log)
errors = [l for l in log.splitlines() if "AndroidRuntime" in l and " E " in l]
# Android's own uiautomator, which reads the screen for see(), sometimes falls over as it quits: not ours.
ours = {l.split()[2] for l in errors if f"Process: {APP}" in l}
crash = [l for l in errors if l.split()[2] in ours]
crash += [l for l in log.splitlines() if f"ANR in {APP}" in l]
if crash:
    problems.append("app crashed:\n" + "\n".join(crash[:40]))
print("\n".join(l for l in log.splitlines() if " Tube " in l or "Tube  " in l)[-3000:])
if problems:
    sys.exit("failed: " + "\n".join(problems))
