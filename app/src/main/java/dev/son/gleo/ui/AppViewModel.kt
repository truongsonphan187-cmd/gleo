// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.son.gleo.GleoApp
import dev.son.gleo.api.SearchFilter
import dev.son.gleo.api.TasteSignals
import dev.son.gleo.auth.Session
import dev.son.gleo.model.*
import dev.son.gleo.update.ReleaseInfo
import dev.son.gleo.update.UpdateCheckResult
import kotlinx.coroutines.*
import java.io.File

enum class MainTab { HOME, EXPLORE, SEARCH, LIBRARY }
enum class SearchTab { ALL, SONGS, ALBUMS, ARTISTS, PLAYLISTS }

sealed interface DetailRoute {
    data class Album(val id: String) : DetailRoute
    data class Playlist(val id: String, val titleHint: String = "") : DetailRoute
    data class Artist(val id: String) : DetailRoute
    data class ArtistReleases(val browseId: String, val params: String? = null, val title: String) : DetailRoute
    data class MoodCategory(val params: String, val title: String) : DetailRoute
    data object LikedSongs : DetailRoute
    data object History : DetailRoute
    data object Downloads : DetailRoute
    data object Settings : DetailRoute
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = GleoApp.from(application)
    val settings = app.settings
    val sessions = app.sessions
    val api = app.api
    val streams = app.streams
    val lyrics = app.lyrics
    val offline = app.offline
    val audioCache = app.audioCache
    val searchHistory = app.searchHistory
    val updater = app.updater

    // In-app GitHub Releases updater state
    var availableUpdate by mutableStateOf<ReleaseInfo?>(null)
    var checkingUpdate by mutableStateOf(false)
    var downloadingUpdate by mutableStateOf(false)
    var updateProgress by mutableFloatStateOf(0f)
    var pendingInstallApk by mutableStateOf<File?>(null)

    var currentTab by mutableStateOf(MainTab.HOME)
    val backStack = mutableStateListOf<DetailRoute>()

    // Global transient banner / snackbar message
    var toastMessage by mutableStateOf<String?>(null)
    var sessionExpiredNotice by mutableStateOf(false)

    // Account & channels
    var channels by mutableStateOf<List<Channel>>(emptyList())
    var loadingAuth by mutableStateOf(false)
    var likedIds by mutableStateOf<Set<String>>(emptySet())

    // Home
    var homePage by mutableStateOf<HomePage?>(null)
    var homeLoading by mutableStateOf(false)
    var homeLoadingMore by mutableStateOf(false)
    var homeLoadMoreError by mutableStateOf(false)
    var homeError by mutableStateOf(false)
    private var homeParams: String? = null
    private var homeJob: Job? = null

    // Explore (40% account/region country spotlight + 60% global discovery)
    var exploreFeed by mutableStateOf<ExploreFeed?>(null)
    var exploreLoading by mutableStateOf(false)
    var exploreError by mutableStateOf(false)
    private var exploreLoaded = false

    // Search
    var searchQuery by mutableStateOf("")
    var searchTab by mutableStateOf(SearchTab.ALL)
    var searchLead by mutableStateOf<SearchLead?>(null)
    var searchSongs by mutableStateOf<List<Track>>(emptyList())
    var searchSongsContinuation by mutableStateOf<String?>(null)
    var searchCards by mutableStateOf<List<Card>>(emptyList())
    var searchSuggestions by mutableStateOf(SearchSuggestions())
    var searchInputFocused by mutableStateOf(false)
    var searchLoading by mutableStateOf(false)
    var searchLoadingMore by mutableStateOf(false)
    var searchLoadMoreError by mutableStateOf(false)
    var searchError by mutableStateOf(false)
    var searchExecuted by mutableStateOf(false)
    var artistPlayLoadingId by mutableStateOf<String?>(null)
    private var searchJob: Job? = null
    private var suggestionsJob: Job? = null
    private var artistPlayJob: Job? = null

    // Library
    var savedPlaylists by mutableStateOf<List<Card>>(emptyList())
    var savedAlbums by mutableStateOf<List<Card>>(emptyList())
    var subscribedArtists by mutableStateOf<List<Card>>(emptyList())
    var libraryLoading by mutableStateOf(false)
    var libraryError by mutableStateOf(false)
    private var libraryLoadedEpoch = -1L

