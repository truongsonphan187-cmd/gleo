// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.storage

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.son.ytmmobile.api.StreamResolver
import dev.son.ytmmobile.api.YtmApi
import dev.son.ytmmobile.lyrics.LyricsRepository
import dev.son.ytmmobile.model.Track
import dev.son.ytmmobile.settings.AppSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class KeptPlaylist(
    val id: String,
    val title: String,
    val isAlbum: Boolean,
    val trackIds: List<String>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("isAlbum", isAlbum)
        .put("trackIds", JSONArray(trackIds))

    companion object {
        fun fromJson(obj: JSONObject): KeptPlaylist? {
            val id = obj.optString("id")
            val title = obj.optString("title")
            if (id.isBlank() || title.isBlank()) return null
            val arr = obj.optJSONArray("trackIds")
            val ids = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i)
                        if (s.isNotBlank()) add(s)
                    }
                }
            }
            return KeptPlaylist(id, title, obj.optBoolean("isAlbum", false), ids)
        }
    }
}

data class OfflineState(
    val tracks: List<Track> = emptyList(),
    val activeProgress: Map<String, Float> = emptyMap(),
    val keptPlaylists: List<KeptPlaylist> = emptyList(),
    val totalBytes: Long = 0L,
) {
    val downloadedIds: Set<String> get() = tracks.mapTo(HashSet()) { it.id }
    fun isDownloaded(videoId: String): Boolean = tracks.any { it.id == videoId }
    fun isKept(collectionId: String): Boolean = keptPlaylists.any { it.id == collectionId }
}

/**
 * Manages offline downloaded songs, cover art, lyrics, and auto-synced kept playlists
 * cleanly inside the app's private storage directory (zero storage permissions needed).
 */
