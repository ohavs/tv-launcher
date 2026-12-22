package com.ohav.tube

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * YouTube's mobile site (m.youtube.com) in a WebView — the phone sibling of TV Home's YouTubeActivity.
 * assets/tube.js strips ads from the page's data and skips SponsorBlock segments. The Google session is
 * ordinary site cookies in this app's private storage; nothing here reads the password or the cookies.
 */
class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var error: TextView
    private lateinit var prefs: Prefs
    private var page: JavaScriptReplyProxy? = null
    private var portraitVideo = false
    private var fullscreen: View? = null
    private var fullscreenDone: WebChromeClient.CustomViewCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        // Dev switch, adb only: `setprop log.tag.Tube DEBUG` → chrome://inspect.
        if (Log.isLoggable(TAG, Log.DEBUG)) WebView.setWebContentsDebuggingEnabled(true)

        root = FrameLayout(this)
        error = TextView(this).apply {
            setText(R.string.load_failed)
            textSize = 16f
            gravity = Gravity.CENTER
            setBackgroundColor(getColor(R.color.page))
            visibility = View.GONE
            setOnClickListener { visibility = View.GONE; web.reload() }
        }
        root.addView(error, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        openWeb(Links.fromIntent(intent)?.takeIf { savedInstanceState == null } ?: savedInstanceState?.getString(STATE_URL) ?: Links.HOME)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreen != null -> leaveFullscreen()
                    web.canGoBack() -> web.goBack()
                    else -> moveTaskToBack(true)
                }
            }
        })
        if (savedInstanceState == null) checkForUpdate()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openWeb(url: String) {
        web = WebView(this).apply {
            setBackgroundColor(getColor(R.color.page))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.userAgentString = browserUserAgent(WebSettings.getDefaultUserAgent(this@MainActivity))
            webChromeClient = Chrome()
            webViewClient = Client()
        }
        // Google renews the YouTube session from an accounts.google.com frame.
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(web, "TubeBridge", ORIGINS) { _, message, _, isMainFrame, reply ->
                if (isMainFrame) onMessage(message.data ?: return@addWebMessageListener, reply)
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, assets.open("tube.js").bufferedReader().use { it.readText() }, ORIGINS)
        } else {
            Toast.makeText(this, R.string.old_webview, Toast.LENGTH_LONG).show()
        }
        root.addView(web, 0, FrameLayout.LayoutParams(-1, -1))
        web.loadUrl(url)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Links.fromIntent(intent)?.let { leaveFullscreen(); web.loadUrl(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_URL, web.url?.takeIf { Links.staysInside(android.net.Uri.parse(it)) })
    }

    override fun onStart() {
        super.onStart()
        web.onResume()
    }

    override fun onStop() {
        // As on the TV: nothing keeps playing behind other apps.
        page?.postMessage("""{"t":"pause"}""")
        web.onPause()
        CookieManager.getInstance().flush() // stay signed in even if the system kills the app now
        super.onStop()
    }

    override fun onDestroy() {
        root.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    private fun onMessage(data: String, reply: JavaScriptReplyProxy) {
        page = reply
        val m = runCatching { JSONObject(data) }.getOrNull() ?: return
        when (m.optString("t")) {
            "video" -> {
                val id = m.optString("id").takeIf(Links::isVideoId) ?: return
                if (!prefs.sponsorBlock) return
                lifecycleScope.launch {
                    try {
                        val segments = SponsorBlock.segments(id)
                        if (segments.isNotEmpty()) reply.postMessage(SponsorBlock.message(id, segments))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "sponsorblock", e)
                    }
                }
            }
            "skipped" -> Toast.makeText(this, R.string.skipped, Toast.LENGTH_SHORT).show()
            "playing" -> {
                portraitVideo = m.optBoolean("portrait")
                val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                if (m.optBoolean("on")) window.addFlags(flag) else window.clearFlags(flag)
            }
        }
    }

    private fun checkForUpdate() {
        val now = System.currentTimeMillis()
        if (now - prefs.lastUpdateCheck < UPDATE_EVERY_MS) return
        lifecycleScope.launch {
            try {
                val release = Updater.newer()
                prefs.lastUpdateCheck = now
                if (release != null) Updater.offer(this@MainActivity, release) {
                    lifecycleScope.launch { Updater.update(this@MainActivity, release) { } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "update check", e)
            }
        }
    }

    private fun leaveFullscreen() {
        val view = fullscreen ?: return
        fullscreen = null
        root.removeView(view)
        web.visibility = View.VISIBLE
        fullscreenDone?.onCustomViewHidden()
        fullscreenDone = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, root).show(WindowInsetsCompat.Type.systemBars())
    }

    private inner class Chrome : WebChromeClient() {
        // Without this, a <video> with no frame yet shows WebView's grey "play" poster.
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullscreen != null) { callback.onCustomViewHidden(); return }
            fullscreen = view
            fullscreenDone = callback
            view.setBackgroundColor(Color.BLACK)
            root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            web.visibility = View.INVISIBLE
            if (!portraitVideo) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            WindowCompat.getInsetsController(window, root).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        override fun onHideCustomView() = leaveFullscreen()

        override fun onPermissionRequest(request: PermissionRequest) {
            // Widevine for protected videos; no microphone or camera.
            val drm = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (drm.isNotEmpty() && Links.staysInside(request.origin)) request.grant(drm.toTypedArray()) else request.deny()
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            if (uri.scheme != "https" && uri.scheme != "http") return true // "open in the YouTube app" (intent:, vnd.youtube:)
            if (!request.isForMainFrame || Links.staysInside(uri)) return false
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, e: WebResourceError) {
            if (request.isForMainFrame) error.apply { visibility = View.VISIBLE; bringToFront() }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.w(TAG, "renderer gone (crash=${detail.didCrash()})")
            val url = view.url?.takeIf { Links.staysInside(android.net.Uri.parse(it)) }
            leaveFullscreen()
            page = null
            root.removeView(view)
            view.destroy()
            openWeb(url ?: Links.HOME)
            return true
        }
    }

    companion object {
        private const val TAG = "Tube"
        private const val STATE_URL = "url"
        private const val UPDATE_EVERY_MS = 12 * 60 * 60 * 1000L
        private val ORIGINS = setOf("https://m.youtube.com", "https://www.youtube.com")

        /** The phone's own browser identity without the "embedded view" markers, so YouTube serves its full mobile site. */
        fun browserUserAgent(default: String) = default.replace("; wv)", ")").replace(Regex("Version/\\S+ "), "")
    }
}