    // Active detail page data
    var detailCollection by mutableStateOf<CollectionPage?>(null)
    var detailArtist by mutableStateOf<ArtistPage?>(null)
    var detailArtistAllTracks by mutableStateOf<List<Track>>(emptyList())
    var detailArtistAllTracksLoading by mutableStateOf(false)
    var detailReleaseGrid by mutableStateOf<Pair<String, List<Card>>?>(null)
    var detailMood by mutableStateOf<MoodPage?>(null)
    var detailHistory by mutableStateOf<List<Track>>(emptyList())
    var detailLoading by mutableStateOf(false)
    var detailLoadingMore by mutableStateOf(false)
    var detailLoadMoreError by mutableStateOf(false)
    var detailError by mutableStateOf(false)
    var detailSaved by mutableStateOf(false)
    private var detailJob: Job? = null
    private var artistCatalogJob: Job? = null

    init {
        loadHome()
        if (sessions.current() != null) {
            refreshAccountMetadata()
        }
    }

    fun showToast(msg: String) {
        toastMessage = msg
    }

    fun consumeToast() {
        toastMessage = null
    }

    // --------------------------------------------------------- App Updates

    fun checkForUpdates(
        manual: Boolean,
        upToDateMsg: String? = null,
        failedMsg: String? = null,
    ) {
        if (checkingUpdate || downloadingUpdate) return
        checkingUpdate = true
        viewModelScope.launch {
            val res = updater.checkForUpdate(manual = manual)
            checkingUpdate = false
            when (res) {
                is UpdateCheckResult.Available -> availableUpdate = res.release
                UpdateCheckResult.UpToDate -> if (manual && upToDateMsg != null) showToast(upToDateMsg)
                UpdateCheckResult.Failed -> if (manual && failedMsg != null) showToast(failedMsg)
            }
        }
    }

    fun startUpdateDownload(onReady: (File) -> Unit, onFailed: () -> Unit) {
        val release = availableUpdate ?: return
        if (downloadingUpdate) return
        downloadingUpdate = true
        updateProgress = 0f
        viewModelScope.launch {
            runCatching {
                updater.downloadApk(release) { p -> updateProgress = p }
            }.onSuccess { file ->
                downloadingUpdate = false
                pendingInstallApk = file
                onReady(file)
            }.onFailure {
                downloadingUpdate = false
                updateProgress = 0f
                onFailed()
            }
        }
    }

    fun dismissUpdateDialog(skipVersion: Boolean = false) {
        if (downloadingUpdate) return
        val cur = availableUpdate
        if (skipVersion && cur != null) {
            updater.dismissVersion(cur.version)
        }
        availableUpdate = null
    }

    // --------------------------------------------------------- Auth & Channels

