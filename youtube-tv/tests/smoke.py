"""Drives the app on an Android TV emulator with remote keys: python tests/smoke.py <apk> <screenshots dir> [update]

update: the apk is this version calling itself 1.0.1, which updates itself to the newest release on GitHub.

Fails when the app misbehaves. YouTube may refuse to play to a data-centre address; that is printed as UNVERIFIED.
SHOTS=1 also prints the screenshots (base64), for reading them from the job's log.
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
from PIL import Image, ImageStat

APK, OUT = sys.argv[1:3]
UPDATE = "update" in sys.argv[3:]
APP = "com.ohav.tubetv"
problems = []
AGAIN = ""  # before the names of the pictures when everything starts over
STATE = """(() => { const v = document.querySelector('video'); return {url: location.href.slice(0, 90), nodes: document.querySelectorAll('*').length,
  text: document.body?.innerText.slice(0, 160) || '', script: !!window.__tvh, bridge: !!window.TubeBridge,
  focus: (() => { const f = [...document.querySelectorAll('.zylon-focus')].pop(); let e = f;
    while (e && !e.innerText.trim()) e = e.parentElement;  // a tile's picture has no text, the tile has
    return f ? f.tagName + ' ' + JSON.stringify(f.getBoundingClientRect().toJSON()).slice(0, 60) + ' ' + e?.innerText.slice(0, 80) : ''; })(),
  error: v && v.error ? v.error.code + ' ' + v.error.message : '',
  fits: (() => { const q = document.querySelector('ytlr-app-background-container')?.getBoundingClientRect(); return q ? Math.abs(q.width - innerWidth) < 2 && Math.abs(q.height - innerHeight) < 2 && Math.abs(q.x) < 2 && Math.abs(q.y) < 2 : null; })(),
  font: getComputedStyle(document.documentElement).fontSize + ' of ' + innerWidth + 'x' + innerHeight,
  ad: !!document.querySelector('.ad-showing, .ytLrAdPreview, ytlr-ad-preview-renderer'), t: v ? v.currentTime : -1, paused: v ? v.paused : true, size: v ? [v.videoWidth, v.videoHeight] : null}; })()"""


def adb(*args, binary=False):
    return subprocess.run(["adb", *args], capture_output=True, text=not binary, timeout=120).stdout


def shell(*args):
    return adb("shell", *args)


def key(*names):
    shell("input", "keyevent", *names)
    time.sleep(1)


def why():
    """Why Android closed the app the last time (Android 11+)."""
    return [l.strip()[:200] for l in shell("dumpsys", "activity", "exit-info", APP).splitlines() if re.search("timestamp|reason|description", l)][:3]


def evaluate(js, first=None):
    """The value of js in the page. first: a DevTools command (method, params) that holds while js runs."""
    pid = shell("pidof", APP).strip()
    if not pid:
        return None
    adb("forward", "tcp:9333", f"localabstract:webview_devtools_remote_{pid}")
    for page in json.load(urllib.request.urlopen("http://127.0.0.1:9333/json", timeout=10)):
        if page["type"] != "page":
            continue
        ws = websocket.create_connection(page["webSocketDebuggerUrl"], suppress_origin=True, timeout=20)
        try:
            if first:
                ws.send(json.dumps({"id": 2, "method": "Page.enable"}))
                ws.send(json.dumps({"id": 3, "method": first[0], "params": first[1]}))
            ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": js, "returnByValue": True, "awaitPromise": True, "userGesture": True}}))
            while True:
                msg = json.loads(ws.recv())
                if msg.get("id") == 1:
                    return msg["result"]["result"].get("value")
        finally:
            ws.close()
    return None


def until(ok, seconds=40):
    """The page's state once ok(state) holds, or the last one seen."""
    state, end = {}, time.time() + seconds
    while time.time() < end:
        try:
            state = evaluate(STATE) or state
            if state and ok(state):
                return state
        except Exception as e:  # page or DevTools socket not up yet
            print("  ..", type(e).__name__, str(e)[:80])
        time.sleep(1)
    return state


def follow(t, seconds):
    """Watches until the video is at t: (did YouTube leave it?, the last few states)."""
    seen, end = [], time.time() + seconds
    while time.time() < end:
        try:
            s = evaluate(STATE) or {}
        except Exception as e:
            s = {"text": type(e).__name__, "url": "/watch"}
        seen = (seen + [(s.get("t", -1), s.get("paused"), s.get("error"), s.get("text", "")[:90])])[-4:]
        if "/watch" not in s.get("url", ""):
            return True, seen
        if s.get("t", -1) > t:
            break
        time.sleep(1)
    return False, seen


