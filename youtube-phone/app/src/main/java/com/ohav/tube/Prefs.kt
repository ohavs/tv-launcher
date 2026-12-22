package com.ohav.tube

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("tube", Context.MODE_PRIVATE)
    /** Which kinds of segments are jumped over; see [SponsorBlock.Category]. */
    var skipped: Set<String>
        get() = p.getStringSet("skipped", null)
            // Up to 1.0.22 there was one switch for all of it.
            ?: if (p.getBoolean("sponsorBlock", true)) SponsorBlock.Category.entries.filter { it.byDefault }.map { it.id }.toSet() else emptySet()
        set(v) = p.edit { putStringSet("skipped", v) }
    var dislikes: Boolean
        get() = p.getBoolean("dislikes", true)
        set(v) = p.edit { putBoolean("dislikes", v) }
    var shortsTab: Boolean
        get() = p.getBoolean("shortsTab", true)
        set(v) = p.edit { putBoolean("shortsTab", v) }
    var shortsFeed: Boolean
        get() = p.getBoolean("shortsFeed", true)
        set(v) = p.edit { putBoolean("shortsFeed", v) }
    /** What a playing video does when the app is left. With the screen off it always plays on. */
    var onLeave: Int
        get() = p.getInt("onLeave", LEAVE_PIP)
        set(v) = p.edit { putInt("onLeave", v) }
    var lastUpdateCheck: Long
        get() = p.getLong("lastUpdateCheck", 0)
        set(v) = p.edit { putLong("lastUpdateCheck", v) }

    /** The part of the settings that assets/tube.js follows. */
    fun forPage(): JSONObject = JSONObject().put("shortsTab", shortsTab).put("shortsFeed", shortsFeed)

    companion object {
        const val LEAVE_PIP = 0
        const val LEAVE_AUDIO = 1
        const val LEAVE_STOP = 2
    }
}
