# DEV-NOTES — device facts & gotchas (read when touching the related area)

## Device
- Google TV Streamer `kirkwood`, Android 14 (SDK 34), 4 GB RAM (~1.4 GB free with an app open), armeabi-v7a apps.
- ADB over network: `10.0.0.43:5555` (mDNS `_adb._tcp`). ADB: `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`.
- Shell user has groups `input`, `uhid` — but SELinux blocks writing `/dev/input/*`.
- Open ports: 5555 adb, 6466/6467 Android TV Remote v2 (`com.google.android.tv.remote.service`), 8008/8009/8443 Cast.
- Display 1920x1080 @ 320 dpi → layouts are **960x540 dp**. UI language Hebrew → RTL (row index 0 is on the right).

## Home network
- Provision DVR (probably) `10.0.0.14`: RTSP 554 open, `Digest realm="RTSP SERVER"`, no HTTP on 80. PC is `10.0.0.24`.
- Imilab EC5 can't be linked to Google Home (user). go2rtc `xiaomi` source lists EC5 Floodlight
  (`chuangmi.camera.055a02` / `055c02`, cs2) as supported (github.com/AlexxIT/go2rtc/issues/1982); needs cloud for keys, stream is LAN.

## YouTube
- `youtube.com/tv` serves "YouTube on TV" (leanback/kabuki) when the UA is a TV/Cobalt UA.
- Ours (L4, `YouTubeActivity`, `:yt` process): WebView 155 + **Cobalt UA** (Google_ATV_kirkwood). A webOS UA gets
  "sign in to confirm you're not a bot" even as guest — keep Cobalt. Viewport 960x540 @ DPR 2 looks right.
- InnerTube responses arrive by XHR (`responseType ''`) + `JSON.parse` → the `JSON.parse` hook in
  `assets/youtube/tvhome.js` empties `adPlacements`/`adSlots` (verified: raw had 2/3, video starts with no ad).
  Calling `/youtubei/v1/player` ourselves from the page → LOGIN_REQUIRED (needs the app's attestation).
- **Server-side ad wait (v1.0.14 fix):** stripping ads client-side isn't enough — googlevideo then answers the first
  media requests with UMP parts `67` (SNACKBAR_MESSAGE) + `58` and **no media** for ~10 s (replays too), so the video
  started ~12 s after the click behind WebView's grey "play" poster. Fix: `isInlinePlaybackNoAd: true` in the player
  request's `playbackContext.contentPlaybackContext` (as inline previews do) → server schedules no ads, start ~2 s;
  formats/tracking/captions unchanged. The player request goes through **onesie** (`initplayback` on googlevideo,
  not an XHR), so the only hook point is `JSON.stringify` of the request object (`tvhome.js`).
  `getDefaultVideoPoster()` returns 1×1 so any loading shows black, not the grey poster.
- **Many videos are Widevine-DRM'd for TV clients.** The player asks EME for `HW_SECURE_ALL`/`SW_SECURE_DECODE` and
  Cobalt-only MIME params (`enableflushduringseek=true`); WebView supports only `SW_SECURE_CRYPTO` → "This video
  format is not supported". Fix in tvhome.js: retry with plain MIME + SW_SECURE_CRYPTO and report the requested
  config back from `getConfiguration()`. Result: DRM'd videos play at **720p max** (L3); non-DRM get 1080p AV1
  (`c2.mtk.av1.decoder`), 0 dropped frames.
- Keys: BACK → we send ESCAPE (the app's back: closes panels, then "exit"); `window.close` → finish().
  `KEYCODE_MEDIA_PLAY_PAUSE` reaches the page (179). The Streamer remote has **no** play/pause key (kl file).
- Remote YouTube/Netflix buttons (BUTTON_3/BUTTON_4): launcherx `GlobalKeyListener` launches the app from the
  background → **BAL-blocked** whenever TV Home (or any app) is in front. `HomeKeyService` launches them itself.
- `:yt` ~93 MB PSS + renderer ~196 MB RSS while playing. Home → audio stops; reopening resumes playback.
- Debug: `adb shell setprop log.tag.YouTube DEBUG` (then reopen) → page console in logcat + DevTools;
  `python tools/cdp.py "<js>"` evaluates in the page (`--reload "<pre-script>" "<url>" "<js>"` for load-time hooks).
- SmartTube **27.99** is installed (`com.teamsmart.videomanager.tv`, June 2025) — older than the Dec 2025 key compromise
  (bad builds 30.43/30.47; clean builds from 30.56 have a new package). User doesn't want to sign in to it.

## YouTube on the phone (`youtube-phone/`)
- `youtube.com/tv` needs a D-pad, so the phone uses `m.youtube.com` + the phone's own UA without `; wv` / `Version/x`.
- The WebView shows the site dark only if the app theme says `isLightTheme=false`.
- Two WebViews: `browse` (feeds, search, channels, sign-in) and `watch` in `PlayerLayer` (full / mini / bare = only the
  video). `assets/tube.js` runs in both with a role; a link that belongs to the other layer is caught on click (or on
  `pushState`) and sent to the app as `open`. Everything goes over `TubeBridge` (page → app `postMessage`, app → page
  `{"t": ...}`).
- Ads: first page load embeds `ytInitialPlayerResponse` / `ytInitialData` → cleaned by property setters; the rest by the
  `JSON.parse` / `Response.json` hooks, plus `isInlinePlaybackNoAd` as on the TV.
- Background: `PlaybackService` (mediaPlayback FGS + MediaSession + wake lock); `PlayerWebView` never learns that its window
  is hidden; the page sees `visibilityState` = visible and gets timer-driven animation frames while away (the site needs
  them to move to the next video). `navigator.mediaSession` does not exist in WebView, so titles come from `getVideoData()`.
- Picture-in-picture: `setAutoEnterEnabled` (Android 12+), `onUserLeaveHint` before, explicitly on back. Closing it with X = pause.
  `pipFor()` says whose video: the player's, or a Short with sound in `browse` (`PullLayout` scales the page to the Short's box).
  Screens the app opens itself carry `FLAG_ACTIVITY_NO_USER_ACTION`. Blocked in the phone's settings = app-op `PICTURE_IN_PICTURE`.
- The player page is never resized for mini/PiP, only scaled and clipped (`PlayerLayer.place`, `FullscreenFrame`): a small
  viewport made the site rearrange and stop the video.
- Rotation → fullscreen: `requestFullscreen` without a tap is allowed only inside the `screen.orientation` change event. When the
  site's button isn't there yet (or the video is opened sideways) the page puts up a cover and asks for `gesture`; the app
  dispatches a real tap on it (`lendTap`) and that tap allows it. Swiping up on the video goes the same way (`onSwipeUp` → `do fullscreen`);
  a touch on the seek bar belongs to the page only while the controls are up, so a swipe may start at the video's lower edge.
- **Going on from where a video was left:** the place is in the card's data (`startTimeSeconds`, or the red line's `percentDurationWatched` /
  `startPercent` × length), not in the link, and the player layer opens links. `learnPlaces` reads it, `open` sends it along (`at`, and `told` =
  when the card came); the app keeps its own `places` of videos put away here, the later of the two wins (`fromWhereLeft` adds `&t=`).
  From 98% on it starts over. The real history can't be seen from the cloud: the shape of its cards is from the site's code.
