package com.ohav.tubetv

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** What the TV's own decoder can play, for assets/tv.js: `{"vp9":[4096,2176], ...}`. H.264 is taken for granted. */
object Chip {
    private val KINDS = mapOf("video/x-vnd.on2.vp9" to "vp9", "video/av01" to "av01", "video/hevc" to "hev1")
    private val SOFTWARE = listOf("OMX.google.", "OMX.ffmpeg.", "c2.android.", "c2.google.")

    fun formats(): JSONObject {
        val found = JSONObject()
        val decoders = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && hardware(it) } }.getOrDefault(emptyList())
        for ((mime, name) in KINDS) {
            // Some makers' descriptions are broken enough to throw.
            val sizes = decoders.mapNotNull { info ->
                runCatching {
                    val type = info.supportedTypes.firstOrNull { it.equals(mime, true) } ?: return@runCatching null
                    info.getCapabilitiesForType(type).videoCapabilities?.let { it.supportedWidths.upper to it.supportedHeights.upper }
                }.getOrNull()
            }
            val best = sizes.maxByOrNull { (w, h) -> w.toLong() * h } ?: continue
            found.put(name, JSONArray().put(best.first).put(best.second))
        }
        return found
    }

    private fun hardware(info: MediaCodecInfo) =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else SOFTWARE.none { info.name.startsWith(it, true) }
}
