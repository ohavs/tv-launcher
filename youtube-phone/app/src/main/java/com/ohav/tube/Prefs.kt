package com.ohav.tube

import android.content.Context
import androidx.core.content.edit

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("tube", Context.MODE_PRIVATE)
    var sponsorBlock: Boolean
        get() = p.getBoolean("sponsorBlock", true)
        set(v) = p.edit { putBoolean("sponsorBlock", v) }
    /** What a playing video does when the app is left. With the screen off it always plays on. */
    var onLeave: Int
        get() = p.getInt("onLeave", LEAVE_PIP)
        set(v) = p.edit { putInt("onLeave", v) }
    var lastUpdateCheck: Long
        get() = p.getLong("lastUpdateCheck", 0)
        set(v) = p.edit { putLong("lastUpdateCheck", v) }

    companion object {
        const val LEAVE_PIP = 0
        const val LEAVE_AUDIO = 1
        const val LEAVE_STOP = 2
    }
}
