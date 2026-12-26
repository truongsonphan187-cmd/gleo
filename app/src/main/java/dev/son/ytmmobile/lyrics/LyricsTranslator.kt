// SPDX-License-Identifier: GPL-3.0-only
// Lyrics romanization & translation (Unison + Google Translate keyless fallback)
// adapted from grapedjuice/ytm-rs 6a6d49b (translate.rs).
package dev.son.ytmmobile.lyrics

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

data class LyricExtras(
    val romanizations: List<String?>,
    val translations: List<String?>,
)

class LyricsTranslator(private val cacheDir: File? = null) {

    fun fetchExtras(
        cacheKey: String,
        lines: List<String>,
        sourceLang: String?,
        targetLang: String,
        wantTranslate: Boolean,
        wantRomanize: Boolean,
    ): LyricExtras? {
        if (!wantTranslate && !wantRomanize) return null
        val unique = lines.map { it.trim() }.filter { it.isNotEmpty() && it != "♪" }.distinct()
        if (unique.isEmpty()) return null

        val safeKey = "${cacheKey}_${targetLang}_${if (wantTranslate) "t" else "n"}_${if (wantRomanize) "r" else "n"}"
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val cacheFile = cacheDir?.let { File(it, "$safeKey.json") }
        cacheFile?.let { f ->
            loadCached(f, lines.size)?.let { return it }
        }

        val romans = arrayOfNulls<String>(unique.size)
        val trans = arrayOfNulls<String>(unique.size)

        // 1. Unison answers both translation and romanization in one call.
        runCatching { fetchUnison(unique, sourceLang, targetLang) }.onSuccess { rows ->
            rows.forEachIndexed { idx, (tr, rm) ->
                if (idx < unique.size) {
                    if (wantTranslate && !tr.isNullOrBlank() && !tr.equals(unique[idx], ignoreCase = true)) {
                        trans[idx] = tr
                    }
                    if (wantRomanize && !rm.isNullOrBlank() && hasNonLatinScript(unique[idx]) && !rm.equals(unique[idx], ignoreCase = true)) {
                        romans[idx] = rm
                    }
                }
            }
        }

        // 2. Google Translate keyless fallback for remaining romanizations.
        if (wantRomanize) {
            val needRoman = unique.indices.filter { romans[it] == null && hasNonLatinScript(unique[it]) }
            if (needRoman.isNotEmpty()) {
                val texts = needRoman.map { unique[it] }
                val lang = detectRomanLang(sourceLang, texts)
                runCatching { googleRomanize(texts, lang) }.onSuccess { out ->
                    needRoman.forEachIndexed { k, origIdx ->
                        val r = out.getOrNull(k)
                        if (!r.isNullOrBlank() && !r.equals(unique[origIdx], ignoreCase = true)) {
                            romans[origIdx] = r
                        }
                    }
                }
            }
        }

        // 3. Google Translate keyless fallback for remaining translations.
        if (wantTranslate) {
            val needTrans = unique.indices.filter { trans[it] == null }
            val same = sourceLang != null && sourceLang.substringBefore('-').equals(targetLang, ignoreCase = true)
            if (needTrans.isNotEmpty() && (!same || needTrans.any { hasNonLatinScript(unique[it]) })) {
                val texts = needTrans.map { unique[it] }
                runCatching { googleTranslate(texts, targetLang) }.onSuccess { out ->
                    needTrans.forEachIndexed { k, origIdx ->
                        val t = out.getOrNull(k)
                        if (!t.isNullOrBlank() && !t.equals(unique[origIdx], ignoreCase = true)) {
                            trans[origIdx] = t
                        }
                    }
                }
            }
        }

        val indexMap = unique.withIndex().associate { it.value to it.index }
        val result = LyricExtras(
            romanizations = lines.map { indexMap[it.trim()]?.let { i -> romans[i] } },
            translations = lines.map { indexMap[it.trim()]?.let { i -> trans[i] } },
        )
        if (cacheFile != null && (result.romanizations.any { it != null } || result.translations.any { it != null })) {
            saveCached(cacheFile, result)
        }
        return result
    }

