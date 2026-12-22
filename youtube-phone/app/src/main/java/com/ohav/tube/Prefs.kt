package com.ohav.tube

import android.content.Context
import androidx.core.content.edit

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("tube", Context.MODE_PRIVATE)
    var sponsorBlock: Boolean
        get() = p.getBoolean("sponsorBlock", true)
        set(v) = p.edit { putBoolean("sponsorBlock", v) }
    var lastUpdateCheck: Long
        get() = p.getLong("lastUpdateCheck", 0)
        set(v) = p.edit { putLong("lastUpdateCheck", v) }
}
