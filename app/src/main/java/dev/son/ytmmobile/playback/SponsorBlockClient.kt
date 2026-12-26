// SPDX-License-Identifier: GPL-3.0-only
// Privacy-preserving SponsorBlock skip segments adapted from grapedjuice/ytm-rs 6a6d49b (sponsorblock.rs).
package dev.son.ytmmobile.playback

import org.json.JSONArray
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs

data class SkipSegment(
    val startSec: Double,
    val endSec: Double,
    val videoDurationSec: Double = 0.0,
) {
    val startMs: Long get() = (startSec * 1000.0).toLong()
    val endMs: Long get() = (endSec * 1000.0).toLong()

    fun fits(durationSec: Double): Boolean =
        videoDurationSec <= 0.0 || durationSec <= 0.0 || abs(videoDurationSec - durationSec) < 3.0
}

class SponsorBlockClient {
    private val cache = ConcurrentHashMap<String, List<SkipSegment>>()

    fun segments(videoId: String): List<SkipSegment> {
        cache[videoId]?.let { return it }
        val result = runCatching { fetch(videoId) }.getOrDefault(emptyList())
        if (cache.size > 200) cache.clear()
        cache[videoId] = result
        return result
    }

    private fun fetch(videoId: String): List<SkipSegment> {
        val prefix = sha256Prefix4(videoId)
        val cats = URLEncoder.encode(CATEGORIES, "UTF-8")
        val url = "$API/$prefix?categories=$cats&actionType=skip"
        val conn = (URL(url).openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 6_000
            conn.readTimeout = 8_000
            if (conn.responseCode == 404) return emptyList()
            if (conn.responseCode !in 200..299) return emptyList()
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return parseResponse(text, videoId)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val API = "https://sponsor.ajay.app/api/skipSegments"
        private const val CATEGORIES = """["music_offtopic","sponsor","selfpromo","interaction"]"""

        internal fun sha256Prefix4(videoId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray(Charsets.UTF_8))
            return "%02x%02x".format(digest[0], digest[1])
        }

        internal fun parseResponse(json: String, videoId: String): List<SkipSegment> {
            val arr = JSONArray(json)
            val out = mutableListOf<SkipSegment>()
            for (i in 0 until arr.length()) {
                val video = arr.optJSONObject(i) ?: continue
                if (video.optString("videoID") != videoId) continue
                val segs = video.optJSONArray("segments") ?: continue
                for (j in 0 until segs.length()) {
                    val s = segs.optJSONObject(j) ?: continue
                    if (s.optString("actionType") != "skip") continue
                    val pair = s.optJSONArray("segment") ?: continue
                    if (pair.length() < 2) continue
                    val start = pair.optDouble(0, -1.0)
                    val end = pair.optDouble(1, -1.0)
                    val dur = s.optDouble("videoDuration", 0.0)
                    if (start >= 0.0 && end > start + 0.5) {
                        out.add(SkipSegment(start, end, dur))
                    }
                }
            }
            return out.sortedBy { it.startSec }
        }
    }
}