def check(name, ok, detail=""):
    print("PASS" if ok else "FAIL", name, detail if not ok else "", flush=True)
    if not ok:
        problems.append(name)


def shot(name):
    name = AGAIN + name
    image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
    image.save(f"{OUT}/{name}.png")
    if os.environ.get("SHOTS") == "1":
        data = io.BytesIO()
        image.resize((640, image.height * 640 // image.width)).save(data, "JPEG", quality=55)
        text = base64.b64encode(data.getvalue()).decode()
        for i in range(0, len(text), 3000):
            print(f"@@{name}@@{text[i:i + 3000]}")


def dark():
    """Whether the middle of the screen is black."""
    image = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("L")
    w, h = image.size
    return ImageStat.Stat(image.crop((w // 4, h // 6, w * 3 // 4, h * 3 // 4))).mean[0] < 5


def views():
    """What Android itself has on screen: [(text, focused)]."""
    shell("uiautomator", "dump", "/sdcard/ui.xml")
    try:
        tree = ET.fromstring(shell("cat", "/sdcard/ui.xml"))
    except ET.ParseError:
        return []
    return [(n.get("text"), n.get("focused") == "true") for n in tree.iter("node") if n.get("text")]


def see(text, seconds=15):
    end = time.time() + seconds
    while time.time() < end:
        if any(re.search(text, t) for t, _ in views()):
            return True
        time.sleep(0.5)
    return False


def choose(text):
    """Down to the row with this text, as with a remote, and OK."""
    for _ in range(6):
        now = [t for t, focused in views() if focused]
        if now and re.search(text, now[0]):
            key("DPAD_CENTER")
            return True
        key("DPAD_DOWN")
    check(f"reached with the remote: {text}", False, views())
    return False


def cut(how, must=True):
    for tool in ("iptables", "ip6tables"):
        subprocess.run(["sudo", tool, how, "OUTPUT", "!", "-o", "lo", "-m", "owner", "--gid-owner", "tvnet", "-j", "REJECT"], check=must and tool == "iptables")


def on_top():
    return shell("dumpsys", "activity", "activities").split("ResumedActivity")[-1][:200]


def start():
    shell("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LEANBACK_LAUNCHER", "-n", APP + "/.MainActivity")


def keeps_to_itself():
    """Next to the regular YouTube, never instead of it."""
    ours = lambda *intent: APP in shell("cmd", "package", "query-activities", "--brief", *intent)
    check("has a tile in the row of apps", ours("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LEANBACK_LAUNCHER"))
    check("does not take YouTube links", not any(ours("-a", "android.intent.action.VIEW", "-d", link) for link in ("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://youtu.be/dQw4w9WgXcQ", "vnd.youtube:dQw4w9WgXcQ")))
    check("is no home screen", not ours("-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"))
    check("has no accessibility service", APP not in shell("dumpsys", "accessibility"))


def menu(opened_by):
    check(f"menu opens: {opened_by}", see("^Version 1", 8), (why(), views()))
    shot(f"menu-{opened_by.split()[0]}")


def run():
    keeps_to_itself()
    start()
    if see("needs one update first", 8):
        shot("old-webview")
        print("WebView too old here:", shell("dumpsys", "package", "com.google.android.webview").split("versionName=")[1:2], [t for t, _ in views()])
        check("the regular way out is there", see("^Exit$", 3))
        key("BACK")
        time.sleep(1)
        check("back leaves", APP not in on_top(), on_top())
        return
    state = until(lambda s: s["nodes"] > 150 and s["text"], 90)
    check("YouTube on TV opens", state.get("nodes", 0) > 150 and "/tv" in state["url"], (state, why()))
    check("the page fits the screen", state.get("fits"), (state.get("fits"), state.get("font")))
    # A browser whose own text size is 19 instead of 16, as on the Müller TV: too wide the moment the page sets its size, right after that.
    wide, fixed = evaluate("""(async () => {
      const box = () => Math.round(document.querySelector('ytlr-app-background-container').getBoundingClientRect().width);
      const html = document.documentElement, width = html.clientWidth;
      html.style.fontSize = Math.min(width / 1280, html.clientHeight / 720) * 100.01 + '%';
      const wide = box();
      await new Promise((r) => setTimeout(r, 500));
      return [wide / width, box() / width];
    })()""", ("Page.setFontSizes", {"fontSizes": {"standard": 19, "fixed": 13}})) or (0, 0)
    check("a browser with larger text outgrows the screen (or the next check says nothing)", wide > 1.1, wide)
    check("and the app puts it right", abs(fixed - 1) < 0.01, fixed)
    check("our script and bridge are in", state.get("script") and state.get("bridge"), state)
    print("  chip:", [l[-160:] for l in adb("logcat", "-d", "-s", "TubeTV:I").splitlines() if "chip" in l])
    shot("home")
    if see("Hold Back", 6):
        shot("hint")
    before = state.get("focus")
    key("DPAD_DOWN")
    key("DPAD_RIGHT")
    state = until(lambda s: s["focus"] != before, 10)
    check("the remote moves in the page", state.get("focus") != before, (before, state))
    shot("moved")

    # The app's own menu.
    key("MENU")
    menu("menu key")
    choose("^Skip sponsored parts: on$")
    check("the switch turns", see("^Skip sponsored parts: off$", 5), views())
    choose("^Skip sponsored parts: off$")
    check("and back", see("^Skip sponsored parts: on$", 5), views())
    choose("^Check for updates$")
    found = see("newest version|Update available|Could not check", 30)
    check("the update check answers", found, views())
    print("  updates:", views())
    shot("updates")
    key("BACK")
    check("back closes the panel, not the app", APP in on_top() and not see("newest version|Update available", 1), on_top())
    shell("input", "keyevent", "--longpress", "BACK")
    menu("holding back")
    key("BACK")
    check("the menu closes", not see("^Version 1", 1), views())

    # As a guest, from a channel into a video with the remote and back again.
    shell("am", "force-stop", APP)
    start()
    until(lambda s: s["nodes"] > 150 and s["text"], 60)
    time.sleep(3)
    for name in ("DPAD_CENTER", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER"):
        key(name)
        time.sleep(1.5)
    evaluate("(location.hash = '#/browse?c=UCLA_DiR1FfKNvjuUpBHmylQ', 1)")
    until(lambda s: "NASA" in s["text"], 30)
    time.sleep(2)
    for name in ("DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER"):
        key(name)
        time.sleep(1)
    state = until(lambda s: "/watch" in s["url"], 20)
    check("the remote opens a video", "/watch" in state.get("url", ""), state)
    time.sleep(3)
    shot("chosen")
    for _ in range(3):  # the first press may only close the player's controls
        key("BACK")
        state = until(lambda s: "/browse" in s["url"], 4)
        if "/browse" in state.get("url", ""):
            break
    check("back returns to the channel", "/browse" in state.get("url", "") and APP in on_top(), state)
    shot("channel")

    # A video that plays is also seen, every time (Android 11 left the screen black until a key was pressed).
    starts = []
    for _ in range(5):
        evaluate("(location.hash = '#/browse?c=UCLA_DiR1FfKNvjuUpBHmylQ', 1)")
        time.sleep(3)
        evaluate("(location.hash = '#/watch?v=dQw4w9WgXcQ', 1)")
        state = until(lambda s: s["t"] > 2 and not s["paused"] and "/watch" in s["url"], 25)
        if state.get("t", -1) > 2:
            time.sleep(1)
            starts.append("black" if dark() and not time.sleep(2) and dark() else "seen")
            if starts[-1] == "black":
                shot("black")
    print("  video starts:", starts)
    check("a playing video is on the screen", "black" not in starts, starts)
    if len(starts) < 3:
        print("UNVERIFIED: the picture of a video, YouTube played only", len(starts))
    evaluate("(location.hash = '#/browse?c=UCLA_DiR1FfKNvjuUpBHmylQ', 1)")
    time.sleep(3)

    # A video.
    evaluate("(location.hash = '#/watch?v=dQw4w9WgXcQ', 1)")
    state = until(lambda s: s["t"] > 3 and not s["paused"], 60)
    shot("video")
    if state.get("t", -1) > 3:
        check("no ad", not state["ad"], state)
        print("  playing:", state["size"])
        check("the screen stays on", "KEEP_SCREEN_ON" in shell("dumpsys", "window", "windows").split(APP)[-1] or "SCREEN_BRIGHT" in shell("dumpsys", "power"))
        at = evaluate(STATE)["t"]
        evaluate("""(TubeBridge.onmessage({data: JSON.stringify({t: 'segments', id: 'dQw4w9WgXcQ', s: [[%f, %f, 'sponsor']]})}), 1)""" % (at + 1, at + 40))
        state = until(lambda s: s["t"] > at + 35, 20)
        check("a sponsored part is jumped over", state["t"] > at + 35, (at, state))
        shot("skipped")
        # An emulator decodes 4K in software: it takes its time to go on.
        at = evaluate(STATE)["t"]
        gone, seen = follow(at + 3, 40)
        if gone:
            # YouTube ends a guest's video on some of these computers. Is it that, or the skip? The same video without one.
            print("  YouTube left the video after the skip:", seen)
            evaluate("(location.hash = '#/watch?v=dQw4w9WgXcQ', 1)")
            until(lambda s: s["t"] > 1 and not s["paused"], 60)
            _, seen = follow(60, 120)
            print("  without a skip:", seen)
            if seen[-1][0] > 60:
                check("plays on after it", False, "without a skip it does")
            else:
                print("UNVERIFIED: playing on after a skip, YouTube refuses the video here also without one")
        else:
            check("plays on after it", seen[-1][0] > at + 3, seen)
        evaluate("((f) => { TubeBridge.onmessage = (e) => { window.__got = e.data; f(e); }; return 1; })(TubeBridge.onmessage)")
        left = evaluate("[document.querySelector('video').currentTime, document.querySelector('video').duration]")
        key("HOME")
        time.sleep(20)
        start()
        state = evaluate(STATE)
        check("paused while away", state["t"] < left[0] + 12, (left, state))
        check("the page hears the app", "pause" in str(evaluate("window.__got")), evaluate("window.__got"))
    else:
        print("UNVERIFIED: YouTube did not play here:", state)
    # Back, one press at a time: first out of the video, and at the very end out of the app.
    way = []
    for _ in range(6):
        key("BACK")
        time.sleep(2)
        if APP not in on_top():
            way.append("left the app")
            break
        try:
            state = evaluate(STATE) or {}
        except Exception as e:
            state = {"text": type(e).__name__}
        way.append(f"{state.get('url', '')[-40:]} | {state.get('text', '')[:60]!r}")
        if len(way) < 3:
            shot(f"back-{len(way)}")
    print("  back:", way)
    check("back leaves the video, then the app", len(way) > 1 and "watch" not in way[-2] or way == ["left the app"], way)

    # No way to YouTube (the computer cuts off the emulator, which runs under a group of its own), then "Try again".
    shell("am", "force-stop", APP)
    cut("-I")
    start()
    check("no connection is told", see("^No connection$", 40), views())
    shot("offline")
    choose("^Try again$")
    check("still none, told again", see("^No connection$", 45), views())
    cut("-D")
    # Connections that were being tried meanwhile hold up the WebView for a while: it may be told once more before it opens.
    state = until(lambda s: s["nodes"] > 150 and s["script"], 150)
    # The page can be there a moment before the app takes "No connection" off it.
    for _ in range(5):
        told = see("^No connection$", 1)
        if not told:
            break
        time.sleep(1)
    check("opens by itself when the connection is back", state.get("nodes", 0) > 150 and not told, (state, views()))
    before = state.get("focus")
    key("DPAD_DOWN")
    state = until(lambda s: s["focus"] != before, 10)
    check("the remote still moves in the page", state.get("focus") != before, (before, state))
    shot("online")

    if "locale" in shell("cmd", "-l") and "Can't find" not in shell("cmd", "locale", "set-app-locales", APP, "--user", "0", "--locales", "iw"):
        shell("am", "force-stop", APP)
        start()
        time.sleep(12)
        key("MENU")
        if see("גרסה 1", 8):
            shot("menu-he")
        else:
            print("  no Hebrew menu:", views())


def version():
    return int((re.findall(r"versionCode=(\d+)", shell("dumpsys", "package", APP)) or ["0"])[0])


def installer(seconds):
    end = time.time() + seconds
    while time.time() < end:
        if "packageinstaller" in on_top().lower():
            return True
        time.sleep(1)
    return False


def update():
    """The app finds the update by itself: first without the permission, then declined, then accepted."""
    start()
    if not see("^Update available$", 90):  # late when the emulator has no connection at first; then it would come over the menu
        key("MENU")
        if not see("^Update available$", 2):
            choose("^Check for updates$")
        if not see("^Update available$", 60):
            print("UNVERIFIED: GitHub did not answer the update check:", views())
            return
    shot("update")
    if not re.search(r"update check: [1-9]\d* tags", adb("logcat", "-d", "-s", "TubeTV:I")):
        print("UNVERIFIED: the update was found through GitHub's API, not by the tags")
    else:
        print("  found by the tags, without GitHub's API")
    choose("^Update$")
    time.sleep(3)
    check("asks for the permission to install", "settings" in on_top().lower(), on_top())
    shot("permission")
    shell("appops", "set", APP, "REQUEST_INSTALL_PACKAGES", "allow")
    key("BACK")
    time.sleep(3)
    if not re.search(APP + "|packageinstaller", on_top().split("\n")[0], re.I):
        print("  Android closed the app with the permission:", why())
        start()
        check("offers the update again", see("^Update available$", 45), views())
        choose("^Update$")
    check("goes on by itself to Android's installer", installer(60), (on_top(), views()))
    time.sleep(2)
    shot("installer")
    key("BACK")
    check("declined: the choice is back", see("^Update available$", 10), views())
    choose("^Update$")
    check("the installer again", installer(60), (on_top(), views()))
    for name in ("", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_LEFT", "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT"):
        if name:
            key(name)
        time.sleep(1.5)
        if any(focused and re.search("^(Update|Install)$", t, re.I) for t, focused in views()):
            key("DPAD_CENTER")
            break
    end = time.time() + 40
    while time.time() < end and version() == 1:
        time.sleep(1)
    print("  version is now", version())
    check("the update is installed", version() > 1, (on_top(), views()))
    start()
    state = until(lambda s: s["nodes"] > 150 and s["script"], 60)
    check("the new version opens", state.get("nodes", 0) > 150, (state, why()))
    shot("updated")


if UPDATE:
    run = update
    adb("uninstall", APP)
for _ in range(60):  # a TV that has just started has no connection for a while
    if re.search(r"NetworkAgentInfo[^\n]*VALIDATED", shell("dumpsys", "connectivity")):
        break
    time.sleep(1)
else:
    print("no validated network, trying anyway")
time.sleep(3)
adb("logcat", "-c")
shell("setprop", "log.tag.TubeTV", "DEBUG")
shell("settings", "put", "global", "hide_error_dialogs", "1")
shell("settings", "put", "secure", "user_setup_complete", "1")
shell("settings", "put", "system", "font_scale", "1.2")  # as on a TV whose maker or owner made the text larger
print("Performing Streamed", adb("install", "-r", APK))
print("Android", shell("getprop", "ro.build.version.release").strip(), "WebView:", re.findall(r"Current WebView package[^\n]*", shell("dumpsys", "webviewupdate")))
try:
    try:
        run()
    except Exception as e:
        problems.append(f"{type(e).__name__}: {e}")
    # Play services update themselves soon after a first start, and Android then closes every app that has one of their fonts open.
    # That is not the app's doing: from the start once more, as new. A second time counts.
    if problems and "DEPENDENCY DIED" in shell("dumpsys", "activity", "exit-info", APP):
        print("AGAIN: Play services restarted and took the app with them; not counted:", [p[:60] for p in problems])
        problems.clear()
        AGAIN = "again-"
        cut("-D", False)
        if UPDATE:
            adb("uninstall", APP)
            adb("install", APK)
        shell("pm", "clear", APP)
        time.sleep(20)
        run()
finally:
    log = adb("logcat", "-d")
    with open(f"{OUT}/logcat{'-update' if UPDATE else ''}.txt", "w") as f:
        f.write(log)
errors = [l for l in log.splitlines() if "AndroidRuntime" in l and " E " in l]
ours = {l.split()[2] for l in errors if f"Process: {APP}" in l}
crash = [l for l in errors if l.split()[2] in ours] + [l for l in log.splitlines() if f"ANR in {APP}" in l]
if crash:
    problems.append("app crashed:\n" + "\n".join(crash[:40]))
print("\n".join(l for l in log.splitlines() if " TubeTV" in l and "console" not in l)[-2500:])
print("\n".join(l[:220] for l in log.splitlines() if re.search(r"(Fatal signal|>>> |Killing|Force stopping|has died|Scheduling restart|am_kill|am_proc_died|WebViewUpdate|webviewupdate)", l) and re.search(APP + "|webview", l, re.I))[-3000:])
print("\n".join(l.strip() for l in shell("dumpsys", "activity", "exit-info", APP).splitlines() if re.search("timestamp|reason|description", l))[:2500])
if problems:
    sys.exit("failed: " + "\n".join(problems))
