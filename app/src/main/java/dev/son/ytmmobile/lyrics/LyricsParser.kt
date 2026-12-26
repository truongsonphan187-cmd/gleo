// SPDX-License-Identifier: GPL-3.0-only
// TTML, LRC, enhanced word-synced LRC, and plain lyrics parsers
// adapted from grapedjuice/ytm-rs 6a6d49b (lyrics.rs).
package dev.son.ytmmobile.lyrics

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt

data class ParsedTtml(
    val lines: List<LyricLine>,
    val wordSynced: Boolean,
    val language: String?,
)

object LyricsParser {
    private const val INSTRUMENTAL_GAP_MS = 5_000
    private val LINE_STAMP = Regex("""\[(\d+):(\d+(?:\.\d+)?)\]""")
    private val WORD_STAMP = Regex("""<(\d+):(\d+(?:\.\d+)?)>""")
    private val META_LINE = Regex("""^\[([a-zA-Z_]+):(.*)\]$""")
    private val META_TAGS = setOf("ar", "ti", "al", "au", "by", "length", "offset", "re", "ve", "tool")
    private val CREDIT_LABELS = setOf(
        "词", "詞", "作词", "作詞", "曲", "作曲", "词曲", "詞曲", "作词作曲", "作詞作曲",
        "编曲", "編曲", "制作人", "製作人", "混音", "录音", "錄音",
        "writtenby", "lyricsby", "composedby", "lyricist", "composer", "producedby",
        "arrangedby", "mixing", "mastering", "producer", "arranger",
    )

    fun parseLrc(text: String, songMs: Int = 0): Pair<List<LyricLine>, Boolean> {
        val rawLines = mutableListOf<LyricLine>()
        var offsetMs = 0
        var hasWords = false

        for (raw in text.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val meta = META_LINE.matchEntire(trimmed)
            if (meta != null && meta.groupValues[1].lowercase() in META_TAGS) {
                if (meta.groupValues[1].equals("offset", ignoreCase = true)) {
                    offsetMs = meta.groupValues[2].trim().toIntOrNull() ?: 0
                }
                continue
            }
            val stamps = LINE_STAMP.findAll(trimmed).toList()
            if (stamps.isEmpty()) continue
            val times = stamps.map { parseLrcTimestamp(it.groupValues[1], it.groupValues[2]) }
            val content = LINE_STAMP.replace(trimmed, "").trim()
            if (content.isEmpty()) continue

            val (mainText, bgText) = splitBg(content)
            val plainCheck = WORD_STAMP.replace(mainText, "").trim()
            if (isCreditLine(plainCheck)) continue

            val parts = mutableListOf<LyricPart>()
            val joined = StringBuilder()

            fun parseSegment(seg: String, isBg: Boolean) {
                val matches = WORD_STAMP.findAll(seg).toList()
                if (matches.isEmpty()) {
                    if (isBg) {
                        parts.add(LyricPart(times.min(), 0, seg.trim(), bg = true))
                    } else {
                        joined.append(seg)
                    }
                    return
                }
                hasWords = true
                var lastEnd = 0
                var prevStart: Int? = null
                for (m in matches) {
                    val before = seg.substring(lastEnd, m.range.first)
                    if (before.isNotEmpty()) {
                        joined.append(before)
                        if (parts.isNotEmpty()) {
                            val idx = parts.lastIndex
                            parts[idx] = parts[idx].copy(text = parts[idx].text + before)
                        }
                    }
                    val ts = parseLrcTimestamp(m.groupValues[1], m.groupValues[2])
                    if (prevStart != null && parts.isNotEmpty()) {
                        val idx = parts.lastIndex
                        parts[idx] = parts[idx].copy(durationMs = (ts - prevStart).coerceAtLeast(0))
                    }
                    parts.add(LyricPart(startMs = ts, durationMs = 0, text = "", bg = isBg))
                    prevStart = ts
                    lastEnd = m.range.last + 1
                }
                val tail = seg.substring(lastEnd)
                if (tail.isNotEmpty()) {
                    joined.append(tail)
                    if (parts.isNotEmpty()) {
                        val idx = parts.lastIndex
                        parts[idx] = parts[idx].copy(text = parts[idx].text + tail)
                    }
                }
            }

            parseSegment(mainText, isBg = false)
            if (!bgText.isNullOrBlank()) parseSegment(bgText, isBg = true)

            val cleanText = joined.toString().trim().ifEmpty { plainCheck }
            val cleanParts = parts.filter { it.text.isNotEmpty() }
            // A line can carry multiple timestamps (repeated chorus in LRC).
            if (times.size > 1 && cleanParts.isEmpty()) {
                for (t in times) {
                    rawLines.add(LyricLine(startMs = t, durationMs = 0, text = cleanText))
                }
            } else {
                val start = times.min()
                val end = times.max()
                rawLines.add(
                    LyricLine(
                        startMs = start,
                        durationMs = (end - start).coerceAtLeast(0),
                        text = cleanText,
                        parts = cleanParts,
                    )
                )
            }
        }

        val sorted = rawLines.sortedBy { it.startMs }.toMutableList()
        for (i in sorted.indices) {
            val cur = sorted[i]
            val nextStart = sorted.getOrNull(i + 1)?.startMs ?: songMs.takeIf { it > cur.startMs } ?: (cur.startMs + 4_000)
            val dur = if (cur.durationMs > 0) cur.durationMs else (nextStart - cur.startMs).coerceAtLeast(0)
            val fixedParts = if (cur.parts.isNotEmpty()) {
                cur.parts.mapIndexed { idx, p ->
                    if (p.durationMs > 0) p
                    else {
                        val pNext = cur.parts.getOrNull(idx + 1)?.startMs ?: nextStart
                        p.copy(durationMs = (pNext - p.startMs).coerceAtLeast(0))
                    }
                }
            } else emptyList()
            sorted[i] = cur.copy(
                startMs = (cur.startMs - offsetMs).coerceAtLeast(0),
                durationMs = dur,
                parts = fixedParts.map { it.copy(startMs = (it.startMs - offsetMs).coerceAtLeast(0)) },
            )
        }
        return insertInstrumentals(sorted, songMs) to hasWords
    }

