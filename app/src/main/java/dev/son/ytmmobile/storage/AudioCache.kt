// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.storage

import dev.son.ytmmobile.api.StreamResolver
import dev.son.ytmmobile.model.StreamInfo
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection

/**
 * Private-storage disk cache for recently played audio streams (LRU trimmed to user cap).
 * Saves 4G/5G bandwidth and allows instant replays with zero extra Android storage permissions.
 */
class AudioCache(
    private val dir: File,
    private val limitMbProvider: () -> Int,
) {
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun fileFor(videoId: String): File? {
        val f = File(dir, "$videoId.audio")
        if (!f.exists() || f.length() <= 0L) return null
        f.setLastModified(System.currentTimeMillis())
        return f
    }

    fun usedBytes(): Long {
        if (!dir.exists()) return 0L
        return dir.listFiles()?.filter { it.isFile && it.name.endsWith(".audio") }?.sumOf { it.length() } ?: 0L
    }

    fun clear() {
        runCatching {
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    fun scheduleCache(videoId: String, info: StreamInfo) {
        val capMb = limitMbProvider()
        if (capMb <= 0) return
        if (info.size <= 0L || info.size > 45L * 1024L * 1024L) return
        val dest = File(dir, "$videoId.audio")
        if (dest.exists() && dest.length() == info.size) return
        if (!inFlight.add(videoId)) return
        // Keep background disk caching gentle: max 2 concurrent writes.
        if (inFlight.size > 2) {
            inFlight.remove(videoId)
            return
        }
        scope.launch {
            try {
                dir.mkdirs()
                val tmp = File(dir, "$videoId.part")
                val ok = downloadChunked(info, tmp)
                if (ok && tmp.length() == info.size) {
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    trimToCap(capMb.toLong() * 1024L * 1024L)
                } else {
                    tmp.delete()
                }
            } catch (_: Exception) {
                File(dir, "$videoId.part").delete()
            } finally {
                inFlight.remove(videoId)
            }
        }
    }

    internal fun trimToCap(maxBytes: Long) {
        if (!dir.exists()) return
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".audio") }
            ?.sortedBy { it.lastModified() }
            ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    companion object {
        internal fun downloadChunked(
            info: StreamInfo,
            dest: File,
            onProgress: ((Float) -> Unit)? = null,
        ): Boolean {
            if (info.size <= 0L) return false
            val sep = if ('?' in info.url) "&" else "?"
            FileOutputStream(dest).use { out ->
                var pos = 0L
                val buf = ByteArray(32 * 1024)
                while (pos < info.size) {
                    val range = info.block(pos, info.size)
                    val conn = (URL("${info.url}${sep}range=${range.first}-${range.last}").openConnection() as HttpsURLConnection)
                    try {
                        conn.connectTimeout = 10_000
                        conn.readTimeout = 20_000
                        conn.setRequestProperty("User-Agent", StreamResolver.VISIONOS_UA)
                        if (conn.responseCode !in 200..299) return false
                        var writtenBlock = 0L
                        val expectedBlock = range.last - range.first + 1L
                        conn.inputStream.use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                writtenBlock += n
                            }
                        }
                        if (writtenBlock != expectedBlock) return false
                        pos = range.last + 1L
                        onProgress?.invoke((pos.toFloat() / info.size.toFloat()).coerceIn(0f, 1f))
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            return true
        }
    }
}
