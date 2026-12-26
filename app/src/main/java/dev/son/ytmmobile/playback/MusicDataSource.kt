// SPDX-License-Identifier: GPL-3.0-only
// Fixed-size range media streaming with StreamInfo caching and 403 refresh
// adapted from grapedjuice/ytm-rs 6a6d49b (stream.rs).
package dev.son.ytmmobile.playback

import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import dev.son.ytmmobile.api.StreamResolver
import dev.son.ytmmobile.model.StreamInfo
import java.io.EOFException
import java.io.File
import java.io.IOException

class ProgressiveRefusedException(cause: Throwable? = null) :
    IOException("Progressive stream refused with HTTP 403", cause)

@androidx.annotation.OptIn(UnstableApi::class)
class MusicDataSource(
    private val http: HttpDataSource,
    private val resolver: StreamResolver,
    private val localFileProvider: (String) -> File? = { null },
    private val onStreamOpened: (String, StreamInfo) -> Unit = { _, _ -> },
) : DataSource {
    private var logical: Uri? = null
    private var fileSource: FileDataSource? = null
    private var directHttp = false
    private var info: StreamInfo? = null
    private var cursor = 0L
    private var end = 0L
    private var blockEnd = 0L
    private var refreshed = false

    override fun getUri(): Uri? = logical

    override fun addTransferListener(listener: TransferListener) {
        http.addTransferListener(listener)
    }

    override fun open(spec: DataSpec): Long {
        logical = spec.uri
        fileSource = null
        directHttp = false
        info = null

        // Direct HTTPS (e.g. HLS .m3u8 playlists & segments) passes straight through HttpDataSource.
        if (spec.uri.scheme != MediaItems.SCHEME) {
            directHttp = true
            return http.open(spec)
        }

        val videoId = spec.uri.lastPathSegment
            ?: throw IOException("Missing videoId in URI")

        // Check offline download or local audio cache first.
        val local = localFileProvider(videoId)
        if (local != null && local.exists() && local.length() > 0L) {
            val fs = FileDataSource()
            fileSource = fs
            val fileSpec = spec.buildUpon().setUri(Uri.fromFile(local)).build()
            return fs.open(fileSpec)
        }

        if (resolver.preferHls) {
            throw ProgressiveRefusedException()
        }

        val resolved = try {
            resolver.resolve(videoId)
        } catch (e: Exception) {
            throw IOException("Could not resolve audio stream", e)
        }
        info = resolved
        onStreamOpened(videoId, resolved)

        cursor = spec.position
        if (cursor > resolved.size) throw EOFException()
        val remaining = resolved.size - cursor
        end = cursor + if (spec.length == C.LENGTH_UNSET.toLong()) remaining else minOf(remaining, spec.length)
        blockEnd = cursor
        refreshed = false
        return end - cursor
    }

    private fun startBlock() {
        http.close()
        val cur = info ?: throw IOException("Stream not opened")
        val range = cur.block(cursor, end)
        val expected = range.last - cursor + 1
        val separator = if ('?' in cur.url) "&" else "?"
        val request = DataSpec("${cur.url}${separator}range=$cursor-${range.last}".toUri())
        try {
            val actual = http.open(request)
            if (actual != expected && actual != C.LENGTH_UNSET.toLong()) {
                throw IOException("Unexpected audio block length ($actual vs $expected)")
            }
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode != 403) throw e
            val videoId = logical?.lastPathSegment ?: throw e
            if (refreshed) {
                resolver.invalidate(videoId)
                resolver.markProgressiveRefused()
                throw ProgressiveRefusedException(e)
            }
            refreshed = true
            http.close()
            resolver.invalidate(videoId)
            val next = try {
                resolver.resolve(videoId, requiredTag = cur.itag, forceRefresh = true)
            } catch (resolveErr: Exception) {
                throw IOException("Failed to refresh audio URL", resolveErr)
            }
            if (next.size != cur.size) {
                throw ProgressiveRefusedException(e)
            }
            info = next
            return startBlock()
        }
        blockEnd = range.last + 1
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        fileSource?.let { return it.read(buffer, offset, length) }
        if (directHttp) return http.read(buffer, offset, length)
        if (cursor >= end) return C.RESULT_END_OF_INPUT
        if (cursor == blockEnd) startBlock()
        val count = http.read(buffer, offset, minOf(length.toLong(), blockEnd - cursor).toInt())
        if (count == C.RESULT_END_OF_INPUT) throw EOFException("Audio block interrupted")
        cursor += count
        return count
    }

    override fun close() {
        logical = null
        info = null
        fileSource?.close()
        fileSource = null
        directHttp = false
        http.close()
    }
}