    fun parseTtml(rawXml: String, songMs: Int = 0): ParsedTtml {
        val cleaned = rawXml.replace("\\\"", "\"")
        val doc = runCatching {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            dbf.newDocumentBuilder().parse(InputSource(StringReader(cleaned)))
        }.getOrNull() ?: return ParsedTtml(emptyList(), false, null)

        val root = doc.documentElement ?: return ParsedTtml(emptyList(), false, null)
        if (localTag(root) != "tt") return ParsedTtml(emptyList(), false, null)

        fun attr(el: Element, name: String): String? {
            val attrs = el.attributes ?: return null
            for (i in 0 until attrs.length) {
                val item = attrs.item(i) ?: continue
                val n = item.nodeName
                if (n == name || n.endsWith(":$name")) return item.nodeValue
            }
            return null
        }

        fun childElements(parent: Node): List<Element> {
            val list = parent.childNodes ?: return emptyList()
            return buildList {
                for (i in 0 until list.length) {
                    val n = list.item(i)
                    if (n is Element) add(n)
                }
            }
        }

        fun findAll(parent: Node, tagName: String): List<Element> {
            val out = mutableListOf<Element>()
            fun walk(n: Node) {
                val kids = n.childNodes ?: return
                for (i in 0 until kids.length) {
                    val c = kids.item(i)
                    if (c is Element) {
                        if (localTag(c) == tagName) out.add(c)
                        walk(c)
                    }
                }
            }
            walk(parent)
            return out
        }

        val body = childElements(root).firstOrNull { localTag(it) == "body" }
        val language = attr(root, "lang") ?: body?.let { attr(it, "lang") }
        if (body == null) return ParsedTtml(emptyList(), false, language)
        val bodyDurMs = attr(body, "dur")?.let { parseTtmlTime(it) } ?: songMs

        val rawLines = mutableListOf<LyricLine>()
        val keyToIndices = mutableMapOf<String, MutableList<Int>>()
        var wordSynced = false

        for (p in findAll(body, "p")) {
            val beginStr = attr(p, "begin") ?: continue
            val start = parseTtmlTime(beginStr)
            val end = attr(p, "end")?.let { parseTtmlTime(it) } ?: start
            val parts = mutableListOf<LyricPart>()
            val textBuf = StringBuilder()

            fun walkParts(node: Node, inheritedBg: Boolean) {
                val kids = node.childNodes ?: return
                for (i in 0 until kids.length) {
                    val c = kids.item(i)
                    when (c.nodeType) {
                        Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                            val txt = c.nodeValue.orEmpty()
                            if (txt.isNotEmpty()) {
                                textBuf.append(txt)
                                if (txt.isBlank() && parts.isNotEmpty()) {
                                    val last = parts.lastIndex
                                    if (!parts[last].text.endsWith(" ")) {
                                        parts[last] = parts[last].copy(text = parts[last].text + " ")
                                    }
                                }
                            }
                        }
                        Node.ELEMENT_NODE -> {
                            val el = c as Element
                            val isBg = inheritedBg || attr(el, "role") == "x-bg"
                            val sBegin = attr(el, "begin")
                            if (localTag(el) == "span" && sBegin != null) {
                                val childTimed = childElements(el).any { localTag(it) == "span" && attr(it, "begin") != null }
                                if (childTimed) {
                                    walkParts(el, isBg)
                                } else {
                                    val st = parseTtmlTime(sBegin)
                                    val en = attr(el, "end")?.let { parseTtmlTime(it) } ?: st
                                    val txt = el.textContent.orEmpty()
                                    if (txt.isNotEmpty()) {
                                        textBuf.append(txt)
                                        parts.add(LyricPart(st, (en - st).coerceAtLeast(0), txt, bg = isBg))
                                        wordSynced = true
                                    }
                                }
                            } else {
                                walkParts(el, isBg)
                            }
                        }
                    }
                }
            }

            walkParts(p, inheritedBg = false)
            val lineText = textBuf.toString().replace(Regex("\\s+"), " ").trim()
            if (lineText.isNotEmpty() && !isCreditLine(lineText)) {
                val idx = rawLines.size
                rawLines.add(
                    LyricLine(
                        startMs = start,
                        durationMs = end - start,
                        text = lineText,
                        parts = parts,
                    )
                )
                attr(p, "key")?.let { keyToIndices.getOrPut(it) { mutableListOf() }.add(idx) }
            }
        }

