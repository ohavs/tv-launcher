package com.ohav.tube

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The whole update in one panel: what is new, the download's progress, and on to Android's installer. */
@SuppressLint("SetTextI18n")
class UpdateSheet(private val activity: ComponentActivity, private val release: Release) {
    private val sheet = Sheet(activity, activity.getString(R.string.update_title))
    private val text = activity.label(null, 14f, R.color.text_dim).apply { setPadding(activity.dp(16), 0, activity.dp(16), activity.dp(16)) }
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        progressTintList = ColorStateList.valueOf(activity.getColor(R.color.red))
        indeterminateTintList = progressTintList
        progressBackgroundTintList = ColorStateList.valueOf(activity.getColor(R.color.line))
    }
    private val later = activity.pill(R.string.later, filled = false) { sheet.dismiss() }
    private val go = activity.pill(R.string.update_now, filled = true) { start() }
    private var job: Job? = null
    private var askedPermission = false

    private val returned = object : DefaultLifecycleObserver {
        // Back from Android's "allow installs" screen: carry on without another tap.
        override fun onResume(owner: LifecycleOwner) {
            if (askedPermission && Updater.allowed(activity)) start()
        }
    }

    fun show() {
        sheet.content.apply {
            addView(text)
            addView(bar, LinearLayout.LayoutParams(-1, activity.dp(4)).apply { setMargins(activity.dp(16), 0, activity.dp(16), activity.dp(16)) })
            addView(LinearLayout(activity).apply {
                addView(later, LinearLayout.LayoutParams(0, -2, 1f))
                addView(go, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = activity.dp(8) })
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(activity.dp(16), 0, activity.dp(16), activity.dp(16)) })
        }
        activity.lifecycle.addObserver(returned)
        sheet.setOnDismissListener {
            job?.cancel()
            Updater.onInstallResult = null
            activity.lifecycle.removeObserver(returned)
        }
        ask()
        sheet.show()
    }

    private fun ask(message: String = activity.getString(R.string.update_versions, release.versionName, BuildConfig.VERSION_NAME)) = look(message, busy = false)

    private fun look(message: String, busy: Boolean) {
        text.text = message
        bar.visibility = if (busy) View.VISIBLE else View.GONE
        (go.parent as? ViewGroup)?.visibility = if (busy) View.GONE else View.VISIBLE
    }

    private fun start() {
        if (job?.isActive == true) return
        if (!Updater.allowed(activity)) {
            askedPermission = true
            ask(activity.getString(R.string.allow_installs))
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        askedPermission = false
        // Android's answer; null = the person said no in its dialog.
        Updater.onInstallResult = { error -> if (error == null) ask() else ask(activity.getString(R.string.update_failed, error)) }
        job = activity.lifecycleScope.launch {
            try {
                bar.isIndeterminate = false
                bar.progress = 0
                look(activity.getString(R.string.downloading, 0), busy = true)
                Updater.update(activity, release) {
                    bar.progress = it
                    text.text = activity.getString(R.string.downloading, it)
                    if (it == 100) { bar.isIndeterminate = true; text.text = activity.getString(R.string.installing) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ask(activity.getString(R.string.update_failed, e.message))
            }
        }
    }
}
