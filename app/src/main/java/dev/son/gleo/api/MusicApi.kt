// SPDX-License-Identifier: GPL-3.0-only
// YouTube Music InnerTube browse/search/library/edit/radio/history endpoints
// adapted from grapedjuice/ytm-rs 6a6d49b (ytm.rs).
package dev.son.gleo.api

import dev.son.gleo.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

enum class SearchFilter(val params: String) {
    SONGS("EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    ALBUMS("EgWKAQIYAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    ARTISTS("EgWKAQIgAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D"),
    PLAYLISTS("EgeKAQQoADgBahIQAxAEEAkQDhAKEAUQERAQEBU%3D"),
    COMMUNITY_PLAYLISTS("EgeKAQQoAEABahIQAxAEEAkQDhAKEAUQERAQEBU%3D"),
}

class MusicApi(val client: InnerTubeClient) {

    // ------------------------------------------------------------------ Home

    fun home(params: String? = null, auth: Boolean = client.isSignedIn()): HomePage {
        val body = JSONObject().put("browseId", "FEmusic_home")
        if (!params.isNullOrBlank()) body.put("params", params)
        return parseHome(client.call("browse", body, auth))
    }

    fun homeMore(continuation: String, auth: Boolean = client.isSignedIn()): HomePage {
        val v = client.call("browse", JSONObject().put("continuation", continuation), auth)
        val sec = v.obj("continuationContents").obj("sectionListContinuation")
        return HomePage(
            chips = emptyList(),
            shelves = parseShelves(sec.optJSONArray("contents")),
            continuation = nextContinuation(sec),
        )
    }

    // --------------------------------------------------------------- Explore

    fun charts(countryCode: String? = null, auth: Boolean = false): ChartsData {
        val gl = countryCode ?: client.resolveCountryCode()
        val body = JSONObject()
            .put("browseId", "FEmusic_charts")
            .put("params", "sgYPRkVtdXNpY19leHBsb3Jl")
        if (gl.length == 2) {
            body.put("formData", JSONObject().put("selectedValues", JSONArray().put(gl)))
        }
        return parseCharts(client.call("browse", body, auth = auth))
    }

    fun newAlbums(auth: Boolean = client.isSignedIn()): List<Card> {
        val fromExplore = runCatching {
            val shelves = parseShelves(browseSections(client.call("browse", JSONObject().put("browseId", "FEmusic_explore"), auth)))
            shelves.filterNot { it.isSongs }.flatMap { it.cards }
        }.getOrDefault(emptyList())
        if (fromExplore.isNotEmpty()) return fromExplore
        return runCatching {
            val v = client.call("browse", JSONObject().put("browseId", "FEmusic_new_releases"), auth)
            parseShelves(browseSections(v)).filterNot { it.isSongs }.flatMap { it.cards }
        }.getOrDefault(emptyList())
    }

    /**
     * Fetches the taste-aware Explore feed:
     * 1. Infers a lightweight [TasteProfile] from the user's Google account (History, Liked Songs,
     *    Subscribed Artists, Home shelves) and on-device signals (Queue, Offline, Recent Searches).
     * 2. Replaces noisy raw ZZ (Bollywood-skewed) global charts with markets matching the user's
     *    actual taste (e.g., GB/US international pop, KR for K-Pop, JP for J-Pop, IN only if listened),
     *    paired with Google's own "Fans might also like" similar artists and fresh Radio discoveries.
     * 3. Organically weaves ~40% regional music with ~60% taste-matched international discovery
     *    across Charts, Top Artists, and Top Songs while retaining instant All / Country / Global pools.
     */
    suspend fun exploreFeed(
        auth: Boolean = client.isSignedIn(),
        localSignals: TasteSignals = TasteSignals(),
    ): ExploreFeed = coroutineScope {
        val country = async(Dispatchers.IO) { client.resolveCountryCode() }.await()

        // Wave 1: Parallel fetch of local charts, signed-in Explore/Moods, and account taste signals
        val localChartsDef = async(Dispatchers.IO) {
            runCatching { charts(countryCode = country, auth = auth) }.getOrNull() ?: ChartsData()
        }
        val exploreShelvesDef = async(Dispatchers.IO) {
            runCatching {
                val v = client.call("browse", JSONObject().put("browseId", "FEmusic_explore"), auth)
                parseShelves(browseSections(v))
            }.getOrDefault(emptyList())
        }
        val moodsDef = async(Dispatchers.IO) {
            runCatching { moods(auth = auth) }.getOrDefault(emptyList())
        }
        val historyDef = async(Dispatchers.IO) {
            when {
                localSignals.historyTracks.isNotEmpty() -> localSignals.historyTracks
                auth -> runCatching { history().take(35) }.getOrDefault(emptyList())
                else -> emptyList()
            }
        }
        val likesDef = async(Dispatchers.IO) {
            when {
                localSignals.likedTracks.isNotEmpty() -> localSignals.likedTracks
                auth -> runCatching { likedSongs(limit = 40).tracks }.getOrDefault(emptyList())
                else -> emptyList()
            }
        }
        val subsDef = async(Dispatchers.IO) {
            when {
                localSignals.subscribedArtists.isNotEmpty() -> localSignals.subscribedArtists
                auth -> runCatching { subscribedArtists().take(40) }.getOrDefault(emptyList())
                else -> emptyList()
            }
        }

        val localChartsData = localChartsDef.await()
        val exploreShelves = exploreShelvesDef.await()
        val rawMoods = moodsDef.await()

        val signals = localSignals.copy(
            accountCountry = country,
            historyTracks = historyDef.await(),
            likedTracks = likesDef.await(),
            subscribedArtists = subsDef.await(),
        )
        val profile = TasteProfile.analyze(signals)

        // Optional lightweight search-artist seed fallback for guests who searched an artist without playing
        val fallbackSearchArtistDef = async(Dispatchers.IO) {
            if (profile.seedLocalArtistId != null || profile.seedIntlArtistId != null) null
            else signals.recentSearches.firstOrNull()?.let { q ->
                runCatching {
                    val lead = searchLead(q, auth = auth)
                    val topArtist = (lead.top?.target as? MediaTarget.Artist)?.let { it.id to lead.top.title }
                    topArtist ?: lead.artists.firstOrNull()?.let { c ->
                        (c.target as? MediaTarget.Artist)?.id?.let { it to c.title }
                    }
                }.getOrNull()
            }
        }

        // Wave 2: Parallel fetch of taste-matched international charts, genre charts,
        // Google "Fans might also like" similar artists, and fresh Google Radio discovery tracks
        val primaryIntlCountry = profile.preferredIntlCountries.firstOrNull() ?: if (country == "GB") "US" else "GB"
        val secondaryIntlCountry = profile.preferredIntlCountries.getOrNull(1)

        val primaryIntlChartsDef = async(Dispatchers.IO) {
            runCatching { charts(countryCode = primaryIntlCountry, auth = false) }.getOrNull() ?: ChartsData()
        }
        val secondaryIntlChartsDef = async(Dispatchers.IO) {
            if (secondaryIntlCountry != null && secondaryIntlCountry != primaryIntlCountry && secondaryIntlCountry != country) {
                runCatching { charts(countryCode = secondaryIntlCountry, auth = false) }.getOrNull() ?: ChartsData()
            } else {
                ChartsData()
            }
        }
        val genreChartsSourceDef = async(Dispatchers.IO) {
            if (country == "US" || primaryIntlCountry == "US" || secondaryIntlCountry == "US") null
            else runCatching { charts(countryCode = "US", auth = false) }.getOrNull()
        }

        val fallbackSearchArtist = fallbackSearchArtistDef.await()
        val effectiveSeedLocalArtist = profile.seedLocalArtistId
            ?: fallbackSearchArtist?.takeIf { TasteProfile.isLikelyLocal(it.second, country) }?.first
        val effectiveSeedIntlArtist = profile.seedIntlArtistId
            ?: fallbackSearchArtist?.takeIf { !TasteProfile.isLikelyLocal(it.second, country) }?.first

        val localSimilarArtistsDef = async(Dispatchers.IO) {
            effectiveSeedLocalArtist?.let { id ->
                runCatching { artist(id, auth = auth).similar }.getOrDefault(emptyList())
            }.orEmpty()
        }
        val intlSimilarArtistsDef = async(Dispatchers.IO) {
            effectiveSeedIntlArtist?.let { id ->
                runCatching { artist(id, auth = auth).similar }.getOrDefault(emptyList())
            }.orEmpty()
        }
        val localRadioDef = async(Dispatchers.IO) {
            profile.seedLocalTrackId?.let { vid ->
                runCatching { radio(vid, auth = auth, limit = 20) }.getOrDefault(emptyList())
            }.orEmpty()
        }
        val intlRadioDef = async(Dispatchers.IO) {
            profile.seedIntlTrackId?.let { vid ->
                runCatching { radio(vid, auth = auth, limit = 20) }.getOrDefault(emptyList())
            }.orEmpty()
        }

        val exploreTrending = exploreShelves.firstOrNull { it.isSongs }?.songs.orEmpty()
        val releaseCardsDef = async(Dispatchers.IO) {
            exploreShelves.filterNot { it.isSongs }.flatMap { it.cards }.ifEmpty {
                runCatching {
                    val v = client.call("browse", JSONObject().put("browseId", "FEmusic_new_releases"), auth)
                    parseShelves(browseSections(v)).filterNot { it.isSongs }.flatMap { it.cards }
                }.getOrDefault(emptyList())
            }
        }

        val primaryIntlCharts = primaryIntlChartsDef.await()
        val secondaryIntlCharts = secondaryIntlChartsDef.await()
        val usGenreSource = genreChartsSourceDef.await() ?: when {
            country == "US" -> localChartsData
            primaryIntlCountry == "US" -> primaryIntlCharts
            secondaryIntlCountry == "US" -> secondaryIntlCharts
            else -> null
        }

        // Fetch local & primary international top chart playlists in parallel when inline topTracks are absent
        val localPlTracksDef = async(Dispatchers.IO) {
            if (localChartsData.topTracks.size >= 15) emptyList()
            else pickPreferredChartPlaylistId(localChartsData.playlists)?.let { plId ->
                runCatching { playlist(plId, auth = false, limit = 40).tracks }.getOrDefault(emptyList())
            }.orEmpty()
        }
        val intlPlTracksDef = async(Dispatchers.IO) {
            if (primaryIntlCharts.topTracks.size >= 20) emptyList()
            else pickPreferredChartPlaylistId(primaryIntlCharts.playlists)?.let { plId ->
                runCatching { playlist(plId, auth = false, limit = 40).tracks }.getOrDefault(emptyList())
            }.orEmpty()
        }

        val daySeed = currentDaySeed()

        // ---- 1. Charts (Local + Taste-matched International + Matching Genre Charts) ----
        val sortedLocalPlaylists = sortChartPlaylists(localChartsData.playlists)
        val matchingGenreCharts = TasteProfile.selectMatchingGenreCharts(
            usGenreSource?.genrePlaylists.orEmpty(),
            profile,
            limit = 2,
        )
        val rawIntlPlaylists = buildList {
            addAll(sortChartPlaylists(primaryIntlCharts.playlists).take(2))
            if (secondaryIntlCharts.playlists.isNotEmpty()) {
                addAll(sortChartPlaylists(secondaryIntlCharts.playlists).take(1))
            }
            addAll(matchingGenreCharts)
        }
        val seenPlIds = HashSet<String>()
        val intlPlaylists = rawIntlPlaylists.filter { c ->
            val key = (c.target as? MediaTarget.Playlist)?.id ?: c.title
            seenPlIds.add(key)
        }
        val (blendedCharts, _) = organicBlend(
            local = sortedLocalPlaylists,
            global = intlPlaylists,
            total = (sortedLocalPlaylists.size + intlPlaylists.size).coerceAtMost(8),
            localRatio = 0.45,
            seed = daySeed + 1L,
            idOf = { (it.target as? MediaTarget.Playlist)?.id ?: it.title },
        )

        // ---- 2. Top Artists (Google Similar Artists + Taste-Matched Regional & Intl Artists) ----
        val localSimilarFresh = localSimilarArtistsDef.await()
            .filter { profile.matchesTasteContent(it.title, it.subtitle) }
            .sortedBy { card -> if ((card.target as? MediaTarget.Artist)?.id in profile.knownArtistIds) 1 else 0 }
        val localChartArtistsClean = localChartsData.topArtists
            .filter { profile.matchesTasteContent(it.title, it.subtitle) }
        val localArtistsList = organicBlend(
            local = localSimilarFresh,
            global = localChartArtistsClean,
            total = 20,
            localRatio = if (localSimilarFresh.isNotEmpty()) 0.50 else 0.0,
            seed = daySeed + 3L,
            idOf = { (it.target as? MediaTarget.Artist)?.id ?: it.title },
        ).first

        val intlSimilarFresh = intlSimilarArtistsDef.await()
            .filter { profile.matchesTasteContent(it.title, it.subtitle) }
            .sortedBy { card -> if ((card.target as? MediaTarget.Artist)?.id in profile.knownArtistIds) 1 else 0 }
        val intlChartArtistsRaw = buildList {
            addAll(primaryIntlCharts.topArtists)
            addAll(secondaryIntlCharts.topArtists)
        }.filter { profile.matchesTasteContent(it.title, it.subtitle) }
        val intlArtistsList = organicBlend(
            local = intlSimilarFresh,
            global = intlChartArtistsRaw,
            total = 20,
            localRatio = if (intlSimilarFresh.isNotEmpty()) 0.55 else 0.0,
            seed = daySeed + 4L,
            idOf = { (it.target as? MediaTarget.Artist)?.id ?: it.title },
        ).first

        val (blendedArtists, _) = organicBlend(
            local = localArtistsList,
            global = intlArtistsList,
            total = 20,
            localRatio = 0.40,
            seed = daySeed + 2L,
            idOf = { (it.target as? MediaTarget.Artist)?.id ?: it.title },
        )

        // ---- 3. Top Songs (Fresh Google Radio Discoveries + Clean Local & Taste-Matched Intl Hits) ----
        val localRadioFresh = localRadioDef.await()
            .filter { it.id !in profile.knownTrackIds && profile.matchesTasteContent(it.title, it.artistText) }
        val localChartTracks = filterCleanChartTracks(
            dedupeTracksByTitle(
                buildList {
                    addAll(localChartsData.topTracks)
                    addAll(localPlTracksDef.await())
                    if (size < 15) addAll(exploreTrending)
                }
            )
        ).filter { profile.matchesTasteContent(it.title, it.artistText) }
        val localTracks = organicBlend(
            local = localRadioFresh,
            global = localChartTracks,
            total = 20,
            localRatio = if (localRadioFresh.size >= 4) 0.50 else if (localRadioFresh.isNotEmpty()) 0.35 else 0.0,
            seed = daySeed + 5L,
            idOf = { it.id },
            groupKeyOf = { it.artists.firstOrNull()?.name?.trim()?.lowercase(Locale.ROOT)?.ifBlank { null } },
        ).first

        val intlRadioFresh = intlRadioDef.await()
            .filter { it.id !in profile.knownTrackIds && profile.matchesTasteContent(it.title, it.artistText) }
        val intlChartTracks = capHolidayTracks(
            filterCleanChartTracks(
                dedupeTracksByTitle(
                    buildList {
                        addAll(primaryIntlCharts.topTracks)
                        addAll(intlPlTracksDef.await())
                    }
                )
            ).filter { profile.matchesTasteContent(it.title, it.artistText) },
            maxHoliday = 2,
        )
        val intlTracks = organicBlend(
            local = intlRadioFresh,
            global = intlChartTracks,
            total = 20,
            localRatio = if (intlRadioFresh.size >= 4) 0.60 else if (intlRadioFresh.isNotEmpty()) 0.40 else 0.0,
            seed = daySeed + 6L,
            idOf = { it.id },
            groupKeyOf = { it.artists.firstOrNull()?.name?.trim()?.lowercase(Locale.ROOT)?.ifBlank { null } },
        ).first

        val (blendedTracks, localIds) = blendLocalAndGlobalTracks(
            local = localTracks,
            global = intlTracks,
            total = 20,
            localRatio = 0.40,
            seed = daySeed,
        )

        // ---- 4. Clean New Releases & Taste-Prioritized Moods & Genres ----
        val releases = filterCleanReleaseCards(releaseCardsDef.await())
            .filter { profile.matchesTasteContent(it.title, it.subtitle) }
            .take(24)
        val prioritizedMoods = TasteProfile.prioritizeMoodGroups(rawMoods, profile)

        ExploreFeed(
            countryCode = country,
            charts = blendedCharts,
            artists = blendedArtists,
            topTracks = blendedTracks,
            localCharts = sortedLocalPlaylists,
            globalCharts = intlPlaylists,
            localArtists = localArtistsList,
            globalArtists = intlArtistsList,
            localTracks = localTracks.take(20),
            globalTracks = intlTracks.take(20),
            localTrackIds = localIds,
            newReleases = releases,
            moodGroups = prioritizedMoods,
        )
    }

