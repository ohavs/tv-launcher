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
from PIL import Image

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



V = sys.argv[3]
from PIL import ImageStat
def light(name=None):
    im = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("L")
    w, h = im.size
    if name: shot(name)
    return round(ImageStat.Stat(im.crop((w // 4, h // 6, w * 3 // 4, h * 3 // 4))).mean[0], 1)
PAGE = {
 "DOM": """(() => { document.addEventListener('playing', () => { const d = document.createElement('div'); d.style.cssText = 'position:fixed;left:0;top:0;width:100%;height:2px;z-index:99999;background:rgba(0,0,0,.02)';
   document.body.appendChild(d); let n = 0; const i = setInterval(() => { d.style.height = (2 + n % 2) + 'px'; if (++n > 30) { clearInterval(i); d.remove(); } }, 100); }, true); return 1; })()""",
 "OPA": """(() => { const s = document.createElement('style'); s.textContent = 'video{opacity:.999!important}'; document.head.appendChild(s); return 1; })()""",
}
WHAT = """(() => { const v = document.querySelector('video'), r = v.getBoundingClientRect(), c = getComputedStyle(v);
  return JSON.stringify({rect: [r.x, r.y, r.width, r.height].map(Math.round), op: c.opacity, vis: c.visibility, frames: v.getVideoPlaybackQuality && v.getVideoPlaybackQuality().totalVideoFrames,
   over: document.elementsFromPoint(innerWidth / 2, innerHeight / 2).map((e) => e.tagName + '.' + String(e.className).slice(0, 24) + ' ' + getComputedStyle(e).backgroundColor + ' ' + getComputedStyle(e).opacity).slice(0, 9)}); })()"""
for _ in range(60):
    if re.search(r"NetworkAgentInfo[^\n]*VALIDATED", shell("dumpsys", "connectivity")): break
    time.sleep(1)
shell("setprop", "log.tag.TubeTV", "DEBUG")
shell("setprop", "log.tag.Tube" + V, "DEBUG")
shell("settings", "put", "secure", "user_setup_complete", "1")
adb("install", "-r", APK)
start()
until(lambda s: s["nodes"] > 150 and s["text"], 90)
time.sleep(3)
for name in ("DPAD_CENTER", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_CENTER"):
    key(name); time.sleep(1.5)
if V in PAGE: print("page:", evaluate(PAGE[V]))
black = total = 0
for i, vid in enumerate(["dQw4w9WgXcQ", "aqz-KE-bpKQ", "dQw4w9WgXcQ", "jNQXAC9IVRw", "dQw4w9WgXcQ", "aqz-KE-bpKQ", "dQw4w9WgXcQ", "dQw4w9WgXcQ"]):
    evaluate("(location.hash = '#/browse?c=UCLA_DiR1FfKNvjuUpBHmylQ', 1)"); time.sleep(4)
    evaluate("(location.hash = '#/watch?v=%s', 1)" % vid)
    s = until(lambda s: s["t"] > 2 and not s["paused"] and "/watch" in s["url"], 25)
    if not s.get("t", -1) > 2: print(i, vid, "did not play", s.get("t"), s.get("text", "")[:60]); continue
    a = light(f"{i}a"); time.sleep(3); b = light(); time.sleep(3); c = light(f"{i}c")
    total += 1; black += c < 5
    line = [a, b, c]
    if c < 5 or i == 0:
        print("   ", evaluate(WHAT))
    if c < 5:
        key("DPAD_UP"); time.sleep(1); line += ["UP", light(f"{i}up")]; time.sleep(8); line += ["later", light(f"{i}later")]
    print(i, vid, s["size"], line, flush=True)
print(f"RESULT {V}: black {black} of {total}")
