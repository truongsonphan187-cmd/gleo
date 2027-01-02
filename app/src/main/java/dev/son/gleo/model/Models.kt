// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.model

import org.json.JSONArray
import org.json.JSONObject

data class Link(
    val name: String,
    val id: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("name", name).apply {
        if (id != null) put("id", id)
    }

    companion object {
        fun fromJson(obj: JSONObject): Link = Link(
            name = obj.optString("name"),
            id = obj.optString("id").ifBlank { null },
        )
    }
}

object ArtworkUrls {
    /**
     * Rewrites Google/YouTube Music CDN thumbnail size suffixes (=w120-h120-..., =s120-...)
     * to a sharp target size (adapted from grapedjuice/ytm-rs model.rs:sized_for).
     */
    fun sized(url: String?, px: Int, wide: Boolean = false): String {
        if (url.isNullOrBlank()) return ""
        if (url.startsWith("file://")) return url
        val lower = url.lowercase()
        if ("googleusercontent.com" in lower || "ggpht.com" in lower) {
            val eq = url.lastIndexOf('=')
            if (eq > 0 && eq < url.length - 1) {
                val opts = url.substring(eq + 1)
                if (opts.startsWith("w") || opts.startsWith("s")) {
                    val crop = !wide && isSquareCrop(opts)
                    return "${url.substring(0, eq)}=w$px-h$px${if (crop) "-p" else ""}-l90-rj"
                }
            }
        }
        if ("i.ytimg.com/vi/" in lower && px >= 480) {
            if (url.endsWith("/default.jpg") || url.endsWith("/mqdefault.jpg")) {
                return url.substringBeforeLast('/') + "/hqdefault.jpg"
            }
        }
        return url
    }

    private fun isSquareCrop(opts: String): Boolean {
        val parts = opts.split('-')
        if (parts.none { it == "p" || it == "c" }) return false
        if (parts.any { it.startsWith("s") && it.drop(1).toIntOrNull() != null }) return true
        val w = parts.firstNotNullOfOrNull { if (it.startsWith("w")) it.drop(1).toIntOrNull() else null }
        val h = parts.firstNotNullOfOrNull { if (it.startsWith("h")) it.drop(1).toIntOrNull() else null }
        return w != null && h != null && w == h
    }
}

