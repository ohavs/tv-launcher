package com.ohav.tube

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * YouTube's mobile site (m.youtube.com) arranged like the YouTube app: one WebView browses (home, Shorts, search,
 * channels, sign-in), a second one in [PlayerLayer] is the watch page, so a video keeps playing in the mini player,
 * in picture-in-picture or in the background. assets/tube.js runs in both: it strips ads from the page's data.
 * The Google session is ordinary site cookies in this app's private storage; nothing here reads the password or them.
 */
class MainActivity : ComponentActivity() {
    private enum class Role { BROWSE, WATCH }

    private lateinit var root: FrameLayout
    private lateinit var pull: PullLayout
    private lateinit var browse: WebView
    private lateinit var player: PlayerLayer
    private var watch: PlayerWebView? = null
    private lateinit var error: View
    private lateinit var errorTitle: TextView
    private lateinit var errorText: TextView
    private lateinit var errorRetry: TextView
    /** The video whose page did not load; null when it was the browsed page. */
    private var failedVideo: String? = null
    private lateinit var prefs: Prefs
    private val pages = HashMap<Role, JavaScriptReplyProxy>()
    private var now: NowPlaying? = null
    /** When [now] was reported: the page speaks up only when something changes. */
    private var nowAt = 0L
    /** The video asked for, until the page plays it from the asked place (it reports 0 just before jumping there). */
    private var opening: String? = null
    private var openedAt = 0L
    private var pageScrolls = false
    private var browsePlaying = false
    /** Shape of the browsed page's video that goes along when the app is left (a Short); null when there is none. */
    private var browseVideo: Rational? = null
    /** Whose video the picture-in-picture window shows. */
    private var pipOf: Role? = null
    /** Pages with a panel (comments, description) open over them: back closes that first. */
    private val panels = HashSet<Role>()
    /** The video whose comments were asked for along with it. */
    private var commentsFor: String? = null
    private val scripts = HashMap<Role, ScriptHandler>()
    /** What the pages were last told of the settings. */
    private var told = ""
    /** When the video was last swiped up, to fill the screen. */
    private var swipedUpAt = -SWIPE_LIMIT_MS
    /** Paused by pushing the small window off the side. */
    private var pausedAside = false
    private var night = 0
    private var themeChanged = false
    private var signingIn = false
    private var coverJob: Job? = null
    /** The video whose still covers the page. */
    private var coveredId: String? = null
    private var fullscreen: FullscreenFrame? = null
    private var fullscreenDone: WebChromeClient.CustomViewCallback? = null
    private var fullscreenByRotation = false

