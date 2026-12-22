package com.ohav.tube

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Opened by the gear on the "You" tab, or by long-pressing the app icon → Settings. */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val status = TextView(this).apply {
            text = getString(R.string.version, BuildConfig.VERSION_NAME)
            setTextColor(getColor(R.color.text_dim))
        }
        val check = TextView(this).apply {
            setText(R.string.check_updates)
            textSize = 16f
            setTextColor(getColor(R.color.text))
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
        }
        check.setOnClickListener {
            check.isEnabled = false
            status.setText(R.string.checking)
            lifecycleScope.launch {
                try {
                    val release = Updater.newer()
                    if (release == null) status.setText(R.string.up_to_date)
                    else {
                        status.text = getString(R.string.update_available, release.versionName)
                        Updater.offer(this@SettingsActivity, release) {
                            lifecycleScope.launch {
                                Updater.update(this@SettingsActivity, release) { status.text = getString(R.string.downloading, it) }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status.text = getString(R.string.update_failed, e.message)
                } finally {
                    check.isEnabled = true
                }
            }
        }
        // Same layout as the YouTube app's settings: back arrow and title, then plain rows with small headings.
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(heading(R.string.playback))
            addView(Switch(context).apply {
                setText(R.string.sponsorblock)
                textSize = 16f
                isChecked = prefs.sponsorBlock
                setOnCheckedChangeListener { _, on -> prefs.sponsorBlock = on }
            }, row())
            addView(heading(R.string.on_leave))
            addView(RadioGroup(context).apply {
                listOf(R.string.leave_pip, R.string.leave_audio, R.string.leave_stop).forEachIndexed { i, label ->
                    addView(RadioButton(context).apply {
                        id = i + 1
                        setText(label)
                        textSize = 16f
                        minHeight = dp(48)
                        setPadding(dp(12), 0, 0, 0)
                    }, RadioGroup.LayoutParams(-1, -2))
                }
                check(prefs.onLeave + 1)
                setOnCheckedChangeListener { _, id -> if (id > 0) prefs.onLeave = id - 1 }
            }, row())
            addView(heading(R.string.about))
            addView(check, row())
            addView(status, row())
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_back)
                imageTintList = ColorStateList.valueOf(getColor(R.color.text))
                contentDescription = getString(R.string.back)
                background = null
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(TextView(context).apply { setText(R.string.settings); textSize = 20f; setTextColor(getColor(R.color.text)) })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.page))
            addView(bar)
            addView(ScrollView(context).apply { addView(rows) })
        })
    }

    private fun heading(label: Int) = TextView(this).apply {
        setText(label)
        textSize = 14f
        setTextColor(getColor(R.color.text_dim))
        setPadding(dp(16), dp(20), dp(16), dp(4))
    }

    private fun row() = LinearLayout.LayoutParams(-1, -2).apply { marginStart = dp(16); marginEnd = dp(16) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
