// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.lyrics

import org.json.JSONArray
import org.json.JSONObject

enum class SyncKind {
    SYLLABLE,
    WORD,
    LINE,
    UNSYNCED,
}

data class LyricPart(
    val startMs: Int,
    val durationMs: Int,
    val text: String,
    val bg: Boolean = false,
) {
    val endMs: Int get() = startMs + durationMs.coerceAtLeast(0)

    fun toJson(): JSONObject = JSONObject()
        .put("s", startMs)
        .put("d", durationMs)
        .put("t", text)
        .apply { if (bg) put("bg", true) }

    companion object {
        fun fromJson(obj: JSONObject): LyricPart = LyricPart(
            startMs = obj.optInt("s", 0),
            durationMs = obj.optInt("d", 0),
            text = obj.optString("t"),
            bg = obj.optBoolean("bg", false),
        )
    }
}

data class LyricLine(
    val startMs: Int,
    val durationMs: Int,
    val text: String,
    val parts: List<LyricPart> = emptyList(),
    val romanization: String? = null,
    val translation: String? = null,
    val instrumental: Boolean = false,
) {
    val endMs: Int get() = startMs + durationMs.coerceAtLeast(0)

    fun toJson(): JSONObject = JSONObject()
        .put("s", startMs)
        .put("d", durationMs)
        .put("t", text)
        .apply {
            if (parts.isNotEmpty()) put("p", JSONArray().apply { parts.forEach { put(it.toJson()) } })
            romanization?.let { put("r", it) }
            translation?.let { put("tr", it) }
            if (instrumental) put("inst", true)
        }

    companion object {
        fun fromJson(obj: JSONObject): LyricLine {
            val partsArr = obj.optJSONArray("p")
            val parts = buildList {
                if (partsArr != null) {
                    for (i in 0 until partsArr.length()) {
                        partsArr.optJSONObject(i)?.let { add(LyricPart.fromJson(it)) }
                    }
                }
            }
            return LyricLine(
                startMs = obj.optInt("s", 0),
                durationMs = obj.optInt("d", 0),
                text = obj.optString("t"),
                parts = parts,
                romanization = obj.optString("r").ifBlank { null },
                translation = obj.optString("tr").ifBlank { null },
                instrumental = obj.optBoolean("inst", false),
            )
        }
    }
}

data class LyricsTrack(
    val providerKey: String,
    val providerName: String,
    val syncKind: SyncKind,
    val lines: List<LyricLine>,
    val language: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", providerKey)
        .put("name", providerName)
        .put("sync", syncKind.name)
        .put("lines", JSONArray().apply { lines.forEach { put(it.toJson()) } })
        .apply { language?.let { put("lang", it) } }

    companion object {
        fun fromJson(obj: JSONObject): LyricsTrack? {
            val key = obj.optString("key")
            val name = obj.optString("name")
            if (key.isBlank() || name.isBlank()) return null
            val sync = runCatching { SyncKind.valueOf(obj.optString("sync", SyncKind.UNSYNCED.name)) }
                .getOrDefault(SyncKind.UNSYNCED)
            val arr = obj.optJSONArray("lines") ?: return null
            val lines = buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(LyricLine.fromJson(it)) }
                }
            }
            if (lines.isEmpty()) return null
            return LyricsTrack(
                providerKey = key,
                providerName = name,
                syncKind = sync,
                lines = lines,
                language = obj.optString("lang").ifBlank { null },
            )
        }
    }
}

data class LyricsResult(
    val sources: List<LyricsTrack> = emptyList(),
)