class OfflineStore(
    private val rootDir: File,
    private val streams: StreamResolver,
    private val lyrics: LyricsRepository,
    private val api: YtmApi,
    private val audioCache: AudioCache,
    private val settings: AppSettings,
    private val isWifiConnected: () -> Boolean = { true },
) {
    constructor(
        context: Context,
        streams: StreamResolver,
        lyrics: LyricsRepository,
        api: YtmApi,
        audioCache: AudioCache,
        settings: AppSettings,
    ) : this(
        rootDir = File(context.applicationContext.filesDir, "offline"),
        streams = streams,
        lyrics = lyrics,
        api = api,
        audioCache = audioCache,
        settings = settings,
        isWifiConnected = {
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            cm.getNetworkCapabilities(cm.activeNetwork)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        },
    )

    private val audioDir = File(rootDir, "audio")
    private val artDir = File(rootDir, "art")
    private val indexFile = File(rootDir, "index.json")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val concurrency = Semaphore(2)

    private val tracksById = linkedMapOf<String, Track>()
    private val keptById = linkedMapOf<String, KeptPlaylist>()
    private val active = linkedMapOf<String, Float>()

    private val _state = MutableStateFlow(OfflineState())
    val state: StateFlow<OfflineState> = _state.asStateFlow()

    init {
        loadIndex()
    }

    fun audioFile(videoId: String): File? {
        val f = File(audioDir, "$videoId.audio")
        return if (f.exists() && f.length() > 0L) f else null
    }

    fun artFile(videoId: String): File? {
        val f = File(artDir, "$videoId.jpg")
        return if (f.exists() && f.length() > 0L) f else null
    }

    fun canDownloadNow(): Boolean = !settings.current.wifiOnlyDownloads || isWifiConnected()

    fun enqueueTrack(track: Track): Boolean {
        if (!canDownloadNow()) return false
        synchronized(this) {
            if (track.id in tracksById && audioFile(track.id) != null) return true
            if (track.id in active) return true
            active[track.id] = 0f
            publish()
        }
        scope.launch {
            concurrency.withPermit {
                performDownload(track)
            }
        }
        return true
    }

    fun enqueueTracks(tracks: List<Track>): Boolean {
        if (!canDownloadNow()) return false
        tracks.forEach { enqueueTrack(it) }
        return true
    }

    fun keepPlaylistSynced(collectionId: String, title: String, isAlbum: Boolean, tracks: List<Track>): Boolean {
        synchronized(this) {
            keptById[collectionId] = KeptPlaylist(collectionId, title, isAlbum, tracks.map { it.id })
            saveIndex()
            publish()
        }
        return enqueueTracks(tracks)
    }

    fun unkeepPlaylist(collectionId: String) {
        synchronized(this) {
            keptById.remove(collectionId)
            saveIndex()
            publish()
        }
    }

    /**
     * Checks all auto-synced kept playlists for newly added songs and downloads them.
     */
    fun syncKeptPlaylists() {
        if (!canDownloadNow()) return
        val kept = synchronized(this) { keptById.values.toList() }
        if (kept.isEmpty()) return
        scope.launch {
            for (kp in kept) {
                if (!canDownloadNow()) break
                val page = runCatching {
                    if (kp.isAlbum) api.album(kp.id) else api.playlist(kp.id)
                }.getOrNull() ?: continue
                synchronized(this@OfflineStore) {
                    keptById[kp.id] = kp.copy(title = page.title, trackIds = page.tracks.map { it.id })
                    saveIndex()
                    publish()
                }
                for (track in page.tracks) {
                    if (audioFile(track.id) == null) {
                        enqueueTrack(track)
                    }
                }
            }
        }
    }

    fun removeTrack(videoId: String) {
        synchronized(this) {
            tracksById.remove(videoId)
            active.remove(videoId)
            File(audioDir, "$videoId.audio").delete()
            File(artDir, "$videoId.jpg").delete()
            saveIndex()
            publish()
        }
    }

    fun clearAll() {
        synchronized(this) {
            tracksById.clear()
            keptById.clear()
            active.clear()
            audioDir.listFiles()?.forEach { it.delete() }
            artDir.listFiles()?.forEach { it.delete() }
            indexFile.delete()
            publish()
        }
    }

    private suspend fun performDownload(track: Track) {
        try {
            audioDir.mkdirs()
            artDir.mkdirs()
            val destAudio = File(audioDir, "${track.id}.audio")

            // 1. Copy from AudioCache if already cached, else download from StreamResolver.
            val cached = audioCache.fileFor(track.id)
            val audioOk = if (cached != null) {
                cached.copyTo(destAudio, overwrite = true)
                true
            } else {
                val info = streams.resolve(track.id)
                val tmp = File(audioDir, "${track.id}.part")
                val ok = AudioCache.downloadChunked(info, tmp) { p ->
                    synchronized(this@OfflineStore) {
                        if (track.id in active) {
                            active[track.id] = p
                            publish()
                        }
                    }
                }
                if (ok && tmp.length() == info.size) {
                    if (destAudio.exists()) destAudio.delete()
                    if (!tmp.renameTo(destAudio)) {
                        tmp.copyTo(destAudio, overwrite = true)
                        tmp.delete()
                    }
                    true
                } else {
                    tmp.delete()
                    false
                }
            }

            if (!audioOk) return

            // 2. Save crisp HD cover art locally for offline UI display.
            var localArtwork = track.artworkUrl
            val artUrl = track.artworkFor(720)
            if (artUrl.startsWith("https://")) {
                val destArt = File(artDir, "${track.id}.jpg")
                runCatching {
                    val conn = (URL(artUrl).openConnection() as HttpsURLConnection)
                    try {
                        conn.connectTimeout = 8_000
                        conn.readTimeout = 10_000
                        if (conn.responseCode in 200..299) {
                            conn.inputStream.use { inp -> destArt.outputStream().use { inp.copyTo(it) } }
                            localArtwork = destArt.toURI().toString()
                        }
                    } finally {
                        conn.disconnect()
                    }
                }
            }

            // 3. Save synced Karaoke lyrics alongside offline track!
            runCatching {
                val durMs = (track.durationSec ?: 0) * 1000
                lyrics.fetch(track, durMs)
            }

            val savedTrack = track.copy(artworkUrl = localArtwork)
            synchronized(this@OfflineStore) {
                tracksById[track.id] = savedTrack
                saveIndex()
            }
        } catch (_: Exception) {
            File(audioDir, "${track.id}.part").delete()
        } finally {
            synchronized(this@OfflineStore) {
                active.remove(track.id)
                publish()
            }
        }
    }

    @Synchronized
    private fun loadIndex() {
        if (!indexFile.exists()) return
        runCatching {
            val root = JSONObject(indexFile.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("tracks")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val t = arr.optJSONObject(i)?.let { Track.fromJson(it) } ?: continue
                    if (audioFile(t.id) != null) tracksById[t.id] = t
                }
            }
            val kArr = root.optJSONArray("kept")
            if (kArr != null) {
                for (i in 0 until kArr.length()) {
                    val kp = kArr.optJSONObject(i)?.let { KeptPlaylist.fromJson(it) } ?: continue
                    keptById[kp.id] = kp
                }
            }
        }
        publish()
    }

    @Synchronized
    private fun saveIndex() {
        runCatching {
            rootDir.mkdirs()
            val root = JSONObject()
                .put("tracks", JSONArray().apply { tracksById.values.forEach { put(it.toJson()) } })
                .put("kept", JSONArray().apply { keptById.values.forEach { put(it.toJson()) } })
            val tmp = File(rootDir, "index.json.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    @Synchronized
    private fun publish() {
        val bytes = (audioDir.listFiles()?.sumOf { it.length() } ?: 0L) +
            (artDir.listFiles()?.sumOf { it.length() } ?: 0L)
        _state.value = OfflineState(
            tracks = tracksById.values.toList().reversed(),
            activeProgress = active.toMap(),
            keptPlaylists = keptById.values.toList(),
            totalBytes = bytes,
        )
    }
}