    fun moods(auth: Boolean = client.isSignedIn()): List<MoodGroup> {
        val v = client.call("browse", JSONObject().put("browseId", "FEmusic_moods_and_genres"), auth)
        return parseMoods(v)
    }

    fun mood(params: String, auth: Boolean = client.isSignedIn()): MoodPage {
        val body = JSONObject()
            .put("browseId", "FEmusic_moods_and_genres_category")
            .put("params", params)
        val v = client.call("browse", body, auth)
        val title = v.obj("header").obj("musicHeaderRenderer").obj("title").runsText().orEmpty()
        return MoodPage(
            params = params,
            title = title,
            shelves = parseShelves(browseSections(v)),
        )
    }

    // ---------------------------------------------------------------- Search

    fun searchSuggestions(input: String, auth: Boolean = client.isSignedIn()): SearchSuggestions {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return SearchSuggestions()
        val v = client.call("music/get_search_suggestions", JSONObject().put("input", trimmed), auth)
        return parseSearchSuggestions(v)
    }

    fun searchLead(query: String, auth: Boolean = client.isSignedIn()): SearchLead {
        val v = client.call("search", JSONObject().put("query", query), auth)
        return parseSearchLead(v)
    }

    fun searchSongs(query: String, auth: Boolean = client.isSignedIn()): SearchPage {
        val body = JSONObject()
            .put("query", query)
            .put("params", SearchFilter.SONGS.params)
        return parseSearchTracks(client.call("search", body, auth))
    }

    fun searchMore(continuation: String, auth: Boolean = client.isSignedIn()): SearchPage {
        val v = client.call("search", JSONObject().put("continuation", continuation), auth)
        return parseSearchTracks(v)
    }

    fun searchCards(query: String, filter: SearchFilter, auth: Boolean = client.isSignedIn()): List<Card> {
        val body = JSONObject()
            .put("query", query)
            .put("params", filter.params)
        val (rows, _) = searchPageRows(client.call("search", body, auth))
        return rows.mapNotNull { parseListCard(it.obj("musicResponsiveListItemRenderer")) }
    }

    // ----------------------------------------------- Album / Playlist / Artist

    fun album(browseId: String): CollectionPage {
        val v = client.call("browse", JSONObject().put("browseId", browseId), auth = false)
        return parseAlbum(v, browseId) ?: throw IOException("Empty album response")
    }

    fun playlist(playlistId: String, auth: Boolean = client.isSignedIn(), limit: Int = 200): CollectionPage {
        if (playlistId == LIBRARY_SONGS_ID) {
            val v = client.callSignedIn("browse", JSONObject().put("browseId", LIBRARY_SONGS_ID))
            return parseLibrarySongs(v)
        }
        val browseId = if (playlistId.startsWith("VL")) playlistId else "VL$playlistId"
        val cleanId = playlistId.removePrefix("VL")
        val v = client.call("browse", JSONObject().put("browseId", browseId), auth)
        val first = parsePlaylist(v, cleanId) ?: throw IOException("Empty playlist response")
        val tracks = first.tracks.toMutableList()
        var token = first.continuation
        while (tracks.size < limit && !token.isNullOrBlank()) {
            val (more, next) = playlistMore(token, auth)
            if (more.isEmpty()) break
            tracks.addAll(more)
            token = next
        }
        return first.copy(tracks = tracks.take(limit), continuation = token)
    }

    fun playlistMore(continuation: String, auth: Boolean = client.isSignedIn()): Pair<List<Track>, String?> {
        val v = client.call("browse", JSONObject().put("continuation", continuation), auth)
        val appended = v.optJSONArray("onResponseReceivedActions")?.optJSONObject(0)
            ?.obj("appendContinuationItemsAction")?.optJSONArray("continuationItems")
        if (appended != null && appended.length() > 0) {
            val (tracks, next) = parseListPage(appended)
            return tracks to next
        }
        val cont = v.obj("continuationContents")
        val shelf = cont.optJSONObject("musicPlaylistShelfContinuation")
            ?: cont.optJSONObject("musicShelfContinuation")
            ?: return emptyList<Track>() to null
        val (tracks, itemNext) = parseListPage(shelf.optJSONArray("contents"))
        return tracks to (itemNext ?: nextContinuation(shelf))
    }

    fun artist(browseId: String, auth: Boolean = client.isSignedIn()): ArtistPage {
        val body = JSONObject().put("browseId", browseId)
        val v = try {
            client.call("browse", body, auth)
        } catch (e: ApiHttpException) {
            if (auth && e.status in setOf(401, 403)) client.call("browse", body, false) else throw e
        }
        return parseArtist(v, browseId) ?: throw IOException("Empty artist response")
    }

    fun artistReleases(
        browseId: String,
        params: String? = null,
        auth: Boolean = client.isSignedIn(),
    ): Pair<String, List<Card>> {
        val body = JSONObject().put("browseId", browseId)
        if (!params.isNullOrBlank()) body.put("params", params)
        val v = client.call("browse", body, auth)
        val title = v.obj("header").obj("musicHeaderRenderer").obj("title").runsText().orEmpty()
        val sections = browseSections(v)
        val grid = gridCards(sections)
        if (grid.isNotEmpty()) return title to grid
        val listCards = sections.objects()
            .flatMap { it.obj("musicShelfRenderer").optJSONArray("contents").objects() }
            .mapNotNull { parseListCard(it.obj("musicResponsiveListItemRenderer")) }
        return title to listCards
    }

    // ------------------------------------------------------------------ Radio

    fun radio(
        videoId: String,
        mixId: String? = null,
        auth: Boolean = client.isSignedIn(),
        limit: Int = 50,
    ): List<Track> {
        val firstTry = if (auth) {
            runCatching { fetchRadio(videoId, mixId, true, limit) }.getOrNull()
        } else null
        val filtered = firstTry?.filterNot { it.id == videoId }.orEmpty()
        if (filtered.isNotEmpty()) return filtered
        return fetchRadio(videoId, mixId, false, limit).filterNot { it.id == videoId }
    }

