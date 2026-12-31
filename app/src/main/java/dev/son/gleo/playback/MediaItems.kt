// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import dev.son.gleo.model.Link
import dev.son.gleo.model.Track

enum class QueueMode {
    /** Single-track Auto Radio (tapped a random song / Start Radio). Shuffle & Smart Shuffle disabled. */
    RADIO,
    /** Curated Mix or Artist Radio (multi-track + infinite mix continuation). Shuffle allowed, Smart Shuffle off. */
    MIX,
    /** Fixed collection (Artist catalog, Album, Playlist, Downloads, Charts). Both Shuffle & Smart Shuffle allowed. */
    LIST,
}

object MediaItems {
    const val SCHEME = "gleo"
    private const val EXTRA_QUEUE_MODE = "queueMode"
    private const val EXTRA_AUTO_RADIO = "autoRadio"
    private const val EXTRA_MIX_ID = "mixId"
    private const val EXTRA_ARTWORK = "artworkUrl"
    private const val EXTRA_IS_MV = "isMusicVideo"
    private const val EXTRA_IS_VIDEO = "isVideo"
    private const val EXTRA_EXPLICIT = "explicit"
    private const val EXTRA_DURATION = "durationSec"
    private const val EXTRA_ALBUM_NAME = "albumName"
    private const val EXTRA_ALBUM_ID = "albumId"
    private const val EXTRA_ARTIST_ID = "primaryArtistId"
    private const val EXTRA_STANDS_FOR = "standsFor"
    private const val EXTRA_IS_HLS_FALLBACK = "isHlsFallback"

    fun fromTrack(
        track: Track,
        mode: QueueMode = QueueMode.RADIO,
        mixId: String? = null,
        hlsUri: String? = null,
    ): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_QUEUE_MODE, mode.name)
            putBoolean(EXTRA_AUTO_RADIO, mode == QueueMode.RADIO || mode == QueueMode.MIX)
            mixId?.let { putString(EXTRA_MIX_ID, it) }
            putString(EXTRA_ARTWORK, track.artworkUrl)
            putBoolean(EXTRA_IS_MV, track.isMusicVideo)
            putBoolean(EXTRA_IS_VIDEO, track.isVideo)
            putBoolean(EXTRA_EXPLICIT, track.explicit)
            track.durationSec?.let { putInt(EXTRA_DURATION, it) }
            track.album?.let {
                putString(EXTRA_ALBUM_NAME, it.name)
                it.id?.let { id -> putString(EXTRA_ALBUM_ID, id) }
            }
            track.artists.firstOrNull()?.id?.let { putString(EXTRA_ARTIST_ID, it) }
            track.standsFor?.let { putString(EXTRA_STANDS_FOR, it) }
            putBoolean(EXTRA_IS_HLS_FALLBACK, hlsUri != null)
        }
        val builder = MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(hlsUri ?: "$SCHEME://song/${track.id}")
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setExtras(extras).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artistText)
                    .setAlbumTitle(track.album?.name)
                    .setArtworkUri(
                        track.artworkFor(720)
                            .takeIf { it.startsWith("https://") || it.startsWith("file://") }
                            ?.let(Uri::parse)
                    )
                    .build()
            )
        if (hlsUri != null) {
            builder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        return builder.build()
    }

    fun toTrack(item: MediaItem): Track {
        val extras = item.requestMetadata.extras
        val artistName = item.mediaMetadata.artist?.toString().orEmpty()
        val artistId = extras?.getString(EXTRA_ARTIST_ID)
        val artists = if (artistName.isBlank()) emptyList() else {
            val parts = artistName.split(", ").filter { it.isNotBlank() }
            parts.mapIndexed { i, name -> Link(name, if (i == 0) artistId else null) }
        }
        val albumName = extras?.getString(EXTRA_ALBUM_NAME) ?: item.mediaMetadata.albumTitle?.toString()
        val album = albumName?.takeIf { it.isNotBlank() }?.let { Link(it, extras?.getString(EXTRA_ALBUM_ID)) }
        val duration = if (extras?.containsKey(EXTRA_DURATION) == true) extras.getInt(EXTRA_DURATION) else null
        return Track(
            id = item.mediaId,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artists = artists,
            album = album,
            durationSec = duration,
            artworkUrl = extras?.getString(EXTRA_ARTWORK)?.ifBlank { null }
                ?: item.mediaMetadata.artworkUri?.toString().orEmpty(),
            isMusicVideo = extras?.getBoolean(EXTRA_IS_MV, false) == true,
            isVideo = extras?.getBoolean(EXTRA_IS_VIDEO, false) == true,
            explicit = extras?.getBoolean(EXTRA_EXPLICIT, false) == true,
            standsFor = extras?.getString(EXTRA_STANDS_FOR),
        )
    }

    fun queueMode(item: MediaItem?): QueueMode {
        val extras = item?.requestMetadata?.extras ?: return QueueMode.LIST
        extras.getString(EXTRA_QUEUE_MODE)?.let { raw ->
            runCatching { return QueueMode.valueOf(raw) }
        }
        return if (extras.getBoolean(EXTRA_AUTO_RADIO, false)) QueueMode.RADIO else QueueMode.LIST
    }

    fun mixId(item: MediaItem?): String? =
        item?.requestMetadata?.extras?.getString(EXTRA_MIX_ID)?.ifBlank { null }

    fun isHlsFallback(item: MediaItem?): Boolean =
        item?.requestMetadata?.extras?.getBoolean(EXTRA_IS_HLS_FALLBACK, false) == true
}
