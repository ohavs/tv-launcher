package com.ohav.tubetv

import android.content.Context
import androidx.core.content.edit

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("tube", Context.MODE_PRIVATE)
    var skipSponsors: Boolean
        get() = p.getBoolean("skipSponsors", true)
        set(v) = p.edit { putBoolean("skipSponsors", v) }
    var lastUpdateCheck: Long
        get() = p.getLong("lastUpdateCheck", 0)
        set(v) = p.edit { putLong("lastUpdateCheck", v) }
    /** How many times the app told where its menu is. */
    var hints: Int
        get() = p.getInt("hints", 0)
        set(v) = p.edit { putInt("hints", v) }
}