    fun completeLogin(rawCookie: String, onDone: (Boolean) -> Unit) {
        if (loadingAuth) return
        loadingAuth = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val base = app.innerTube.sessionFromCookie(rawCookie)
                    sessions.save(base)
                    val (name, photo) = runCatching { api.accountMenu() }.getOrDefault(null to null)
                    val enriched = base.copy(accountName = name, accountPhoto = photo)
                    sessions.save(enriched)
                    val ch = runCatching { api.channels() }.getOrDefault(emptyList())
                    enriched to ch
                }
            }
            loadingAuth = false
            result.onSuccess { (_, ch) ->
                channels = ch
                sessionExpiredNotice = false
                reloadAccountScopedData()
                onDone(true)
            }.onFailure {
                sessions.clear()
                onDone(false)
            }
        }
    }

    fun refreshAccountMetadata() {
        if (sessions.current() == null) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.innerTube.rotateCookies() }
            runCatching { app.innerTube.resolveCountryCode() }
            val (name, photo) = runCatching { api.accountMenu() }.getOrDefault(null to null)
            val cur = sessions.current()
            if (cur != null && (name != null || photo != null)) {
                sessions.updateIfSameLogin(cur.loginId) {
                    it.copy(accountName = name ?: it.accountName, accountPhoto = photo ?: it.accountPhoto)
                }
            }
            val ch = runCatching { api.channels() }.getOrDefault(emptyList())
            val likes = runCatching { api.likedSongs(limit = 120).tracks.map { it.likeId }.toSet() }.getOrDefault(emptySet())
            withContext(Dispatchers.Main) {
                channels = ch
                if (likes.isNotEmpty()) likedIds = likes
                checkSignedOut()
            }
        }
    }

    fun switchChannel(pageId: String?) {
        val cur = sessions.current() ?: return
        if (cur.pageId == pageId) return
        loadingAuth = true
        viewModelScope.launch {
            val next = cur.onChannel(pageId)
            sessions.save(next)
            val (name, photo) = withContext(Dispatchers.IO) {
                runCatching { api.accountMenu() }.getOrDefault(null to null)
            }
            sessions.updateIfSameLogin(next.loginId) {
                it.copy(accountName = name ?: it.accountName, accountPhoto = photo ?: it.accountPhoto)
            }
            loadingAuth = false
            reloadAccountScopedData()
        }
    }

    fun signOut() {
        sessions.clear()
        channels = emptyList()
        likedIds = emptySet()
        savedPlaylists = emptyList()
        savedAlbums = emptyList()
        subscribedArtists = emptyList()
        libraryLoadedEpoch = -1L
        exploreLoaded = false
        sessionExpiredNotice = false
        loadHome(params = null)
    }

    private fun reloadAccountScopedData() {
        libraryLoadedEpoch = -1L
        exploreLoaded = false
        loadHome(params = null)
        loadLibrary(force = true)
        if (currentTab == MainTab.EXPLORE) ensureExploreLoaded(force = true)
    }

    private fun checkSignedOut() {
        if (app.innerTube.takeSignedOut() && sessions.current() != null) {
            sessionExpiredNotice = true
        }
    }

    // ------------------------------------------------------------------ Home

    fun loadHome(params: String? = homeParams) {
        homeParams = params
        homeJob?.cancel()
        homeJob = viewModelScope.launch {
            homeLoading = true
            homeError = false
            homeLoadMoreError = false
            val res = withContext(Dispatchers.IO) { runCatching { api.home(params) } }
            homeLoading = false
            res.onSuccess { page ->
                homePage = page
                checkSignedOut()
            }.onFailure {
                homeError = true
            }
        }
    }

    fun loadMoreHome() {
        val cont = homePage?.continuation ?: return
        if (homeLoadingMore) return
        homeLoadingMore = true
        homeLoadMoreError = false
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api.homeMore(cont) } }
            homeLoadingMore = false
            res.onSuccess { more ->
                val cur = homePage ?: return@onSuccess
                homePage = cur.copy(
                    shelves = cur.shelves + more.shelves,
                    continuation = more.continuation,
                )
            }.onFailure {
                homeLoadMoreError = true
            }
        }
    }

    // --------------------------------------------------------------- Explore

    fun ensureExploreLoaded(force: Boolean = false) {
        if (exploreLoaded && !force) return
        if (exploreLoading) return
        exploreLoading = true
        exploreError = false
        viewModelScope.launch {
            val persisted = withContext(Dispatchers.IO) { runCatching { app.queuePersistence.load() }.getOrNull() }
            val localSignals = TasteSignals(
                historyTracks = detailHistory,
                subscribedArtists = subscribedArtists,
                homeShelves = homePage?.shelves.orEmpty(),
                queueTracks = persisted?.tracks.orEmpty(),
                currentTrack = persisted?.tracks?.getOrNull(persisted.index),
                offlineTracks = offline.state.value.tracks,
                recentSearches = searchHistory.current,
            )
            val res = runCatching { api.exploreFeed(localSignals = localSignals) }
            exploreLoading = false
            res.onSuccess { feed ->
                exploreFeed = feed
                exploreLoaded = !feed.isEmpty
                exploreError = !exploreLoaded
            }.onFailure {
                exploreError = true
            }
        }
    }

    // ---------------------------------------------------------------- Search

    fun onSearchQueryChanged(newQuery: String) {
        searchQuery = newQuery
        val trimmed = newQuery.trim()
        suggestionsJob?.cancel()
        if (trimmed.isEmpty()) {
            searchJob?.cancel()
            searchLoading = false
            searchExecuted = false
            searchError = false
            searchSuggestions = SearchSuggestions()
            return
        }
        searchInputFocused = true
        suggestionsJob = viewModelScope.launch {
            delay(200L)
            val res = withContext(Dispatchers.IO) {
                runCatching { api.searchSuggestions(trimmed) }.getOrDefault(SearchSuggestions())
            }
            if (searchQuery.trim() == trimmed) {
                searchSuggestions = res
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        suggestionsJob?.cancel()
        searchQuery = ""
        searchLoading = false
        searchExecuted = false
        searchError = false
        searchSuggestions = SearchSuggestions()
    }

    fun openSearchForQuery(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        backStack.clear()
        currentTab = MainTab.SEARCH
        submitSearch(query = clean, tab = SearchTab.ALL)
    }

    fun submitSearch(query: String = searchQuery, tab: SearchTab = searchTab) {
        val trimmed = query.trim()
        searchQuery = trimmed
        searchTab = tab
        searchInputFocused = false
        suggestionsJob?.cancel()
        if (trimmed.isEmpty()) return
        searchHistory.record(trimmed)
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            searchLoading = true
            searchLoadingMore = false
            searchLoadMoreError = false
            searchError = false
            searchExecuted = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    when (tab) {
                        SearchTab.ALL -> {
                            val lead = runCatching { api.searchLead(trimmed) }.getOrNull()
                            val songs = runCatching { api.searchSongs(trimmed) }.getOrDefault(SearchPage())
                            Triple(lead, songs, emptyList<Card>())
                        }
                        SearchTab.SONGS -> {
                            Triple(null, api.searchSongs(trimmed), emptyList<Card>())
                        }
                        SearchTab.ALBUMS -> {
                            Triple(null, SearchPage(), api.searchCards(trimmed, SearchFilter.ALBUMS))
                        }
                        SearchTab.ARTISTS -> {
                            Triple(null, SearchPage(), api.searchCards(trimmed, SearchFilter.ARTISTS))
                        }
                        SearchTab.PLAYLISTS -> {
                            Triple(null, SearchPage(), api.searchCards(trimmed, SearchFilter.PLAYLISTS))
                        }
                    }
                }
            }
            searchLoading = false
            res.onSuccess { (lead, songs, cards) ->
                searchLead = lead
                searchSongs = songs.tracks
                searchSongsContinuation = songs.continuation
                searchCards = cards
            }.onFailure {
                searchError = true
            }
        }
    }

    /**
     * Resolves an artist's full official song catalog (via YouTube Music's topPlaylistId,
     * typically 50-100+ tracks) so Play All / Shuffle plays ALL songs of that artist cleanly.
     */
    fun playArtistCatalog(
        artistId: String,
        shuffle: Boolean,
        startTrackId: String? = null,
        onReady: (tracks: List<Track>, startIndex: Int, shuffle: Boolean, mixId: String?) -> Unit,
        onFailed: () -> Unit,
    ) {
        // Fast path: full catalog already loaded for the open Artist page
        val curArtist = detailArtist
        if (curArtist != null && curArtist.id == artistId && detailArtistAllTracks.isNotEmpty()) {
            val idx = startTrackId?.let { id -> detailArtistAllTracks.indexOfFirst { it.id == id } }
                ?.takeIf { it >= 0 } ?: 0
            onReady(detailArtistAllTracks, idx, shuffle, null)
            return
        }
        artistPlayJob?.cancel()
        artistPlayLoadingId = artistId
        artistPlayJob = viewModelScope.launch {
            val tracks = withContext(Dispatchers.IO) {
                runCatching {
                    val artist = if (curArtist != null && curArtist.id == artistId) curArtist else api.artist(artistId)
                    val plId = artist.topPlaylistId
                    val full = if (!plId.isNullOrBlank()) {
                        runCatching { api.playlist(plId, limit = 200).tracks }.getOrDefault(emptyList())
                    } else emptyList()
                    if (full.isNotEmpty()) full else artist.topTracks
                }.getOrDefault(emptyList())
            }
            artistPlayLoadingId = null
            if (tracks.isEmpty()) {
                onFailed()
            } else {
                if (detailArtist?.id == artistId) {
                    detailArtistAllTracks = tracks
                }
                val idx = startTrackId?.let { id -> tracks.indexOfFirst { it.id == id } }
                    ?.takeIf { it >= 0 } ?: 0
                onReady(tracks, idx, shuffle, null)
            }
        }
    }

    fun loadMoreSearchSongs() {
        val cont = searchSongsContinuation ?: return
        if (searchLoading || searchLoadingMore) return
        searchLoadingMore = true
        searchLoadMoreError = false
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api.searchMore(cont) } }
            searchLoadingMore = false
            res.onSuccess { more ->
                searchSongs = searchSongs + more.tracks
                searchSongsContinuation = more.continuation
            }.onFailure {
                searchLoadMoreError = true
            }
        }
    }

    fun loadMoreDetailCollection() {
        val cur = detailCollection ?: return
        val cont = cur.continuation ?: return
        if (detailLoading || detailLoadingMore) return
        detailLoadingMore = true
        detailLoadMoreError = false
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api.playlistMore(cont) } }
            detailLoadingMore = false
            res.onSuccess { (moreTracks, nextCont) ->
                val latest = detailCollection
                if (latest != null && latest.id == cur.id) {
                    detailCollection = latest.copy(
                        tracks = latest.tracks + moreTracks,
                        continuation = nextCont,
                    )
                }
            }.onFailure {
                detailLoadMoreError = true
            }
        }
    }

    // --------------------------------------------------------------- Library

    fun loadLibrary(force: Boolean = false) {
        if (sessions.current() == null) return
        val epoch = sessions.epoch
        if (!force && libraryLoadedEpoch == epoch) return
        if (libraryLoading) return
        libraryLoading = true
        libraryError = false
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val playlists = runCatching { api.savedPlaylists() }.getOrDefault(emptyList())
                    val albums = runCatching { api.savedAlbums() }.getOrDefault(emptyList())
                    val artists = runCatching { api.subscribedArtists() }.getOrDefault(emptyList())
                    Triple(playlists, albums, artists)
                }
            }
            libraryLoading = false
            res.onSuccess { (pl, al, ar) ->
                savedPlaylists = pl
                savedAlbums = al
                subscribedArtists = ar
                libraryLoadedEpoch = epoch
                checkSignedOut()
            }.onFailure {
                libraryError = true
            }
        }
    }

    // ------------------------------------------------------------ Navigation

    fun openDetail(route: DetailRoute) {
        if (backStack.size >= 20) backStack.removeAt(0)
        backStack.add(route)
        loadDetail(route)
    }

    fun popDetail(): Boolean {
        if (backStack.isEmpty()) return false
        backStack.removeAt(backStack.lastIndex)
        backStack.lastOrNull()?.let { loadDetail(it) }
        return true
    }

    fun openTarget(target: MediaTarget, onPlaySong: (Track) -> Unit) {
        when (target) {
            is MediaTarget.Song -> onPlaySong(target.track)
            is MediaTarget.Album -> openDetail(DetailRoute.Album(target.id))
            is MediaTarget.Playlist -> openDetail(DetailRoute.Playlist(target.id))
            is MediaTarget.Artist -> openDetail(DetailRoute.Artist(target.id))
        }
    }

    fun loadDetail(route: DetailRoute) {
        if (route is DetailRoute.Settings || route is DetailRoute.Downloads) {
            if (route is DetailRoute.Settings && sessions.current() != null && channels.isEmpty()) refreshAccountMetadata()
            return
        }
        detailJob?.cancel()
        artistCatalogJob?.cancel()
        detailJob = viewModelScope.launch {
            detailLoading = true
            detailError = false
            detailCollection = null
            detailArtist = null
            detailArtistAllTracks = emptyList()
            detailArtistAllTracksLoading = false
            detailReleaseGrid = null
            detailMood = null
            detailHistory = emptyList()
            detailSaved = false
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    when (route) {
                        is DetailRoute.Album -> detailCollection = api.album(route.id)
                        is DetailRoute.Playlist -> detailCollection = api.playlist(route.id)
                        is DetailRoute.Artist -> detailArtist = api.artist(route.id)
                        is DetailRoute.ArtistReleases -> detailReleaseGrid = api.artistReleases(route.browseId, route.params)
                        is DetailRoute.MoodCategory -> detailMood = api.mood(route.params)
                        is DetailRoute.LikedSongs -> {
                            val liked = api.likedSongs()
                            detailCollection = liked
                            likedIds = liked.tracks.map { it.likeId }.toSet()
                        }
                        is DetailRoute.History -> detailHistory = api.history()
                        is DetailRoute.Downloads, is DetailRoute.Settings -> Unit
                    }
                }
            }
            detailLoading = false
            if (res.isFailure) {
                detailError = true
            } else {
                checkSignedOut()
                // Pre-load full artist catalog (all 50-100+ songs) in background so Play All / Shuffle is instant!
                if (route is DetailRoute.Artist) {
                    val artist = detailArtist
                    val topPl = artist?.topPlaylistId
                    if (artist != null && !topPl.isNullOrBlank()) {
                        detailArtistAllTracksLoading = true
                        artistCatalogJob = viewModelScope.launch {
                            val full = withContext(Dispatchers.IO) {
                                runCatching { api.playlist(topPl, limit = 200).tracks }.getOrDefault(emptyList())
                            }
                            if (detailArtist?.id == artist.id) {
                                detailArtistAllTracks = full.ifEmpty { artist.topTracks }
                                detailArtistAllTracksLoading = false
                            }
                        }
                    } else if (artist != null) {
                        detailArtistAllTracks = artist.topTracks
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------- Mutations

    fun toggleLike(track: Track, failedMsg: String) {
        if (sessions.current() == null) return
        val id = track.likeId
        val targetLike = id !in likedIds
        likedIds = if (targetLike) likedIds + id else likedIds - id
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { api.setLike(id, targetLike) }.onFailure {
                withContext(Dispatchers.Main) {
                    likedIds = if (targetLike) likedIds - id else likedIds + id
                    showToast(failedMsg)
                }
            }
        }
    }

    fun createPlaylist(title: String, initialTrackId: String? = null, onCreated: (String) -> Unit, onFailed: () -> Unit) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api.createPlaylist(title, initialTrackId) }
            }
            res.onSuccess { pid ->
                loadLibrary(force = true)
                onCreated(pid)
            }.onFailure { onFailed() }
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: Track, onSuccess: () -> Unit, onFailed: () -> Unit) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api.addVideos(playlistId, listOf(track.id)) }
            }
            res.onSuccess { onSuccess() }.onFailure { onFailed() }
        }
    }

    fun removeTrackFromCurrentPlaylist(track: Track, onFailed: () -> Unit) {
        val col = detailCollection ?: return
        if (!col.owned) return
        val before = col.tracks
        detailCollection = col.copy(tracks = before.filterNot {
            if (track.setVideoId != null) it.setVideoId == track.setVideoId else it.id == track.id
        })
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api.removeVideos(col.id, listOf(track.id to track.setVideoId)) }
            }
            res.onFailure {
                detailCollection = col.copy(tracks = before)
                onFailed()
            }
        }
    }

    fun moveTrackInCurrentPlaylist(fromIndex: Int, toIndex: Int, onFailed: () -> Unit) {
        val col = detailCollection ?: return
        if (!col.owned || fromIndex == toIndex) return
        if (fromIndex !in col.tracks.indices || toIndex !in col.tracks.indices) return
        val moving = col.tracks[fromIndex]
        val setId = moving.setVideoId ?: return
        val list = col.tracks.toMutableList()
        list.removeAt(fromIndex)
        list.add(toIndex, moving)
        val successor = list.getOrNull(toIndex + 1)?.setVideoId
        val before = col.tracks
        detailCollection = col.copy(tracks = list)
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api.moveVideo(col.id, setId, successor) }
            }
            res.onFailure {
                detailCollection = col.copy(tracks = before)
                onFailed()
            }
        }
    }

    fun editCurrentPlaylist(title: String, description: String, onFailed: () -> Unit) {
        val col = detailCollection ?: return
        if (!col.owned) return
        val before = col
        // Optimistic UI update immediately, cleanly rolling back if server edit fails.
        detailCollection = col.copy(title = title.trim(), description = description.ifBlank { null })
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { api.editPlaylist(col.id, title, description) }
            }
            res.onSuccess {
                loadLibrary(force = true)
            }.onFailure {
                if (detailCollection?.id == before.id) detailCollection = before
                onFailed()
            }
        }
    }

    fun deleteCurrentPlaylist(onDeleted: () -> Unit, onFailed: () -> Unit) {
        val col = detailCollection ?: return
        if (!col.owned) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api.deletePlaylist(col.id) } }
            res.onSuccess {
                loadLibrary(force = true)
                popDetail()
                onDeleted()
            }.onFailure { onFailed() }
        }
    }

    fun toggleSaveCollection(onFailed: () -> Unit) {
        val col = detailCollection ?: return
        val targetId = col.saveId ?: col.id
        val next = !detailSaved
        detailSaved = next
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api.saveCollection(targetId, next) } }
            res.onSuccess { loadLibrary(force = true) }
                .onFailure {
                    detailSaved = !next
                    onFailed()
                }
        }
    }

    fun toggleSubscribeArtist(onFailed: () -> Unit) {
        val artist = detailArtist ?: return
        val cid = artist.channelId ?: return
        val next = !artist.subscribed
        detailArtist = artist.copy(subscribed = next)
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { api.setSubscribed(cid, next) } }
            res.onSuccess { loadLibrary(force = true) }
                .onFailure {
                    detailArtist = artist
                    onFailed()
                }
        }
    }
}