- The page reports playback only when something changes, and 0 just before jumping to `&t=` → `opening` / `nowAt` in `MainActivity`.
- Android re-creates the screen on font/wallpaper changes → video + position are in the saved state (same process only).
- WebView also lacks `navigator.share` and voice search → bridged to Android's share sheet / speech dialog.
- YouTube enforces Trusted Types: build injected elements with DOM calls, not `innerHTML`.
- **Touch, not mouse:** after each tap Chromium plays out emulated mouse events (`sourceCapabilities.firesTouchEvents`) that
  never leave. The site took them for a hovering pointer: seek preview stuck over the video, grey frame around cards. `tube.js`
  swallows the hover events everywhere and press events only on the seek bar and cards (search suggestions need `mousedown`),
  rewrites `:hover` rules to `:active`, and answers "no" to hover/fine-pointer media queries. The site seeks on a *tap* only for
  a mouse, so tapping the bar is ours (`seekTo`); dragging it is the site's. Scroll start = `pointercancel` → `tube-scrolling`.
- `load` of `<link>/<style>` is seen by capture listeners on `document`, never on `window`.
- Site controls are on screen exactly while `#player-control-overlay` has `fadein` (~3 s).
- App messages (page → app): `ready, video, skipped{from,category}, state, open{url,comments,at,told}, route{bar,pull}, back, mini, settings, share,
  voice, touch, more, create, inbox{items}, notice{what,id}`; app → page: `segments, dislikes, settings, bare, away, do{c}`.
