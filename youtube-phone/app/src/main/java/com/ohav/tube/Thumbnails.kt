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
        return withContext(Dispatchers.IO) {
            runCatching {
                val conn = URL("https://i.ytimg.com/vi/$id/hqdefault.jpg").openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                try {
                    val full = conn.inputStream.use(BitmapFactory::decodeStream) ?: return@runCatching null
                    val height = full.width * 9 / 16
                    if (height >= full.height) full else Bitmap.createBitmap(full, 0, (full.height - height) / 2, full.width, height)
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        }?.also { last = id to it }
    }
}
