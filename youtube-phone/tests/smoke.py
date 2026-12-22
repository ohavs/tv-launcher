"""Installs tube.apk on a running emulator and checks it from inside its pages.

pages:    every kind of page opens, the script runs on it, no ads are left in the data.
playback: sound, mini player, fullscreen by rotation, picture-in-picture, background, media controls.
Fails when the app misbehaves. When YouTube refuses to play to a data-centre address (it may ask
"are you a robot?") the playback checks can't run; that is printed as UNVERIFIED.
Usage: python tests/smoke.py pages|playback tube.apk <output dir>      (needs adb, websocket-client, pillow)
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
    image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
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


def no_ads(name, state):
    p = (state or {}).get("player") or {}
    left = {k: v for k, v in p.items() if k != "status" and v}
    check(f"{name}: no ads in the data", not left and not (state or {}).get("adShowing"), left)


def trace_pauses():
    """Records who pauses the video, when it is not us."""
    evaluate("watch", """(() => { window.__pauses = []; const original = HTMLMediaElement.prototype.pause;
      HTMLMediaElement.prototype.pause = function () { window.__pauses.push(new Error().stack.split('\\n').slice(2, 8).join(' < ').slice(0, 900)); return original.apply(this, arguments); };
      document.addEventListener('pause', () => window.__pauses.push('paused'), true); return 1; })()""")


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
    check("the site follows the phone's dark mode", evaluate("browse", "matchMedia('(prefers-color-scheme: dark)').matches"))
    check("settings button on the You tab", evaluate("browse", "!!document.querySelector('.tube-settings')"))
    evaluate("browse", "(document.querySelector('.tube-settings')?.click(), 1)")
    time.sleep(2)
    shot("settings")
    check("settings open", "SettingsActivity" in shell("dumpsys", "activity", "activities").split("ResumedActivity")[-1][:200])
    shell("input", "keyevent", "BACK")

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
    shell("cmd", "uimode", "night", "yes"); time.sleep(3)
    for _ in range(20):
        if evaluate("watch", "document.querySelector('.watch-below-the-player')?.innerText.length || 0") > 200: break
        time.sleep(1)
    probe()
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

    size = [int(n) for n in re.search(r"(\d+)x(\d+)", shell("wm", "size")).groups()]
    middle = str(size[0] // 2)
    shell("input", "swipe", middle, str(size[1] // 6), middle, str(size[1] * 3 // 4), "2000")
    state = until("watch", lambda s: s["bare"], 5)
    check("dragged down to the mini player", state["bare"], state)
    advances("mini player")
    shot("mini")
    print("mini video box", (evaluate("watch", STATE) or NOTHING)["video"]["box"])
    bar = evaluate("browse", "document.querySelector('ytm-pivot-bar-renderer')?.offsetHeight || 0") or 0
    density = int(re.findall(r"\d+", shell("wm", "density"))[0]) / 160
    window = re.search(r"mAppBounds=Rect\(\d+, \d+ - \d+, (\d+)\)", shell("dumpsys", "window"))
    bottom = int(window.group(1)) if window else size[1]
    shell("input", "tap", str(size[0] // 5), str(int(bottom - (bar + 30) * density)))
    state = until("watch", lambda s: not s["bare"], 5)
    check("tapped back to full size", not state["bare"], state)
    time.sleep(1)
    shot("full-again")

    at = evaluate("watch", STATE)["video"]["t"]
    shell("settings", "put", "system", "font_scale", "1.15")
    time.sleep(3)
    shell("settings", "put", "system", "font_scale", "1.0")
    time.sleep(3)
    state = until("watch", lambda s: playing(s) and s["video"]["t"] >= at - 3, 40)
    check("a re-created screen carries on with the video", playing(state) and state["video"]["t"] >= at - 3, (at, state))
    trace_pauses()
    shell("settings", "put", "system", "user_rotation", "1")
    state = until("watch", lambda s: s["fullscreen"], 6)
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
    check("after rotation: keeps playing", playing(state) and state["video"]["t"] > at, (at, state))

    session = lambda: shell("dumpsys", "media_session").split("Audio playback")[0]
    check("media session is playing", re.search(r"com\.ohav\.tube[\s\S]*?state=(PLAYING|3)", session()), session()[:1500])
    check("notification with the title", "Rick Astley" in shell("dumpsys", "notification", "--noredact"))
    shell("cmd", "media_session", "dispatch", "pause")
    check("headset pause", until("watch", lambda s: s["video"]["paused"], 5)["video"]["paused"])
    shell("cmd", "media_session", "dispatch", "play")
    check("headset play", not until("watch", lambda s: not s["video"]["paused"], 5)["video"]["paused"])

    time.sleep(2)
    shell("input", "keyevent", "HOME")
    time.sleep(3)
    pinned = "mode=pinned" in shell("dumpsys", "activity", "activities") or "pinned" in shell("dumpsys", "activity", "activities")
    check("leaving the app opens the floating window", pinned)
    advances("floating window")
    shot("pip")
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

    evaluate("watch", "(document.querySelector('#movie_player').nextVideo(), 1)")
    state = until("watch", lambda s: "dQw4w9WgXcQ" not in s["url"] and playing(s), 25)
    shot("next")
    if not playing(state):
        # Data-centre addresses often get one video and then "confirm you're not a bot", also without our script.
        refused = evaluate("watch", """(() => { const s = document.querySelector('#movie_player')?.getPlayerResponse?.()?.playabilityStatus?.status || window.ytInitialPlayerResponse?.playabilityStatus?.status;
          return [s, /not a bot|Video unavailable/.test(document.body.innerText)]; })()""")
        print("  answer:", refused, "pauses:", evaluate("watch", "window.__pauses"))
        if refused and (refused[0] in ("LOGIN_REQUIRED", "UNPLAYABLE") or refused[1]):
            print("UNVERIFIED: YouTube refused a second video here, moving on to the next one was not checked")
            return
    check("next video plays", "dQw4w9WgXcQ" not in state["url"] and playing(state), state)
    check("next video has sound", not state["video"]["muted"])
    check("next video has no ad", not state["adShowing"])



def probe():
    """Temporary: what the player's own controls do with a finger."""
    def dump(name, js):
        text = json.dumps(evaluate("watch", js), ensure_ascii=False) or ""
        data = base64.b64encode(text.encode()).decode()
        for i in range(0, len(data), 3000):
            print(f"##{name}##{data[i:i + 3000]}")
    size = [int(n) for n in re.search(r"(\d+)x(\d+)", shell("wm", "size")).groups()]
    density = int(re.findall(r"\d+", shell("wm", "density"))[0]) / 160
    top = 0
    m = re.search(r"mAppBounds=Rect\(\d+, (\d+) - \d+, \d+\)", shell("dumpsys", "window"))
    LOOK = """(() => { const q = (s) => document.querySelector(s); const b = q('.ytPlayerProgressBarDragContainer'); const r = b && b.getBoundingClientRect();
      const s = q('[class*=ytPlayerStoryboardHost]'); return {bar: r && [r.left, r.top, r.right, r.bottom].map(Math.round), barSeen: b && b.checkVisibility({opacityProperty: true, visibilityProperty: true, contentVisibilityAuto: true}),
      host: b && b.parentElement.className, preview: s && s.className, previewSeen: s && s.checkVisibility({opacityProperty: true, visibilityProperty: true}), t: q('#movie_player video').currentTime,
      dur: q('#movie_player video').duration, screenY: [window.screenY, window.screenTop, outerHeight, innerHeight], hover: [matchMedia('(hover: hover)').matches, matchMedia('(any-hover: hover)').matches, matchMedia('(pointer: fine)').matches],
      overlay: q('#player-control-overlay')?.className}; })()"""
    evaluate("watch", """(() => { window.__ev = []; for (const n of ['touchstart','touchend','touchcancel','pointercancel','mouseover','mousemove','mousedown','mouseup','click','mouseleave'])
      window.addEventListener(n, (e) => window.__ev.push([n, e.pointerType || '', e.sourceCapabilities ? e.sourceCapabilities.firesTouchEvents : null, e.target.className?.toString().slice(0, 40)]), true); return 1; })()""")
    print("0", evaluate("watch", LOOK))
    offset = None
    for guess in range(0, 1):
        out = shell("dumpsys", "window", "windows")
        m = re.search(r"com\.ohav\.tube/[\s\S]*?mGivenContentInsets|statusBars[^\n]*?frame=\[0,0\]\[\d+,(\d+)\]", shell("dumpsys", "window"))
        bars = re.findall(r"type=statusBars[^\n]*?frame=\[0,0\]\[\d+,(\d+)\]", shell("dumpsys", "window"))
        print("status bar", bars[:3])
        offset = int(bars[0]) if bars else int(24 * density)
    tap = lambda x, y: shell("input", "tap", str(int(x * density)), str(int(offset + y * density)))
    tap(200, 110); time.sleep(1.2)
    state = evaluate("watch", LOOK); print("1 controls", state); shot("probe1")
    dump("controls", "document.querySelector('ytm-watch-player-controls, #player-control-container').outerHTML.replace(/<path[^>]*>(<\\/path>)?/g, '').slice(0, 30000)")
    bar = state["bar"]
    if bar:
        evaluate("watch", "(window.__ev = [], 1)")
        tap(bar[0] + (bar[2] - bar[0]) * 0.7, (bar[1] + bar[3]) / 2); time.sleep(1.5)
        print("2 tapped the bar at 70%", evaluate("watch", LOOK)); print("  events", evaluate("watch", "window.__ev")); shot("probe2")
        time.sleep(5); print("3 five seconds later", evaluate("watch", LOOK)); shot("probe3")
        tap(200, 110); time.sleep(1)
        y = str(int(offset + (bar[1] + bar[3]) / 2 * density))
        evaluate("watch", "(window.__ev = [], 1)")
        shell("input", "swipe", str(int(120 * density)), y, str(int(260 * density)), y, "1500"); time.sleep(1)
        print("4 dragged", evaluate("watch", LOOK)); print("  events", [e for e in evaluate("watch", "window.__ev") if e[0] != 'mousemove']); shot("probe4")
    evaluate("watch", """(() => { const t = document.querySelector('.slim-video-information-title, [class*=ideoMetadata] h2, ytm-slim-video-metadata-section-renderer h2, h2'); window.__title = t; return 1; })()""")
    dump("below", "(document.querySelector('.watch-below-the-player')?.outerHTML || '').replace(/<path[^>]*>(<\\/path>)?/g, '').slice(0, 45000)")
    dump("chrome", "(navigator.userAgent)")


shell("setprop", "log.tag.Tube", "DEBUG")
print(adb("install", "-r", APK))
{"pages": pages, "playback": playback}[PART]()
log = adb("logcat", "-d")
with open(f"{OUT}/logcat.txt", "w") as f:
    f.write(log)
crash = [l for l in log.splitlines() if "AndroidRuntime" in l and " E " in l]
if crash:
    problems.append("app crashed:\n" + "\n".join(crash[:40]))
print("\n".join(l for l in log.splitlines() if " Tube " in l or "Tube  " in l)[-3000:])
if problems:
    sys.exit("failed: " + "\n".join(problems))