    private fun fetchRadio(videoId: String, mixId: String?, auth: Boolean, limit: Int): List<Track> {
        val body = if (!mixId.isNullOrBlank()) {
            JSONObject()
                .put("playlistId", mixId)
                .put("params", "wAEB")
                .put("enablePersistentPlaylistPanel", true)
                .put("isAudioOnly", true)
        } else {
            JSONObject()
                .put("playlistId", "RDAMVM$videoId")
                .put("params", "wAEB8gECeAE%3D")
                .put("enablePersistentPlaylistPanel", true)
                .put("isAudioOnly", true)
                .put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        }
        val v = client.call("next", body, auth)
        val panel = watchNextPanel(v)
        val all = mutableListOf<Pair<Track, Boolean>>()
        val (firstItems, firstToken) = parsePanelPage(panel)
        all.addAll(firstItems)
        var token = firstToken
        while (radioNonVideoCount(all) < limit && !token.isNullOrBlank()) {
            val nextBody = JSONObject()
                .put("continuation", token)
                .put("enablePersistentPlaylistPanel", true)
                .put("isAudioOnly", true)
            val nv = client.call("next", nextBody, auth)
            val (more, nextTok) = parsePanelPage(nv.obj("continuationContents").obj("playlistPanelContinuation"))
            if (more.isEmpty()) break
            all.addAll(more)
            token = nextTok
        }
        val hasAudioSongs = all.any { !it.second }
        val seen = LinkedHashSet<String>()
        return all.asSequence()
            .filter { !hasAudioSongs || !it.second }
            .map { it.first }
            .filter { seen.add(it.id) }
            .take(limit)
            .toList()
    }

    private fun radioNonVideoCount(items: List<Pair<Track, Boolean>>): Int {
        val hasSongs = items.any { !it.second }
        return if (hasSongs) items.count { !it.second } else items.size
    }

    // ------------------------------------------------------- Account & Library

    fun accountMenu(): Pair<String?, String?> {
        val v = client.callSignedIn("account/account_menu", JSONObject())
        val header = findKey(v, "activeAccountHeaderRenderer") ?: return null to null
        val name = header.obj("accountName").runsText()
        val photo = header.obj("accountPhoto").optJSONArray("thumbnails").objects()
            .lastOrNull()?.optString("url")?.ifBlank { null }
        return name to photo
    }

    fun channels(): List<Channel> {
        val v = client.callAsGoogleAccount("account/accounts_list", JSONObject())
        return parseChannels(v)
    }

    fun savedPlaylists(): List<Card> =
        fetchSavedGrid("4qmFsgIrEhdGRW11c2ljX2xpa2VkX3BsYXlsaXN0cxoQZ2dNR0tnUUlBQkFCb0FZQg%3D%3D")

    fun savedAlbums(): List<Card> =
        fetchSavedGrid("4qmFsgIoEhRGRW11c2ljX2xpa2VkX2FsYnVtcxoQZ2dNR0tnUUlBQkFCb0FZQg%3D%3D")

    fun subscribedArtists(): List<Card> {
        val v = client.callSignedIn("browse", JSONObject().put("browseId", "FEmusic_library_corpus_artists"))
        val sections = browseSections(v).objects()
        val shelf = sections.mapNotNull { it.optJSONObject("musicShelfRenderer") }.firstOrNull()
            ?: return emptyList()
        val out = mutableListOf<Card>()
        out.addAll(shelf.optJSONArray("contents").objects().mapNotNull {
            parseListCard(it.obj("musicResponsiveListItemRenderer"))
        })
        var token = nextContinuation(shelf) ?: trailingContinuationToken(shelf.optJSONArray("contents"))
        var pages = 0
        while (!token.isNullOrBlank() && pages++ < 20) {
            val nv = runCatching { client.callSignedIn("browse", JSONObject().put("continuation", token)) }.getOrNull() ?: break
            val appended = nv.optJSONArray("onResponseReceivedActions")?.optJSONObject(0)
                ?.obj("appendContinuationItemsAction")?.optJSONArray("continuationItems")
            if (appended != null && appended.length() > 0) {
                val more = appended.objects().mapNotNull { parseListCard(it.obj("musicResponsiveListItemRenderer")) }
                if (more.isEmpty()) break
                out.addAll(more)
                token = trailingContinuationToken(appended)
            } else {
                val ms = nv.obj("continuationContents").optJSONObject("musicShelfContinuation") ?: break
                val more = ms.optJSONArray("contents").objects().mapNotNull { parseListCard(it.obj("musicResponsiveListItemRenderer")) }
                if (more.isEmpty()) break
                out.addAll(more)
                token = nextContinuation(ms)
            }
        }
        return out
    }

    fun likedSongs(limit: Int = 200): CollectionPage =
        playlist("LM", auth = true, limit = limit)

    fun history(): List<Track> {
        val v = client.callSignedIn(
            "browse",
            JSONObject().put("browseId", "FEmusic_history").put("params", "oggECgIIAQ%3D%3D")
        )
        val seen = LinkedHashSet<String>()
        return browseSections(v).objects()
            .flatMap { it.obj("musicShelfRenderer").optJSONArray("contents").objects() }
            .mapNotNull { parseListItem(it.obj("musicResponsiveListItemRenderer")) }
            .filter { seen.add(it.id) }
    }

    private fun fetchSavedGrid(initialContinuation: String): List<Card> {
        val v = client.callSignedIn("browse", JSONObject().put("continuation", initialContinuation))
        val sections = v.obj("continuationContents").obj("sectionListContinuation").optJSONArray("contents")
        val out = gridCards(sections).toMutableList()
        var token = sections.objects().firstNotNullOfOrNull { s ->
            val g = s.optJSONObject("gridRenderer") ?: return@firstNotNullOfOrNull null
            nextContinuation(g) ?: trailingContinuationToken(g.optJSONArray("items"))
        }
        var pages = 0
        while (!token.isNullOrBlank() && pages++ < 25) {
            val nv = runCatching { client.callSignedIn("browse", JSONObject().put("continuation", token)) }.getOrNull() ?: break
            val appended = nv.optJSONArray("onResponseReceivedActions")?.optJSONObject(0)
                ?.obj("appendContinuationItemsAction")?.optJSONArray("continuationItems")
            if (appended != null && appended.length() > 0) {
                val more = appended.objects().mapNotNull { parseTwoRow(it.obj("musicTwoRowItemRenderer")) }
                if (more.isEmpty()) break
                out.addAll(more)
                token = trailingContinuationToken(appended)
            } else {
                val grid = nv.obj("continuationContents").optJSONObject("gridContinuation") ?: break
                val items = grid.optJSONArray("items")
                val more = items.objects().mapNotNull { parseTwoRow(it.obj("musicTwoRowItemRenderer")) }
                if (more.isEmpty()) break
                out.addAll(more)
                token = nextContinuation(grid) ?: trailingContinuationToken(items)
            }
        }
        return out
    }

    // ------------------------------------------------------------- Mutations

    fun setLike(videoId: String, like: Boolean) {
        val endpoint = if (like) "like/like" else "like/removelike"
        callWrite(endpoint, JSONObject().put("target", JSONObject().put("videoId", videoId)))
    }

    fun createPlaylist(title: String, videoId: String? = null): String {
        val cleanTitle = title.filterNot { it == '<' || it == '>' }.trim()
        require(cleanTitle.isNotEmpty()) { "Playlist title required" }
        val body = JSONObject()
            .put("title", cleanTitle)
            .put("description", "")
            .put("privacyStatus", "PRIVATE")
        if (!videoId.isNullOrBlank()) body.put("videoIds", JSONArray().put(videoId))
        val resp = callWrite("playlist/create", body)
        return resp.optString("playlistId").ifBlank { throw IOException("Playlist ID missing") }
    }

    fun addVideos(playlistId: String, videoIds: List<String>) {
        if (videoIds.isEmpty()) return
        val actions = JSONArray()
        for (id in videoIds) {
            actions.put(
                JSONObject()
                    .put("action", "ACTION_ADD_VIDEO")
                    .put("addedVideoId", id)
                    .put("dedupeOption", "DEDUPE_OPTION_DROP_DUPLICATE")
            )
        }
        callWrite(
            "browse/edit_playlist",
            JSONObject().put("playlistId", playlistId.removePrefix("VL")).put("actions", actions)
        )
    }

    fun removeVideos(playlistId: String, items: List<Pair<String, String?>>) {
        if (items.isEmpty()) return
        val actions = JSONArray()
        for ((vid, setId) in items) {
            val action = if (setId.isNullOrBlank()) {
                JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", vid)
            } else {
                JSONObject().put("action", "ACTION_REMOVE_VIDEO").put("removedVideoId", vid).put("setVideoId", setId)
            }
            actions.put(action)
        }
        callWrite(
            "browse/edit_playlist",
            JSONObject().put("playlistId", playlistId.removePrefix("VL")).put("actions", actions)
        )
    }

    fun moveVideo(playlistId: String, setVideoId: String, beforeSetVideoId: String?) {
        val action = JSONObject()
            .put("action", "ACTION_MOVE_VIDEO_BEFORE")
            .put("setVideoId", setVideoId)
        if (!beforeSetVideoId.isNullOrBlank()) {
            action.put("movedSetVideoIdSuccessor", beforeSetVideoId)
        }
        callWrite(
            "browse/edit_playlist",
            JSONObject().put("playlistId", playlistId.removePrefix("VL")).put("actions", JSONArray().put(action))
        )
    }

    fun editPlaylist(playlistId: String, title: String, description: String = "") {
        val actions = JSONArray()
            .put(JSONObject().put("action", "ACTION_SET_PLAYLIST_NAME").put("playlistName", title.trim()))
            .put(JSONObject().put("action", "ACTION_SET_PLAYLIST_DESCRIPTION").put("playlistDescription", description))
        callWrite(
            "browse/edit_playlist",
            JSONObject().put("playlistId", playlistId.removePrefix("VL")).put("actions", actions)
        )
    }

    fun deletePlaylist(playlistId: String) {
        callWrite("playlist/delete", JSONObject().put("playlistId", playlistId.removePrefix("VL")))
    }

    fun saveCollection(playlistId: String, save: Boolean) {
        val endpoint = if (save) "like/like" else "like/removelike"
        callWrite(endpoint, JSONObject().put("target", JSONObject().put("playlistId", playlistId.removePrefix("VL"))))
    }

    fun setSubscribed(channelId: String, subscribe: Boolean) {
        val endpoint = if (subscribe) "subscription/subscribe" else "subscription/unsubscribe"
        callWrite(endpoint, JSONObject().put("channelIds", JSONArray().put(channelId)))
    }

    private fun callWrite(endpoint: String, body: JSONObject): JSONObject {
        val resp = client.callSignedIn(endpoint, body)
        val status = resp.optString("status")
        if (status.isNotBlank() && !status.contains("SUCCEEDED")) {
            throw IOException("YouTube Music rejected edit ($status)")
        }
        return resp
    }

    // --------------------------------------------------- Watch History Sync