- **New look (Nov 2026 app design)**, all in `tube.js`: `tube-tabbed` = pages with the tabs row (History and Subs only when signed in; `tube-past` =
  History, which keeps the site's ⋮ menu), `tube-home` = card layout, `tube-topic` =
  Music/Live/Podcasts (the site's channel header hidden), `tube-up` = header and tabs scrolled away. Cards are the site's own
  (`ytm-video-with-context-renderer` or `yt-lockup-view-model`), rearranged by CSS grid + `display: contents`; only `.tube-acts` is ours.
- **Moving without a reload:** the bottom bar comes from the `guide` answer (`pivotBarRenderer`) → `takeBars` adds hidden items for every
  place (`PLACES`), and `go(name)` clicks them. They only navigate: other commands in such an item do nothing.
- **Like / save from a card:** the microphone button's `serviceEndpoint` (topbar data) is a live object: swap its command and click it, and the
  site sends `like/like`, `browse/edit_playlist` itself, with its own sign-in. The page's `fetch` is wrapped only to learn if it worked.
  Without that button: the same request with the headers of the site's last own request (`youtube()`; also bell and account picture).
- The mobile site has no notifications page: bell = `notification/get_unseen_count` + `get_notification_menu`, hidden if refused.
- "Watch in YouTube app" pop-up over Shorts = `showDialogCommand … bkaEnforcementMessageViewModel` in the answer → stripped like an ad.
- Signed-in pages can't be seen from the cloud: fake `ytcfg` `LOGGED_IN`/`ID_TOKEN` and put real cards from search/channels into Home's data.
- Comments / description = `panel-container` children, unknown to the browser's history → page reports `panel{open}`, back sends `closePanel`.
  The site's three-dot menus do push `#bottom-sheet`, so back closes them by itself.
- The small windows (ours and picture-in-picture) are cut out of the page by the video's place. The site moves the video without
  resizing it: `.player-container` loses `sticky-player` when the page gets low (keyboard, sideways: player > 60% of `innerHeight`) and
  then scrolls away until the next scroll event; tall videos get a lower player with a negative `top` inside; an unstarted video sits
  above its player. So: `hold` pins the player (`--tube-top` while `tube-bare`), `watchPlace` reports every move (250 ms).
- The site can mute a video again just after it starts (seen on "next") → `soundOn` repeats until it has run a second with sound.
- Shorts don't play for CI addresses: `smoke.py` puts a drawn stand-in video in the page to check its floating window.
- Dislikes: `returnyoutubedislikeapi.com/votes?videoId=` (gets the video id in the clear; SponsorBlock only a hash prefix).
- Settings the page follows (`Prefs.forPage`) are written into the script (`'__SETTINGS__'`) and sent live when coming back from the settings.
- Own UI (`Ui.kt`): `Row`, `pill`, `Sheet` (bottom panel), `Snack`, `PullLayout`; colours in `values/themes.xml` + `values-night`.
  The gear on the You tab opens `SettingsActivity`; the site's own settings are a row there (`MainActivity.ACTION_PAGE`).
- Mini player = floating window (`PlayerLayer.home()` decides its place): corners, double tap/pinch = size, off a side = pause + tab.
- Tests: `node youtube-phone/tests/tube.test.js` (stand-in page); CI runs `tests/smoke.py pages|playback|app` with the signed APK
  on three emulators (`app` installs the same build as 1.0.1 and updates it for real to the newest release) and publishes only from main. Push to a `claude/tube*` branch = same checks, no release, and small
  screenshots in the log (`@@name@@` base64 lines). Cloud IPs get
  google.com/sorry, or one video and then "confirm you're not a bot" (same with the script off) → such checks print UNVERIFIED.
- Emulators in CI: no network for a while after boot (wait for `VALIDATED`); two `input tap`s in a row are too slow for a double tap
  (start the first in the background); site controls hide after 3 s, so tap and act in one `adb shell` command.
- `adb shell input swipe` with a short duration sends no MOVE events on a busy emulator: use ~2000 ms.
- A new emulator shows Android's "Viewing full screen" notice once, and it takes the first BACK → `immersive_mode_confirmations=confirmed`.
  The site's fullscreen button came ~20 s after the video there; a swipe before it waits 8 s for it.
- Android keeps `requestedOrientation` when it re-creates the screen → reset in `onCreate`.
- Debug: `adb shell setprop log.tag.Tube DEBUG`, reopen → chrome://inspect.

## YouTube for any Android TV (`youtube-tv/`, `com.ohav.tubetv`)
- For other people's TVs. **Nothing here may touch TV Home**: `release.yml` ignores `youtube-tv/**` (every new top-level folder needs
  such a line, or a push to main releases a TV Home update), releases are `ytv-v1.0.N` with `--latest=false`.
- Same idea as TV Home's `YouTubeActivity` + `tvhome.js`, copied, not shared. Sits next to the regular YouTube: no link filters, no
  remote buttons, no accessibility service, so the remote's YouTube key stays with the regular app.
- Formats: a WebView answers "yes" to every codec, so YouTube picks AV1, which cheap chips decode in software (stutter). `Chip.kt` reads
  the hardware decoders and their sizes, `tv.js` refuses the rest in `isTypeSupported` / `decodingInfo`; H.264 is never refused.
- YouTube on TV is laid out in `rem` and sets `<html style="font-size: 75%">` for its window, assuming 100% = 16px. On the Müller TV everything
  was ~1.2× too big (cut at the top and right). A browser text size of 19 gives exactly that picture; Android's `font_scale` 1.2 does **not**
  (only the letters grow; checked on six emulators), so why it is so on that TV is unknown. Also: in an Android WebView `innerWidth`, which the page
  goes by, grows with content that sticks out (`clientWidth` does not) → `fit()` in `tv.js` measures a rem and sets what the page meant in px,
  at most what 80 × 45 rem have room for. `textZoom = 100` keeps the letters in their boxes. The app's panel shows the measures (window, rem → wanted) for a photo.
- **Black video on Android 11 (WebView 90)**: 4 of 10 starts played with sound and no picture until a key was pressed (the same as on the
  Müller TV). The WebView misses that the video wants to be drawn; any change on the page or redraw of the view frees it, for the whole
  video. Tried on the emulator, 5 starts each: page change 0 black, `invalidate()` 0, something over it 0, Up key 0; `opacity` on the video
  still 1 → page change + `invalidate()`. 10, 13, 14 and 16 never showed it. `smoke.py` starts five videos and looks at the screen.
- **Update check**: GitHub's API answers 60 times an hour per address, and a home may share its address with many (403 on the Müller TV) →
  `Updater` reads the tags from `<repo>.git/info/refs?service=git-upload-pack` (no such limit, all tags at once), the API only if that
  fails. The file has to stay named `tube-tv.apk`. TV Home and the phone app still use the API.
- A hidden WebView never reports `onPageCommitVisible` and loses the focus → it is covered by a black view, not hidden.
- Holding Back (0.5 s) or Menu opens the app's panel; a short Back goes to the page as Escape on release. The page asks to exit through
  `window.close`.
- WebView without `DOCUMENT_START_SCRIPT` (83 on Android 10, 90 on 11; 101 on 13 has it): cheap TVs have no store, so it stays old →
  `OldWebView.kt` loads the `/tv` document itself (`shouldInterceptRequest`), puts the script first with the page's own CSP nonce, and
  talks through `addJavascriptInterface`. Below Chrome 80 → a panel that sends to the store.
  Old WebViews run `shouldInterceptRequest` one at a time: a connect that hangs blocked "Try again" → own thread, 20 s, `abort()`.
- A network that leads nowhere gives no error for minutes: 25 s without a page → "No connection" (`WAIT_MS`). While that shows, the app
  asks YouTube every 8 s and opens by itself; the WebView keeps half-open connections, so it can take another round or two.
- CI: TV images refuse adb unless the key exists before the emulator starts; `adb wait-for-device shell` dies when the connection drops
  during boot, so poll. The images have no root and keep their cable: the emulator runs under the group `tvnet`, and iptables cuts that group off
  (HttpURLConnection goes around a dead proxy, so a proxy is no test). A guest's video is sometimes ended by YouTube → tried once more.
- Android 11 closes an app the moment it may install apps: `lastUpdateCheck = 0` before asking, so the next start offers the update again.
- Some CI machines answer 127.0.0.2 for api.github.com → the emulator gets `-dns-server 8.8.8.8`.
- `DEPENDENCY DIED` in `dumpsys activity exit-info`: the WebView holds a font of Play services open, so when they restart (an update; on
  the Android 14 images right after the first start) Android closes the app. Rare on a real TV, impossible on one without Google. The checks
  start over once (`AGAIN`).
- Debug: `adb shell setprop log.tag.TubeTV DEBUG`, reopen → chrome://inspect.

## Testing rules
- **Never use `monkey` to launch apps** — it injects a random event (e.g. MEDIA_PLAY → Spotify starts playing).
  Launch with: `cmd package resolve-activity --brief -c android.intent.category.LEANBACK_LAUNCHER <pkg>` → `am start -n <component>`.
- `adb shell input keyevent` events are injected and **skip accessibility key filters**. To test like a real remote use
  the `hid` tool with a virtual remote: `tools/hid/make.py` (JSON → `/data/local/tmp`, `adb shell hid file.json`).
- Top activity: `dumpsys activity activities | grep -m1 topResumedActivity`.
- Screenshot: `adb exec-out screencap -p > backup/x.png` (backup/ is gitignored); downscale before viewing.
- Local builds: `BUILD_NUMBER=<next CI run number> ./gradlew :app:assembleRelease`, else adb refuses a versionCode downgrade.
  The first build after edits sometimes fails in ~4 s with no message; check for `BUILD SUCCESSFUL` and rerun,
  otherwise the old APK gets installed.
- Git Bash: prefix adb commands with `MSYS_NO_PATHCONV=1`, else `/data/local/tmp/...` is rewritten to a Windows path.
- D-pad tests: `input keyevent DPAD_*` is fine (only Home/Google Home need `tools/hid`). Contact sheets:
  Pillow is in `C:/Users/ohav8/AppData/Local/Programs/Python/Python310/python.exe`.
- `local.properties`: `sdk.dir=C:/Users/ohav8/AppData/Local/Android/Sdk` (forward slashes).

## Home button / stock launcher
- Google TV forces Home to `launcherx` regardless of the Home role (`cmd role get-role-holders android.app.role.HOME` = us).
- launcherx must stay **enabled**: Google Home panel (dreamx smarthome) binds to launcherx coreservices
  (`TrustedNetworkStateService`); disabled → "משהו השתבש". Dashboard also lives in launcherx.
- `pm disable <launcherx>/.home.HomeActivity` (component) is refused for shell.
- `setupwraith` has higher HOME priority than 3rd-party launchers only when launcherx is disabled (left enabled now).
- `HomeKeyService` (accessibility, `flagRequestFilterKeyEvents`): short Home → TV Home, long Home (600 ms) →
  `GLOBAL_ACTION_NOTIFICATIONS` (= Google TV dashboard), bounces launcherx HomeActivity if it appears (boot).
- Remote Google Home button = `KEYCODE_MACRO_1` (HID usage 0x0c0186). launcherx's FGS tries to start
  `OPEN_SMART_HOME` but Android blocks it (BAL) when launcherx home isn't visible → our a11y service starts it
  (a11y services are BAL-exempt); second press = BACK if `rootInActiveWindow` is dreamx.
- `am force-stop com.ohav.tvhome` **clears** `enabled_accessibility_services` → re-run the two `settings put` lines below.
- Accessibility enabled via adb: `settings put secure enabled_accessibility_services com.ohav.tvhome/com.ohav.tvhome.HomeKeyService`
  + `accessibility_enabled 1`. Sideloaded apps hit "restricted settings" in the UI; adb bypasses it. Survives app updates (verified).
- Remote key layout `/system/usr/keylayout/Vendor_18d1_Product_9451.kl`: MACRO_1, BUTTON_3 (YouTube key), BUTTON_4 (Netflix key).

## Launcher UI (Compose)
- On window focus Compose focuses the top-left focusable (the Settings circle) → HomeScreen re-focuses the apps row
  until "settled", then restores the last section on every window focus.
- Key handling is ours: Left/Right inside a section, Up/Down between sections (Top/Widgets/Apps/Content) with
  remembered index. Avoids Compose's geometric search jumping between rows.
- No shadow on translucent glass: the elevation shadow shows *through* the surface as a light bar.
- App icons: adaptive layers rendered at 216px, cropped to the 72/108 visible area. Glyph = foreground if it reads on
  dark (mean luminance > 0.10), else the flat plate behind the logo is keyed out (YouTube/Netflix/Cellcom). Logos are
  trimmed to their bounds and drawn at one optical size. Focus fills the tile with the icon's background colour.
- "Now playing": `MediaListener` (NotificationListenerService) only for `getActiveSessions`; grant with
  `cmd notification allow_listener com.ohav.tvhome/com.ohav.tvhome.media.MediaListener` (install script does it).
  Paused sessions older than 30 min are hidden (Spotify's boot session).
- Weather: Open-Meteo, refreshed on resume when > 30 min old; city from a fixed list (no keyboard).
- Memory: decode wallpaper/artwork as `Bitmap.Config.HARDWARE` (one GPU copy instead of heap + texture):
  home with 2 live cameras 106 MB PSS classic, ~135 MB cinematic (1280px backdrops). Budget 150 MB.
- Cinematic layout reads `lastIndex` while composing → `focusMoves` state forces recomposition on focus moves.
- ImageLoader cache key includes the requested width (thumbnails vs backdrops).

## Clock layout (depth clock + parallax, v1.0.17)
- Layout `Clock` (default; Settings → פריסה cycles Classic → Clock → Cinema). Page 0 = big clock, page 1 = the
  classic layout over it. Focus decides the page (`Section.Hero` → 0, Widgets/Apps/Content → 1, Top keeps it);
  Down from the clock → apps, Up from cameras → clock. Home (from another app) snaps to the clock
  (`homeSnap` = `!hasWindowFocus()` in `onNewIntent`); Back/Home on the home screen scrolls up to it.
- Depth (`DepthScene.kt`): `DepthBack` (photo) → `BigClock` → `DepthFront` (the land) → date/weather line → UI.
  `Wallpapers.decode` bakes them once per photo: the shade (`Shade`) drawn into the photo (opaque → drawn without
  blending), and the land = photo rows from `fgTop` × mask (DST_IN), both copied to HARDWARE bitmaps. So each is one
  plain bitmap draw, no offscreen layers. Page scroll moves them: bg 36dp, clock 96dp, fg 140dp (max: the photo's
  spare height). The fg may only move **up** relative to the bg (it's solid from its skyline down, so it always
  covers the bg's copy of the land); sideways/down offsets would show a double edge.
- Everything behind the apps (depth stack + the apps page's `PanelScrim`) sits in one Box whose layer is
  `Offscreen` while `pageAnim`/`enter` aren't running (one cached full-screen pass per frame) and `Auto` while
  they run (layers draw directly; re-rendering a layer every frame would cost more).
- The clock stays behind the apps on page 1 (alpha 0.6); the apps page carries its own dark gradient (`PanelScrim`).
- Wallpapers: `tools/wallpapers/make.py` + `wallpapers.json` (Wikimedia Featured Pictures). Depth Anything V2 base
  (ONNX, CPU) → land = depth > tau, connected to the bottom edge → colour guided filter on the photo → mask.
  Output: `NN.webp` 1920x1360 (screen + 140dp parallax room) + `NN_fg.webp` (alpha only, from row `fgTop`) + `index.json`.
  `place.py` chooses `zoom/x0/y0`: every digit (all ten overlaid, Oswald 600, 560 px, centre + 20 px at 1080p =
  `ClockFontSize`/`ClockCenterOffset`) at most ~25% hidden, also with the screensaver's land lift (+24 px) and clock
  wander (±16 px); closest to the old placement, mean overlap ~15%. `place.py --check sheet.jpg` measures the built
  assets. Before (v1.0.17) some digits were 80–100% hidden. Mixed-depth scenes (forest in front of a
  far mountain) give inconsistent masks: dropped those.
- Clock fonts: `assets/fonts` (OFL), subset to digits/colon with `pyftsubset`; sized so every font's digits are as tall
  as Oswald's. Drawn with a native `Paint` (shadow layer) inside an offscreen layer: re-rasterised once a minute.
- Measured (2 live cameras): idle 0 frames; Down/Back ×8: 2.5% janky, GPU 9–25 ms during the scroll (bg + clock + fg +
  panel scrim ≈ 3 screens of fill). PSS ~154 MB (GL ~109 MB).
- Slowed-down captures: `settings put global animator_duration_scale 10` (then `settings delete`); `screenrecord`
  drops most frames on this device. `pip install imageio-ffmpeg` gives an ffmpeg for frame extraction.

## Screensaver (DreamService, v1.0.17)
- `screensaver/ClockDream` = system screensaver: `settings put secure screensaver_components
  com.ohav.tvhome/.screensaver.ClockDream` (Google's was `com.google.android.apps.tv.dreamx/.service.Backdrop`, saved in
  prefs and restored when ours is turned off). Starts after `system screen_off_timeout` (was 10 min; ours sets 1 min on
  first run). Device sleeps after `secure sleep_timeout` (20 min). Both need `pm grant ... WRITE_SECURE_SETTINGS` and
  `appops set ... WRITE_SETTINGS allow` (install script).
- `cmd dreams start-dreaming` needs root → test by setting the timeout to 1 min and waiting; or Settings → הצג עכשיו
  (`ScreensaverActivity`, same scene).
- Compose in a DreamService: the service is its own `LifecycleOwner` + `SavedStateRegistryOwner`, set on the
  ComposeView and the decor view. RESUMED from `onDreamingStarted`.
- Drift at 20 fps: sky 0–10dp, clock 0–22dp, land 0–34dp (36 s cycle), clock wanders ±8dp (160 s; photos change every minute, so burn-in is no concern).
  Photo every `screensaverPhotoSeconds` (15 s–5 min, default 60). "Now playing" card (bottom start) from
  `NowPlaying` (media sessions, needs the notification-listener grant), shown only while playing.
- Videos keep the screen on: our YouTube sets `FLAG_KEEP_SCREEN_ON` while a `<video>` plays (`playing` message from
  tvhome.js), cameras always.

## Performance (measured 2026-10-27, `dumpsys gfxinfo` + `framestats` while pressing DPAD)
- GPU (PowerVR) is fill-rate bound: each full-screen translucent pass costs ~5 ms. Wallpaper/backdrop + scrims live in
  one `CompositingStrategy.Offscreen` layer (cached, redrawn only when the picture changes); no window background
  (`setBackgroundDrawable(null)`) and no root background. Check with `setprop debug.hwui.overdraw show` +
  `service call activity 1599295570`; set it back to `false` after.
- Blurred text shadows (`Shadow(blurRadius)`) cost ~3 ms of RenderThread per frame → none; scrims keep text legible.
- TextureView redraws the whole window on every video frame (2 cameras = ~25 redraws/s, 34% CPU idle). Dashboard
  cameras use SurfaceView (punches a hole; rounded clip works because the window around it is opaque). It can't
  fade (alpha < 1 → offscreen layer → no hole) or follow 3D rotation (`tilt = false`). 2 SurfaceViews + full-screen
  camera + grid cycled: no HWC crash.
- `HomeScreen` content is one recompose scope (Box/Column are inline): read focus state only in `derivedStateOf`
  or inside `Isolated { }`; the focused tile's zIndex comes from the tile itself.
- Sideloaded installs are only `verify` (Compose interpreted/JIT): ~2× the janky frames. `baseline-prof.txt`
  (wildcards over our code + Compose/Kotlin) → AGP writes `outputs/apk/release/baselineProfiles/*/app-release.dm`;
  the API 31+ one is released as `tv-home.dm` and the updater adds it to the install session as `base.dm`
  → `speed-profile` at install. Local: `adb install-multiple -r app-release.apk baselineProfiles/<n>/app-release.dm`
  (`<n>` from `output-metadata.json`, minApi 31). Check: `dumpsys package dexopt | grep -A3 "\[com.ohav.tvhome\]"`.
- Restart the app process without `force-stop` (which drops the accessibility service): `am crash <pid>`.
- After the fix (classic layout, 2 cameras): idle 0 frames; D-pad ~6% janky, p99 ~60 ms (was 45–65%, p99 150 ms).
  PSS ~143 MB (odex + background layer).

- Clock layout, 2026-11-09 (v1.0.17 → 1.0.18), D-pad on the apps page: GPU p50 34 ms → ~14 ms. Found by turning
  parts off one at a time: photo layer ~10 ms, land layer ~10 ms, `PanelScrim` ~17 ms (each a full-screen blended
  pass); the cameras made no difference (an earlier "kill :camera → fast" was GPU DVFS noise: the same frames
  measure 12–35 ms depending on the GPU clock, so compare A/B back to back).

- Stage 10 (2026-11-09, v1.0.20): main PSS ~165 MB in front (Graphics ~90 MB, mostly Skia scratch render targets —
  purgeable, cache cap ~100 MB, grows to ~130 MB after hours), ~83 MB behind another app. The process never becomes
  cached (accessibility service) → `onTrimMemory(UI_HIDDEN)` trims what the UI can rebuild.
- **Coroutine gotcha:** `finally { withContext(NonCancellable + Dispatchers.IO) { a() }; b() }` — `b()` never runs: a
  dispatcher-changing `withContext` resumes with prompt cancellation and rethrows. Put `b()` inside the block.
  Check camera bindings: `dumpsys activity services com.ohav.tvhome/.camera.CameraService | grep -o "ConnectionRecord{[0-9a-f]*" | sort -u | wc -l`
  (each record is printed 3×); on the apps page = 3 (2 cards + motion), behind another app = 0.
- A composable lambda called from two call sites (`if (x) { a(); b() } else b()`) is recreated when `x` flips; keep one call site.

## Control center / overlays (stage 6)
- Remote has no spare buttons (keylayout: POWER, ASSIST, D-pad, BACK, HOME, volume/mute, MACRO_1, BUTTON_3 YouTube,
  BUTTON_4 Netflix). Control center = long press Netflix (600 ms, `HomeKeyService`) or the sliders circle on the dashboard.
- Panel = `TYPE_ACCESSIBILITY_OVERLAY` window added by `HomeKeyService` (`control/Overlay.kt`). Focusable → it gets the
  remote's keys; the app below stays resumed (verified: YouTube kept playing under it). `FLAG_DIM_BEHIND` dims the rest.
  A ComposeView outside an activity needs Lifecycle + SavedStateRegistry + ViewModelStore owners on the view tree.
- `hid` long press: hold the report for ~1100 ms (`report` usage, `delay` 1100, `report [0,0]`).
- Panel open ⇔ `dumpsys window | grep mCurrentFocus` shows `Window{… u0 com.ohav.tvhome}` (no activity name).
  `dumpsys window windows` does not print "ACCESSIBILITY_OVERLAY" — don't grep for it.
- Sleep timer: `Handler` delays use uptime → stop while the device sleeps; the timer is cancelled on `ACTION_SCREEN_OFF`.
  Screensaver (dream) is still "interactive" → no SCREEN_OFF, timer keeps running.
- HDMI-CEC: `power_control_mode=broadcast`, `tv_send_standby_on_sleep=1` → device sleep turns the TV off.

## TV provider (Top Shelf)
- Needs `READ_EPG_DATA` (normal) **and** `android.permission.READ_TV_LISTINGS` (runtime on 14; `pm grant`).
- Non-privileged callers: no selection allowed → query all, filter in code. Preview channels exist for YouTube,
  Prime, Spotify, Stremio, SmartTube; Netflix uses Watch Next.

## Spotify Connect gotcha
- Spotify TV app runs a BLE GATT server + DIAL for Spotify Connect; nearby phones on the same account connect and
  can start playback on the Streamer (even with the TV off). Seen 2026-10-24 after a `monkey` test started playback.
- Fix: `am force-stop com.spotify.tv.android` (stays stopped until opened/cast) + user picks "This phone" in Spotify.
- Spotify has `com.spotify.androidtv.bootreceiver.BootReceiver` → starts at every boot and keeps a paused media
  session, so Google Home shows "Spotify" on the Streamer. User declined disabling the receiver (2026-10-26).
- Streamer never fully powers off (networked standby for Cast / Google Home hub); `mWakefulness=Asleep` is normal.

## Audio
- HDMI is a *full-volume* device; `mHdmiCecVolumeControlEnabled=false`; no absolute-volume devices.
  TV volume is changed by the remote's IR. Volume from phone needs HDMI-CEC volume control (untested).

## Stremio (com.stremio.one 1.11.2)
- Ships libmpv + libVLC + Media3 (+libass); has subtitle-delay code (`sub-delay`, `subtitlesDelay`). No external API.

## Cameras (L2)
- DVR `10.0.0.14` = TVT/Provision-ISR (`Server: Apache`, Digest realm "RTSP SERVER"); paths `/chID=N&streamType=main|sub`.
  8 channels; 5/7/8 send black frames (no camera). Main = 960x1080 (1080N), sub = 352x288 (CIF), H.264, no aspect
  info → always display 16:9 (`displayAspect`).
- **8 SurfaceView video layers at once crashed the vendor HWC** (`hwcomposer.mt8696` BlitJob SIGSEGV → soft reboot of
  the whole UI). Multi-video screens must use TextureView. One full-screen SurfaceView is fine.
- MediaTek `c2.mtk.avc.decoder`: ~4 instances, then `NO_MEMORY` → `setEnableDecoderFallback(true)` (software decoder).
  Without valid login every path returns 401, so the format can only be detected after login (`RtspProbe`).
- Card: Media3 RTSP (TCP) in `CameraService` (`:camera` process), rendering into the launcher's SurfaceView Surface
  passed over AIDL. Starts 1.2 s after home shows, stops on `onStop`. Full screen = `CameraActivity` (also `:camera`).
- Settings text fields: `TextRow` (row → field on OK) so D-pad browsing doesn't pop the keyboard; IME shows Latin.

## Smart dashboard (L2b, v1.0.19)
- **Google Home APIs can't run on the Streamer** (tested 2026-11-09, SDK 1.11.1 = `play-services-home[-types]:17.1.0`,
  a Maven-layout zip at `storage.googleapis.com/home_sdk_android/`, not on Google Maven; needs Kotlin ≥ 2.3, metadata 2.4):
  `requestPermissions` → `Home.Permissions.API is not available on this device` (API_UNAVAILABLE) before any OAuth.
  TV GMS 26.44 only ships the hub side (`home.matter.*COMMISSIONING*`, `InteractionApiPersistentService`).
  dreamx `content://com.google.android.libraries.tv.smarthome.core.state.SmartHomeStateContentProvider/smart_home_state`
  returns nothing. → device data must come from the phone (Home APIs work there; needs a Cloud OAuth client, Android
  type, package + SHA-1 `6D:92:54:1A:45:F6:EB:93:29:7E:72:A3:34:ED:63:A5:D6:E7:C8:8A`, consent screen test user).
- Dashboard row is 864dp (960 − 2×48): 2 cameras (160) + all-cameras (117) + now playing (279) + play/pause (52) + gaps
  already fill it, so the Google Home card (225, opens `OPEN_SMART_HOME`) shows only when there is no track.
- DVR exposes only RTSP 554 (80/443/6036/8000/8080/9000/34567/37777… closed): no motion events → `MotionWatch` (`:camera`)
  keeps one RTSP-over-TCP session per channel (sub stream) and sums inter-frame bytes (RTP ts/marker, key frames dropped),
  2 s windows vs a baseline (fast down, slow up); motion = 2.5× and +3 KB/s; ends 12 s after the last hit.
  `MotionDetector.DEBUG = true` logs every window (`logcat -s Motion`).

## Self-update
- Releases `v1.0.<run>`; asset `tv-home.apk`; PackageInstaller session; first adb-installed copy needs a confirm dialog.
- `appops set com.ohav.tvhome REQUEST_INSTALL_PACKAGES allow` (install script).

## Wikimedia
- Requires a descriptive User-Agent with contact (robot policy) or returns 429; only standard thumb sizes (330px…).
