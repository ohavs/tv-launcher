package com.ohav.tube

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Opened by the gear on the "You" tab, or by long-pressing the app icon → Settings. Laid out as the YouTube app's own. */
class SettingsActivity : ComponentActivity() {
    private val prefs by lazy { Prefs(this) }
    private val leaveOptions = listOf(R.string.leave_pip, R.string.leave_audio, R.string.leave_stop)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
            addView(heading(R.string.account))
            addView(site(R.drawable.ic_person, R.string.google_account, null, "https://myaccount.google.com/"))
            addView(site(R.drawable.ic_history, R.string.history, null, Links.HOME + "feed/history"))
            addView(site(R.drawable.ic_settings, R.string.site_settings, R.string.site_settings_more, Links.HOME + "select_site"))
            addView(heading(R.string.video_audio))
            addView(leaveRow())
            addView(sponsorRow())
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

    private fun leaveRow(): Row {
        lateinit var row: Row
        row = Row(this, R.drawable.ic_pip, getString(R.string.on_leave), getString(leaveOptions[prefs.onLeave])) {
            Sheet.choose(this, R.string.on_leave, leaveOptions, prefs.onLeave) {
                prefs.onLeave = it
                row.summary = getString(leaveOptions[it])
            }
        }
        return row
    }

    @Suppress("UseSwitchCompatOrMaterialCode")
    private fun sponsorRow(): Row {
        // The row is the button; the switch only shows the state.
        val switch = Switch(this).apply {
            isChecked = prefs.sponsorBlock
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        lateinit var row: Row
        fun tell() { if (Build.VERSION.SDK_INT >= 30) row.stateDescription = getString(if (prefs.sponsorBlock) R.string.on else R.string.off) }
        row = Row(this, R.drawable.ic_skip, getString(R.string.sponsorblock), getString(R.string.sponsorblock_more), switch) {
            prefs.sponsorBlock = !prefs.sponsorBlock
            switch.isChecked = prefs.sponsorBlock
            tell()
        }
        tell()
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