    fun reportPlay(videoId: String): Watchtime? {
        if (!client.isSignedIn()) return null
        val body = JSONObject()
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
        val player = client.callSignedIn("player", body)
        val tracking = player.optJSONObject("playbackTracking") ?: return null
        val baseUrl = tracking.obj("videostatsPlaybackUrl").optString("baseUrl").ifBlank { return null }
        val cpn = randomCpn()
        client.getSignedIn(baseUrl, listOf("ver" to "2", "c" to "WEB_REMIX", "cpn" to cpn))
        val watchUrl = tracking.obj("videostatsWatchtimeUrl").optString("baseUrl").ifBlank { null }
        val flushArr = tracking.optJSONArray("videostatsScheduledFlushWalltimeSeconds")
        val flushAt = buildList {
            if (flushArr != null) {
                for (i in 0 until flushArr.length()) {
                    val v = flushArr.optLong(i, -1L)
                    if (v > 0L) add(v)
                }
            }
        }
        val flushEvery = tracking.optLong("videostatsDefaultFlushIntervalSeconds", 40L).takeIf { it > 0L } ?: 40L
        return Watchtime(watchUrl, cpn, flushAt, flushEvery)
    }

    fun reportWatchtime(
        watchtime: Watchtime,
        fromSec: Double,
        toSec: Double,
        elapsedSec: Double,
        finalReport: Boolean,
    ) {
        val url = watchtime.url ?: return
        val st = String.format(Locale.US, "%.3f", fromSec.coerceAtLeast(0.0))
        val et = String.format(Locale.US, "%.3f", toSec.coerceAtLeast(fromSec))
        val rt = String.format(Locale.US, "%.3f", elapsedSec.coerceAtLeast(0.0))
        val params = mutableListOf(
            "ver" to "2",
            "c" to "WEB_REMIX",
            "cpn" to watchtime.cpn,
            "cmt" to et,
            "st" to st,
            "et" to et,
            "rt" to rt,
            "state" to if (finalReport) "paused" else "playing",
        )
        if (finalReport) params.add("final" to "1")
        client.getSignedIn(url, params)
    }

    // ------------------------------------ Song counterpart & Plain lyrics

    /**
     * Resolves an official Music Video to its clean album audio track (for Phase 2 "Songs, not music videos").
     * Uses YouTube's paired ATV counterpart when signed-in Premium returns one, otherwise does a
     * strict signed-out song search matching title + artist + duration.
     */
    fun findAudioVersion(video: Track): Track? {
        if (!video.isMusicVideo && !video.isVideo) return null
        if (client.isSignedIn()) {
            val paired = runCatching {
                val body = JSONObject()
                    .put("videoId", video.id)
                    .put("isAudioOnly", true)
                    .put("enablePersistentPlaylistPanel", true)
                val v = client.callSignedIn("next", body)
                parsePairedSong(v, video.id)
            }.getOrNull()
            if (paired != null) return paired
        }
        if (video.artists.isEmpty()) return null
        val query = "${video.title} ${video.artists.first().name}"
        val hits = runCatching { searchSongs(query, auth = false).tracks }.getOrDefault(emptyList())
        val normTitle = normalizeTitle(video.title)
        val normArtist = normalizeTitle(video.artists.first().name)
        return hits.firstOrNull { candidate ->
            !candidate.isVideo && !candidate.isMusicVideo &&
                candidate.id != video.id &&
                normalizeTitle(candidate.title) == normTitle &&
                candidate.artists.any { normalizeTitle(it.name) == normArtist } &&
                (video.durationSec == null || candidate.durationSec == null ||
                    kotlin.math.abs(video.durationSec - candidate.durationSec) <= 35)
        }
    }

    /**
     * Fetches plain lyrics directly from YouTube Music's Lyrics tab (fallback when synced sources miss).
     */
    fun plainLyrics(videoId: String): String? {
        val next = client.call(
            "next",
            JSONObject().put("videoId", videoId).put("isAudioOnly", true),
            auth = false,
        )
        val tabs = next.obj("contents")
            .obj("singleColumnMusicWatchNextResultsRenderer")
            .obj("tabbedRenderer")
            .obj("watchNextTabbedResultsRenderer")
            .optJSONArray("tabs")
            .objects()
        val browseId = tabs.firstNotNullOfOrNull { tab ->
            val ep = tab.obj("tabRenderer").obj("endpoint").obj("browseEndpoint")
            val id = ep.optString("browseId")
            val pt = ep.obj("browseEndpointContextSupportedConfigs")
                .obj("browseEndpointContextMusicConfig")
                .optString("pageType")
            if (pt == "MUSIC_PAGE_TYPE_TRACK_LYRICS" && id.isNotBlank()) id else null
        } ?: return null
        val browse = client.call("browse", JSONObject().put("browseId", browseId), auth = false)
        val sections = browseSections(browse).objects()
        return sections.firstNotNullOfOrNull { s ->
            s.obj("musicDescriptionShelfRenderer").obj("description").runsText()
        }?.takeIf { it.isNotBlank() }
    }

    // =========================================================================
    // JSON Parsers (internal for JVM unit tests)
    // =========================================================================

