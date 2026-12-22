package com.ohav.tube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** Community-marked segments of a video that most people skip (sponsor.ajay.app). */
object SponsorBlock {
    data class Segment(val start: Double, val end: Double, val category: String)

    enum class Category(val id: String, val title: Int, val more: Int, val done: Int, val byDefault: Boolean) {
        SPONSOR("sponsor", R.string.skip_sponsor, R.string.skip_sponsor_more, R.string.skipped_sponsor, true),
        SELF_PROMO("selfpromo", R.string.skip_selfpromo, R.string.skip_selfpromo_more, R.string.skipped_selfpromo, true),
        INTERACTION("interaction", R.string.skip_interaction, R.string.skip_interaction_more, R.string.skipped_interaction, true),
        INTRO("intro", R.string.skip_intro, R.string.skip_intro_more, R.string.skipped_intro, true),
        OUTRO("outro", R.string.skip_outro, R.string.skip_outro_more, R.string.skipped_outro, true),
        MUSIC("music_offtopic", R.string.skip_music, R.string.skip_music_more, R.string.skipped_music, true),
        PREVIEW("preview", R.string.skip_preview, R.string.skip_preview_more, R.string.skipped_preview, false),
        FILLER("filler", R.string.skip_filler, R.string.skip_filler_more, R.string.skipped_filler, false),
    }

    fun category(id: String) = Category.entries.firstOrNull { it.id == id } ?: Category.SPONSOR

    /**
     * Uses the hash-prefix endpoint, so the server never learns which video is playing:
     * it returns every video whose id hashes to the same 4-character prefix.
     */
    suspend fun segments(videoId: String, wanted: Set<String>): List<Segment> = withContext(Dispatchers.IO) {
        val prefix = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(4)
        val categories = URLEncoder.encode(JSONArray(wanted).toString(), "UTF-8")
        val conn = URL("https://sponsor.ajay.app/api/skipSegments/$prefix?categories=$categories").openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        try {
            if (conn.responseCode == 404) return@withContext emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val videos = JSONArray(body)
            (0 until videos.length()).map { videos.getJSONObject(it) }
                .firstOrNull { it.optString("videoID") == videoId }
                ?.optJSONArray("segments")
                ?.let { segs -> (0 until segs.length()).map { segs.getJSONObject(it) } }
                .orEmpty()
                .filter { it.optString("actionType", "skip") == "skip" && it.optString("category") in wanted }
                .mapNotNull { s ->
                    val range = s.optJSONArray("segment") ?: return@mapNotNull null
                    Segment(range.getDouble(0), range.getDouble(1), s.optString("category"))
                }
                .filter { it.end - it.start >= 1.0 }
        } finally {
            conn.disconnect()
        }
    }

    fun message(videoId: String, segments: List<Segment>): String = JSONObject()
        .put("t", "segments")
        .put("id", videoId)
        .put("s", JSONArray(segments.map { JSONArray().put(it.start).put(it.end).put(it.category) }))
        .toString()
}
