package com.ohav.tube

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object Thumbnails {
    private var last: Pair<String, Bitmap>? = null

    /** The video's still, cut to 16:9 (hqdefault is 4:3 with black bars). */
    suspend fun load(id: String): Bitmap? {
        last?.let { if (it.first == id) return it.second }
        val full = picture("https://i.ytimg.com/vi/$id/hqdefault.jpg") ?: return null
        val height = full.width * 9 / 16
        val still = if (height >= full.height) full else Bitmap.createBitmap(full, 0, (full.height - height) / 2, full.width, height)
        last = id to still
        return still
    }

    /** A picture from YouTube's own image servers; anything else is refused. */
    suspend fun picture(address: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL(address)
            if (url.protocol != "https" || HOSTS.none { url.host == it || url.host.endsWith(".$it") }) return@runCatching null
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            try {
                conn.inputStream.use(BitmapFactory::decodeStream)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private val HOSTS = listOf("ytimg.com", "ggpht.com", "googleusercontent.com")
}
