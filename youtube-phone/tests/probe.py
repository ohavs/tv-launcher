import base64, json, subprocess, sys, time, urllib.request
import websocket
APP = "com.ohav.tube"
def adb(*a, binary=False): return subprocess.run(["adb", *a], capture_output=True, text=not binary, timeout=120).stdout
def ev(js, gesture=False):
    pid = adb("shell", "pidof", APP).strip()
    adb("forward", "tcp:9333", f"localabstract:webview_devtools_remote_{pid}")
    pages = json.load(urllib.request.urlopen("http://127.0.0.1:9333/json", timeout=10))
    ws = websocket.create_connection(next(p for p in pages if p["type"] == "page")["webSocketDebuggerUrl"], suppress_origin=True, timeout=20)
    ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": js, "returnByValue": True, "awaitPromise": True, "userGesture": gesture}}))
    while True:
        m = json.loads(ws.recv())
        if m.get("id") == 1: ws.close(); return m["result"]["result"].get("value", m["result"])
def shot(name):
    open("s.png", "wb").write(adb("exec-out", "screencap", "-p", binary=True))
    subprocess.run(["convert", "s.png", "-resize", "360x", "-quality", "60", "s.jpg"])
    d = base64.b64encode(open("s.jpg", "rb").read()).decode()
    for i in range(0, len(d), 3000): print(f"@@{name}@@{d[i:i+3000]}")
OUT = """(()=>{const o=[];const w=(e,d)=>{if(d>9)return;for(const k of e.children){const r=k.getBoundingClientRect();if(['SCRIPT','STYLE','SVG','svg'].includes(k.tagName)||!r.width||!r.height||r.y>900)continue;const s=getComputedStyle(k);o.push(' '.repeat(d)+k.tagName.toLowerCase()+(k.id?'#'+k.id:'')+(typeof k.className==='string'&&k.className?'.'+k.className.trim().split(/\\s+/).slice(0,5).join('.'):'')+` ${Math.round(r.x)},${Math.round(r.y)} ${Math.round(r.width)}x${Math.round(r.height)} ${s.position}${s.zIndex!=='auto'?' z'+s.zIndex:''}`);w(k,d+1)}};w(document.body,0);return o.slice(0,170).join('\\n')})()"""
INFO = """JSON.stringify({ms:'mediaSession' in navigator, meta: navigator.mediaSession?.metadata?.title, orient: screen.orientation?.type, mini:[...new Set([...document.querySelectorAll('*')].map(e=>e.tagName.toLowerCase()+'.'+(typeof e.className==='string'?e.className:'')).filter(s=>/mini/i.test(s)))].slice(0,8), unmute:document.querySelector('.ytp-unmute')?.outerHTML.slice(0,200), api: Object.keys(document.querySelector('#movie_player')||{}).filter(k=>/^(next|prev|mute|unMute|play|pause|seek|getVideoData|getPlayerState|toggleFull|setPlaybackQ|isMuted|loadVideo)/.test(k)), data: document.querySelector('#movie_player')?.getVideoData?.(), v:(()=>{const v=document.querySelector('video');return v&&{t:v.currentTime,p:v.paused,m:v.muted,w:v.videoWidth,h:v.videoHeight}})(), fs: !!document.fullscreenElement, html: document.documentElement.className, vp:[innerWidth,innerHeight], nav: performance.getEntriesByType('navigation')[0]?.domContentLoadedEventEnd})"""
adb("shell", "setprop", "log.tag.Tube", "DEBUG"); print(adb("install", "-r", "tube.apk")); adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
t0 = time.time(); adb("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", "https://youtu.be/dQw4w9WgXcQ", APP + "/.MainActivity")
for _ in range(40):
    time.sleep(1)
    try:
        v = ev("(()=>{const v=document.querySelector('video');return v?[v.currentTime,v.readyState,v.muted,location.href.slice(0,60)]:location.href})()"); print(round(time.time() - t0, 1), v)
        if isinstance(v, list) and v[0] > 3: break
    except Exception as e: print("..", e)
print(ev(INFO)); print(ev(OUT)); shot("watch")
print("TOPBAR", ev("document.querySelector('#header-bar')?.outerHTML.replace(/<svg.*?<\\/svg>/gs,'').slice(0,3500)"))
print("LINKS", ev("JSON.stringify([...document.querySelectorAll('a[href]')].slice(0,25).map(a=>a.getAttribute('href').slice(0,60)+' '+a.className.slice(0,60)))"))
adb("shell", "settings", "put", "system", "user_rotation", "1"); time.sleep(4); print("ROT", ev(INFO)); shot("rot")
adb("shell", "settings", "put", "system", "user_rotation", "0"); time.sleep(4); print("ROTBACK", ev(INFO)); shot("rotback")
print("NAV", ev("(()=>{const a=[...document.querySelectorAll('a[href^=\"/watch\"]')].pop(); const h=a&&a.href; a&&a.click(); return h})()", True)); time.sleep(7); print(ev(INFO)); shot("second")
print("BACK", adb("shell", "input", "keyevent", "4")); time.sleep(3); print(ev("location.href"))
print("SEARCH", ev("location.href='https://m.youtube.com/results?search_query=lofi'")); time.sleep(8); print(ev(INFO)); shot("search")
print("CHAN", ev("location.href='https://m.youtube.com/@LofiGirl'")); time.sleep(8); print(ev(OUT)[:2500]); shot("channel")
