// SPDX-License-Identifier: GPL-3.0-only
// Direct audio stream resolution (VISIONOS, HLS itag 234, IOS_PRODUCER, xtags original track)
// adapted from grapedjuice/ytm-rs 6a6d49b (innertube.rs).
package dev.son.gleo.api

import dev.son.gleo.model.StreamInfo
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection

class StreamUnavailableException(val status: String = "UNPLAYABLE", val reason: String = "") :
    IOException("$status: $reason")

class StreamResolver(
    private val visitorProvider: () -> String,
) {
    private data class HlsEntry(val url: String, val fetchedAtMs: Long = System.currentTimeMillis()) {
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs - fetchedAtMs < HLS_CACHE_TTL_MS
    }

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, StreamInfo>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StreamInfo>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val hlsCache = object : LinkedHashMap<String, HlsEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HlsEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val hlsPreferredUntilMs = AtomicLong(0L)

    val preferHls: Boolean
        get() = System.currentTimeMillis() < hlsPreferredUntilMs.get()

    fun markProgressiveRefused() {
        hlsPreferredUntilMs.set(System.currentTimeMillis() + HLS_PREFER_TTL_MS)
    }

    fun invalidate(videoId: String) {
        synchronized(cacheLock) {
            cache.remove(videoId)
            hlsCache.remove(videoId)
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            cache.clear()
            hlsCache.clear()
        }
    }

    fun pruneExpired() {
        synchronized(cacheLock) {
            val iter = cache.entries.iterator()
            while (iter.hasNext()) {
                if (!iter.next().value.isFresh()) iter.remove()
            }
            val hIter = hlsCache.entries.iterator()
            while (hIter.hasNext()) {
                if (!hIter.next().value.isFresh()) hIter.remove()
            }
        }
    }

    fun cached(videoId: String): StreamInfo? =
        synchronized(cacheLock) { cache[videoId]?.takeIf { it.isFresh() } }

    fun cachedHls(videoId: String): String? =
        synchronized(cacheLock) { hlsCache[videoId]?.takeIf { it.isFresh() }?.url }

    /**
     * Pre-warms either the direct StreamInfo or (when progressive URLs are throttled)
     * the ready-to-play HLS audio playlist URL so upcoming track switches start immediately.
     */
    fun prefetch(videoId: String): String? {
        if (!VIDEO_ID_PATTERN.matches(videoId)) return null
        return if (preferHls) {
            cachedHls(videoId) ?: runCatching { resolveHlsPlaylistUrl(videoId) }.getOrNull()
        } else {
            if (cached(videoId) == null) runCatching { resolve(videoId) }
            null
        }
    }

    /**
     * Resolves an audio stream for [videoId], reusing a fresh cached StreamInfo unless
     * [forceRefresh] or [requiredTag] is requested. Falls back to IOS_PRODUCER if VISIONOS
     * refuses a Made-for-Kids video.
     */
    fun resolve(videoId: String, requiredTag: Int? = null, forceRefresh: Boolean = false): StreamInfo {
        require(VIDEO_ID_PATTERN.matches(videoId)) { "Invalid videoId" }
        if (!forceRefresh && requiredTag == null) {
            cached(videoId)?.let { return it }
        }
        val visitor = visitorProvider()
        val info = try {
            val resp = callPlayer(videoId, visitor, VISIONOS)
            pickAudio(resp, requiredTag)
        } catch (e: StreamUnavailableException) {
            // Made-for-Kids tracks refused by VISIONOS play via IOS_PRODUCER (AAC direct).
            val resp = callPlayer(videoId, visitor, IOS_PRODUCER)
            pickAudio(resp, requiredTag)
        }
        if (requiredTag == null) {
            synchronized(cacheLock) { cache[videoId] = info }
        }
        return info
    }

    /**
     * Resolves and caches the direct HLS audio playlist URL (itag 234 AAC-LC) when progressive URLs
     * are cut off at 1 MiB with HTTP 403. Reuses a fresh cached StreamInfo manifest when available
     * to avoid redundant /player round-trips.
     */
    fun resolveHlsPlaylistUrl(videoId: String, forceRefresh: Boolean = false): String {
        if (!forceRefresh) {
            cachedHls(videoId)?.let { return it }
        }
        var info = if (!forceRefresh) cached(videoId) else null
        if (info == null || info.hlsManifestUrl.isNullOrBlank()) {
            info = resolve(videoId, forceRefresh = forceRefresh || info != null)
        }
        val masterUrl = info.hlsManifestUrl
            ?: throw IOException("No HLS manifest in VISIONOS response")
        val master = try {
            fetchText(masterUrl, VISIONOS.ua)
        } catch (e: IOException) {
            if (forceRefresh) throw e
            val fresh = resolve(videoId, forceRefresh = true)
            val freshMaster = fresh.hlsManifestUrl ?: throw e
            info = fresh
            fetchText(freshMaster, VISIONOS.ua)
        }
        val playlistUrl = selectBestHlsAudioPlaylist(master, trackId = info.audioTrackId)
            ?: throw IOException("No stereo audio rendition in HLS manifest")
        synchronized(cacheLock) { hlsCache[videoId] = HlsEntry(playlistUrl) }
        return playlistUrl
    }

    private data class PlayerClient(
        val name: String,
        val id: String,
        val version: String,
        val ua: String,
        val model: String,
        val os: String,
        val osVersion: String,
    )

    private fun callPlayer(videoId: String, visitor: String, client: PlayerClient): JSONObject {
        val clientObj = JSONObject()
            .put("clientName", client.name)
            .put("clientVersion", client.version)
            .put("deviceMake", "Apple")
            .put("deviceModel", client.model)
            .put("userAgent", client.ua)
            .put("osName", client.os)
            .put("osVersion", client.osVersion)
            .put("hl", "en")
            .put("gl", "US")
        if (visitor.isNotBlank()) clientObj.put("visitorData", visitor)

        val body = JSONObject()
            .put("context", JSONObject().put("client", clientObj))
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)

        val conn = (URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", client.ua)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Origin", "https://www.youtube.com")
            conn.setRequestProperty("X-YouTube-Client-Name", client.id)
            conn.setRequestProperty("X-YouTube-Client-Version", client.version)
            if (visitor.isNotBlank()) conn.setRequestProperty("X-Goog-Visitor-Id", visitor)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Player HTTP $code")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            val playability = json.optJSONObject("playabilityStatus") ?: JSONObject()
            val status = playability.optString("status")
            if (status != "OK") {
                throw StreamUnavailableException(
                    status = status.ifBlank { "UNPLAYABLE" },
                    reason = playability.optString("reason"),
                )
            }
            return json
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchText(url: String, ua: String): String {
        val conn = (URL(url).openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", ua)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HLS HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val MAX_CACHE_ENTRIES = 120
        private const val HLS_PREFER_TTL_MS = 30L * 60_000L
        private const val HLS_CACHE_TTL_MS = 25L * 60_000L
        const val VISIONOS_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        private const val IOS_PRODUCER_UA = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        private val VIDEO_ID_PATTERN = Regex("[a-zA-Z0-9_-]{11}")

        // Protobuf key-value bytes for acont=original inside base64 xtags (innertube.rs:64-68)
        private val ORIGINAL_PAIR = byteArrayOf(
            0x05, 'a'.code.toByte(), 'c'.code.toByte(), 'o'.code.toByte(), 'n'.code.toByte(), 't'.code.toByte(),
            0x12, 0x08, 'o'.code.toByte(), 'r'.code.toByte(), 'i'.code.toByte(), 'g'.code.toByte(),
            'i'.code.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'l'.code.toByte(),
        )

        private val VISIONOS = PlayerClient(
            name = "VISIONOS",
            id = "101",
            version = "1.02",
            ua = VISIONOS_UA,
            model = "RealityDevice17,1",
            os = "visionOS",
            osVersion = "26.5.23O471",
        )

        private val IOS_PRODUCER = PlayerClient(
            name = "IOS_PRODUCER",
            id = "92",
            version = "0.147.945",
            ua = IOS_PRODUCER_UA,
            model = "iPhone16,2",
            os = "iPhone",
            osVersion = "18.3.2.22D82",
        )

        fun isOriginalAudio(xtags: String?): Boolean {
            if (xtags.isNullOrBlank()) return false
            val decoded = runCatching {
                Base64.getUrlDecoder().decode(xtags.trimEnd('='))
            }.getOrNull() ?: return false
            if (decoded.size < ORIGINAL_PAIR.size) return false
            outer@ for (i in 0..(decoded.size - ORIGINAL_PAIR.size)) {
                for (j in ORIGINAL_PAIR.indices) {
                    if (decoded[i + j] != ORIGINAL_PAIR[j]) continue@outer
                }
                return true
            }
            return false
        }

        fun pickAudio(resp: JSONObject, requiredTag: Int? = null): StreamInfo {
            val status = resp.optJSONObject("playabilityStatus")?.optString("status")
            if (status != "OK") {
                throw StreamUnavailableException(
                    status = status.orEmpty().ifBlank { "UNPLAYABLE" },
                    reason = resp.optJSONObject("playabilityStatus")?.optString("reason").orEmpty(),
                )
            }
            val streaming = resp.optJSONObject("streamingData") ?: JSONObject()
            val hlsManifest = streaming.optString("hlsManifestUrl").ifBlank { null }
            val formatsArr = streaming.optJSONArray("adaptiveFormats")
            val formats = buildList {
                if (formatsArr != null) {
                    for (i in 0 until formatsArr.length()) {
                        formatsArr.optJSONObject(i)?.let { add(it) }
                    }
                }
            }
            val aacFormat = selectAudioFormat(formats, 140)
            val aacTrackId = aacFormat?.optJSONObject("audioTrack")?.optString("id")?.ifBlank { null }

            for (tag in listOf(774, 141, 251, 140, 139)) {
                if (requiredTag != null && tag != requiredTag) continue
                val chosen = selectAudioFormat(formats, tag) ?: continue
                val url = chosen.optString("url")
                val size = chosen.optString("contentLength").toLongOrNull() ?: chosen.optLong("contentLength", 0L)
                if (size > 0L && url.startsWith("https://") && isGoogleVideoHost(url)) {
                    val dur = chosen.optString("approxDurationMs").toLongOrNull() ?: 0L
                    val trackId = chosen.optJSONObject("audioTrack")?.optString("id")?.ifBlank { null } ?: aacTrackId
                    return StreamInfo(
                        url = url,
                        size = size,
                        durationMs = dur,
                        loudnessDb = extractLoudnessDb(resp, chosen),
                        opus = tag == 251 || tag == 774,
                        itag = tag,
                        hlsManifestUrl = hlsManifest,
                        audioTrackId = trackId,
                    )
                }
            }
            throw IOException("No direct audio stream available")
        }

        internal fun selectAudioFormat(formats: List<JSONObject>, itag: Int): JSONObject? {
            val matching = formats.filter { it.optInt("itag") == itag }
            if (matching.isEmpty()) return null
            return matching.firstOrNull { isOriginalAudio(it.optString("xtags")) }
                ?: matching.firstOrNull { it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") == true }
                ?: matching.first()
        }

        internal fun extractLoudnessDb(resp: JSONObject, format: JSONObject): Float? {
            if (format.has("loudnessDb")) {
                val v = format.optDouble("loudnessDb", Double.NaN)
                if (!v.isNaN()) return v.toFloat()
            }
            val audioCfg = resp.optJSONObject("playerConfig")?.optJSONObject("audioConfig") ?: return null
            val track = audioCfg.optDouble("trackAbsoluteLoudnessLkfs", Double.NaN)
                .takeIf { !it.isNaN() }
                ?: audioCfg.optDouble("perceptualLoudnessDb", Double.NaN).takeIf { !it.isNaN() }
                ?: return null
            val target = audioCfg.optDouble("loudnessTargetLkfs", -14.0).takeIf { !it.isNaN() } ?: -14.0
            return (track - target).toFloat()
        }

        private val HLS_GROUP_PRIORITY = listOf("774", "251", "235", "141", "234", "140", "233")
        private val HLS_ATTR_PATTERN = Regex("""([A-Z0-9-]+)=("([^"]*)"|[^,]*)""")

        /**
         * Selects the highest-quality stereo audio rendition from a YouTube HLS master manifest,
         * preferring Opus 48 kHz (774/251) and high-bitrate stereo AAC (235/141/234) over low-bitrate
         * (233) or multi-channel 5.1 downmixes, while preserving the original audio track match
         * (`YT-EXT-AUDIO-CONTENT-ID`) to avoid AI-dubbed tracks.
         */
        internal fun selectBestHlsAudioPlaylist(master: String, trackId: String?): String? {
            data class AudioRendition(
                val groupId: String,
                val uri: String,
                val contentId: String?,
                val isDefault: Boolean,
                val channels: Int,
            )

            // Collect peak stream bandwidth advertised per AUDIO group in #EXT-X-STREAM-INF lines.
            val groupBandwidth = HashMap<String, Long>()
            for (line in master.lineSequence()) {
                if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
                val attrs = parseHlsAttributes(line.substringAfter(':'))
                val audioGroup = attrs["AUDIO"] ?: continue
                val bw = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                val prev = groupBandwidth[audioGroup] ?: 0L
                if (bw > prev) groupBandwidth[audioGroup] = bw
            }

            val renditions = master.lineSequence().mapNotNull { line ->
                if (!line.startsWith("#EXT-X-MEDIA:")) return@mapNotNull null
                val attrs = parseHlsAttributes(line.substringAfter(':'))
                if (attrs["TYPE"] != "AUDIO") return@mapNotNull null
                val groupId = attrs["GROUP-ID"]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val uri = attrs["URI"]?.takeIf {
                    it.startsWith("https://") && isGoogleVideoHost(it)
                } ?: return@mapNotNull null
                val ch = attrs["CHANNELS"]?.substringBefore('/')?.toIntOrNull() ?: 2
                AudioRendition(
                    groupId = groupId,
                    uri = uri,
                    contentId = attrs["YT-EXT-AUDIO-CONTENT-ID"],
                    isDefault = attrs["DEFAULT"] == "YES",
                    channels = ch,
                )
            }.toList()

            if (renditions.isEmpty()) return null

            // Prefer stereo (<= 2 ch) renditions for clean Bluetooth playback; fall back to any if none.
            val stereoPool = renditions.filter { it.channels <= 2 }.ifEmpty { renditions }
            val byGroup = stereoPool.groupBy { it.groupId }

            val bestGroupId = byGroup.keys.minWithOrNull(
                compareBy<String>(
                    { g -> HLS_GROUP_PRIORITY.indexOf(g).let { if (it >= 0) it else Int.MAX_VALUE } },
                    { g -> -(groupBandwidth[g] ?: 0L) },
                )
            ) ?: return null

            val candidates = byGroup[bestGroupId].orEmpty()
            return trackId?.let { id -> candidates.firstOrNull { it.contentId == id } }?.uri
                ?: candidates.firstOrNull { it.isDefault }?.uri
                ?: candidates.firstOrNull()?.uri
        }

        private fun parseHlsAttributes(raw: String): Map<String, String> {
            val map = HashMap<String, String>(8)
            for (match in HLS_ATTR_PATTERN.findAll(raw)) {
                val key = match.groupValues[1]
                val quoted = match.groupValues[3]
                val unquoted = match.groupValues[2]
                map[key] = if (unquoted.startsWith("\"")) quoted else unquoted
            }
            return map
        }

        internal fun parseHlsAudioPlaylist(master: String, group: String, trackId: String?): String? {
            val groupToken = "GROUP-ID=\"$group\""
            val renditions = master.lineSequence().filter { line ->
                line.startsWith("#EXT-X-MEDIA:") &&
                    line.contains("TYPE=AUDIO") &&
                    line.contains(groupToken) &&
                    line.contains("URI=\"")
            }.toList()
            if (renditions.isEmpty()) return null
            val wanted = trackId?.let { "YT-EXT-AUDIO-CONTENT-ID=\"$it\"" }
            val chosen = wanted?.let { w -> renditions.firstOrNull { it.contains(w) } }
                ?: renditions.first()
            val start = chosen.indexOf("URI=\"")
            if (start < 0) return null
            val from = start + 5
            val end = chosen.indexOf('"', from)
            if (end < 0) return null
            return chosen.substring(from, end).takeIf {
                it.startsWith("https://") && isGoogleVideoHost(it)
            }
        }

        private fun isGoogleVideoHost(url: String): Boolean =
            runCatching { URL(url).host.endsWith(".googlevideo.com") }.getOrDefault(false)
    }
}
