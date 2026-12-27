// SPDX-License-Identifier: GPL-3.0-only
// Multi-source synced karaoke lyrics repository (Better Lyrics proxy, Unison, LRCLib, YouTube Music)
// adapted from grapedjuice/ytm-rs 6a6d49b (lyrics.rs).
package dev.son.gleo.lyrics

import android.content.Context
import androidx.core.content.edit
import dev.son.gleo.BuildConfig
import dev.son.gleo.api.MusicApi
import dev.son.gleo.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs

class LyricsRepository(
    private val api: MusicApi,
    private val cacheDir: File? = null,
    context: Context? = null,
) {
    private val memoryLock = Any()
    private val memory = object : LinkedHashMap<String, LyricsResult>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsResult>?): Boolean =
            size > MAX_MEMORY_ENTRIES
    }
    private val offsetPrefs = context?.applicationContext?.getSharedPreferences("gleo_lyrics_offsets", Context.MODE_PRIVATE)
    val translator = LyricsTranslator(cacheDir?.let { File(it, "translations") })

    fun clearMemoryCache() {
        synchronized(memoryLock) { memory.clear() }
    }

    fun getOffsetMs(videoId: String): Int = offsetPrefs?.getInt(videoId, 0) ?: 0

    fun setOffsetMs(videoId: String, offsetMs: Int) {
        val clamped = offsetMs.coerceIn(-5_000, 5_000)
        offsetPrefs?.edit {
            if (clamped == 0) remove(videoId) else putInt(videoId, clamped)
        }
    }

    fun readSavedLyrics(videoId: String): LyricsTrack? = runCatching {
        val file = cacheDir?.let { File(it, "$videoId.json") } ?: return null
        if (!file.exists()) return null
        LyricsTrack.fromJson(JSONObject(file.readText(Charsets.UTF_8)))
    }.getOrNull()

    fun saveLyricsForOffline(videoId: String, track: LyricsTrack) {
        val dir = cacheDir ?: return
        runCatching {
            dir.mkdirs()
            File(dir, "$videoId.json").writeText(track.toJson().toString(), Charsets.UTF_8)
        }
    }

    suspend fun fetch(track: Track, durationMs: Int): LyricsResult = coroutineScope {
        synchronized(memoryLock) { memory[track.id] }?.let { return@coroutineScope it }
        val durSec = (durationMs / 1000).takeIf { it > 0 } ?: track.durationSec ?: 0
        val effectiveDurMs = if (durationMs > 0) durationMs else durSec * 1000

        val bLyricsDef = async(Dispatchers.IO) { runCatching { fetchBetterLyrics(track, durSec, effectiveDurMs) }.getOrDefault(emptyList()) }
        val unisonDef = async(Dispatchers.IO) { runCatching { fetchUnison(track, durSec, effectiveDurMs) }.getOrDefault(emptyList()) }
        val lrclibDef = async(Dispatchers.IO) { runCatching { fetchLrcLib(track, durSec, effectiveDurMs) }.getOrDefault(emptyList()) }
        val ytPlainDef = async(Dispatchers.IO) { runCatching { fetchYoutubePlain(track.id) }.getOrNull() }

        val combined = mutableListOf<LyricsTrack>()
        combined.addAll(bLyricsDef.await())
        combined.addAll(unisonDef.await())
        combined.addAll(lrclibDef.await())
        ytPlainDef.await()?.let { combined.add(it) }

        // If offline and nothing came from network, fall back to saved disk cache.
        if (combined.isEmpty()) {
            readSavedLyrics(track.id)?.let { combined.add(it) }
        }

        val ordered = combined
            .filter { it.lines.isNotEmpty() }
            .distinctBy { it.providerKey }
            .sortedBy { providerRank(it.providerKey, it.syncKind) }

        val result = LyricsResult(ordered)
        if (ordered.isNotEmpty()) {
            synchronized(memoryLock) { memory[track.id] = result }
            saveLyricsForOffline(track.id, ordered.first())
        }
        result
    }

    private fun fetchBetterLyrics(track: Track, durSec: Int, durMs: Int): List<LyricsTrack> {
        val form = buildList {
            add("videoId" to track.id)
            if (track.title.isNotBlank()) add("song" to track.title)
            if (track.artistText.isNotBlank()) add("artist" to track.artistText)
            if (durSec > 0) add("duration" to durSec.toString())
            track.album?.name?.takeIf { it.isNotBlank() }?.let { add("album" to it) }
        }
        val body = form.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val conn = (URL("${LYRICS_PROXY}v2/lyrics").openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 14_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return emptyList()
            val sse = conn.inputStream.bufferedReader().use { it.readText() }
            return parseBetterLyricsSse(sse, durMs)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchUnison(track: Track, durSec: Int, durMs: Int): List<LyricsTrack> {
        val params = buildList {
            add("v" to track.id)
            add("song" to track.title)
            add("artist" to track.artistText)
            add("duration" to durSec.toString())
            track.album?.name?.takeIf { it.isNotBlank() }?.let { add("album" to it) }
        }
        val query = params.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val conn = (URL("$UNISON_API?$query").openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode !in 200..299) return emptyList()
            val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val data = root.optJSONObject("data") ?: return emptyList()
            val format = data.optString("format")
            val text = data.optString("lyrics")
            if (text.isBlank()) return emptyList()
            return when (format) {
                "ttml" -> {
                    val t = LyricsParser.parseTtml(text, durMs)
                    if (t.lines.isEmpty()) emptyList()
                    else listOf(
                        LyricsTrack(
                            providerKey = if (t.wordSynced) "unison-richsynced" else "unison-synced",
                            providerName = "Unison",
                            syncKind = if (t.wordSynced) SyncKind.SYLLABLE else SyncKind.LINE,
                            lines = t.lines,
                            language = t.language,
                        )
                    )
                }
                "lrc" -> {
                    val (lines, hasWords) = LyricsParser.parseLrc(text, durMs)
                    if (lines.isEmpty()) emptyList()
                    else listOf(
                        LyricsTrack(
                            providerKey = if (hasWords || data.optString("syncType") == "richsync") "unison-wordsynced" else "unison-synced",
                            providerName = "Unison",
                            syncKind = if (hasWords || data.optString("syncType") == "richsync") SyncKind.WORD else SyncKind.LINE,
                            lines = lines,
                            language = data.optString("language").ifBlank { null },
                        )
                    )
                }
                "plain" -> {
                    val lines = LyricsParser.parsePlain(text)
                    if (lines.isEmpty()) emptyList()
                    else listOf(LyricsTrack("unison-plain", "Unison", SyncKind.UNSYNCED, lines))
                }
                else -> emptyList()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchLrcLib(track: Track, durSec: Int, durMs: Int): List<LyricsTrack> {
        val bareTitle = bareSongTitle(track.title)
        val mainArtist = track.artists.firstOrNull()?.name?.trim().orEmpty()
        if (bareTitle.isBlank()) return emptyList()
        val params = buildList {
            add("track_name" to bareTitle)
            if (mainArtist.isNotBlank()) add("artist_name" to mainArtist)
        }
        val query = params.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val conn = (URL("$LRCLIB_SEARCH?$query").openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode !in 200..299) return emptyList()
            val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            val candidates = buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(it) }
                }
            }
            val matching = if (durSec > 0) {
                candidates.filter { item ->
                    val d = item.optDouble("duration", -1.0)
                    d <= 0.0 || abs(d - durSec) <= 4.0
                }.ifEmpty { candidates }
            } else candidates

            val out = mutableListOf<LyricsTrack>()
            val bestSynced = matching.firstOrNull { !it.optString("syncedLyrics").isNullOrBlank() }
            if (bestSynced != null) {
                val (lines, hasWords) = LyricsParser.parseLrc(bestSynced.optString("syncedLyrics"), durMs)
                if (lines.isNotEmpty()) {
                    out.add(
                        LyricsTrack(
                            providerKey = "lrclib-synced",
                            providerName = "LRCLib",
                            syncKind = if (hasWords) SyncKind.WORD else SyncKind.LINE,
                            lines = lines,
                        )
                    )
                }
            }
            if (out.isEmpty()) {
                val bestPlain = matching.firstOrNull { !it.optString("plainLyrics").isNullOrBlank() }
                if (bestPlain != null) {
                    val lines = LyricsParser.parsePlain(bestPlain.optString("plainLyrics"))
                    if (lines.isNotEmpty()) {
                        out.add(LyricsTrack("lrclib-plain", "LRCLib", SyncKind.UNSYNCED, lines))
                    }
                }
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchYoutubePlain(videoId: String): LyricsTrack? {
        val text = api.plainLyrics(videoId) ?: return null
        val lines = LyricsParser.parsePlain(text)
        return if (lines.isEmpty()) null
        else LyricsTrack("yt-lyrics", "YouTube Music", SyncKind.UNSYNCED, lines)
    }

    companion object {
        private const val MAX_MEMORY_ENTRIES = 40
        private const val LYRICS_PROXY = "https://ytm-rs-lyrics.grapedjuice.workers.dev/"
        private const val UNISON_API = "https://unison.betterlyrics.org/lyrics"
        private const val LRCLIB_SEARCH = "https://lrclib.net/api/search"
        private val USER_AGENT = "Gleo/${BuildConfig.VERSION_NAME} (https://github.com/truongsonphan187-cmd/gleo)"

        private val PRIORITY = listOf(
            "bLyrics-richsynced",
            "unison-richsynced",
            "binimum-richsynced",
            "unison-wordsynced",
            "bLyrics-synced",
            "unison-synced",
            "binimum-synced",
            "lrclib-synced",
            "legato-synced",
            "unison-plain",
            "lrclib-plain",
            "yt-lyrics",
        )

        private fun providerRank(key: String, syncKind: SyncKind): Int {
            val idx = PRIORITY.indexOf(key)
            if (idx >= 0) return idx
            return when (syncKind) {
                SyncKind.SYLLABLE -> 20
                SyncKind.WORD -> 21
                SyncKind.LINE -> 22
                SyncKind.UNSYNCED -> 23
            }
        }

        private fun bareSongTitle(title: String): String =
            title.replace(Regex("""\s*[\(\[](feat\.?|ft\.?|official|audio|lyric|mv)[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
                .trim()

        internal fun parseBetterLyricsSse(sse: String, durMs: Int): List<LyricsTrack> {
            val out = mutableListOf<LyricsTrack>()
            for (line in sse.lineSequence()) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("data:")) continue
                val payload = trimmed.removePrefix("data:").trim()
                if (!payload.startsWith("{")) continue
                val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                val provider = obj.optString("provider").ifBlank { obj.optString("source") }
                val rawTtml = obj.optString("ttml").ifBlank {
                    obj.optJSONObject("data")?.optString("ttml").orEmpty()
                }
                val rawLrc = obj.optString("lrc").ifBlank {
                    obj.optString("syncedLyrics").ifBlank {
                        obj.optJSONObject("data")?.optString("lrc").orEmpty()
                    }
                }
                val rawLyrics = obj.optString("lyrics").ifBlank {
                    obj.optJSONObject("data")?.optString("lyrics").orEmpty()
                }
                val label = when {
                    provider.contains("bini", ignoreCase = true) -> "BiniLyrics"
                    provider.contains("lrclib", ignoreCase = true) -> "LRCLib"
                    provider.contains("legato", ignoreCase = true) -> "KuGou"
                    else -> "Better Lyrics"
                }
                if (rawTtml.contains("<tt")) {
                    val parsed = LyricsParser.parseTtml(rawTtml, durMs)
                    if (parsed.lines.isNotEmpty()) {
                        val key = if (parsed.wordSynced) "${provider.ifBlank { "bLyrics" }}-richsynced"
                        else "${provider.ifBlank { "bLyrics" }}-synced"
                        out.add(
                            LyricsTrack(
                                providerKey = key,
                                providerName = label,
                                syncKind = if (parsed.wordSynced) SyncKind.SYLLABLE else SyncKind.LINE,
                                lines = parsed.lines,
                                language = parsed.language,
                            )
                        )
                    }
                } else if (rawLrc.contains("[") || rawLyrics.trimStart().startsWith("[")) {
                    val text = rawLrc.ifBlank { rawLyrics }
                    val (lines, hasWords) = LyricsParser.parseLrc(text, durMs)
                    if (lines.isNotEmpty()) {
                        out.add(
                            LyricsTrack(
                                providerKey = "${provider.ifBlank { "bLyrics" }}-synced",
                                providerName = label,
                                syncKind = if (hasWords) SyncKind.WORD else SyncKind.LINE,
                                lines = lines,
                            )
                        )
                    }
                }
            }
            return out
        }
    }
}
