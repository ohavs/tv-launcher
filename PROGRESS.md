# PROGRESS

## Now
- Live: **TV Home v1.0.20** on the TV (Google TV Streamer, `10.0.0.43:5555`). Repo https://github.com/ohavs/tv-launcher (public).
- **Next: ROADMAP שלב G** (Google Photos/Drive) → 9 → L3 → phone. Stage P dropped by user (2026-11-09); dashboard motion stays.
- **Tube for TV v1.0.34** (`youtube-tv/`, tags `ytv-v…`): for other people's Android TVs, separate from TV Home.
- L4 confirmed by user (2026-11-07): signed in, no ads in the account.
- TV is set to: layout **Clock**, font Oswald, **our screensaver after 1 min**, photo every 1 min, cameras primary = channel 2.

## Last session (2026-12-28) — Tube on the phone: swipe up, going on, History tab
- User: hard to swipe a video up into fullscreen, always has to press the button; a video opened from the history starts over although its
  red line is right; wants History among the tabs, right after Home.
- Swipe up on the video (a short one is enough, also from its lower edge) → fills the screen, sideways. Swiping down there leaves it.
- A video already begun goes on from where it was left, from any card, not only in the history. Cause: the place is in the card's data,
  the app opened only its link. The app also remembers what was put away since the card was loaded.
