package com.ohav.tube

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(val versionName: String, val versionCode: Int, val apkUrl: String)

/**
 * Self-update from this repo's GitHub Releases. TV Home owns the plain `v1.0.N` tags and GitHub's
 * "latest"; this app's releases are tagged `yt-v1.0.N`, so it looks for that prefix.
 */
object Updater {
    private const val TAG_PREFIX = "yt-v"
    private const val API = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases?per_page=100"

    /** The newest release if it is newer than this build, else null. */
    suspend fun newer(): Release? = withContext(Dispatchers.IO) {
        val conn = (URL(API).openConnection() as HttpURLConnection).apply {
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 10_000
            readTimeout = 15_000
        }
        try {
            if (conn.responseCode != 200) error("GitHub ${conn.responseCode}")
            val all = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            (0 until all.length()).map { all.getJSONObject(it) }.mapNotNull { r ->
                val tag = r.getString("tag_name")
                if (!tag.startsWith(TAG_PREFIX)) return@mapNotNull null
                val code = tag.substringAfterLast('.').toIntOrNull() ?: return@mapNotNull null
                val assets = r.getJSONArray("assets")
                val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.getString("name").endsWith(".apk") } ?: return@mapNotNull null
                Release(tag.removePrefix(TAG_PREFIX), code, apk.getString("browser_download_url"))
            }.maxByOrNull { it.versionCode }?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
        } finally {
            conn.disconnect()
        }
    }

    fun offer(activity: Activity, release: Release, onAccept: () -> Unit) {
        AlertDialog.Builder(activity)
            .setMessage(activity.getString(R.string.update_available, release.versionName))
            .setPositiveButton(R.string.update_now) { _, _ -> onAccept() }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    /** Downloads and hands the APK to Android's installer, which asks the user and checks the signature. */
    suspend fun update(activity: Activity, release: Release, onProgress: (Int) -> Unit) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, R.string.allow_installs, Toast.LENGTH_LONG).show()
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            )
            return
        }
        try {
            val apk = download(activity, release, onProgress)
            withContext(Dispatchers.IO) { install(activity, apk) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(activity, activity.getString(R.string.update_failed, e.message), Toast.LENGTH_LONG).show()
        }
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
