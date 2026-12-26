// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.playback

import android.content.Context
import androidx.media3.common.Player
import dev.son.ytmmobile.model.Track
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PersistedQueue(
    val tracks: List<Track>,
    val modes: List<QueueMode>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeatMode: Int,
)

class QueuePersistence(private val file: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "queue_state.json"))

    @Synchronized
    fun save(state: PersistedQueue) {
        runCatching {
            val arr = JSONArray()
            state.tracks.forEachIndexed { i, track ->
                val item = track.toJson()
                item.put("_mode", state.modes.getOrElse(i) { QueueMode.RADIO }.name)
                arr.put(item)
            }
            val root = JSONObject()
                .put("tracks", arr)
                .put("index", state.index)
                .put("positionMs", state.positionMs.coerceAtLeast(0L))
                .put("shuffle", state.shuffle)
                .put("repeatMode", state.repeatMode)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun load(): PersistedQueue? = runCatching {
        if (!file.exists()) return null
        val root = JSONObject(file.readText(Charsets.UTF_8))
        val arr = root.optJSONArray("tracks") ?: return null
        val tracks = mutableListOf<Track>()
        val modes = mutableListOf<QueueMode>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val track = Track.fromJson(obj) ?: continue
            val mode = runCatching { QueueMode.valueOf(obj.optString("_mode", QueueMode.RADIO.name)) }
                .getOrDefault(QueueMode.RADIO)
            tracks.add(track)
            modes.add(mode)
        }
        if (tracks.isEmpty()) return null
        val index = root.optInt("index", 0).coerceIn(0, tracks.lastIndex)
        val pos = root.optLong("positionMs", 0L).coerceAtLeast(0L)
        val shuffle = root.optBoolean("shuffle", false)
        val repeat = root.optInt("repeatMode", Player.REPEAT_MODE_OFF)
        PersistedQueue(tracks, modes, index, pos, shuffle, repeat)
    }.getOrNull()

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
    }
}
