package com.ohav.tubetv

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The whole update in one panel: what is new, the download's progress, and on to Android's installer. */
class Update(private val activity: ComponentActivity, private val panel: Panel, private val release: Release) {
    private var job: Job? = null
    private var askedPermission = false
    private val prefs = Prefs(activity)

    private val returned = object : DefaultLifecycleObserver {
        // Back from Android's "allow installs" screen: carry on without another press.
        override fun onResume(owner: LifecycleOwner) {
            if (askedPermission && Updater.allowed(activity)) start()
        }
    }

    fun show() {
        activity.lifecycle.addObserver(returned)
        panel.setOnDismissListener {
            job?.cancel()
            Updater.onInstallResult = null
            prefs.lastUpdateCheck = System.currentTimeMillis()
            activity.lifecycle.removeObserver(returned)
        }
        ask()
        panel.show()
    }

    private fun ask(message: String = activity.getString(R.string.update_versions, release.versionName, BuildConfig.VERSION_NAME)) {
        panel.fill(activity.getString(R.string.update_title), message, null, listOf(
            Panel.Choice(activity.getString(R.string.update_now)) { start() },
            Panel.Choice(activity.getString(R.string.later)) { panel.dismiss() },
        ))
    }

    private fun busy(message: String, progress: Int) {
        panel.fill(activity.getString(R.string.update_title), message, progress)
    }

    private fun start() {
        if (job?.isActive == true) return
        if (!Updater.allowed(activity)) {
            askedPermission = true
            prefs.lastUpdateCheck = 0 // Android 11 closes the app when the permission is given: the next start offers the update again
            ask(activity.getString(R.string.allow_installs))
            // Not every TV has every one of these screens.
            listOf(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                Intent(Settings.ACTION_SECURITY_SETTINGS),
                Intent(Settings.ACTION_SETTINGS),
            ).firstOrNull { runCatching { activity.startActivity(it) }.isSuccess }
            return
        }
        askedPermission = false
        prefs.lastUpdateCheck = System.currentTimeMillis()
        // Android's answer; null = the person said no in its dialog.
        Updater.onInstallResult = { error -> if (error == null) ask() else failed(error) }
        job = activity.lifecycleScope.launch {
            try {
                busy(activity.getString(R.string.downloading, 0), 0)
                Updater.update(activity, release) {
                    if (it == 100) busy(activity.getString(R.string.installing), -1) else busy(activity.getString(R.string.downloading, it), it)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e.message)
            }
        }
    }

    private fun failed(why: String?) = ask(activity.getString(R.string.update_failed, why))
}
