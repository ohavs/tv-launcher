package com.ohav.tubetv

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(val versionName: String, val versionCode: Int, val apkUrl: String)

/**
 * Self-update from this repo's GitHub Releases. TV Home owns the plain `v1.0.N` tags and GitHub's
 * "latest"; this app's releases are tagged `ytv-v1.0.N`, so it looks for that prefix.
 */
object Updater {
    private const val TAG_PREFIX = "ytv-v"
    private const val SITE = "https://github.com/${BuildConfig.GITHUB_REPO}"
    private const val API = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases?per_page=100"
    private val TAG = Regex("refs/tags/$TAG_PREFIX(\\d+\\.\\d+\\.(\\d+))$", RegexOption.MULTILINE)

    /** The newest release if it is newer than this build, else null. */
    suspend fun newer(): Release? = withContext(Dispatchers.IO) {
        val all = runCatching { byTag() }.onFailure { Log.w("TubeTV", "update check by tag", it) }.getOrNull()?.ifEmpty { null } ?: byApi()
        all.maxByOrNull { it.versionCode }?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
    }

    /**
     * The repo's tags, the way git itself asks for them. GitHub's API answers only 60 times an hour to one address, and homes
     * can share theirs with many others: 403 on somebody's TV.
     */
    private fun byTag(): List<Release> = TAG.findAll(read("$SITE.git/info/refs?service=git-upload-pack")).map {
        val (name, code) = it.destructured
        Release(name, code.toInt(), "$SITE/releases/download/$TAG_PREFIX$name/tube-tv.apk")
    }.toList().also { Log.i("TubeTV", "update check: ${it.size} tags") }

    private fun byApi(): List<Release> {
        val all = JSONArray(read(API))
        return (0 until all.length()).map { all.getJSONObject(it) }.mapNotNull { r ->
            val tag = r.getString("tag_name")
            if (!tag.startsWith(TAG_PREFIX)) return@mapNotNull null
            val code = tag.substringAfterLast('.').toIntOrNull() ?: return@mapNotNull null
            val assets = r.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk") } ?: return@mapNotNull null
            Release(tag.removePrefix(TAG_PREFIX), code, apk.getString("browser_download_url"))
        }
    }

    private fun read(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "Tube")
            connectTimeout = 10_000
            readTimeout = 15_000
        }
        try {
            if (conn.responseCode != 200) error("GitHub ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** Told how an install ended without replacing the app: null = declined, else Android's reason. */
    var onInstallResult: ((error: String?) -> Unit)? = null

    fun allowed(context: Context) = context.packageManager.canRequestPackageInstalls()

    /** Downloads and hands the APK to Android's installer, which asks the user and checks the signature. */
    suspend fun update(context: Context, release: Release, onProgress: (Int) -> Unit) {
        val apk = download(context, release, onProgress)
        withContext(Dispatchers.IO) { install(context.applicationContext, apk) }
    }

    private suspend fun download(context: Context, r: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val out = File(context.cacheDir, "update.apk")
        val conn = (URL(r.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        try {
            if (conn.responseCode != 200) error("download ${conn.responseCode}")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        if (pct != last) { last = pct; withContext(Dispatchers.Main) { onProgress(pct) } }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        out
    }

    private fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // The system fills in the result extras, so the intent has to be mutable (flag exists from API 31).
            val mutable = if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(
                context, id, Intent(context, InstallResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or mutable,
            )
            session.commit(pending.intentSender)
        }
    }
}