    companion object {
        const val LIBRARY_SONGS_ID = "FEmusic_liked_videos"
        private val VIDEO_ID_REGEX = Regex("[a-zA-Z0-9_-]{11}")
        private val DURATION_REGEX = Regex("""^\d+:\d{2}(:\d{2})?$""")
        private val YEAR_REGEX = Regex("""^(19|20)\d{2}$""")
        private val CPN_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        private fun randomCpn(): String {
            val rnd = java.security.SecureRandom()
            return buildString(16) {
                repeat(16) { append(CPN_CHARS[rnd.nextInt(CPN_CHARS.length)]) }
            }
        }

        private fun normalizeTitle(raw: String): String =
            raw.lowercase(Locale.ROOT)
                .replace(Regex("""\s*[\(\[](official|music video|mv|lyric|audio|hd|4k)[^\)\]]*[\)\]]"""), "")
                .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
                .trim()

        private fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: JSONObject()

        private fun JSONArray?.objects(): List<JSONObject> {
            if (this == null) return emptyList()
            return buildList(length()) {
                for (i in 0 until length()) optJSONObject(i)?.let { add(it) }
            }
        }

        private fun JSONObject.runsText(): String? {
            val runs = optJSONArray("runs")
            if (runs != null && runs.length() > 0) {
                val joined = runs.objects().joinToString("") { it.optString("text") }.trim()
                if (joined.isNotEmpty()) return joined
            }
            val simple = optString("simpleText").trim()
            return simple.ifEmpty { null }
        }

        private fun browseSections(v: JSONObject): JSONArray? =
            v.obj("contents")
                .obj("singleColumnBrowseResultsRenderer")
                .optJSONArray("tabs")?.optJSONObject(0)
                ?.obj("tabRenderer")?.obj("content")
                ?.obj("sectionListRenderer")?.optJSONArray("contents")

        private fun watchNextPanel(v: JSONObject): JSONObject =
            v.obj("contents")
                .obj("singleColumnMusicWatchNextResultsRenderer")
                .obj("tabbedRenderer")
                .obj("watchNextTabbedResultsRenderer")
                .optJSONArray("tabs")?.optJSONObject(0)
                ?.obj("tabRenderer")?.obj("content")
                ?.obj("musicQueueRenderer")?.obj("content")
                ?.obj("playlistPanelRenderer") ?: JSONObject()

        private fun nextContinuation(node: JSONObject): String? =
            node.optJSONArray("continuations")?.optJSONObject(0)
                ?.obj("nextContinuationData")?.optString("continuation")?.ifBlank { null }

        private fun trailingContinuationToken(items: JSONArray?): String? =
            items.objects().firstNotNullOfOrNull { item ->
                item.obj("continuationItemRenderer")
                    .obj("continuationEndpoint")
                    .obj("continuationCommand")
                    .optString("token")
                    .ifBlank { null }
            }

        private fun thumbsUrl(renderer: JSONObject): String {
            val direct = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails").objects()
            val nested = renderer.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails").objects()
            val list = if (nested.isNotEmpty()) nested else direct
            val raw = list.lastOrNull()?.optString("url").orEmpty()
            return ArtworkUrls.sized(raw, 544)
        }

        private fun pageType(nav: JSONObject): String? =
            nav.obj("browseEndpoint")
                .obj("browseEndpointContextSupportedConfigs")
                .obj("browseEndpointContextMusicConfig")
                .optString("pageType")
                .ifBlank { null }

        private fun browseId(nav: JSONObject): String? =
            nav.obj("browseEndpoint").optString("browseId").ifBlank { null }

        private fun findMusicVideoType(node: Any?): String? = when (node) {
            is JSONObject -> {
                val direct = node.optString("musicVideoType").ifBlank { null }
                if (direct != null) direct
                else {
                    var found: String? = null
                    val keys = node.keys()
                    while (keys.hasNext() && found == null) {
                        found = findMusicVideoType(node.opt(keys.next()))
                    }
                    found
                }
            }
            is JSONArray -> {
                var found: String? = null
                for (i in 0 until node.length()) {
                    found = findMusicVideoType(node.opt(i))
                    if (found != null) break
                }
                found
            }
            else -> null
        }

        private fun hasVideoType(vararg parts: JSONObject): Boolean =
            parts.firstNotNullOfOrNull { findMusicVideoType(it) } in setOf(
                "MUSIC_VIDEO_TYPE_OMV",
                "MUSIC_VIDEO_TYPE_UGC",
                "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC",
            )

        private fun isOfficialMv(vararg parts: JSONObject): Boolean =
            parts.firstNotNullOfOrNull { findMusicVideoType(it) } == "MUSIC_VIDEO_TYPE_OMV"

        private fun isVideoItem(item: JSONObject): Boolean {
            val two = item.obj("musicTwoRowItemRenderer")
            val row = item.obj("musicResponsiveListItemRenderer")
            val col0 = row.optJSONArray("flexColumns")?.optJSONObject(0) ?: JSONObject()
            return hasVideoType(two.obj("navigationEndpoint"), row.obj("overlay"), col0, item.obj("navigationEndpoint"))
        }

        private fun isExplicit(badges: JSONArray?): Boolean =
            badges.objects().any {
                it.obj("musicInlineBadgeRenderer").obj("icon").optString("iconType") == "MUSIC_EXPLICIT_BADGE"
            }

        internal fun isAdNode(node: JSONObject): Boolean {
            if (node.has("adSlotRenderer") ||
                node.has("promotedSparklesWebRenderer") ||
                node.has("promotedSparklesTextSearchRenderer") ||
                node.has("displayAdRenderer") ||
                node.has("inFeedAdLayoutRenderer") ||
                node.has("adBadgeRenderer") ||
                node.has("statementBannerRenderer") ||
                node.has("mealbarPromoRenderer")
            ) return true
            if (node.optBoolean("isAd", false)) return true
            val badgeLists = listOf(node.optJSONArray("badges"), node.optJSONArray("subtitleBadges"))
            for (arr in badgeLists) {
                if (arr.objects().any { b ->
                        b.has("adBadgeRenderer") ||
                            b.obj("metadataBadgeRenderer").optString("style").contains("AD", ignoreCase = true)
                    }
                ) return true
            }
            return false
        }

        internal fun parseDuration(text: String?): Int? {
            val s = text?.trim() ?: return null
            if (!DURATION_REGEX.matches(s)) return null
            val parts = s.split(':').mapNotNull { it.toIntOrNull() }
            return when (parts.size) {
                2 -> parts[0] * 60 + parts[1]
                3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                else -> null
            }
        }

        internal fun parseHome(v: JSONObject): HomePage {
            val sec = v.obj("contents")
                .obj("singleColumnBrowseResultsRenderer")
                .optJSONArray("tabs")?.optJSONObject(0)
                ?.obj("tabRenderer")?.obj("content")
                ?.obj("sectionListRenderer") ?: JSONObject()
            val chips = sec.obj("header").obj("chipCloudRenderer").optJSONArray("chips").objects()
                .map { it.obj("chipCloudChipRenderer") }
                .filterNot { isPodcastsChip(it) }
                .mapNotNull { c ->
                    val title = c.obj("text").runsText() ?: return@mapNotNull null
                    val selected = c.optBoolean("isSelected", false)
                    val ep = if (selected) c.obj("onDeselectedCommand") else c.obj("navigationEndpoint")
                    val params = ep.obj("browseEndpoint").optString("params").ifBlank { null }
                    Chip(title = title, params = params, selected = selected)
                }
            return HomePage(
                chips = chips,
                shelves = parseShelves(sec.optJSONArray("contents")),
                continuation = nextContinuation(sec),
            )
        }

        private fun isPodcastsChip(chip: JSONObject): Boolean {
            val params = chip.obj("navigationEndpoint").obj("browseEndpoint").optString("params")
            val title = chip.obj("text").runsText()
            return title.equals("Podcasts", ignoreCase = true) ||
                (params.startsWith("ggNC") && params.removePrefix("ggNC").chunked(8).any { it == "SgQIDBAD" })
        }

        internal fun parseShelves(contents: JSONArray?): List<Shelf> =
            contents.objects().mapNotNull { parseShelf(it) }

        private fun parseShelf(node: JSONObject): Shelf? {
            if (isAdNode(node)) return null
            val r = node.optJSONObject("musicCarouselShelfRenderer") ?: return null
            val h = r.obj("header").obj("musicCarouselShelfBasicHeaderRenderer")
            val title = h.obj("title").runsText() ?: return null
            val strapline = h.obj("strapline").runsText()
            val moreId = h.obj("moreContentButton").obj("buttonRenderer").obj("navigationEndpoint")
                .obj("browseEndpoint").optString("browseId")
            val titleId = h.obj("title").optJSONArray("runs")?.optJSONObject(0)
                ?.obj("navigationEndpoint")?.obj("browseEndpoint")?.optString("browseId")
            val speedDial = moreId == "FEmusic_listen_again" || titleId == "FEmusic_listen_again"

            val items = r.optJSONArray("contents").objects().filterNot { isVideoItem(it) }
            // Skip podcasts shelves (musicMultiRowListItemRenderer) per product spec.
            if (items.any { it.has("musicMultiRowListItemRenderer") }) return null
            return if (items.any { it.has("musicResponsiveListItemRenderer") }) {
                val songs = items.mapNotNull { parseListItem(it.obj("musicResponsiveListItemRenderer")) }
                if (songs.isEmpty()) null else Shelf(title = title, strapline = strapline, songs = songs)
            } else {
                val cards = items.mapNotNull { parseTwoRow(it.obj("musicTwoRowItemRenderer")) }
                if (cards.isEmpty()) null else Shelf(title = title, strapline = strapline, cards = cards, speedDial = speedDial)
            }
        }

        private fun gridCards(sections: JSONArray?): List<Card> =
            sections.objects()
                .flatMap { it.obj("gridRenderer").optJSONArray("items").objects() }
                .mapNotNull { parseTwoRow(it.obj("musicTwoRowItemRenderer")) }

        internal fun parseTarget(nav: JSONObject): MediaTarget? {
            val id = browseId(nav) ?: return null
            return when (pageType(nav)) {
                "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK" -> MediaTarget.Album(id)
                "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" -> MediaTarget.Artist(id)
                "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" -> MediaTarget.Artist(id.removePrefix("MPLA"))
                "MUSIC_PAGE_TYPE_PLAYLIST" -> MediaTarget.Playlist(id.removePrefix("VL"))
                else -> null
            }
        }

        internal fun parseTwoRow(r: JSONObject): Card? {
            if (isAdNode(r)) return null
            val title = r.obj("title").runsText() ?: return null
            val subtitle = r.obj("subtitle").runsText().orEmpty()
            val art = thumbsUrl(r.obj("thumbnailRenderer"))
            val nav = r.obj("navigationEndpoint")
            val videoId = nav.obj("watchEndpoint").optString("videoId").ifBlank { null }
            val watchPlaylist = nav.obj("watchPlaylistEndpoint").optString("playlistId").ifBlank { null }
            val target = when {
                videoId != null && VIDEO_ID_REGEX.matches(videoId) -> MediaTarget.Song(
                    Track(
                        id = videoId,
                        title = title,
                        artists = parseArtistLinks(r.obj("subtitle")),
                        artworkUrl = art,
                        isMusicVideo = isOfficialMv(nav),
                        isVideo = hasVideoType(nav),
                        explicit = isExplicit(r.optJSONArray("subtitleBadges")),
                    )
                )
                watchPlaylist != null -> MediaTarget.Playlist(watchPlaylist)
                else -> parseTarget(nav) ?: return null
            }
            return Card(
                title = title,
                subtitle = subtitle,
                artworkUrl = art,
                target = target,
                round = target is MediaTarget.Artist,
            )
        }

        internal fun parseListCard(r: JSONObject): Card? {
            val target = parseTarget(r.obj("navigationEndpoint")) ?: return null
            val cols = r.optJSONArray("flexColumns").objects()
            val title = cols.getOrNull(0)?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")?.runsText()
                ?: return null
            val detail = cols.getOrNull(1)?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text") ?: JSONObject()
            val subtitle = detail.runsText().orEmpty()
            return Card(
                title = title,
                subtitle = subtitle,
                artworkUrl = thumbsUrl(r.obj("thumbnail")),
                target = target,
                round = target is MediaTarget.Artist,
            )
        }

        internal fun parseListItem(r: JSONObject): Track? {
            if (isAdNode(r)) return null
            val cols = r.optJSONArray("flexColumns").objects()
            val col0Text = cols.getOrNull(0)?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text") ?: return null
            val title = col0Text.runsText() ?: return null
            val videoId = r.obj("playlistItemData").optString("videoId").ifBlank { null }
                ?: col0Text.optJSONArray("runs").objects().firstNotNullOfOrNull {
                    it.obj("navigationEndpoint").obj("watchEndpoint").optString("videoId").ifBlank { null }
                }
                ?: return null
            if (!VIDEO_ID_REGEX.matches(videoId)) return null

            val artists = mutableListOf<Link>()
            var album: Link? = null
            var durationSec: Int? = null
            var inArtists = true
            for (c in 1 until cols.size) {
                val runs = cols[c].obj("musicResponsiveListItemFlexColumnRenderer").obj("text").optJSONArray("runs").objects()
                for ((idx, run) in runs.withIndex()) {
                    val text = run.optString("text")
                    val nav = run.obj("navigationEndpoint")
                    val pt = pageType(nav)
                    val bid = browseId(nav)
                    if (c == 1 && inArtists) {
                        val trimmed = text.trim()
                        when {
                            trimmed == "•" -> inArtists = false
                            trimmed.lowercase() in setOf(",", "&", "x", "feat.", "ft.", "·", "và", "and", "with", "feat", "ft") || trimmed.isEmpty() -> Unit
                            idx == 0 && trimmed in setOf("Song", "Video", "Bài hát", "Episode") -> Unit
                            (pt == null || pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL") &&
                                parseDuration(trimmed) == null && !trimmed.contains("plays", true) && !trimmed.contains("lượt", true) -> {
                                artists.add(Link(trimmed, bid))
                            }
                        }
                        if (inArtists) continue
                    }
                    when (pt) {
                        "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" -> {
                            if (artists.none { it.name == text.trim() }) artists.add(Link(text.trim(), bid))
                        }
                        "MUSIC_PAGE_TYPE_ALBUM" -> album = Link(text.trim(), bid)
                        else -> if (durationSec == null) durationSec = parseDuration(text)
                    }
                }
                inArtists = false
            }
            if (durationSec == null) {
                val fixed = r.optJSONArray("fixedColumns")?.optJSONObject(0)
                    ?.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text")?.runsText()
                durationSec = parseDuration(fixed)
            }
            val setVideoId = r.obj("playlistItemData").optString("playlistSetVideoId").ifBlank { null }
            val overlay = r.obj("overlay")
            val col0 = cols.first()
            return Track(
                id = videoId,
                title = title,
                artists = artists,
                album = album,
                durationSec = durationSec,
                artworkUrl = thumbsUrl(r.obj("thumbnail")),
                isMusicVideo = isOfficialMv(overlay, col0),
                isVideo = hasVideoType(overlay, col0),
                explicit = isExplicit(r.optJSONArray("badges")),
                setVideoId = setVideoId,
                standsFor = findLikeTarget(r.obj("menu"))?.takeIf { it != videoId },
            )
        }

        private fun findLikeTarget(menu: JSONObject): String? {
            val found = findKey(menu, "likeEndpoint") ?: return null
            return found.obj("target").optString("videoId").ifBlank { null }
        }

        private fun parseArtistLinks(textObj: JSONObject): List<Link> {
            val runs = textObj.optJSONArray("runs").objects()
            val linked = runs.mapNotNull { run ->
                val pt = pageType(run.obj("navigationEndpoint"))
                if (pt == "MUSIC_PAGE_TYPE_ARTIST" || pt == "MUSIC_PAGE_TYPE_USER_CHANNEL") {
                    val name = run.optString("text").trim()
                    if (name.isNotEmpty()) Link(name, browseId(run.obj("navigationEndpoint"))) else null
                } else null
            }
            if (linked.isNotEmpty()) return linked
            val first = runs.firstOrNull()?.optString("text")?.trim().orEmpty()
            return if (first.isNotEmpty() && first != "Song" && first != "Bài hát") listOf(Link(first)) else emptyList()
        }

        private fun parseHeaderLinks(textObj: JSONObject): List<Link> =
            textObj.optJSONArray("runs").objects().mapNotNull { run ->
                val name = run.optString("text").trim()
                if (name.isEmpty() || name in setOf("•", ",", "&")) null
                else Link(name, browseId(run.obj("navigationEndpoint")))
            }

        private fun parseListPage(items: JSONArray?): Pair<List<Track>, String?> {
            val tracks = items.objects().mapNotNull { parseListItem(it.obj("musicResponsiveListItemRenderer")) }
            return tracks to trailingContinuationToken(items)
        }

        private fun parsePanelItem(r: JSONObject): Track? {
            if (isAdNode(r)) return null
            val id = r.optString("videoId")
            if (!VIDEO_ID_REGEX.matches(id)) return null
            val title = r.obj("title").runsText() ?: return null
            val byline = r.obj("longBylineText").takeIf { it.length() > 0 } ?: r.obj("shortBylineText")
            val artists = parseArtistLinks(byline)
            val album = byline.optJSONArray("runs").objects().firstNotNullOfOrNull { run ->
                if (pageType(run.obj("navigationEndpoint")) == "MUSIC_PAGE_TYPE_ALBUM") {
                    Link(run.optString("text").trim(), browseId(run.obj("navigationEndpoint")))
                } else null
            }
            val nav = r.obj("navigationEndpoint")
            return Track(
                id = id,
                title = title,
                artists = artists,
                album = album,
                durationSec = parseDuration(r.obj("lengthText").runsText()),
                artworkUrl = thumbsUrl(r),
                isMusicVideo = isOfficialMv(nav),
                isVideo = hasVideoType(nav),
                explicit = isExplicit(r.optJSONArray("badges")),
            )
        }

        private fun parsePanelPage(panel: JSONObject): Pair<List<Pair<Track, Boolean>>, String?> {
            val tracks = panel.optJSONArray("contents").objects().mapNotNull { item ->
                val wrapped = item.optJSONObject("playlistPanelVideoWrapperRenderer")
                    ?.obj("primaryRenderer")?.optJSONObject("playlistPanelVideoRenderer")
                val r = wrapped ?: item.optJSONObject("playlistPanelVideoRenderer") ?: return@mapNotNull null
                val track = parsePanelItem(r) ?: return@mapNotNull null
                track to hasVideoType(r.obj("navigationEndpoint"))
            }
            val token = panel.optJSONArray("continuations")?.optJSONObject(0)
                ?.obj("nextRadioContinuationData")?.optString("continuation")?.ifBlank { null }
            return tracks to token
        }

        private fun parsePairedSong(v: JSONObject, videoId: String): Track? {
            val panel = watchNextPanel(v)
            val contents = panel.optJSONArray("contents").objects()
            for (item in contents) {
                val wrapper = item.optJSONObject("playlistPanelVideoWrapperRenderer") ?: continue
                val primaryId = wrapper.obj("primaryRenderer").obj("playlistPanelVideoRenderer").optString("videoId")
                if (primaryId != videoId) continue
                val counterparts = wrapper.optJSONArray("counterpart").objects()
                for (c in counterparts) {
                    val renderer = c.obj("counterpartRenderer").obj("playlistPanelVideoRenderer")
                    if (findMusicVideoType(renderer.obj("navigationEndpoint")) == "MUSIC_VIDEO_TYPE_ATV") {
                        return parsePanelItem(renderer)
                    }
                }
            }
            return null
        }

        private fun twoColumnHeader(two: JSONObject): JSONObject? {
            val tabContent = two.optJSONArray("tabs")?.optJSONObject(0)?.obj("tabRenderer")
                ?.obj("content")?.obj("sectionListRenderer")?.optJSONArray("contents")?.optJSONObject(0)
                ?: return null
            return tabContent.optJSONObject("musicResponsiveHeaderRenderer")
                ?: tabContent.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")
                    ?.obj("header")?.optJSONObject("musicResponsiveHeaderRenderer")
        }

        private fun headerMixId(h: JSONObject): String? {
            val found = findKey(h, "watchPlaylistEndpoint") ?: findKey(h, "watchEndpoint") ?: return null
            val pid = found.optString("playlistId")
            return pid.takeIf { it.startsWith("RD") }
        }

        internal fun parseAlbum(v: JSONObject, id: String): CollectionPage? {
            val two = v.obj("contents").optJSONObject("twoColumnBrowseResultsRenderer") ?: return null
            val h = twoColumnHeader(two) ?: return null
            val title = h.obj("title").runsText() ?: return null
            val words = h.obj("subtitle").optJSONArray("runs").objects()
                .map { it.optString("text").trim() }.filter { it.isNotEmpty() && it != "•" }
            val kind = words.firstOrNull() ?: "Album"
            val year = words.lastOrNull { YEAR_REGEX.matches(it) }
            val artists = parseHeaderLinks(h.obj("straplineTextOne"))
            val artistStr = artists.joinToString(", ") { it.name }
            val subtitle = listOfNotNull(kind, artistStr.ifBlank { null }, year).joinToString(" • ")
            val art = thumbsUrl(h.obj("thumbnail"))
            val albumLink = Link(title, id)
            val rows = two.obj("secondaryContents").obj("sectionListRenderer").optJSONArray("contents").objects()
                .flatMap { it.obj("musicShelfRenderer").optJSONArray("contents").objects() }
            val tracks = rows.mapNotNull { parseListItem(it.obj("musicResponsiveListItemRenderer")) }
                .map { t ->
                    t.copy(
                        artworkUrl = t.artworkUrl.ifBlank { art },
                        artists = t.artists.ifEmpty { artists },
                        album = t.album ?: albumLink,
                    )
                }
            val saveId = h.optJSONArray("buttons").objects().firstNotNullOfOrNull { b ->
                val play = b.obj("musicPlayButtonRenderer").obj("playNavigationEndpoint")
                play.obj("watchPlaylistEndpoint").optString("playlistId").ifBlank { null }
                    ?: play.obj("watchEndpoint").optString("playlistId").ifBlank { null }
                    ?: b.obj("downloadButtonRenderer").obj("command").obj("offlinePlaylistEndpoint")
                        .optString("playlistId").ifBlank { null }
            }
            return CollectionPage(
                id = id,
                isAlbum = true,
                saveId = saveId,
                mixId = headerMixId(h),
                title = title,
                subtitle = subtitle,
                artists = artists,
                description = h.obj("description").obj("musicDescriptionShelfRenderer").obj("description").runsText(),
                artworkUrl = art,
                tracks = tracks,
            )
        }

        internal fun parsePlaylist(v: JSONObject, id: String): CollectionPage? {
            val two = v.obj("contents").optJSONObject("twoColumnBrowseResultsRenderer") ?: return null
            val firstHeaderContainer = two.optJSONArray("tabs")?.optJSONObject(0)?.obj("tabRenderer")
                ?.obj("content")?.obj("sectionListRenderer")?.optJSONArray("contents")?.optJSONObject(0)
            val owned = firstHeaderContainer?.has("musicEditablePlaylistDetailHeaderRenderer") == true
            val h = twoColumnHeader(two) ?: return null
            val title = h.obj("title").runsText() ?: return null
            val shelfWrap = two.obj("secondaryContents").obj("sectionListRenderer").optJSONArray("contents")
                ?.optJSONObject(0) ?: JSONObject()
            val shelf = shelfWrap.optJSONObject("musicPlaylistShelfRenderer")
                ?: shelfWrap.optJSONObject("musicShelfRenderer")
                ?: JSONObject()
            val (tracks, itemTok) = parseListPage(shelf.optJSONArray("contents"))
            val token = itemTok ?: nextContinuation(shelf)
            val ownerName = h.obj("facepile").obj("avatarStackViewModel").obj("text").optString("content").ifBlank { null }
                ?: h.obj("straplineTextOne").runsText()
            val thumbWrap = h.obj("thumbnail")
            val art = thumbsUrl(
                thumbWrap.optJSONObject("musicThumbnailRenderer")
                    ?.let { JSONObject().put("musicThumbnailRenderer", it) }
                    ?: thumbWrap.optJSONObject("croppedSquareThumbnailRenderer")
                    ?: thumbWrap
            )
            return CollectionPage(
                id = id,
                isAlbum = false,
                mixId = headerMixId(h),
                title = title,
                subtitle = ownerName.orEmpty(),
                description = h.obj("description").obj("musicDescriptionShelfRenderer").obj("description").runsText(),
                artworkUrl = art,
                tracks = tracks,
                owned = owned,
                continuation = token,
            )
        }

        private fun parseLibrarySongs(v: JSONObject): CollectionPage {
            val shelf = browseSections(v).objects().firstNotNullOfOrNull { it.optJSONObject("musicShelfRenderer") }
            val (tracks, tok) = if (shelf != null) parseListPage(shelf.optJSONArray("contents")) else emptyList<Track>() to null
            return CollectionPage(
                id = LIBRARY_SONGS_ID,
                isAlbum = false,
                title = "Library Songs",
                tracks = tracks,
                continuation = tok ?: shelf?.let { nextContinuation(it) },
            )
        }

        internal fun parseArtist(v: JSONObject, id: String): ArtistPage? {
            val headerObj = v.obj("header")
            val h = headerObj.optJSONObject("musicImmersiveHeaderRenderer")
                ?: headerObj.optJSONObject("musicVisualHeaderRenderer")
                ?: return null
            val name = h.obj("title").runsText() ?: return null
            val sub = h.obj("subscriptionButton").obj("subscribeButtonRenderer")
            val subscribers = h.obj("monthlyListenerCount").runsText()
                ?: sub.obj("subscriberCountText").runsText()
                ?: sub.obj("shortSubscriberCountText").runsText()
            val subscribed = sub.optBoolean("subscribed", false)
            val channelId = sub.optString("channelId").ifBlank { null }
            val mixId = h.obj("startRadioButton").obj("buttonRenderer").obj("navigationEndpoint")
                .let { ep ->
                    ep.obj("watchEndpoint").optString("playlistId").ifBlank { null }
                        ?: ep.obj("watchPlaylistEndpoint").optString("playlistId").ifBlank { null }
                }
            val shufflePlaylistId = h.obj("playButton").obj("buttonRenderer").obj("navigationEndpoint")
                .let { ep ->
                    ep.obj("watchEndpoint").optString("playlistId").ifBlank { null }
                        ?: ep.obj("watchPlaylistEndpoint").optString("playlistId").ifBlank { null }
                }
            var description = h.obj("description").runsText()

            var topTracks = emptyList<Track>()
            var topPlaylistId: String? = null
            val releases = mutableListOf<ReleaseShelf>()
            val playlists = mutableListOf<Card>()
            val similar = mutableListOf<Card>()

            for (sec in browseSections(v).objects()) {
                val shelf = sec.optJSONObject("musicShelfRenderer")
                if (shelf != null && topTracks.isEmpty()) {
                    topTracks = shelf.optJSONArray("contents").objects()
                        .mapNotNull { parseListItem(it.obj("musicResponsiveListItemRenderer")) }
                    val ep = shelf.optJSONObject("bottomEndpoint")
                        ?: shelf.obj("title").optJSONArray("runs")?.optJSONObject(0)?.obj("navigationEndpoint")
                    topPlaylistId = ep?.obj("browseEndpoint")?.optString("browseId")
                        ?.removePrefix("VL")?.ifBlank { null }
                    continue
                }
                if (description == null) {
                    description = sec.obj("musicDescriptionShelfRenderer").obj("description").runsText()
                }
                val carousel = sec.optJSONObject("musicCarouselShelfRenderer") ?: continue
                val ch = carousel.obj("header").obj("musicCarouselShelfBasicHeaderRenderer")
                val cTitle = ch.obj("title").runsText().orEmpty()
                val moreEp = ch.obj("moreContentButton").obj("buttonRenderer")
                    .obj("navigationEndpoint").obj("browseEndpoint")
                val moreBrowseId = moreEp.optString("browseId").ifBlank { null }
                val moreParams = moreEp.optString("params").ifBlank { null }
                val cards = carousel.optJSONArray("contents").objects()
                    .mapNotNull { parseTwoRow(it.obj("musicTwoRowItemRenderer")) }
                val albumCards = mutableListOf<Card>()
                for (card in cards) {
                    when (card.target) {
                        is MediaTarget.Album -> albumCards.add(card)
                        is MediaTarget.Playlist -> playlists.add(card)
                        is MediaTarget.Artist -> similar.add(card)
                        is MediaTarget.Song -> Unit
                    }
                }
                if (albumCards.isNotEmpty()) {
                    releases.add(
                        ReleaseShelf(
                            title = cTitle,
                            cards = albumCards,
                            moreBrowseId = moreBrowseId,
                            moreParams = moreParams,
                        )
                    )
                }
            }
            return ArtistPage(
                id = id,
                name = name,
                bannerUrl = thumbsUrl(h.obj("thumbnail")),
                subscribers = subscribers,
                subscribed = subscribed,
                channelId = channelId,
                mixId = mixId,
                shufflePlaylistId = shufflePlaylistId,
                description = description,
                topTracks = topTracks,
                topPlaylistId = topPlaylistId,
                releases = releases,
                playlists = playlists,
                similar = similar,
            )
        }

        internal fun parseCharts(v: JSONObject): ChartsData {
            val top = mutableListOf<Track>()
            val playlists = mutableListOf<Card>()
            val genrePlaylists = mutableListOf<Card>()
            val artists = mutableListOf<Card>()
            val seenArtists = HashSet<String>()
            val seenPlaylists = HashSet<String>()
            for (sec in browseSections(v).objects()) {
                val carousel = sec.obj("musicCarouselShelfRenderer")
                val headerTitle = carousel.obj("header")
                    .obj("musicCarouselShelfBasicHeaderRenderer")
                    .obj("title")
                    .runsText()
                    .orEmpty()
                // Skip podcast shows carousels (e.g. "Weekly top podcast shows" in US charts)
                if (headerTitle.contains("podcast", ignoreCase = true)) continue
                val isGenreCarousel = headerTitle.equals("Genres", ignoreCase = true) ||
                    headerTitle.contains("Thể loại", ignoreCase = true)
                val items = carousel.optJSONArray("contents").objects()
                for (item in items) {
                    val twoRow = item.optJSONObject("musicTwoRowItemRenderer")
                    if (twoRow != null) {
                        val card = parseTwoRow(twoRow) ?: continue
                        val target = card.target
                        if (target is MediaTarget.Playlist && seenPlaylists.add(target.id)) {
                            if (isGenreCarousel || card.title.startsWith("Top 50", ignoreCase = true)) {
                                genrePlaylists.add(card)
                            } else {
                                playlists.add(card)
                            }
                        } else if (target is MediaTarget.Artist && seenArtists.add(target.id)) {
                            artists.add(card)
                        }
                        continue
                    }
                    val row = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                    val listCard = parseListCard(row)
                    if (listCard?.target is MediaTarget.Artist) {
                        if (seenArtists.add(listCard.target.id)) artists.add(listCard)
                        continue
                    }
                    if (!isVideoItem(item) && top.size < 50) {
                        parseListItem(row)?.let { top.add(it) }
                    }
                }
            }
            return ChartsData(
                topTracks = top,
                playlists = playlists,
                genrePlaylists = genrePlaylists,
                topArtists = artists,
            )
        }

        private fun pickPreferredChartPlaylistId(playlists: List<Card>): String? {
            val targets = playlists.mapNotNull { c -> (c.target as? MediaTarget.Playlist)?.let { c.title to it.id } }
            if (targets.isEmpty()) return null
            // Prefer "Top 100 Music Videos/Songs" over "Top 100 Live Performances"
            return targets.firstOrNull {
                it.first.contains("Top 100", ignoreCase = true) && !it.first.contains("Live", ignoreCase = true)
            }?.second
                ?: targets.firstOrNull { it.first.contains("Daily Top", ignoreCase = true) }?.second
                ?: targets.firstOrNull { it.first.contains("Trending", ignoreCase = true) }?.second
                ?: targets.first().second
        }

        private fun sortChartPlaylists(playlists: List<Card>): List<Card> {
            fun priority(title: String): Int = when {
                title.contains("Top 100", ignoreCase = true) && !title.contains("Live", ignoreCase = true) -> 0
                title.contains("Trending", ignoreCase = true) -> 1
                title.contains("Daily Top", ignoreCase = true) -> 2
                title.contains("Live", ignoreCase = true) -> 4
                else -> 3
            }
            return playlists.sortedBy { priority(it.title) }
        }

        internal fun capHolidayTracks(tracks: List<Track>, maxHoliday: Int = 2): List<Track> {
            if (tracks.isEmpty()) return tracks
            val nonHoliday = tracks.filterNot { TasteProfile.isHolidayTrack(it.title) }
            if (nonHoliday.size < 6) return tracks
            var holidayCount = 0
            return tracks.filter { t ->
                if (!TasteProfile.isHolidayTrack(t.title)) true
                else (++holidayCount) <= maxHoliday
            }
        }

        internal fun filterCleanChartTracks(tracks: List<Track>): List<Track> {
            val clean = tracks.filterNot { t ->
                val title = t.title
                title.length > 88 ||
                    title.contains("[Nhạc chế]", ignoreCase = true) ||
                    title.contains(" AI ", ignoreCase = true) ||
                    title.endsWith(" AI", ignoreCase = true) ||
                    title.contains("NHẠC LỘN XỘN", ignoreCase = true) ||
                    title.contains("SIÊU PEAK", ignoreCase = true) ||
                    title.contains("CỰC CUỐN", ignoreCase = true) ||
                    title.contains("Nghe Đi Nghe Lại", ignoreCase = true)
            }
            return if (clean.size >= 8) clean else tracks
        }

        internal fun filterCleanReleaseCards(cards: List<Card>): List<Card> {
            val clean = cards.filterNot { c ->
                val title = c.title
                title.length > 80 ||
                    title.contains(" AI ", ignoreCase = true) ||
                    title.endsWith(" AI", ignoreCase = true) ||
                    title.contains("CỰC CUỐN", ignoreCase = true) ||
                    title.contains("Nghe Đi Nghe Lại", ignoreCase = true) ||
                    title.any { ch -> ch == '\uD83C' || ch == '\uD83D' || ch == '\uD83E' || ch == '\u2600' || ch == '\u2728' }
            }
            return if (clean.size >= 6) clean else cards
        }

        private fun currentDaySeed(): Long = System.currentTimeMillis() / 86_400_000L

        /**
         * Smooth, anti-clumping organic interleaver for weaving local-country (~40%) and global (~60%)
         * items across Charts, Top Artists, and Top Songs.
         *
         * Uses continuous deficit error-diffusion with a gentle deterministic daily phase and
         * lookahead artist/group spacing so local items appear naturally in every viewport window
         * without clumping back-to-back or isolating global music at the bottom.
         */
        internal fun <T> organicBlend(
            local: List<T>,
            global: List<T>,
            total: Int,
            localRatio: Double = 0.40,
            seed: Long = currentDaySeed(),
            idOf: (T) -> String,
            groupKeyOf: (T) -> String? = { null },
        ): Pair<List<T>, Set<String>> {
            if (total <= 0) return emptyList<T>() to emptySet()
            val targetLocal = kotlin.math.round(total * localRatio).toInt().coerceIn(0, total)
            val targetGlobal = total - targetLocal

            val seen = LinkedHashSet<String>()
            val localPool = ArrayList<T>(targetLocal)
            for (item in local) {
                if (localPool.size >= targetLocal) break
                if (seen.add(idOf(item))) localPool.add(item)
            }
            val globalPool = ArrayList<T>(targetGlobal)
            for (item in global) {
                if (globalPool.size >= targetGlobal) break
                if (seen.add(idOf(item))) globalPool.add(item)
            }
            // Top up smoothly if one pool was shorter than its quota
            for (item in local) {
                if (localPool.size + globalPool.size >= total) break
                if (seen.add(idOf(item))) localPool.add(item)
            }
            for (item in global) {
                if (localPool.size + globalPool.size >= total) break
                if (seen.add(idOf(item))) globalPool.add(item)
            }

            val localIds = localPool.mapTo(HashSet(), idOf)
            val outSize = localPool.size + globalPool.size
            if (outSize == 0) return emptyList<T>() to emptySet()

            val effRatio = localPool.size.toDouble() / outSize.toDouble()
            val phaseIdx = ((seed % 3L) + 3L) % 3L
            var deficit = when (phaseIdx) {
                0L -> 0.65
                1L -> 0.25
                else -> 0.45
            }
            var localStreak = 0
            var globalStreak = 0
            val recentGroups = ArrayDeque<String>()

            fun popDiverse(pool: MutableList<T>): T {
                if (pool.size <= 1) return pool.removeAt(0)
                val lookahead = minOf(pool.size, 5)
                for (idx in 0 until lookahead) {
                    val key = groupKeyOf(pool[idx])
                    if (key == null || key !in recentGroups) {
                        return pool.removeAt(idx)
                    }
                }
                return pool.removeAt(0)
            }

            val result = ArrayList<T>(outSize)
            var step = 0
            while (localPool.isNotEmpty() || globalPool.isNotEmpty()) {
                val pickLocal = when {
                    globalPool.isEmpty() -> true
                    localPool.isEmpty() -> false
                    localPool.size >= globalPool.size + 1 && localStreak == 0 -> true
                    localStreak >= 1 && localPool.size <= globalPool.size -> false
                    globalStreak >= 2 && effRatio >= 0.30 -> true
                    else -> {
                        val jitter = (((((seed * 31L + step * 17L) % 9L) + 9L) % 9L) - 4L) * 0.02
                        (deficit + effRatio + jitter) >= 1.0
                    }
                }
                deficit += effRatio
                val chosen = if (pickLocal) {
                    deficit -= 1.0
                    localStreak++
                    globalStreak = 0
                    popDiverse(localPool)
                } else {
                    globalStreak++
                    localStreak = 0
                    popDiverse(globalPool)
                }
                groupKeyOf(chosen)?.let { g ->
                    recentGroups.addLast(g)
                    while (recentGroups.size > 3) recentGroups.removeFirst()
                }
                result.add(chosen)
                step++
            }
            return result to localIds
        }

        internal fun blendLocalAndGlobalTracks(
            local: List<Track>,
            global: List<Track>,
            total: Int = 20,
            localRatio: Double = 0.40,
            seed: Long = currentDaySeed(),
        ): Pair<List<Track>, Set<String>> = organicBlend(
            local = local,
            global = global,
            total = total,
            localRatio = localRatio,
            seed = seed,
            idOf = { it.id },
            groupKeyOf = { it.artists.firstOrNull()?.name?.trim()?.lowercase(Locale.ROOT)?.ifBlank { null } },
        )

        private fun parseMoods(v: JSONObject): List<MoodGroup> =
            browseSections(v).objects().mapNotNull { sec ->
                val grid = sec.optJSONObject("gridRenderer") ?: return@mapNotNull null
                val title = grid.obj("header").obj("gridHeaderRenderer").obj("title").runsText()
                    ?: return@mapNotNull null
                val moods = grid.optJSONArray("items").objects().mapNotNull { item ->
                    val b = item.optJSONObject("musicNavigationButtonRenderer") ?: return@mapNotNull null
                    val label = b.obj("buttonText").runsText() ?: return@mapNotNull null
                    val params = b.obj("clickCommand").obj("browseEndpoint").optString("params")
                        .ifBlank { return@mapNotNull null }
                    val color = b.obj("solid").optLong("leftStripeColor", 0L)
                    Mood(title = label, params = params, colorArgb = color)
                }
                if (moods.isEmpty()) null else MoodGroup(title, moods)
            }

        private fun searchPageRows(v: JSONObject): Pair<List<JSONObject>, String?> {
            val tabs = v.obj("contents").obj("tabbedSearchResultsRenderer").optJSONArray("tabs").objects()
            val selectedTab = tabs.map { it.obj("tabRenderer") }.firstOrNull { it.optBoolean("selected") }
                ?: tabs.firstOrNull()?.obj("tabRenderer")
            val sections = selectedTab?.obj("content")
                ?.obj("sectionListRenderer")?.optJSONArray("contents").objects()
            if (sections.isNotEmpty()) {
                val rows = mutableListOf<JSONObject>()
                var token: String? = null
                for (s in sections) {
                    val shelf = s.optJSONObject("musicShelfRenderer")
                        ?: s.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")?.optJSONObject(0)
                            ?.optJSONObject("musicShelfRenderer")
                        ?: continue
                    val items = shelf.optJSONArray("contents")
                    rows.addAll(items.objects())
                    if (token == null) token = nextContinuation(shelf) ?: trailingContinuationToken(items)
                }
                return rows to token
            }
            val appended = v.optJSONArray("onResponseReceivedActions")?.optJSONObject(0)
                ?.obj("appendContinuationItemsAction")?.optJSONArray("continuationItems")
            if (appended != null && appended.length() > 0) {
                return appended.objects() to trailingContinuationToken(appended)
            }
            val ms = v.obj("continuationContents").optJSONObject("musicShelfContinuation")
            if (ms != null) {
                val items = ms.optJSONArray("contents")
                return items.objects() to (nextContinuation(ms) ?: trailingContinuationToken(items))
            }
            return emptyList<JSONObject>() to null
        }

        private fun parseSearchTracks(v: JSONObject): SearchPage {
            val (rows, tok) = searchPageRows(v)
            val tracks = rows.mapNotNull { parseListItem(it.obj("musicResponsiveListItemRenderer")) }
            return SearchPage(tracks = tracks, continuation = tok)
        }

        internal fun parseSearchSuggestions(v: JSONObject): SearchSuggestions {
            val queries = mutableListOf<String>()
            val seenQueries = LinkedHashSet<String>()
            val entities = mutableListOf<Card>()
            val seenEntities = LinkedHashSet<String>()

            for (sec in v.optJSONArray("contents").objects()) {
                val items = sec.obj("searchSuggestionsSectionRenderer").optJSONArray("contents").objects()
                for (item in items) {
                    item.optJSONObject("searchSuggestionRenderer")?.let { ssr ->
                        val q = ssr.obj("navigationEndpoint").obj("searchEndpoint").optString("query").ifBlank { null }
                            ?: ssr.obj("suggestion").runsText()
                        if (!q.isNullOrBlank() && seenQueries.add(q.lowercase(Locale.ROOT))) {
                            queries.add(q)
                        }
                    }
                    item.optJSONObject("historySuggestionRenderer")?.let { hsr ->
                        val q = hsr.obj("navigationEndpoint").obj("searchEndpoint").optString("query").ifBlank { null }
                            ?: hsr.obj("suggestion").runsText()
                        if (!q.isNullOrBlank() && seenQueries.add(q.lowercase(Locale.ROOT))) {
                            queries.add(q)
                        }
                    }
                    item.optJSONObject("musicResponsiveListItemRenderer")?.let { row ->
                        val card = parseListCard(row) ?: parseListItem(row)?.let { track ->
                            Card(
                                title = track.title,
                                subtitle = track.artistText,
                                artworkUrl = track.artworkUrl,
                                target = MediaTarget.Song(track),
                                round = false,
                            )
                        }
                        if (card != null) {
                            val key = when (val t = card.target) {
                                is MediaTarget.Artist -> "ar:${t.id}"
                                is MediaTarget.Album -> "al:${t.id}"
                                is MediaTarget.Playlist -> "pl:${t.id}"
                                is MediaTarget.Song -> "so:${t.track.id}"
                            }
                            if (seenEntities.add(key)) entities.add(card)
                        }
                    }
                }
            }
            return SearchSuggestions(queries = queries.take(8), entities = entities.take(5))
        }

        internal fun dedupeTracksByTitle(tracks: List<Track>): List<Track> {
            val seenIds = LinkedHashSet<String>()
            val seenKeys = LinkedHashSet<String>()
            return tracks.filter { t ->
                if (!seenIds.add(t.id)) return@filter false
                val normTitle = normalizeTitle(t.title)
                val firstArtist = t.artists.firstOrNull()?.name?.let { normalizeTitle(it) }.orEmpty()
                if (normTitle.isBlank()) true else seenKeys.add("$normTitle|$firstArtist")
            }
        }

        internal fun parseSearchLead(v: JSONObject): SearchLead {
            val tabs = v.obj("contents").obj("tabbedSearchResultsRenderer").optJSONArray("tabs").objects()
            val tab = tabs.map { it.obj("tabRenderer") }.firstOrNull { it.optBoolean("selected") }
                ?: tabs.firstOrNull()?.obj("tabRenderer")
                ?: return SearchLead()
            val sections = tab.obj("content").obj("sectionListRenderer").optJSONArray("contents").objects()
            var top: Card? = null
            var topShuffleId: String? = null
            var topMixId: String? = null
            var corrected: String? = null
            val artists = mutableListOf<Card>()
            val albums = mutableListOf<Card>()
            val playlists = mutableListOf<Card>()
            val seenIds = LinkedHashSet<String>()

            fun addCard(card: Card) {
                val key = when (val t = card.target) {
                    is MediaTarget.Artist -> "ar:${t.id}"
                    is MediaTarget.Album -> "al:${t.id}"
                    is MediaTarget.Playlist -> "pl:${t.id}"
                    is MediaTarget.Song -> return
                }
                if (!seenIds.add(key)) return
                when (card.target) {
                    is MediaTarget.Artist -> artists.add(card)
                    is MediaTarget.Album -> albums.add(card)
                    is MediaTarget.Playlist -> playlists.add(card)
                    is MediaTarget.Song -> Unit
                }
            }

            fun collectRows(items: List<JSONObject>) {
                for (item in items) {
                    item.optJSONObject("showingResultsForRenderer")?.obj("correctedQuery")?.runsText()?.let { corrected = it }
                    item.optJSONObject("didYouMeanRenderer")?.obj("correctedQuery")?.runsText()?.let { if (corrected == null) corrected = it }
                    item.optJSONObject("musicShelfRenderer")?.let { innerShelf ->
                        collectRows(innerShelf.optJSONArray("contents").objects())
                    }
                    val row = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                    val card = parseListCard(row) ?: continue
                    addCard(card)
                }
            }

            for (sec in sections) {
                if (top == null) {
                    sec.optJSONObject("musicCardShelfRenderer")?.let { cardShelf ->
                        top = parseTopCard(cardShelf)
                        for (btnWrap in cardShelf.optJSONArray("buttons").objects()) {
                            val br = btnWrap.obj("buttonRenderer")
                            val ep = br.optJSONObject("command") ?: br.optJSONObject("navigationEndpoint") ?: continue
                            val pid = ep.obj("watchPlaylistEndpoint").optString("playlistId").ifBlank { null }
                                ?: ep.obj("watchEndpoint").optString("playlistId").ifBlank { null }
                                ?: continue
                            val icon = br.obj("icon").optString("iconType")
                            when {
                                icon == "MUSIC_SHUFFLE" || pid.startsWith("RDAO") -> if (topShuffleId == null) topShuffleId = pid
                                icon == "MIX" || pid.startsWith("RDEM") -> if (topMixId == null) topMixId = pid
                            }
                        }
                    }
                }
                sec.optJSONObject("itemSectionRenderer")?.let { collectRows(it.optJSONArray("contents").objects()) }
                sec.optJSONObject("musicShelfRenderer")?.let { collectRows(it.optJSONArray("contents").objects()) }
            }
            return SearchLead(
                top = top,
                topArtistShuffleId = topShuffleId,
                topArtistMixId = topMixId,
                correctedQuery = corrected,
                artists = artists,
                albums = albums,
                playlists = playlists,
            )
        }

        private fun parseTopCard(r: JSONObject): Card? {
            val title = r.obj("title").runsText() ?: return null
            val nav = r.obj("title").optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
                ?: r.obj("onTap")
            val sub = r.obj("subtitle")
            val art = thumbsUrl(r.obj("thumbnail"))
            val vid = nav.obj("watchEndpoint").optString("videoId").ifBlank { null }
            val target = if (vid != null && VIDEO_ID_REGEX.matches(vid)) {
                MediaTarget.Song(
                    Track(
                        id = vid,
                        title = title,
                        artists = parseArtistLinks(sub),
                        artworkUrl = art,
                        isMusicVideo = isOfficialMv(nav),
                        isVideo = hasVideoType(nav),
                        explicit = isExplicit(r.optJSONArray("subtitleBadges")),
                    )
                )
            } else {
                parseTarget(nav) ?: return null
            }
            return Card(
                title = title,
                subtitle = sub.runsText().orEmpty(),
                artworkUrl = art,
                target = target,
                round = target is MediaTarget.Artist,
            )
        }

        internal fun parseChannels(v: JSONObject): List<Channel> {
            val items = mutableListOf<JSONObject>()
            fun collect(node: Any?) {
                when (node) {
                    is JSONObject -> {
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val child = node.opt(k)
                            if (k == "accountItem" && child is JSONObject) items.add(child)
                            else collect(child)
                        }
                    }
                    is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i))
                }
            }
            collect(v)

