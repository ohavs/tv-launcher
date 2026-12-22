package com.ohav.tube

import android.content.Intent
import android.net.Uri

/** Which addresses stay inside the app, and how incoming links map to the mobile site. */
object Links {
    const val HOME = "https://m.youtube.com/"
    private val VIDEO_ID = Regex("[\\w-]{11}")
    private val URL_IN_TEXT = Regex("https://\\S+")
    // Signing in bounces through accounts.google.<country>.
    private val ACCOUNTS = Regex("accounts\\.google\\.(com|[a-z]{2}|co\\.[a-z]{2}|com\\.[a-z]{2})")

    fun isVideoId(id: String) = VIDEO_ID.matches(id)

    private fun isYouTube(host: String) = host == "youtube.com" || host.endsWith(".youtube.com")

    fun staysInside(uri: Uri): Boolean {
        if (uri.scheme != "https") return false
        val host = uri.host.orEmpty().lowercase()
        return isYouTube(host) || ACCOUNTS.matches(host) ||
            host == "myaccount.google.com" || host == "consent.google.com" || host == "gds.google.com" ||
            // "I'm not a robot" check, returns to the page it interrupted.
            (host == "www.google.com" && uri.path.orEmpty().startsWith("/sorry/"))
    }

    /** Links in descriptions go through youtube.com/redirect; this is where they lead. */
    fun outside(uri: Uri): Uri? {
        if (!isYouTube(uri.host.orEmpty().lowercase()) || uri.path != "/redirect") return null
        return uri.getQueryParameter("q")?.let(Uri::parse)?.takeIf { it.scheme == "https" || it.scheme == "http" }
    }

    fun watch(id: String, seconds: Long) = "${HOME}watch?v=$id" + if (seconds > 0) "&t=${seconds}s" else ""

    fun isWatch(url: String) = Uri.parse(url).path == "/watch"

    /** An address the page asked to open, if it is one of the mobile site's own. */
    fun internal(url: String): String? = Uri.parse(url).takeIf { it.scheme == "https" && it.host == "m.youtube.com" }?.toString()

    /** The page for a tapped or shared YouTube link; null when there is none (plain launch). */
    fun fromIntent(intent: Intent): String? = when (intent.action) {
        Intent.ACTION_VIEW -> intent.data?.let(::toMobile)
        MainActivity.ACTION_PAGE -> intent.data?.takeIf(::staysInside)?.toString()
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            ?.let { URL_IN_TEXT.find(it)?.value }?.let { toMobile(Uri.parse(it)) }
        else -> null
    }

    private fun toMobile(uri: Uri): String? {
        if (uri.scheme != "https") return null
        val host = uri.host.orEmpty().lowercase()
        if (host == "youtu.be") {
            val id = uri.lastPathSegment?.takeIf(::isVideoId) ?: return null
            val t = uri.getQueryParameter("t")
            return Uri.parse(HOME + "watch").buildUpon().appendQueryParameter("v", id)
                .apply { if (t != null) appendQueryParameter("t", t) }.build().toString()
        }
        return if (isYouTube(host)) uri.buildUpon().authority("m.youtube.com").build().toString() else null
    }
}
