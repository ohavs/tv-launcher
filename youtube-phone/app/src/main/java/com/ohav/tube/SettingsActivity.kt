package com.ohav.tube

import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Opened by long-pressing the app icon → Settings. */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val status = TextView(this).apply {
            text = getString(R.string.version, BuildConfig.VERSION_NAME)
            setPadding(0, pad / 2, 0, 0)
        }
        val check = Button(this).apply { setText(R.string.check_updates) }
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
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(Switch(this@SettingsActivity).apply {
                setText(R.string.sponsorblock)
                textSize = 16f
                isChecked = prefs.sponsorBlock
                setPadding(0, 0, 0, pad)
                setOnCheckedChangeListener { _, on -> prefs.sponsorBlock = on }
            })
            addView(TextView(this@SettingsActivity).apply { setText(R.string.on_leave); textSize = 16f })
            addView(RadioGroup(this@SettingsActivity).apply {
                setPadding(0, 0, 0, pad)
                listOf(R.string.leave_pip, R.string.leave_audio, R.string.leave_stop).forEachIndexed { i, label ->
                    addView(RadioButton(context).apply { id = i + 1; setText(label); textSize = 16f })
                }
                check(prefs.onLeave + 1)
                setOnCheckedChangeListener { _, id -> if (id > 0) prefs.onLeave = id - 1 }
            })
            addView(check)
            addView(status)
        })
    }
}