data class Track(
    val id: String,
    val title: String,
    val artists: List<Link> = emptyList(),
    val album: Link? = null,
    val durationSec: Int? = null,
    val artworkUrl: String = "",
    val isMusicVideo: Boolean = false,
    val isVideo: Boolean = false,
    val explicit: Boolean = false,
    val setVideoId: String? = null,
    val standsFor: String? = null,
) {
    val artistText: String
        get() = artists.joinToString(", ") { it.name }.ifBlank { "" }

    val likeId: String
        get() = standsFor?.takeIf { it.isNotBlank() } ?: id

    val displayArtwork: String
        get() = artworkFor(544)

    fun artworkFor(px: Int): String {
        val raw = artworkUrl.ifBlank { "https://i.ytimg.com/vi/$id/hqdefault.jpg" }
        return ArtworkUrls.sized(raw, px)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("artists", JSONArray().apply { artists.forEach { put(it.toJson()) } })
        .put("artworkUrl", artworkUrl)
        .put("isMusicVideo", isMusicVideo)
        .put("isVideo", isVideo)
        .put("explicit", explicit)
        .apply {
            album?.let { put("album", it.toJson()) }
            durationSec?.let { put("durationSec", it) }
            setVideoId?.let { put("setVideoId", it) }
            standsFor?.let { put("standsFor", it) }
        }

    companion object {
        fun fromJson(obj: JSONObject): Track? {
            val id = obj.optString("id")
            val title = obj.optString("title")
            if (id.isBlank() || title.isBlank()) return null
            val artistArr = obj.optJSONArray("artists")
            val artists = buildList {
                if (artistArr != null) {
                    for (i in 0 until artistArr.length()) {
                        artistArr.optJSONObject(i)?.let { add(Link.fromJson(it)) }
                    }
                }
            }
            val album = obj.optJSONObject("album")?.let { Link.fromJson(it) }
            val dur = if (obj.has("durationSec")) obj.optInt("durationSec", -1).takeIf { it >= 0 } else null
            return Track(
                id = id,
                title = title,
                artists = artists,
                album = album,
                durationSec = dur,
                artworkUrl = obj.optString("artworkUrl"),
                isMusicVideo = obj.optBoolean("isMusicVideo", false),
                isVideo = obj.optBoolean("isVideo", false),
                explicit = obj.optBoolean("explicit", false),
                setVideoId = obj.optString("setVideoId").ifBlank { null },
                standsFor = obj.optString("standsFor").ifBlank { null },
            )
        }
    }
}

sealed interface MediaTarget {
    data class Song(val track: Track) : MediaTarget
    data class Album(val id: String) : MediaTarget
    data class Playlist(val id: String) : MediaTarget
    data class Artist(val id: String) : MediaTarget
}

data class Card(
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String = "",
    val target: MediaTarget,
    val round: Boolean = false,
)

data class Shelf(
    val title: String,
    val strapline: String? = null,
    val songs: List<Track> = emptyList(),
    val cards: List<Card> = emptyList(),
    val speedDial: Boolean = false,
) {
    val isSongs: Boolean get() = songs.isNotEmpty()
}

data class Chip(
    val title: String,
    val params: String? = null,
    val selected: Boolean = false,
)

data class HomePage(
    val chips: List<Chip> = emptyList(),
    val shelves: List<Shelf> = emptyList(),
    val continuation: String? = null,
)

data class CollectionPage(
    val id: String,
    val isAlbum: Boolean,
    val saveId: String? = null,
    val mixId: String? = null,
    val title: String,
    val subtitle: String = "",
    val artists: List<Link> = emptyList(),
    val description: String? = null,
    val artworkUrl: String = "",
    val tracks: List<Track> = emptyList(),
    val owned: Boolean = false,
    val continuation: String? = null,
)

data class ReleaseShelf(
    val title: String,
    val cards: List<Card>,
    val moreBrowseId: String? = null,
    val moreParams: String? = null,
)

data class ArtistPage(
    val id: String,
    val name: String,
    val bannerUrl: String = "",
    val subscribers: String? = null,
    val subscribed: Boolean = false,
    val channelId: String? = null,
    val mixId: String? = null,
    val shufflePlaylistId: String? = null,
    val description: String? = null,
    val topTracks: List<Track> = emptyList(),
    val topPlaylistId: String? = null,
    val releases: List<ReleaseShelf> = emptyList(),
    val playlists: List<Card> = emptyList(),
    val similar: List<Card> = emptyList(),
)

data class Mood(
    val title: String,
    val params: String,
    val colorArgb: Long = 0L,
)

data class MoodGroup(
    val title: String,
    val moods: List<Mood>,
)

data class MoodPage(
    val params: String,
    val title: String,
    val shelves: List<Shelf>,
)

data class ChartsData(
    val topTracks: List<Track> = emptyList(),
    val playlists: List<Card> = emptyList(),
    val genrePlaylists: List<Card> = emptyList(),
    val topArtists: List<Card> = emptyList(),
)

data class ExploreFeed(
    val countryCode: String = "US",
    val charts: List<Card> = emptyList(),
    val artists: List<Card> = emptyList(),
    val topTracks: List<Track> = emptyList(),
    val localCharts: List<Card> = emptyList(),
    val globalCharts: List<Card> = emptyList(),
    val localArtists: List<Card> = emptyList(),
    val globalArtists: List<Card> = emptyList(),
    val localTracks: List<Track> = emptyList(),
    val globalTracks: List<Track> = emptyList(),
    val localTrackIds: Set<String> = emptySet(),
    val newReleases: List<Card> = emptyList(),
    val moodGroups: List<MoodGroup> = emptyList(),
) {
    val isEmpty: Boolean
        get() = charts.isEmpty() &&
            artists.isEmpty() &&
            topTracks.isEmpty() &&
            newReleases.isEmpty() &&
            moodGroups.isEmpty()
}

data class SearchLead(
    val top: Card? = null,
    val topArtistShuffleId: String? = null,
    val topArtistMixId: String? = null,
    val correctedQuery: String? = null,
    val artists: List<Card> = emptyList(),
    val albums: List<Card> = emptyList(),
    val playlists: List<Card> = emptyList(),
)

data class SearchSuggestions(
    val queries: List<String> = emptyList(),
    val entities: List<Card> = emptyList(),
)

data class SearchPage(
    val tracks: List<Track> = emptyList(),
    val continuation: String? = null,
)

data class Channel(
    val name: String,
    val handle: String? = null,
    val hasChannel: Boolean = true,
    val pageId: String? = null,
)

data class Watchtime(
    val url: String?,
    val cpn: String,
    val flushAtSec: List<Long>,
    val flushEverySec: Long,
)

data class StreamInfo(
    val url: String,
    val size: Long,
    val durationMs: Long,
    val loudnessDb: Float? = null,
    val opus: Boolean = true,
    val itag: Int = 251,
    val hlsManifestUrl: String? = null,
    val audioTrackId: String? = null,
    val fetchedAtMs: Long = System.currentTimeMillis(),
) {
    fun block(position: Long, end: Long): LongRange {
        require(position >= 0 && position < end && end <= size)
        return position until (position + minOf(256L * 1024, end - position))
    }

    fun isFresh(nowMs: Long = System.currentTimeMillis(), ttlMs: Long = 30L * 60_000L): Boolean =
        nowMs - fetchedAtMs < ttlMs
}
