"""Installs tube.apk on a running emulator, opens it and checks it from inside the page.

Fails when the app crashes or the ad script is not running on m.youtube.com. What YouTube itself
serves to a data-centre address (it may ask "are you a robot?") is only printed.
Usage: python tests/smoke.py tube.apk <output dir>      (needs adb, websocket-client)
"""
import json
import subprocess
import sys
import time
import urllib.request

import websocket

APK, OUT = sys.argv[1], sys.argv[2]
APP = "com.ohav.tube"
STATE = """JSON.stringify({url: location.href.slice(0, 120), title: document.title, script: window.__tube === true,
  ua: navigator.userAgent, bridge: !!window.TubeBridge, videos: document.querySelectorAll('a[href^="/watch"]').length,
  adCards: document.querySelectorAll('ad-slot-renderer').length,
  player: (() => { const p = window.ytInitialPlayerResponse; return p ? {status: p.playabilityStatus?.status,
    adPlacements: p.adPlacements, adSlots: p.adSlots, playerAds: p.playerAds} : null; })(),
  adShowing: !!document.querySelector('.ad-showing'), time: document.querySelector('video')?.currentTime})"""


def adb(*args, binary=False):
    return subprocess.run(["adb", *args], capture_output=True, text=not binary, timeout=120).stdout


def state():
    pid = adb("shell", "pidof", APP).strip()
    if not pid:
        return None
    adb("forward", "tcp:9333", f"localabstract:webview_devtools_remote_{pid}")
    pages = json.load(urllib.request.urlopen("http://127.0.0.1:9333/json", timeout=10))
    ws = websocket.create_connection(next(p for p in pages if p["type"] == "page")["webSocketDebuggerUrl"],
                                     suppress_origin=True, timeout=20)
    ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": STATE, "returnByValue": True}}))
    while True:
        msg = json.loads(ws.recv())
        if msg.get("id") == 1:
            ws.close()
            return json.loads(msg["result"]["result"]["value"])


def visit(name, *intent):
    print(adb("shell", "am", "start", "-W", *intent, APP + "/.MainActivity"))
    result = error = None
    for _ in range(12):
        time.sleep(5)
        try:
            result = state()
            if result and result["url"].startswith("https://") and result["title"]:
                break
        except Exception as e:  # page or DevTools socket not up yet
            error = e
    time.sleep(8)
    try:
        result = state() or result
    except Exception as e:
        error = e
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", binary=True))
    print(name, json.dumps(result, indent=1, ensure_ascii=False), error or "")
    return result


adb("shell", "setprop", "log.tag.Tube", "DEBUG")
print(adb("install", "-r", APK))
results = [
    visit("home"),
    visit("watch", "-a", "android.intent.action.VIEW", "-d", "https://youtu.be/dQw4w9WgXcQ"),
]
adb("shell", "am", "start", "-n", APP + "/.SettingsActivity")
time.sleep(4)
with open(f"{OUT}/settings.png", "wb") as f:
    f.write(adb("exec-out", "screencap", "-p", binary=True))

log = adb("logcat", "-d")
with open(f"{OUT}/logcat.txt", "w") as f:
    f.write(log)
crash = [l for l in log.splitlines() if "AndroidRuntime" in l and " E " in l]
if crash:
    sys.exit("app crashed:\n" + "\n".join(crash[:40]))
if not all(results):
    sys.exit("app is not running or its page did not load")
for r in results:
    if r["url"].startswith("https://m.youtube.com") and not (r["script"] and r["bridge"]):
        sys.exit("the ad script is not running on the page")
    p = r["player"]
    if p and (p.get("adPlacements") or p.get("adSlots") or p.get("playerAds")):
        sys.exit("ads were left in the player data")