            data class Entry(val selected: Boolean, val manager: String?, val channel: Channel)

            val entries = items.mapNotNull { item ->
                val name = item.obj("accountName").runsText() ?: return@mapNotNull null
                val tokens = item.obj("serviceEndpoint").obj("selectActiveIdentityEndpoint")
                    .optJSONArray("supportedTokens").objects()
                val datasync = tokens.firstNotNullOfOrNull {
                    it.obj("datasyncIdToken").optString("datasyncIdToken").ifBlank { null }
                }
                val manager = datasync?.split("||", limit = 2)?.let { parts ->
                    if (parts.size == 2) parts[1].ifBlank { parts[0] }.ifBlank { null } else null
                }
                val pageId = tokens.firstNotNullOfOrNull {
                    it.obj("pageIdToken").optString("pageId").ifBlank { null }
                }
                val handle = item.obj("channelHandle").runsText()
                    ?: item.obj("accountByline").runsText()?.takeIf { it.startsWith("@") }
                val hasChannel = if (item.has("hasChannel")) item.optBoolean("hasChannel", true)
                else tokens.firstNotNullOfOrNull {
                    val tok = it.optJSONObject("accountStateToken")
                    if (tok != null && tok.has("hasChannel")) tok.optBoolean("hasChannel", true) else null
                } ?: true
                Entry(
                    selected = item.optBoolean("isSelected", false),
                    manager = manager,
                    channel = Channel(name = name, handle = handle, hasChannel = hasChannel, pageId = pageId),
                )
            }
            val own = entries.firstOrNull { it.selected && it.channel.pageId == null } ?: return emptyList()
            val alone = entries.count { it.channel.pageId == null } == 1
            val out = mutableListOf(own.channel)
            for (e in entries) {
                val theirs = if (own.manager != null && e.manager != null) own.manager == e.manager else alone
                if (e.channel.pageId != null && theirs && out.none { it.pageId == e.channel.pageId }) {
                    out.add(e.channel)
                }
            }
            return out
        }

        private fun findKey(node: Any?, key: String): JSONObject? = when (node) {
            is JSONObject -> {
                node.optJSONObject(key) ?: run {
                    var found: JSONObject? = null
                    val keys = node.keys()
                    while (keys.hasNext() && found == null) {
                        found = findKey(node.opt(keys.next()), key)
                    }
                    found
                }
            }
            is JSONArray -> {
                var found: JSONObject? = null
                for (i in 0 until node.length()) {
                    found = findKey(node.opt(i), key)
                    if (found != null) break
                }
                found
            }
            else -> null
        }
    }
}
