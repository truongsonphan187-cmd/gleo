// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.storage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * Lightweight local search history persisted in private app SharedPreferences
 * (newest first, case-insensitive deduplication, capped at 20 queries).
 */
class SearchHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _history = MutableStateFlow(load())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    val current: List<String> get() = _history.value

    fun record(query: String) {
        val next = recordInto(_history.value, query)
        if (next != _history.value) {
            _history.value = next
            save(next)
        }
    }

    fun remove(query: String) {
        val next = _history.value.filterNot { it.equals(query, ignoreCase = true) }
        if (next.size != _history.value.size) {
            _history.value = next
            save(next)
        }
    }

    fun clear() {
        if (_history.value.isNotEmpty()) {
            _history.value = emptyList()
            prefs.edit().remove(KEY_ITEMS).apply()
        }
    }

    fun matching(prefix: String): List<String> = filterMatching(_history.value, prefix)

    private fun load(): List<String> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty()) add(s)
                }
            }.take(MAX_ITEMS)
        }.getOrDefault(emptyList())
    }

    private fun save(items: List<String>) {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "gleo_search_history"
        private const val KEY_ITEMS = "recent_queries"
        internal const val MAX_ITEMS = 20

        internal fun recordInto(existing: List<String>, rawQuery: String): List<String> {
            val clean = rawQuery.trim().replace(Regex("""\s+"""), " ")
            if (clean.isEmpty()) return existing
            val deduped = existing.filterNot { it.equals(clean, ignoreCase = true) }
            return (listOf(clean) + deduped).take(MAX_ITEMS)
        }

        internal fun filterMatching(existing: List<String>, rawPrefix: String): List<String> {
            val p = rawPrefix.trim()
            if (p.isEmpty()) return existing
            val starts = existing.filter { it.startsWith(p, ignoreCase = true) }
            val contains = existing.filter { !it.startsWith(p, ignoreCase = true) && it.contains(p, ignoreCase = true) }
            return (starts + contains).take(6)
        }
    }
}
