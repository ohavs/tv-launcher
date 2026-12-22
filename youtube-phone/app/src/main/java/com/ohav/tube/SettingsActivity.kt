package com.ohav.tube

import android.app.AppOpsManager
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Opened by the gear on the "You" tab, or by long-pressing the app icon → Settings. Laid out as the YouTube app's own. */
class SettingsActivity : ComponentActivity() {
    private val prefs by lazy { Prefs(this) }
    private lateinit var leave: Row
    private val leaveOptions = listOf(R.string.leave_pip, R.string.leave_audio, R.string.leave_stop)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        leave = leaveRow()
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
            addView(heading(R.string.account))
            addView(site(R.drawable.ic_person, R.string.google_account, null, "https://myaccount.google.com/"))
            addView(site(R.drawable.ic_history, R.string.history, null, Links.HOME + "feed/history"))
            addView(site(R.drawable.ic_settings, R.string.site_settings, R.string.site_settings_more, Links.HOME + "select_site"))
            addView(heading(R.string.shorts))
            addView(switchRow(R.drawable.ic_shorts, R.string.shorts_tab, R.string.shorts_tab_more, prefs.shortsTab) { prefs.shortsTab = it })
            addView(switchRow(R.drawable.ic_home, R.string.shorts_feed, R.string.shorts_feed_more, prefs.shortsFeed) { prefs.shortsFeed = it })
            addView(heading(R.string.video_audio))
            addView(leave)
            addView(skipRow())
            addView(switchRow(R.drawable.ic_dislike, R.string.dislikes, R.string.dislikes_more, prefs.dislikes) { prefs.dislikes = it })
            addView(heading(R.string.about))
            addView(updateRow())
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.page))
            addView(topBar())
            addView(ScrollView(context).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun topBar() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageButton(context).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(getColor(R.color.text))
            contentDescription = getString(R.string.back)
            setBackgroundResource(R.drawable.ripple_round)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4); marginEnd = dp(8); topMargin = dp(4); bottomMargin = dp(4) })
        addView(label(getString(R.string.settings), 20f, bold = true).also { ViewCompat.setAccessibilityHeading(it, true) })
    }

    private fun heading(text: Int) = label(getString(text), 14f, R.color.text_dim, bold = true).apply {
        setPadding(dp(16), dp(20), dp(16), dp(8))
        ViewCompat.setAccessibilityHeading(this, true)
    }

    /** A page of the site itself, opened in the main screen. */
    private fun site(icon: Int, title: Int, summary: Int?, url: String) = Row(this, icon, getString(title), summary?.let(::getString)) {
        startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_PAGE).setData(Uri.parse(url)))
        finish()
    }

    override fun onResume() {
        super.onResume()
        leave.summary = leaveSummary() // the phone's settings may have changed meanwhile
    }

    private fun leaveRow() = Row(this, R.drawable.ic_pip, getString(R.string.on_leave)) {
        if (pipBlocked()) {
            startActivity(Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS", Uri.fromParts("package", packageName, null)))
        } else Sheet.choose(this, R.string.on_leave, leaveOptions, prefs.onLeave) {
            prefs.onLeave = it
            leave.summary = leaveSummary()
        }
    }

    private fun leaveSummary() = getString(if (pipBlocked()) R.string.pip_blocked else leaveOptions[prefs.onLeave])

    /** The small window was chosen here but is turned off for this app in the phone's own settings. */
    private fun pipBlocked(): Boolean {
        if (prefs.onLeave != Prefs.LEAVE_PIP) return false
        val ops = getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), packageName)
        return mode != AppOpsManager.MODE_ALLOWED && mode != AppOpsManager.MODE_DEFAULT
    }

    private fun skipRow(): Row {
        fun summary() = SponsorBlock.Category.entries.filter { it.id in prefs.skipped }.joinToString(" · ") { getString(it.title) }.ifEmpty { getString(R.string.off) }
        lateinit var row: Row
        row = Row(this, R.drawable.ic_skip, getString(R.string.skips), summary()) {
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(8)) }
            for (kind in SponsorBlock.Category.entries) list.addView(switchRow(R.drawable.ic_skip, kind.title, kind.more, kind.id in prefs.skipped) { on ->
                prefs.skipped = if (on) prefs.skipped + kind.id else prefs.skipped - kind.id
                row.summary = summary()
            })
            Sheet(this, getString(R.string.skips)).apply { scrolling(list) }.show()
        }
        return row
    }

    private fun updateRow(): Row {
        lateinit var row: Row
        row = Row(this, R.drawable.ic_update, getString(R.string.check_updates), getString(R.string.version, BuildConfig.VERSION_NAME)) {
            row.isEnabled = false
            row.summary = getString(R.string.checking)
            lifecycleScope.launch {
                try {
                    val release = Updater.newer()
                    prefs.lastUpdateCheck = System.currentTimeMillis()
                    if (release == null) row.summary = getString(R.string.up_to_date, BuildConfig.VERSION_NAME)
                    else {
                        row.summary = getString(R.string.update_versions, release.versionName, BuildConfig.VERSION_NAME)
                        UpdateSheet(this@SettingsActivity, release).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    row.summary = getString(R.string.check_failed)
                } finally {
                    row.isEnabled = true
                }
            }
        }
        return row
    }
}
