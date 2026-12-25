package com.ohav.tubetv

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube on TV (youtube.com/tv) in a WebView, an app of its own next to the regular one. The page is told it runs on a TV;
 * assets/tv.js strips ads from its data, skips sponsored parts and keeps it to formats this TV's chip can decode.
 * Holding Back (or the Menu key) opens the app's own menu.
 */
class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var toast: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var cover: View
    private lateinit var prefs: Prefs
    private var web: WebView? = null
    private var send: ((String) -> Unit)? = null
    private var old: OldWebView? = null
    private var videoId: String? = null
    private var playing = false
    private var panel: Panel? = null
    private var offline = false
    private var backHeld = false
    private var toastJob: Job? = null
    private var waiting: Job? = null
    private var probing: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        toast = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xE6202124.toInt()) }
            visibility = View.GONE
        }
        spinner = ProgressBar(this).apply { visibility = View.GONE }
        // Over the page until it is there: a hidden WebView would never say that it has something to show, and would lose the focus.
        cover = View(this).apply { setBackgroundColor(Color.BLACK) }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(cover, FrameLayout.LayoutParams(-1, -1))
            addView(spinner, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
            addView(toast, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { topMargin = dp(28); marginEnd = dp(36) })
        }
        setContentView(root)
        // Dev switch, adb only: `setprop log.tag.TubeTV DEBUG` → DevTools and the page's console in logcat.
        if (debug) runCatching { WebView.setWebContentsDebuggingEnabled(true) }
        if (!open()) { tooOld(); return }
        getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(network)
        lifecycleScope.launch {
            delay(4000)
            if (prefs.hints < 3) { prefs.hints++; say(getString(R.string.hint), 7000) }
            lookForUpdate()
        }
    }

    /** False when this TV's WebView is missing or too old to run the page the way the app needs. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun open(): Boolean {
        val view = runCatching { WebView(this) }.onFailure { Log.w(TAG, "no WebView", it) }.getOrNull() ?: return false
        val version = webViewPackage()?.versionName
        val modern = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (!modern && (CHROME.find(view.settings.userAgentString)?.groupValues?.get(1)?.toIntOrNull() ?: 0) < OldWebView.OLDEST) {
            view.destroy()
            return false
        }
        view.apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = USER_AGENT
            // The page has no room for the TV's "large text"; see also "size" in assets/tv.js.
            settings.textZoom = 100
            settings.defaultFontSize = 16
            webChromeClient = Chrome()
            webViewClient = Client()
        }
        val chip = Chip.formats()
        Log.i(TAG, "chip $chip, WebView $version${if (modern) "" else ", the old way"}")
        val script = assets.open("tv.js").bufferedReader().use { it.readText() }.replace("'__CHIP__'", chip.toString())
        if (modern) {
            WebViewCompat.addWebMessageListener(view, "TubeBridge", ORIGINS) { _, message, _, isMainFrame, reply ->
                if (isMainFrame) { send = reply::postMessage; onMessage(message.data ?: return@addWebMessageListener) }
            }
            WebViewCompat.addDocumentStartJavaScript(view, script, ORIGINS)
        } else {
            old = OldWebView(view, script, USER_AGENT, ::onMessage, ::noConnection).also { send = it::send }
        }
        web = view
        if (Log.isLoggable("TubeLAYER", Log.DEBUG)) view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        view.requestFocus()
        load()
        return true
    }

    /** A TV can be on a network that leads nowhere: then no error comes, for minutes. */
    private fun load() {
        offline = false
        cover.visibility = View.VISIBLE
        spinner.visibility = View.VISIBLE
        old?.abort()
        web?.loadUrl(HOME)
        waiting?.cancel()
        waiting = lifecycleScope.launch {
            delay(WAIT_MS)
            Log.w(TAG, "page: no answer")
            noConnection()
            web?.stopLoading()
        }
    }

    private fun arrived() {
        waiting?.cancel()
        spinner.visibility = View.GONE
        cover.visibility = View.GONE
    }

    private fun webViewPackage(): PackageInfo? = runCatching { WebViewCompat.getCurrentWebViewPackage(this) }.getOrNull()

    override fun onStart() {
        super.onStart()
        web?.onResume()
        web?.resumeTimers()
    }

    override fun onStop() {
        // The WebView would keep playing behind other apps.
        send?.invoke("""{"t":"pause"}""")
        web?.onPause()
        web?.pauseTimers()
        if (web != null) CookieManager.getInstance().flush() // TVs are often switched off at the wall
        super.onStop()
    }

    override fun onDestroy() {
        panel?.dismiss()
        web?.let {
            getSystemService(ConnectivityManager::class.java)?.let { m -> runCatching { m.unregisterNetworkCallback(network) } }
            root.removeView(it)
            it.destroy()
        }
        super.onDestroy()
    }

    // ---- remote ----------------------------------------------------------------------------------

    /** Back is Escape for the page (it decides between closing something and "Exit YouTube?"); held down, it opens the menu. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_MENU -> { if (!down) menu(); return true }
            KeyEvent.KEYCODE_BACK -> {
                if (down && event.repeatCount == 0) backHeld = false
                else if (down && !backHeld && (event.isLongPress || event.eventTime - event.downTime >= HOLD_MS)) { backHeld = true; menu() }
                else if (!down && !backHeld && !event.isCanceled) {
                    val view = web ?: return super.dispatchKeyEvent(event)
                    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                        view.dispatchKeyEvent(KeyEvent(event.downTime, event.eventTime, action, KeyEvent.KEYCODE_ESCAPE, 0, event.metaState))
                    }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---- the page --------------------------------------------------------------------------------

    /** What the page measured, see "size" in assets/tv.js. */
    private var pageSize = ""

    private fun onMessage(data: String) {
        val m = runCatching { JSONObject(data) }.getOrNull() ?: return
        when (m.optString("t")) {
            "video" -> {
                videoId = m.optString("id").takeIf { VIDEO_ID.matches(it) }
                loadSegments()
            }
            "skipped" -> say(getString(if (m.optString("c") == "selfpromo") R.string.skipped_selfpromo else R.string.skipped_sponsor))
            "playing" -> {
                playing = m.optBoolean("on")
                val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                if (playing) window.addFlags(flag) else window.clearFlags(flag)
                if (playing) lifecycleScope.launch {
                    val view = web ?: return@launch
                    if (Log.isLoggable("TubeINV", Log.DEBUG)) repeat(30) { view.invalidate(); delay(100) }
                    if (Log.isLoggable("TubeUP", Log.DEBUG)) { delay(600)
                        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) view.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_DPAD_UP)) }
                    if (Log.isLoggable("TubeTOP", Log.DEBUG)) { spinner.alpha = 0.02f; spinner.visibility = View.VISIBLE; delay(3000); spinner.visibility = View.GONE; spinner.alpha = 1f }
                }
            }
            "size" -> pageSize = m.optString("text")
            "exit" -> finish()
        }
    }

    private fun loadSegments() {
        val id = videoId ?: return
        val send = send ?: return
        if (!prefs.skipSponsors) { send(SponsorBlock.message(id, emptyList())); return }
        lifecycleScope.launch {
            val segments = runCatching { SponsorBlock.segments(id) }.onFailure { Log.w(TAG, "sponsorblock", it) }.getOrNull()
            if (!segments.isNullOrEmpty() && prefs.skipSponsors) send(SponsorBlock.message(id, segments))
        }
    }

    private fun say(text: String, ms: Long = 2500) {
        toast.text = text
        toast.alpha = 0f
        toast.visibility = View.VISIBLE
        toast.animate().alpha(1f).setDuration(180).start()
        toastJob?.cancel()
        toastJob = lifecycleScope.launch {
            delay(ms)
            toast.animate().alpha(0f).setDuration(300).withEndAction { toast.visibility = View.GONE }.start()
        }
    }

    // ---- panels ----------------------------------------------------------------------------------

    private fun panel() = Panel(this).also { panel?.dismiss(); panel = it }

    private fun menu() {
        if (panel?.isShowing == true) return
        val p = panel()
        fun fill() {
            p.fill(getString(R.string.menu), getString(R.string.version, BuildConfig.VERSION_NAME) + "\n" + about(), null, listOfNotNull(
                Panel.Choice(getString(if (prefs.skipSponsors) R.string.sponsors_on else R.string.sponsors_off)) {
                    prefs.skipSponsors = !prefs.skipSponsors
                    loadSegments()
                    fill()
                },
                Panel.Choice(getString(R.string.check_updates)) { p.dismiss(); checkUpdates() },
                regular(p),
                Panel.Choice(getString(R.string.close)) { p.dismiss() },
            ))
        }
        fill()
        p.show()
    }

    /** For a photo of the screen when something is off on a TV nobody can connect to. */
    private fun about(): String {
        val m = resources.displayMetrics
        val webView = webViewPackage()?.versionName?.substringBefore('.') ?: "—"
        return "\u200EAndroid ${Build.VERSION.RELEASE} · WebView $webView · ${root.width}×${root.height} / ${m.density} · Aa ${resources.configuration.fontScale}\n\u200E$pageSize"
    }

    /** The regular YouTube app, when this TV has it. */
    private fun regular(p: Panel): Panel.Choice? {
        val open = REGULAR.firstNotNullOfOrNull { packageManager.getLeanbackLaunchIntentForPackage(it) ?: packageManager.getLaunchIntentForPackage(it) } ?: return null
        return Panel.Choice(getString(R.string.regular)) {
            runCatching { startActivity(open) }.onSuccess { p.dismiss(); if (web == null || offline) finish() }
        }
    }

    private fun checkUpdates() {
        val p = panel().fill(getString(R.string.check_updates), getString(R.string.checking), -1)
        p.show()
        lifecycleScope.launch {
            val found = runCatching { Updater.newer() }
            if (!p.isShowing) return@launch
            val release = found.getOrNull()
            if (release != null) { Update(this@MainActivity, p, release).show(); return@launch }
            val text = found.exceptionOrNull()?.let { getString(R.string.check_failed, it.message) } ?: getString(R.string.up_to_date, BuildConfig.VERSION_NAME)
            p.fill(getString(R.string.check_updates), text, null, listOf(Panel.Choice(getString(R.string.close)) { p.dismiss() }))
        }
    }

    /** Once a day, and never over a video. */
    private suspend fun lookForUpdate() {
        val now = System.currentTimeMillis()
        if (now - prefs.lastUpdateCheck in 0 until DAY_MS) return
        val release = runCatching { Updater.newer() }.onFailure { Log.w(TAG, "update check", it) }.getOrElse { return }
        if (release != null && (playing || panel?.isShowing == true)) return
        prefs.lastUpdateCheck = now
        if (release != null) Update(this, panel(), release).show()
    }

    private fun noConnection() {
        if (isDestroyed) return
        offline = true
        arrived()
        old?.abort()
        cover.visibility = View.VISIBLE
        // Android only tells when the TV's own network comes back, not when the internet behind it does.
        probing?.cancel()
        probing = lifecycleScope.launch {
            do delay(8000) while (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || !reachable())
            again()
        }
        if (panel?.isShowing == true) return
        val p = panel()
        p.setOnCancelListener { finish() }
        p.fill(getString(R.string.offline), getString(R.string.offline_more), null, listOfNotNull(
            Panel.Choice(getString(R.string.retry)) { p.dismiss(); again() },
            regular(p),
            Panel.Choice(getString(R.string.exit)) { finish() },
        ))
        p.show()
    }

    private fun again() {
        if (!offline) return
        probing?.cancel()
        panel?.dismiss()
        load()
    }

    private suspend fun reachable() = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL("https://www.youtube.com/generate_204").openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            try { conn.responseCode == 204 } finally { conn.disconnect() }
        }.getOrDefault(false)
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { runOnUiThread { if (!isDestroyed) again() } }
    }

    private fun tooOld() {
        val p = panel()
        p.setOnCancelListener { finish() }
        val pkg = webViewPackage()?.packageName ?: "com.google.android.webview"
        val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
        p.fill(getString(R.string.old_webview), getString(R.string.old_webview_more, webViewPackage()?.versionName ?: "—"), null, listOf(
            Panel.Choice(getString(R.string.update_now)) { if (runCatching { startActivity(store) }.isSuccess) finish() else say(getString(R.string.no_store), 5000) },
        ) + listOfNotNull(regular(p), Panel.Choice(getString(R.string.exit)) { finish() }))
        p.show()
    }

    private val debug get() = Log.isLoggable(TAG, Log.DEBUG)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private inner class Chrome : WebChromeClient() {
        // Without this, a <video> with no frame yet shows WebView's grey "play" poster, stretched.
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (debug) Log.d(TAG, "console: ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            // Widevine for films and paid content.
            val drm = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (drm.isNotEmpty() && request.origin.host?.endsWith("youtube.com") == true) request.grant(drm.toTypedArray()) else request.deny()
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = old?.intercept(request)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val host = request.url.host.orEmpty()
            return !(host == "youtube.com" || host.endsWith(".youtube.com") || host == "google.com" || host.endsWith(".google.com"))
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) { Log.w(TAG, "page: ${error.description}"); noConnection() }
        }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            if (!offline) arrived()
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (!offline) arrived()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.w(TAG, "renderer gone (crash=${detail.didCrash()})")
            finish()
            return true
        }
    }

    companion object {
        private const val TAG = "TubeTV"
        private const val HOME = "https://www.youtube.com/tv"
        private const val HOLD_MS = 500L
        private const val WAIT_MS = 25_000L
        private const val DAY_MS = 20 * 60 * 60 * 1000L
        private val REGULAR = listOf("com.google.android.youtube.tv", "com.google.android.youtube")
        private val ORIGINS = setOf("https://www.youtube.com")
        private val CHROME = Regex("Chrome/(\\d+)")
        private val VIDEO_ID = Regex("[\\w-]{11}")

        /** A Cobalt (YouTube on Android TV) user agent: youtube.com/tv only serves the TV app to TVs. */
        private const val USER_AGENT = "Mozilla/5.0 (Linux armeabi-v7a; Android 14) Cobalt/25.lts.30.1034958-gold " +
            "(unlike Gecko) v8/8.8.278.17-jit gles Starboard/15, Google_ATV_kirkwood_2024/UTTK.260317.003 " +
            "(google, Google TV Streamer) com.google.android.youtube.tv/5.30.340"
    }
}