- History tab after Home (signed in only); it keeps the site's ⋮ menu.
- Also fixed: a screen re-created during fullscreen stayed sideways.
- Released **yt-v1.0.41** (CI #41).
- User to confirm on the phone (needs the account): the History page itself, and that its videos go on from the red line.
- Leftover: remote branches `claude/tube-swipe` (merged) and `claude/tube-swipe-probe` (experiment, never merge).

## Session before (2026-12-25) — Tube for TV on the Müller: cut picture, black videos
- User installed 1.0.20 there; it works, signed in. Two faults:
  1. The page was ~1.2× too big, cut at the top and right (photos). By the user it "sorted itself out" before any update; the cause on that TV
     is not known. The app now measures the page and makes it fit.
  2. Every video started black until Up was pressed. Reproduced on Android 11 (WebView 90): 4 of 10 starts; with the fix 0 of 39.
- Holding Back now also shows the TV's Android / WebView versions and measures, for a photo when something is off.
- Released **ytv-v1.0.28** (CI #28; one emulator run a second time: the update offer came over the menu in the test, test fixed).
  TV Home: nothing changed, `releases/latest` still v1.0.20.
- Updating from inside the app failed there: "GitHub 403" (GitHub's API answers one address 60 times an hour, and that home shares its address).
  Released **ytv-v1.0.34** (CI #34): finds updates by the repo's Git tags, no such limit. The version on the Müller (1.0.20) still has the old
  check → one more install from USB. TV Home and the phone app have the same weakness, not changed.
- User to confirm on the Müller after installing 1.0.34: videos start with a picture, nothing cut, "Check for updates" answers.
- User asked about Xiaomi streamers (should work, Android 8+; not tried) and about personal data in the app (none; the repo is public and its
  notes hold home addresses). Offered: a repo of its own for Tube. No answer yet.
- Leftover: remote branch `claude/ytv-black` (experiment, never merge); deleting from the cloud session gives 403.

## Session before (2026-12-24, evening) — Tube for TV: a YouTube app of its own
- User wants the TV's YouTube on another TV (Müller, cheap, from the last year, Android without Google by its look: own launcher, APP STORE
  and mouse keys). **Hard condition: nothing at all changes on the user's own TV**, and the regular YouTube there is not replaced.
- Built `youtube-tv/` (`com.ohav.tubetv`): own icon (YouTube's colours reversed), no ads, sponsor skipping, menu on holding Back / Menu,
  "בדוק עדכונים", only formats the TV's chip decodes, works with an old WebView (no store there), "no connection" screen.
- Released **ytv-v1.0.20** (CI #20; the same number as TV Home by chance). TV Home: no change under `app/`, no build, `releases/latest`
  still v1.0.20. Fixed after 1.0.11: updating on Android 11, "Try again" with an old WebView, opening by itself when the internet is back.
- Checked on emulators: Android 10, 11, 13, 14, 16 and Google TV 14, a real update from inside the app too.

## Session before (2026-12-24) — Tube: cut picture in the small windows
- User (screenshot): the floating window showed the video cut at the top and black below; the mini player inside the app too; it came
  right by itself after going in and out.
- Cause: the site moves its player without resizing it, and the app cut the page at the old place. Reproduced on a stand-in page; what
  set it off on the phone is not known. Now the page holds the player and reports every move; tall videos are no longer cut either.
- Released **yt-v1.0.33** (CI #33; the update check was run a second time: its tap on Android's installer got lost, the check now repeats it).
- User to confirm on the phone: small windows after scrolling, turning the phone, typing a comment.
- No answer yet: which of the ideas below to build.

## Session before (2026-12-22, night) — Tube: YouTube's new design + features
- User: no ads, works well → "exactly like YouTube's new design" and more features. Chosen: the official Nov 2026 look; dislikes + more
  skips; floating window whenever something plays; hide Shorts with two separate switches (tab / among the videos); ideas, "think big".
- Done: tabs row (Home, Subs, Music, Live, Podcasts, More), icons-only bottom bar with +, Home cards with like / comments / save,
  round duration badges, ▷ counts, bell with a native list, account picture on You. Settings: Shorts ×2, kinds of skips, dislikes.
- Floating window: also for Shorts, also on back; the settings row says when the phone blocks it.
- Default skips: sponsor, self-promotion, reminders, intro, outro, non-music; off: previews, tangents.
- Not selected by the user: playback gestures, notifications about new videos. Advised against: downloads, casting.
- Back closes open comments / description first; a video that stops on the player's error screen is loaded once more.
- Ideas offered, nothing chosen yet: carry on a video on the TV (TV Home) from the same second and back; AI summary / ask the video
  (needs an API key); honest titles and thumbnails (DeArrow); own feed rules (words, channels, watched); Shorts limit, bedtime;
  speed / quality per channel, volume levelling; audio only + sleep timer; two subtitles at once; search in transcripts;
  "continue watching" widget; car mode.
- Released **yt-v1.0.32** (CI #32 green; `releases/latest` still v1.0.20). Not checked in CI: moving on to the next video and its sound
  (YouTube refuses a second video there), and a real Short (a drawn stand-in was used for its floating window).
- Only the user can check (needs the account): cards on the real Home, like/save from a card, bell, account picture, Subs tab,
  next video with sound, a Short's floating window.
- Leftover: remote branch `claude/tube-design` (merged) can't be deleted from the cloud session (403).

## Session before (2026-12-22, evening) — Tube: touch and the app's look
- User (from the phone): tapping the seek bar left a preview stuck and didn't seek; grey frames around cards while scrolling;
  no ads so far ("ללא פרסומות") → make everything look exactly like the app, touch instead of mouse, incl. settings and updates.
- Cause: the browser's emulated mouse after each tap (reproduced on the emulator). Fixed in `tube.js`; tapping the bar now seeks.
- Look: floating mini player (corners, resize, push off a side, X), corner arrow on the video, full-screen search list, back
  arrow on pages below the tabs, two-line titles, settings screen and bottom panels as in the app, update panel with progress
  (asks for the install permission and goes on by itself), "no connection" screen, "sponsor skipped · undo" notice.
- Sideways = fullscreen also when the player wasn't ready yet or the video was opened with the phone on its side.
- The gear on the You tab opens our settings; the site's own are the row "הגדרות YouTube" there.
- CI now has a third emulator (`app`): a real update from 1.0.1 to the newest release.
- Released **yt-v1.0.22** (CI #22, all checks green; same signing key; TV Home's `releases/latest` still v1.0.20). Installed
  version on the user's phone shows the old update dialog once; from 1.0.22 on, the new panel.
- Only the user can check on the phone: seek bar and scrolling there, sign-in pages, next video, the account's own feed.
- Leftover: remote branch `claude/tube-probe` (temporary test code, never merge) — deleting it from the cloud session gives 403.

## Session before (2026-12-22) — YouTube app for the phone (`youtube-phone/`)
- User: wants on the phone what L4 gives on the TV — own app, no third-party apps (rejected Morphe/microG), own account.
- Built "Tube" (`com.ohav.tube`): separate Gradle project, workflow `youtube-phone.yml`, releases `yt-v1.0.N` with
  `--latest=false` (TV Home's updater reads `releases/latest`). Same signing secrets. TV app untouched.
- Then (user: "add background play and a floating window, make it identical to the mobile app"; no root, no microG): two layers
  like the app (browse + player), drag-down mini player, picture-in-picture, background/screen-off play with lock-screen
  controls, rotate → fullscreen, sound from the start, dark mode, pull to refresh, Android share sheet, voice search.
- Settings (SponsorBlock, what happens on leaving the app, "בדוק עדכונים") = sliders icon on the You tab, or long-press the icon.
- Checked on CI emulators (Android 16) with a real video: all of the above except voice search, share and pull to refresh.
- Can't match the YouTube app: downloads, Cast, push notifications, Shorts camera/live, home-screen widgets.
- Open, only the user can check on the phone: sign-in, ads with their account, moving on to the next video (YouTube refuses
  a second video to CI addresses), also with the screen off.

## Session before (2026-11-09, night) — stage 10 polish/perf
- User: dropped parking/cars (P); keeps motion → camera jumps first ("useful"). Asked about phone alerts → advised an
  always-on box + Frigate, not the TV (sleeps when off, weak CPU) — user dropped the idea.
- Measured on TV: apps row + clock↔apps transition at 60 fps, idle 0 frames. Found a camera binding leak (every motion /
  screensaver swap left a binding: `withContext(NonCancellable + IO)` rethrows on return, `close()` after it never ran)
  → `:camera` pinned at adj 100 forever. Fixed; background: main 112 → 83 MB, `:camera` cached (adj 905).
- Thumbnails trimmed to ~4 MB on UI_HIDDEN; camera cards no longer reconnect when "now playing first" flips.

## Session before (2026-11-09, evening) — L2b smart dashboard
- Google Home APIs don't work on the Streamer (`Home.Permissions.API is not available`) → devices only via phone (stage 3).
  Fallback (user's choice): Google Home card opens the built-in panel; shown when no track (no room).
- Context order: camera with motion → first slot + "תנועה" badge (cards keyed by channel); playing track → first.
- Motion = inter-frame bytes of sub streams (`MotionWatch`, no decoding, ~3% of a core for 8 channels). Verified on TV:
  hits on street cams 2/4 matched passing cars, no false hits on other channels. Toggle in Settings → cameras.
- Released v1.0.19 (CI #19); installed the release APK + .dm on the TV; "בדוק עדכונים" = up to date; settings row seen.
  Camera swap verified: a camera that only moves keeps streaming. Not seen: "now playing first" with real playback.

## Session before (2026-11-09) — performance + screensaver upgrade (stage 6d)
- User: Down from the big clock felt laggy ("performance first, always"); land hid too much of the clock;
  parallax too slow (home transition + screensaver); screensaver: "now playing" from Spotify + photo interval setting.
- User choices: now playing = what plays on the TV (MediaSession, no Spotify login); per-digit cap ~25%; both parallaxes faster.
- Found (part-by-part A/B on the TV): apps page = photo layer + land layer + panel shade, each a full-screen blended pass →
  GPU 34 ms/frame. Cameras were *not* the cause (earlier hint was GPU-clock noise). Fixed: baked bitmaps + one cached
  layer while the page rests → ~14 ms (60 fps). Transition spring 110 → 300, shifts 36/96/140dp.
- Wallpapers: `tools/wallpapers/place.py` re-placed every photo (cap 25% per digit incl. screensaver motion);
  4 dropped (Flatirons, Lake Mystery, Passo Pordoi, Watzmann) → 13 photos. Before: up to 100% of a digit hidden.
- Screensaver: now-playing card (only while playing), photo every 15 s–5 min (default 1 min), 36 s drift, 20 fps (GPU 8 ms).
- Verified on TV: frame stats, clock/apps pages, screensaver started by itself with the card (test build showing a
  paused track). Not seen: the card with real playback (didn't start music on the TV).

## Session before (2026-11-07, evening) — depth clock + screensaver (stage 6c)
- Built depth wallpapers (Depth Anything V2 masks), `DepthScene.kt`, `ClockDream` (DreamService), font choice, screensaver settings.

## Session before (2026-11-07, later) — big clock + parallax (design, before L2b)
- User choices: Home opens on a full-screen clock; thin & huge; the clock shrinks into the header when scrolling to apps.
- New layout `Clock` (default; Classic/Cinema kept). Photo slides up a little (parallax) while the page scrolls.

## Session before (2026-11-07) — stage 6 (TV part)
- User choices: control center opens by long-press Netflix + dashboard button; sleep timer = full off (CEC);
  panel has now-playing, quick switches, cameras; YouTube/Netflix buttons remappable (short press).
- Built `control/` (Overlay, ControlCenter, SleepTimer), wallpaper interval, quiet mode, remote-button mapping in Settings.
- Verified on TV: panel over home and over a playing video (video keeps playing), pause/−10 s, next wallpaper,
  Netflix short/long press, Home closes it, 15-min sleep timer → device slept (`mLastSleepReason=accessibility`).
  Not seen on screen: the 1-minute notice (my check missed it). Details: DEV-NOTES "Control center".
- User: control center design + features will be revisited later.

## Done
- Debloat: 11 system packages + iQIYI/Disney+/Apple TV disabled (`debloat.txt`, `pm disable-user`); Projectivy + Surfshark uninstalled on request.
- TV Home (`com.ohav.tvhome`, Kotlin/Compose): dashboard + apps row + content row (v1.0.7), all-apps grid,
  long-press menu (move/hide/info), rotating wallpapers (12 bundled photos, 5 min), Home Settings (updates,
  Home-button service, appearance, weather city, hidden apps, credits), self-update from GitHub Releases.
- Home button + remote Google Home button handled by `HomeKeyService` (accessibility); stock launcher stays enabled.
- Scripts: `install-launcher.cmd`, `launcher-stock.cmd`, `restore-all.cmd`. Test tools: `tools/hid/`.

## Secrets (GitHub Actions) — names only
- KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD.
- Local keystore `C:\Users\ohav8\.android-keys\tv-launcher.jks` + `keystore.properties` (repo root, gitignored). Same key forever.

## Earlier (2026-10-27, late) — YouTube start delay
- User: video click → grey screen with a black play icon, video starts later ("plays the ad behind an image").
- Found: server-side ad enforcement (googlevideo holds media ~10 s when ads were stripped) + WebView default poster.
  Fixed (v1.0.14): `isInlinePlaybackNoAd` on the player request → no ads scheduled, start ~2 s; black instead of poster.

## Session before (2026-10-28) — L4 ad-free YouTube
- Order changed by user: L4 → L3 → phone. L4 choices: remote button → ours, SponsorBlock auto-skip, keep Shorts,
  replace the official tile.
- Built `youtube/YouTubeActivity` (WebView, `:yt`), `assets/youtube/tvhome.js` (ads, DRM fix, SponsorBlock, exit),
  `SponsorBlock.kt` (hash-prefix API), settings section, tile/content/remote redirect, `tools/cdp.py`.
- Found: TV client DRM'd streams (fixed, 720p cap), YouTube/Netflix remote buttons were BAL-blocked (fixed). DEV-NOTES "YouTube".

## Earlier (2026-10-27, night) — performance
- User: "much laggier". Measured: GPU-bound frames (~5 full-screen passes, 34 ms), cameras' TextureViews redrawing
  the window ~25×/s, whole-screen recomposition per key, and sideloaded APK running uncompiled.
- Fixed (v1.0.11): cached background layer, SurfaceView cameras (kept both — no UI cost now), scoped recomposition,
  debounced content row, no text blur shadows, baseline profile + `tv-home.dm` installed by the updater.
  Result: D-pad janky frames ~45–65% → ~6%, p99 150 → ~60 ms, idle 0 frames. Details: DEV-NOTES "Performance".

## Earlier (2026-10-27, evening)
- L2 done: DVR cameras (8 ch). Dashboard: 2 live cameras + all-cameras grid + now playing; Google Home card hidden.
- New: round tile style (replaced icons/mono), cinematic layout (backdrop of focused app + centred carousel),
  Beit She'an weather. Memory fix (HARDWARE bitmaps). Found vendor HWC crash with many SurfaceViews (DEV-NOTES).

## Earlier (2026-10-27)
- Launcher redesign (Plume-inspired): dashboard (clock/date/weather, now playing, smart home), glass app row with
  brand-colour focus, content row, all-apps grid, entrance + zoom-launch animations, appearance settings.
- Researched: Brave can't show youtube.com/tv (no UA override) → own WebView wrapper planned (L4); Imilab not in
  Google Home → go2rtc (L3); DVR RTSP found at 10.0.0.14 (L2, needs user/password typed by the user).

## Earlier (2026-10-24)
- Google Home remote button fixed (v1.0.5). Wrote `docs/ROADMAP.md` + `docs/DEV-NOTES.md`.
- Lesson: `monkey` started Spotify (random media key) — never use it (see DEV-NOTES).
- 2026-10-26: Spotify auto-play/"connected" investigated — Spotify Connect + its boot receiver, not TV Home. No change (user declined).