    private val speak = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return@registerForActivityResult
        browse.loadUrl(Uri.parse(Links.HOME + "results").buildUpon().appendQueryParameter("search_query", words).build().toString())
    }
    private var filesWanted: ValueCallback<Array<Uri>>? = null
    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        filesWanted?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
        filesWanted = null
    }

    private val pickUpload = registerForActivityResult(ActivityResultContracts.GetContent()) { video ->
        val send = Intent(Intent.ACTION_SEND).setType("video/*").setPackage(YOUTUBE_APP).putExtra(Intent.EXTRA_STREAM, video ?: return@registerForActivityResult)
        runCatching { startActivity(send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { outside(UPLOAD_PAGE) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        told = prefs.forPage().toString()
        night = night()
        // Re-created while a video filled the screen: Android would keep the new screen sideways for good.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        // Dev switch, adb only: `setprop log.tag.Tube DEBUG` → chrome://inspect.
        if (Log.isLoggable(TAG, Log.DEBUG)) WebView.setWebContentsDebuggingEnabled(true)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            Toast.makeText(this, R.string.old_webview, Toast.LENGTH_LONG).show()
        }

        root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.page)) }
        pull = PullLayout(this).apply {
            setColorSchemeColors(getColor(R.color.text))
            setProgressBackgroundColorSchemeColor(getColor(R.color.mini))
            setOnRefreshListener { browse.reload() }
            setOnChildScrollUpCallback { _, _ -> browse.scrollY > 0 || pageScrolls }
        }
        error = errorScreen().apply { visibility = View.GONE }
        player = PlayerLayer(this, playerListener)
        root.addView(pull, FrameLayout.LayoutParams(-1, -1))
        root.addView(error, FrameLayout.LayoutParams(-1, -1))
        root.addView(player, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        val link = Links.fromIntent(intent)?.takeIf { savedInstanceState == null }
        openBrowse(link?.takeUnless(Links::isWatch) ?: savedInstanceState?.getString(STATE_URL) ?: Links.HOME)
        if (link != null && Links.isWatch(link)) openVideo(link)
        // Android re-created the screen (font size, wallpaper colours...): carry on with the video. Not after the app
        // was closed by the system: a video starting by itself hours later would only surprise.
        savedInstanceState?.getString(STATE_VIDEO)?.takeIf { sameProcess }?.let {
            openVideo(it)
            if (savedInstanceState.getBoolean(STATE_MINI)) player.minimize()
        }
        sameProcess = true

        Playback.control = ::control
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val page = watch
                when {
                    fullscreen != null -> leaveFullscreen()
                    player.mode == PlayerLayer.Mode.FULL && closePanel(Role.WATCH) -> Unit
                    player.mode == PlayerLayer.Mode.FULL -> if (page != null && page.canGoBack()) page.goBack() else player.minimize()
                    closePanel(Role.BROWSE) -> Unit
                    browse.canGoBack() -> browse.goBack()
                    // The system opens the small window by itself only for the home gesture.
                    pipFor() == null || !runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false) -> moveTaskToBack(true)
                }
            }
        })
        if (savedInstanceState == null) checkForUpdate()
    }

    private fun errorScreen() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true // nothing behind it can be tapped
        setBackgroundColor(getColor(R.color.page))
        setPadding(dp(32), dp(32), dp(32), dp(32))
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_offline)
            imageTintList = ColorStateList.valueOf(getColor(R.color.text_dim))
        }, LinearLayout.LayoutParams(dp(96), dp(96)))
        fun line(size: Float, color: Int, bold: Boolean, top: Int) = label(null, size, color, bold).also {
            it.textAlignment = View.TEXT_ALIGNMENT_CENTER
            addView(it, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(top) })
        }
        errorTitle = line(20f, R.color.text, bold = true, top = 16)
        errorText = line(14f, R.color.text_dim, bold = false, top = 8)
        errorRetry = pill(R.string.retry, filled = true) {
            error.visibility = View.GONE
            failedVideo?.let(::openVideo) ?: browse.reload()
        }
        addView(errorRetry, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(24) })
    }

    // ---- the two pages ---------------------------------------------------------------------------

    private fun openBrowse(url: String) {
        browse = WebView(this)
        setUp(browse, Role.BROWSE)
        pull.addView(browse, FrameLayout.LayoutParams(-1, -1))
        browse.loadUrl(url)
    }

    /** Opens a watch link in the player layer, above whatever is being browsed. */
    private fun openVideo(url: String) {
        val id = Uri.parse(url).getQueryParameter("v")
        if (watch != null && id != null && id == now?.id && player.mode != PlayerLayer.Mode.HIDDEN) {
            player.expand()
            showComments(id)
            return
        }
        val page = watch ?: PlayerWebView(this).also {
            setUp(it, Role.WATCH)
            player.attach(it)
            watch = it
        }
        rememberPlace()
        page.onResume()
        page.forgetHistory = true
        now = null
        pausedAside = false
        opening = url
        openedAt = SystemClock.elapsedRealtime()
        coverUntilPlaying(id)
        page.loadUrl(url)
        player.expand()
    }

    private fun coverUntilPlaying(id: String?) {
        coverJob?.cancel()
        coveredId = id
        player.showCover(null)
        coverJob = lifecycleScope.launch {
            if (id != null) Thumbnails.load(id)?.let { player.showCover(it) }
            delay(COVER_LIMIT_MS)
            player.hideCover()
        }
    }

    private fun uncover() {
        coverJob?.cancel()
        player.hideCover()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUp(web: WebView, role: Role) {
        web.setBackgroundColor(getColor(R.color.page))
        web.isHapticFeedbackEnabled = role == Role.WATCH
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = browserUserAgent(WebSettings.getDefaultUserAgent(this@MainActivity))
        }
        web.webChromeClient = Chrome()
        web.webViewClient = Client(role)
        // Google renews the YouTube session from an accounts.google.com frame.
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(web, "TubeBridge", ORIGINS) { _, message, _, isMainFrame, reply ->
                if (isMainFrame) onMessage(role, message.data ?: return@addWebMessageListener, reply)
            }
        }
        inject(web, role)
    }

    private fun inject(web: WebView, role: Role) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val script = assets.open("tube.js").bufferedReader().use { it.readText() }
            .replace("'__ROLE__'", "'${role.name.lowercase()}'").replace("'__SETTINGS__'", told)
        scripts.remove(role)?.remove()
        scripts[role] = WebViewCompat.addDocumentStartJavaScript(web, script, ORIGINS)
    }

    /** Back from the settings screen: the open pages follow at once, the next ones start with the new settings. */
    private fun followSettings() {
        val settings = prefs.forPage()
        if (settings.toString() == told) return
        told = settings.toString()
        inject(browse, Role.BROWSE)
        watch?.let { inject(it, Role.WATCH) }
        for (role in Role.entries) send(role, JSONObject().put("t", "settings").put("values", settings))
    }

    private fun send(role: Role, message: JSONObject) {
        runCatching { pages[role]?.postMessage(message.toString()) }
    }

    private fun onMessage(role: Role, data: String, reply: JavaScriptReplyProxy) {
        pages[role] = reply
        val m = runCatching { JSONObject(data) }.getOrNull() ?: return
        when (m.optString("t")) {
            "ready" -> {
                panels.remove(role)
                if (role == Role.WATCH) tellMode() else { browsePlaying = false; browseVideo = null; keepScreenOn(); updatePictureInPicture() }
            }
            "panel" -> if (m.optBoolean("open")) panels.add(role) else panels.remove(role)
            "video" -> if (role == Role.WATCH) {
                val id = m.optString("id")
                // Moving to another video inside the page: the site goes blank for a moment, the app shows the next still.
                if (id != coveredId && Links.isVideoId(id)) coverUntilPlaying(id)
                loadSegments(id, reply)
                loadDislikes(id, reply)
                showComments(id)
            }
            "skipped" -> if (role == Role.WATCH && !isInPictureInPictureMode) {
                val from = (m.optDouble("from", 0.0) * 1000).toLong()
                val above = if (player.mode == PlayerLayer.Mode.MINI) player.barHeight else 0
                Snack.show(root, above, SponsorBlock.category(m.optString("category")).done, R.string.undo) { control("seek", from) }
            }
            "state" -> if (role == Role.WATCH) NowPlaying.parse(m)?.let(::onPlayback) else {
                browsePlaying = m.optBoolean("on")
                val w = m.optInt("w")
                val h = m.optInt("h")
                browseVideo = if (m.optBoolean("float") && w > 0 && h > 0) shape(w, h) else null
                m.optJSONArray("box")?.let { box ->
                    val (l, t, r, b) = (0..3).map { (box.optDouble(it) * resources.displayMetrics.density).toFloat() }
                    pull.video.set(l, t, r, b)
                    if (isInPictureInPictureMode) pull.requestLayout()
                }
                keepScreenOn()
                updatePictureInPicture()
                // A Short with sound takes over from the mini player.
                if (m.optBoolean("sound") && now?.playing == true) control("pause", 0)
            }
            // A video link in the browsed page, or a channel/search link in the watch page.
            "open" -> {
                val url = Links.internal(m.optString("url")) ?: return
                commentsFor = Uri.parse(url).getQueryParameter("v")?.takeIf { m.optBoolean("comments") }
                if (Links.isWatch(url)) openVideo(fromWhereLeft(url, m)) else { leaveFullscreen(); player.minimize(); browse.loadUrl(url) }
            }
            "route" -> if (role == Role.BROWSE) {
                player.barHeight = (m.optInt("bar") * resources.displayMetrics.density).toInt()
                pull.isEnabled = m.optBoolean("pull")
            }
            "back" -> if (role == Role.BROWSE) { if (browse.canGoBack()) browse.goBack() else browse.loadUrl(Links.HOME) }
            "gesture" -> if (role == Role.WATCH && fullscreen == null && player.mode == PlayerLayer.Mode.FULL &&
                (landscape() || SystemClock.elapsedRealtime() - swipedUpAt < SWIPE_LIMIT_MS)) lendTap()
            "mini" -> if (role == Role.WATCH) { leaveFullscreen(); player.minimize() }
            "settings" -> startInside(Intent(this, SettingsActivity::class.java))
            "more" -> if (role == Role.BROWSE) Menus.more(this, ::go)
            "create" -> if (role == Role.BROWSE) Menus.create(this, ::upload) { outside(STUDIO_PAGE) }
            "inbox" -> if (role == Role.BROWSE) Menus.inbox(this, m.optJSONArray("items") ?: JSONArray()) { url ->
                Links.internal(url)?.let { if (Links.isWatch(it)) openVideo(it) else browse.loadUrl(it) }
            }
            "notice" -> if (role == Role.BROWSE) notice(m.optString("what"), m.optString("id"))
            "share" -> {
                val text = m.optString("text").takeIf(String::isNotBlank) ?: return
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, m.optString("title"))
                startInside(Intent.createChooser(send, null))
            }
            "voice" -> runCatching {
                speak.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))
            }
            "touch" -> if (role == Role.BROWSE) pageScrolls = m.optBoolean("scrolls") else if (m.optBoolean("bar")) player.leaveTouchToPage()
        }
    }

    /** A screen of this app, or one that returns to it: not "leaving", so no small window (Android 11 and older ask). */
    private fun startInside(intent: Intent) = startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))

    private fun outside(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
    }

    /** To a place of tube.js's, by the site itself: the page is not loaded anew. */
    private fun go(place: String) = send(Role.BROWSE, JSONObject().put("t", "do").put("c", "go").put("to", place))

    /** The mobile site has no uploads: the YouTube app takes the video when there is one, else YouTube Studio's page. */
    private fun upload() {
        val app = runCatching { packageManager.getApplicationInfo(YOUTUBE_APP, 0).enabled }.getOrDefault(false)
        if (!app || runCatching { pickUpload.launch("video/*") }.isFailure) outside(UPLOAD_PAGE)
    }

    private fun notice(what: String, id: String) {
        val above = player.barHeight
        when (what) {
            "saved" -> Snack.show(root, above, R.string.saved, R.string.undo) {
                send(Role.BROWSE, JSONObject().put("t", "do").put("c", "unsave").put("id", id))
            }
            "unsaved" -> Snack.show(root, above, R.string.unsaved)
            "signin" -> Snack.show(root, above, R.string.sign_in_first, R.string.sign_in) { go("you") }
            else -> Snack.show(root, above, R.string.action_failed)
        }
    }

    /** Once per panel: should the page not manage to close it, the next back does what it always does. */
    private fun closePanel(role: Role): Boolean {
        if (!panels.remove(role)) return false
        send(role, JSONObject().put("t", "do").put("c", "closePanel"))
        return true
    }

    private fun showComments(id: String?) {
        if (id == null || id != commentsFor) return
        commentsFor = null
        control("comments", 0)
    }

    private fun loadDislikes(id: String, reply: JavaScriptReplyProxy) {
        if (!prefs.dislikes || !Links.isVideoId(id)) return
        lifecycleScope.launch {
            try {
                Dislikes.count(id)?.let { reply.postMessage(Dislikes.message(id, it).toString()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "dislikes", e)
            }
        }
    }

    private fun loadSegments(id: String, reply: JavaScriptReplyProxy) {
        val wanted = prefs.skipped
        if (wanted.isEmpty() || !Links.isVideoId(id)) return
        lifecycleScope.launch {
            try {
                val segments = SponsorBlock.segments(id, wanted)
                if (segments.isNotEmpty()) reply.postMessage(SponsorBlock.message(id, segments))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sponsorblock", e)
            }
        }
    }

    // ---- playback --------------------------------------------------------------------------------

    private fun onPlayback(state: NowPlaying) {
        if (player.mode == PlayerLayer.Mode.HIDDEN) return
        if (now?.id != state.id) rememberPlace()
        now = state
        nowAt = SystemClock.elapsedRealtime()
        opening?.let {
            val asked = Uri.parse(it)
            val start = asked.getQueryParameter("t")?.removeSuffix("s")?.toLongOrNull() ?: 0
            // Past the first second it plays for real, even if short of the asked place: someone went back at once.
            val begun = state.positionMs >= minOf(start - 2, 1) * 1000
            if (state.id != asked.getQueryParameter("v") || begun || nowAt - openedAt > START_LIMIT_MS) opening = null
        }
        if (state.playing && (coveredId == null || state.id == coveredId)) uncover()
        player.show(state)
        watch?.keepAlive = true // also while paused: play may be pressed from the notification
        Playback.update(this, state)
        keepScreenOn()
        updatePictureInPicture()
    }

    /** Where [state], the last report, has got to by now. */
    private fun position(state: NowPlaying): Long {
        val since = if (state.playing) ((SystemClock.elapsedRealtime() - nowAt) * state.rate).toLong() else 0
        return state.positionMs + since
    }

    /** The video is put away. One closed before it got to the asked place, or without a length (live), changes nothing. */
    private fun rememberPlace() {
        val state = now?.takeIf { opening == null && it.durationMs > 0 } ?: return
        val at = position(state)
        places[state.id] = Place(if (at < state.durationMs * FINISHED) at / 1000 else 0, System.currentTimeMillis())
    }

    /** Whoever spoke last knows where the video was left: the tapped card (`at`, `told`) or this app. A link that names a place keeps it. */
    private fun fromWhereLeft(url: String, card: JSONObject): String {
        val asked = Uri.parse(url)
        if (asked.getQueryParameter("t") != null) return url
        val mine = places[asked.getQueryParameter("v")]?.takeIf { it.time > card.optLong("told") }
        val seconds = mine?.seconds ?: card.optLong("at")
        return if (seconds > 4) asked.buildUpon().appendQueryParameter("t", "${seconds}s").build().toString() else url
    }

    /** The page shows nothing over the video while it is small. */
    private fun tellMode() {
        val small = player.mode == PlayerLayer.Mode.MINI || player.mode == PlayerLayer.Mode.BARE
        send(Role.WATCH, JSONObject().put("t", "bare").put("on", small))
    }

    private fun keepScreenOn() {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (now?.playing == true || browsePlaying) window.addFlags(flag) else window.clearFlags(flag)
    }

    private fun control(command: String, positionMs: Long) {
        if (command == "close") { closePlayer(); return }
        send(Role.WATCH, JSONObject().put("t", "do").put("c", command).put("pos", positionMs / 1000.0))
    }

    private val playerListener = object : PlayerLayer.Listener {
        override fun onModeChanged(mode: PlayerLayer.Mode) {
            val full = mode == PlayerLayer.Mode.FULL
            // Black behind the status bar while the video touches it, as in the YouTube app.
            window.statusBarColor = if (full) Color.BLACK else getColor(R.color.page)
            WindowCompat.getInsetsController(window, root).isAppearanceLightStatusBars = !full && resources.getBoolean(R.bool.light_bars)
            pull.importantForAccessibility =
                if (full) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            tellMode()
            updatePictureInPicture()
        }

        override fun onToggle() = control(if (now?.playing == true) "pause" else "play", 0)

        override fun onSwipeUp() {
            swipedUpAt = SystemClock.elapsedRealtime()
            control("fullscreen", 0)
        }

        override fun onClose() = closePlayer()

        override fun onAside(aside: Boolean) {
            if (aside) {
                pausedAside = now?.playing == true
                if (pausedAside) control("pause", 0)
            } else if (pausedAside) {
                pausedAside = false
                control("play", 0)
            }
        }
    }

    private fun closePlayer() {
        leaveFullscreen()
        rememberPlace()
        control("pause", 0)
        player.hide()
        now = null
        opening = null
        pausedAside = false
        Playback.stop()
        keepScreenOn()
        watch?.apply { keepAlive = false; loadUrl("about:blank") }
        pages.remove(Role.WATCH)
        updatePictureInPicture()
    }

    // ---- picture-in-picture ----------------------------------------------------------------------

    private val canPip by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }

    /** Whose video goes into the small window if the app is left now; null: none does. */
    private fun pipFor(): Role? = when {
        !canPip || prefs.onLeave != Prefs.LEAVE_PIP -> null
        now?.playing == true && player.mode != PlayerLayer.Mode.HIDDEN -> Role.WATCH
        browseVideo != null -> Role.BROWSE
        else -> null
    }

    private fun shape(width: Int, height: Int): Rational {
        val ratio = (width.toFloat() / height).coerceIn(0.42f, 2.38f) // Android's limits
        return Rational((ratio * 1000).toInt(), 1000)
    }

    private fun pipParams(): PictureInPictureParams {
        val state = now
        val of = pipFor()
        val builder = PictureInPictureParams.Builder()
        if (of == Role.BROWSE) builder.setAspectRatio(browseVideo)
        else if (state != null && state.width > 0 && state.height > 0) {
            builder.setAspectRatio(shape(state.width, state.height))
            if (player.mode == PlayerLayer.Mode.FULL && fullscreen == null) {
                val at = IntArray(2).also(player::getLocationInWindow)
                val density = resources.displayMetrics.density
                fun px(dp: Int) = (dp * density).toInt()
                builder.setSourceRectHint(
                    Rect(at[0] + px(state.box.left), at[1] + px(state.box.top), at[0] + px(state.box.right), at[1] + px(state.box.bottom))
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(of != null)
        return builder.build()
    }

    private fun updatePictureInPicture() {
        if (canPip && !isInPictureInPictureMode) runCatching { setPictureInPictureParams(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // From Android 12 the system does this itself (setAutoEnterEnabled).
        if (Build.VERSION.SDK_INT < 31 && pipFor() != null) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            pipOf = pipFor() ?: if (player.mode == PlayerLayer.Mode.HIDDEN) Role.BROWSE else Role.WATCH
            if (pipOf == Role.BROWSE) { player.visibility = View.INVISIBLE; bareBrowse(true) }
            else if (fullscreen == null) { pull.visibility = View.GONE; player.bare(true) }
            return
        }
        if (pipOf == Role.BROWSE) { player.visibility = View.VISIBLE; bareBrowse(false) }
        pipOf = null
        pull.visibility = View.VISIBLE
        player.bare(false)
        // Closed with its X rather than opened back up.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) control("pause", 0)
    }

    private fun bareBrowse(on: Boolean) = send(Role.BROWSE, JSONObject().put("t", "bare").put("on", on))

    // ---- fullscreen ------------------------------------------------------------------------------

    private fun landscape(config: Configuration = resources.configuration) = config.orientation == Configuration.ORIENTATION_LANDSCAPE

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (night(newConfig) != night) { themeChanged = true; followTheme() }
        if (isInPictureInPictureMode) return
        if (fullscreen != null && fullscreenByRotation && !landscape(newConfig)) leaveFullscreen()
    }

    private fun night(config: Configuration = resources.configuration) = config.uiMode and Configuration.UI_MODE_NIGHT_MASK

    /** Dark/light changed: start over in the new colours, but never in the middle of a video. */
    private fun followTheme() {
        if (themeChanged && player.mode == PlayerLayer.Mode.HIDDEN) recreate()
    }

    /** The page may fill the screen only right after a tap; it has put a cover of its own there to receive this one. */
    private fun lendTap() {
        val page = watch ?: return
        val time = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to time, MotionEvent.ACTION_UP to time + 40)) {
            val e = MotionEvent.obtain(time, at, action, page.width / 2f, page.height / 2f, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            page.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    private fun leaveFullscreen() {
        val view = fullscreen ?: return
        fullscreen = null
        view.removeAllViews()
        root.removeView(view)
        fullscreenDone?.onCustomViewHidden()
        fullscreenDone = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, root).show(WindowInsetsCompat.Type.systemBars())
        updatePictureInPicture()
    }

    // ---- lifecycle -------------------------------------------------------------------------------

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val link = Links.fromIntent(intent) ?: return
        leaveFullscreen()
        if (Links.isWatch(link)) openVideo(link) else { player.minimize(); browse.loadUrl(link) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_URL, browse.url?.takeIf { Links.staysInside(Uri.parse(it)) })
        val video = opening ?: now?.let { Links.watch(it.id, position(it) / 1000) } ?: return
        outState.putString(STATE_VIDEO, video)
        outState.putBoolean(STATE_MINI, player.mode == PlayerLayer.Mode.MINI)
    }

    override fun onStart() {
        super.onStart()
        browse.onResume()
        followTheme()
        followSettings()
        updatePictureInPicture()
        send(Role.WATCH, JSONObject().put("t", "away").put("on", false))
    }

    override fun onStop() {
        send(Role.BROWSE, JSONObject().put("t", "do").put("c", "pause"))
        browse.onPause()
        val screenOn = getSystemService(PowerManager::class.java).isInteractive
        if (prefs.onLeave == Prefs.LEAVE_STOP && screenOn) control("pause", 0)
        else send(Role.WATCH, JSONObject().put("t", "away").put("on", true))
        CookieManager.getInstance().flush() // stay signed in even if the system kills the app now
        super.onStop()
    }

    override fun onDestroy() {
        Playback.control = null
        Playback.stop()
        browse.destroy()
        watch?.destroy()
        super.onDestroy()
    }

    private fun checkForUpdate() {
        val time = System.currentTimeMillis()
        if (time - prefs.lastUpdateCheck < UPDATE_EVERY_MS) return
        lifecycleScope.launch {
            try {
                val release = Updater.newer()
                // Not over a video, and not when the app has been left meanwhile; the next start asks again.
                if (release == null) prefs.lastUpdateCheck = time
                else if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && player.mode == PlayerLayer.Mode.HIDDEN) {
                    prefs.lastUpdateCheck = time
                    UpdateSheet(this@MainActivity, release).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "update check", e)
            }
        }
    }

    // ---- WebView callbacks -----------------------------------------------------------------------

    private inner class Chrome : WebChromeClient() {
        // Without this, a <video> with no frame yet shows WebView's grey "play" poster.
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullscreen != null) { callback.onCustomViewHidden(); return }
            val frame = FullscreenFrame(this@MainActivity, view)
            fullscreen = frame
            fullscreenDone = callback
            root.addView(frame, FrameLayout.LayoutParams(-1, -1))
            // Turned sideways → turning back leaves; pressed the button → stay sideways until it is pressed again.
            fullscreenByRotation = landscape()
            if (!fullscreenByRotation && now?.portrait != true) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            WindowCompat.getInsetsController(window, root).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        override fun onHideCustomView() = leaveFullscreen()

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            filesWanted?.onReceiveValue(null)
            filesWanted = callback
            return runCatching { pickFiles.launch(params.createIntent()) }.onFailure { filesWanted = null }.isSuccess
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            // Widevine for protected videos; no microphone or camera.
            val drm = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (drm.isNotEmpty() && Links.staysInside(request.origin)) request.grant(drm.toTypedArray()) else request.deny()
        }
    }

    private inner class Client(private val role: Role) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            if (uri.scheme != "https" && uri.scheme != "http") return true // "open in the YouTube app" (intent:, vnd.youtube:)
            if (!request.isForMainFrame) return false
            val outside = Links.outside(uri) ?: uri.takeUnless(Links::staysInside)
            if (outside != null) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, outside).addCategory(Intent.CATEGORY_BROWSABLE)) }
                return true
            }
            val url = uri.toString()
            if (role == Role.BROWSE && Links.isWatch(url)) { openVideo(url); return true }
            if (role == Role.WATCH && !Links.isWatch(url) && !request.isRedirect) {
                // Signing in from the watch page, and anything else that isn't a video, happens in the browsed page.
                leaveFullscreen()
                player.minimize()
                browse.loadUrl(url)
                return true
            }
            return false
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (role != Role.BROWSE) return
            val host = Uri.parse(url).host.orEmpty()
            if (host.startsWith("accounts.google.")) signingIn = true
            // Google's own pages (sign-in, account) scroll inside themselves and have no bottom bar.
            if (host != "m.youtube.com") { pull.isEnabled = false; player.barHeight = 0 }
            else if (signingIn) {
                signingIn = false
                if (player.mode != PlayerLayer.Mode.HIDDEN) watch?.reload() // now with the account
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (role == Role.BROWSE) pull.isRefreshing = false
            (view as? PlayerWebView)?.let { if (it.forgetHistory) { it.forgetHistory = false; it.clearHistory() } }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, e: WebResourceError) {
            if (!request.isForMainFrame) return
            pull.isRefreshing = false
            failedVideo = if (role == Role.WATCH) request.url.toString() else null
            if (role == Role.WATCH) closePlayer()
            val offline = e.errorCode in OFFLINE
            errorTitle.setText(if (offline) R.string.offline else R.string.load_failed)
            errorText.setText(if (offline) R.string.offline_more else R.string.load_failed_more)
            errorRetry.setText(R.string.retry) // this screen outlives a change of language
            error.visibility = View.VISIBLE
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.w(TAG, "renderer gone (crash=${detail.didCrash()})")
            // Both pages share the renderer, so start over where the user was browsing.
            recreate()
            return true
        }
    }

    companion object {
        /** A page of the site asked for by this app's own settings. */
        const val ACTION_PAGE = "com.ohav.tube.PAGE"
        private const val TAG = "Tube"
        private const val STATE_URL = "url"
        private const val STATE_VIDEO = "video"
        private const val STATE_MINI = "mini"
        private var sameProcess = false
        private class Place(val seconds: Long, val time: Long)
        /** Where videos were left, as long as the app runs; after that the cards come anew and know it. */
        private val places = HashMap<String, Place>()
        /** Watched this far, a video starts over. */
        private const val FINISHED = 0.98
        private const val YOUTUBE_APP = "com.google.android.youtube"
        private const val STUDIO_PAGE = "https://studio.youtube.com/"
        private const val UPLOAD_PAGE = "https://studio.youtube.com/channel/UC/videos/upload?d=ud"
        private const val UPDATE_EVERY_MS = 12 * 60 * 60 * 1000L
        private const val COVER_LIMIT_MS = 8000L
        private const val START_LIMIT_MS = 15_000L
        private const val SWIPE_LIMIT_MS = 9000L
        private val OFFLINE = setOf(WebViewClient.ERROR_HOST_LOOKUP, WebViewClient.ERROR_CONNECT, WebViewClient.ERROR_TIMEOUT, WebViewClient.ERROR_IO, WebViewClient.ERROR_PROXY_AUTHENTICATION)
        private val ORIGINS = setOf("https://m.youtube.com", "https://www.youtube.com")

        /** The phone's own browser identity without the "embedded view" markers, so YouTube serves its full mobile site. */
        fun browserUserAgent(default: String) = default.replace("; wv)", ")").replace(Regex("Version/\\S+ "), "")
    }
}
