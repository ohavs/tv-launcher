package com.ohav.tube

import android.graphics.Rect
import org.json.JSONObject

/** What the player page reports; the media notification, picture-in-picture and mini player show it. */
data class NowPlaying(
    val id: String,
    val title: String,
    val channel: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val rate: Float,
    val width: Int,
    val height: Int,
    /** The video's rectangle in the page, in dp. */
    val box: Rect,
) {
    val portrait get() = height > width

    companion object {
        fun parse(m: JSONObject): NowPlaying? {
            val id = m.optString("id").takeIf(Links::isVideoId) ?: return null
            return NowPlaying(
                id, m.optString("title"), m.optString("channel"), m.optBoolean("on"),
                (m.optDouble("pos", 0.0) * 1000).toLong(), (m.optDouble("dur", 0.0) * 1000).toLong(),
                m.optDouble("rate", 1.0).toFloat(), m.optInt("w"), m.optInt("h"),
                m.optJSONArray("box")?.let { Rect(it.optInt(0), it.optInt(1), it.optInt(2), it.optInt(3)) } ?: Rect(),
            )
        }
    }
}

/** Ties the activity (owner of the player page) to [PlaybackService] (notification, lock screen, headset). */
object Playback {
    var now: NowPlaying? = null
        private set
    /** play, pause, next, prev, close; or seek with a position in ms. */
    var control: ((command: String, positionMs: Long) -> Unit)? = null

    fun update(context: android.content.Context, state: NowPlaying) {
        now = state
        val service = PlaybackService.running
        if (service != null) service.show(state)
        else if (state.playing) runCatching {
            context.startForegroundService(android.content.Intent(context, PlaybackService::class.java))
        }
    }

    fun stop() {
        now = null
        PlaybackService.running?.stopSelf()
    }
}
