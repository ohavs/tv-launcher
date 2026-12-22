package com.ohav.tube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** How many dislikes a video has: YouTube hides it, the Return YouTube Dislike project estimates it. */
object Dislikes {
    suspend fun count(videoId: String): Long? = withContext(Dispatchers.IO) {
        val conn = URL("https://returnyoutubedislikeapi.com/votes?videoId=$videoId").openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        try {
            if (conn.responseCode != 200) return@withContext null
            parse(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    fun parse(body: String): Long? = JSONObject(body).takeUnless { it.optBoolean("deleted") }?.optLong("dislikes", -1)?.takeIf { it >= 0 }

    fun message(videoId: String, count: Long): JSONObject = JSONObject().put("t", "dislikes").put("id", videoId).put("count", count)
}