        // Attach embedded Apple/iTunes translations and transliterations
        val head = childElements(root).firstOrNull { localTag(it) == "head" }
        if (head != null) {
            for (transGroup in findAll(head, "translations")) {
                for (item in findAll(transGroup, "text")) {
                    val key = attr(item, "for") ?: continue
                    val txt = item.textContent.orEmpty().replace(Regex("\\s+"), " ").trim()
                    if (txt.isEmpty()) continue
                    for (idx in keyToIndices[key].orEmpty()) {
                        if (rawLines[idx].translation == null) {
                            rawLines[idx] = rawLines[idx].copy(translation = txt)
                        }
                    }
                }
            }
            for (translitGroup in findAll(head, "transliterations")) {
                for (item in findAll(translitGroup, "text")) {
                    val key = attr(item, "for") ?: continue
                    val txt = item.textContent.orEmpty().replace(Regex("\\s+"), " ").trim()
                    if (txt.isEmpty()) continue
                    for (idx in keyToIndices[key].orEmpty()) {
                        if (rawLines[idx].romanization == null) {
                            rawLines[idx] = rawLines[idx].copy(romanization = txt)
                        }
                    }
                }
            }
        }

        return ParsedTtml(
            lines = insertInstrumentals(rawLines, bodyDurMs),
            wordSynced = wordSynced,
            language = language,
        )
    }

    private fun localTag(el: Element): String = el.tagName.substringAfter(':')

    fun parsePlain(text: String): List<LyricLine> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isCreditLine(it) }
            .map { LyricLine(startMs = 0, durationMs = 0, text = it) }
            .toList()

    internal fun insertInstrumentals(input: List<LyricLine>, songMs: Int): List<LyricLine> {
        if (input.isEmpty()) return emptyList()
        val fixed = input.mapIndexed { i, line ->
            if (line.durationMs > 0) line
            else {
                val until = input.getOrNull(i + 1)?.startMs ?: songMs.takeIf { it > line.startMs } ?: (line.startMs + 3_000)
                line.copy(durationMs = (until - line.startMs).coerceAtLeast(0))
            }
        }
        val out = mutableListOf<LyricLine>()
        if (fixed.first().startMs > INSTRUMENTAL_GAP_MS) {
            out.add(LyricLine(0, fixed.first().startMs, "", instrumental = true))
        }
        for (i in fixed.indices) {
            out.add(fixed[i])
            if (i + 1 < fixed.size) {
                val end = fixed[i].endMs
                val gap = fixed[i + 1].startMs - end
                if (gap > INSTRUMENTAL_GAP_MS) {
                    out.add(LyricLine(end, gap, "", instrumental = true))
                }
            }
        }
        return out
    }

    internal fun parseLrcTimestamp(minStr: String, secStr: String): Int {
        val mins = minStr.toIntOrNull() ?: 0
        val secs = secStr.toDoubleOrNull() ?: 0.0
        return (mins * 60_000) + (secs * 1000.0).roundToInt()
    }

    internal fun parseTtmlTime(raw: String): Int {
        val s = raw.trim()
        if (s.endsWith("ms")) return s.removeSuffix("ms").toDoubleOrNull()?.roundToInt() ?: 0
        if (s.endsWith("s")) return ((s.removeSuffix("s").toDoubleOrNull() ?: 0.0) * 1000.0).roundToInt()
        val parts = s.split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toIntOrNull() ?: 0
                val m = parts[1].toIntOrNull() ?: 0
                val sec = parts[2].toDoubleOrNull() ?: 0.0
                (h * 3600 + m * 60) * 1000 + (sec * 1000.0).roundToInt()
            }
            2 -> {
                val m = parts[0].toIntOrNull() ?: 0
                val sec = parts[1].toDoubleOrNull() ?: 0.0
                m * 60_000 + (sec * 1000.0).roundToInt()
            }
            1 -> ((parts[0].toDoubleOrNull() ?: 0.0) * 1000.0).roundToInt()
            else -> 0
        }
    }

    private fun splitBg(content: String): Pair<String, String?> {
        val idx = content.lastIndexOf("[bg:")
        if (idx >= 0 && content.endsWith("]")) {
            val main = content.substring(0, idx).trim()
            val bg = content.substring(idx + 4, content.length - 1).trim()
            return main to bg
        }
        return content to null
    }

    private fun isCreditLine(line: String): Boolean {
        val sep = line.indexOfFirst { it == ':' || it == '：' }
        if (sep <= 0 || sep > 24) return false
        val label = line.substring(0, sep).lowercase().replace(" ", "")
        return label in CREDIT_LABELS
    }
}