    private fun fetchUnison(lines: List<String>, fromLang: String?, toLang: String): List<Pair<String?, String?>> {
        val body = JSONObject()
            .put("lines", JSONArray(lines))
            .put("to", toLang)
            .apply { if (!fromLang.isNullOrBlank()) put("from", fromLang) }
        val conn = (URL(UNISON_TRANSLATE).openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 12_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return emptyList()
            val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val arr = root.optJSONArray("lines") ?: return emptyList()
            if (arr.length() != lines.size) return emptyList()
            return List(arr.length()) { i ->
                val row = arr.optJSONObject(i) ?: JSONObject()
                val needs = row.optBoolean("needsTranslation", true)
                val tr = if (needs) row.optString("translation").trim().ifEmpty { null } else null
                val rm = row.optString("romanization").trim().ifEmpty { null }
                tr to rm
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun googleRomanize(lines: List<String>, lang: String): List<String?> {
        var sep = "0000"
        while (lines.any { sep in it }) sep += "0"
        val text = lines.joinToString(" $sep ")
        val arr = callGoogle(listOf("sl" to lang, "tl" to "$lang-Latn", "dt" to "t", "dt" to "rm"), text)
        val first = arr.optJSONArray(0) ?: return emptyList()
        val sb = StringBuilder()
        for (i in 0 until first.length()) {
            val seg = first.optJSONArray(i) ?: continue
            val r = seg.optString(3).ifBlank { seg.optString(2) }
            if (r.isNotBlank()) sb.append(r)
        }
        val parts = sb.toString().split(sep).map { it.trim().ifEmpty { null } }
        return if (parts.size == lines.size) parts else emptyList()
    }

    private fun googleTranslate(lines: List<String>, target: String): List<String?> {
        val text = lines.joinToString(BATCH_SEP)
        val arr = callGoogle(listOf("sl" to "auto", "tl" to target, "dt" to "t"), text)
        val first = arr.optJSONArray(0) ?: return emptyList()
        val full = buildString {
            for (i in 0 until first.length()) {
                val seg = first.optJSONArray(i) ?: continue
                append(seg.optString(0))
            }
        }
        var parts = full.split(BATCH_SEP)
        if (parts.size < lines.size) {
            val semi = full.split(';').map { it.trim() }.filter { it.isNotEmpty() }
            val byLine = full.lines().map { it.trim() }.filter { it.isNotEmpty() }
            parts = when {
                semi.size == lines.size -> semi
                byLine.size == lines.size -> byLine
                else -> parts
            }
        }
        return List(lines.size) { i -> parts.getOrNull(i)?.trim()?.ifEmpty { null } }
    }

    private fun callGoogle(params: List<Pair<String, String>>, text: String): JSONArray {
        var lastErr: Exception? = null
        for ((base, client) in GOOGLE_ENDPOINTS) {
            val q = (listOf("client" to client) + params).joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
            val conn = (URL("$base?$q").openConnection() as HttpsURLConnection)
            try {
                conn.connectTimeout = 8_000
                conn.readTimeout = 12_000
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                val form = "q=${URLEncoder.encode(text, "UTF-8")}"
                conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode in 200..299) {
                    return JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
                }
            } catch (e: Exception) {
                lastErr = e
            } finally {
                conn.disconnect()
            }
        }
        throw lastErr ?: IllegalStateException("Translation unavailable")
    }

    private fun loadCached(file: File, expectedLen: Int): LyricExtras? = runCatching {
        if (!file.exists()) return null
        val root = JSONObject(file.readText(Charsets.UTF_8))
        val rArr = root.optJSONArray("r") ?: return null
        val tArr = root.optJSONArray("t") ?: return null
        if (rArr.length() != expectedLen || tArr.length() != expectedLen) return null
        LyricExtras(
            romanizations = List(expectedLen) { i -> if (rArr.isNull(i)) null else rArr.optString(i).ifBlank { null } },
            translations = List(expectedLen) { i -> if (tArr.isNull(i)) null else tArr.optString(i).ifBlank { null } },
        )
    }.getOrNull()

    private fun saveCached(file: File, extras: LyricExtras) {
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
                .put("r", JSONArray().apply { extras.romanizations.forEach { put(it ?: JSONObject.NULL) } })
                .put("t", JSONArray().apply { extras.translations.forEach { put(it ?: JSONObject.NULL) } })
            file.writeText(root.toString(), Charsets.UTF_8)
        }
    }

    companion object {
        private const val UNISON_TRANSLATE = "https://unison.betterlyrics.org/translate"
        private const val BATCH_SEP = "\n\n;\n\n"
        private val GOOGLE_ENDPOINTS = listOf(
            "https://translate.googleapis.com/translate_a/single" to "gtx",
            "https://clients5.google.com/translate_a/single" to "dict-chrome-ex",
        )
        private val ROMAN_LANGS = setOf("ja", "ko", "zh", "ru", "hi", "ar", "th", "el", "he", "uk", "bg", "sr", "fa")

        fun hasNonLatinScript(text: String): Boolean = text.any { ch ->
            val cp = ch.code
            cp in 0x3040..0x30FF || // Hiragana & Katakana
                cp in 0xAC00..0xD7AF || // Hangul
                cp in 0x4E00..0x9FFF || // CJK
                cp in 0x0400..0x04FF || // Cyrillic
                cp in 0x0E00..0x0E7F || // Thai
                cp in 0x0600..0x06FF || // Arabic
                cp in 0x0900..0x097F    // Devanagari
        }

        internal fun detectRomanLang(hint: String?, lines: List<String>): String {
            val base = hint?.substringBefore('-')?.lowercase()
            if (base != null && base in ROMAN_LANGS) return base
            val joined = lines.joinToString(" ")
            return when {
                joined.any { it.code in 0x3040..0x30FF } -> "ja"
                joined.any { it.code in 0xAC00..0xD7AF } -> "ko"
                joined.any { it.code in 0x4E00..0x9FFF } -> "zh"
                joined.any { it.code in 0x0400..0x04FF } -> "ru"
                joined.any { it.code in 0x0E00..0x0E7F } -> "th"
                else -> "auto"
            }
        }
    }
}
