package com.ohav.tubetv

import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * For TVs without a store, whose WebView can't be updated and has no "run this script first": the app loads the page's document
 * itself and hands it over with the script as its first line. The page's own protection (CSP) stays, the script takes its nonce.
 */
class OldWebView(
    private val view: WebView,
    script: String,
    private val userAgent: String,
    private val onMessage: (String) -> Unit,
    private val onNoConnection: () -> Unit,
) {
    // A worker of the site could answer with a document of its own, without the script.
    private val inject = "window.TubeBridge={postMessage:function(m){TubeHost.postMessage(m)}};" +
        "try{navigator.serviceWorker.register=function(){return Promise.reject(new Error('off'))}}catch(e){}\n" + script

    @Volatile private var loading: FutureTask<WebResourceResponse?>? = null

    init { view.addJavascriptInterface(this, "TubeHost") }

    @JavascriptInterface
    fun postMessage(message: String) { view.post { onMessage(message) } }

    fun send(message: String) {
        view.evaluateJavascript("window.TubeBridge&&TubeBridge.onmessage&&TubeBridge.onmessage({data:${JSONObject.quote(message)}})", null)
    }

    /** Before another try: these WebViews ask one at a time, and a dead network holds the last one for minutes. */
    fun abort() { loading?.cancel(true) }

    /** The document of YouTube on TV with the script in it; null = not ours, or not a page (a redirect), and the WebView loads it alone. */
    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (!request.isForMainFrame || request.method != "GET" || url.host != "www.youtube.com" || url.path?.trimEnd('/') != "/tv") return null
        val task = FutureTask { load(url.toString(), request.requestHeaders) }
        loading = task
        Thread(task, "document").start()
        return try {
            task.get(20, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w("TubeTV", "document: $e")
            if (e !is CancellationException) view.post(onNoConnection)
            WebResourceResponse("text/html", "utf-8", ByteArray(0).inputStream())
        }
    }

    private fun load(url: String, headers: Map<String, String>): WebResourceResponse? {
        val cookies = CookieManager.getInstance()
        val conn = (URL(url.substringBefore('#')).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 15_000
            for ((k, v) in headers) if (!k.equals("Accept-Encoding", true)) setRequestProperty(k, v)
            setRequestProperty("User-Agent", userAgent)
            cookies.getCookie(url)?.let { setRequestProperty("Cookie", it) }
        }
        try {
            if (conn.responseCode != 200 || conn.contentType?.startsWith("text/html") != true) return null
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            val fields = conn.headerFields.filterKeys { it != null }
            fields.entries.firstOrNull { it.key.equals("Set-Cookie", true) }?.value?.forEach { cookies.setCookie(url, it) }
            val head = HEAD.find(html)?.range?.last?.plus(1) ?: return null
            val nonce = NONCE.find(html)?.groupValues?.get(1)?.let { " nonce=\"$it\"" }.orEmpty()
            val page = html.substring(0, head) + "<script$nonce>" + inject.replace("</script", "<\\/script") + "</script>" + html.substring(head)
            val kept = fields.filterKeys { k -> DROP.none { it.equals(k, true) } }.mapValues { it.value.joinToString(", ") }
            return WebResourceResponse("text/html", "utf-8", 200, "OK", kept, page.byteInputStream())
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** `?.` and `??` in the site's code and in ours. */
        const val OLDEST = 80
        private val HEAD = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)
        private val NONCE = Regex("<script[^>]*\\snonce=\"([\\w+/=-]+)\"")
        private val DROP = listOf("Set-Cookie", "Content-Encoding", "Content-Length", "Transfer-Encoding", "Content-Type")
    }
}
