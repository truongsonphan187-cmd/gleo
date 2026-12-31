// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.son.gleo.R
import dev.son.gleo.api.MusicApi
import dev.son.gleo.model.*

@Composable
fun SearchScreen(
    vm: AppViewModel,
    currentTrackId: String?,
    onPlaySong: (Track, List<Track>?) -> Unit,
    onPlayList: (tracks: List<Track>, startIndex: Int, shuffle: Boolean, mixId: String?) -> Unit,
    onOpenCard: (Card) -> Unit,
    onMoreTrack: (Track) -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val recentHistory by vm.searchHistory.history.collectAsState()
    val failedMsg = stringResource(R.string.action_failed)

    val showSuggestionsPanel = !vm.searchExecuted ||
        vm.searchQuery.isBlank() ||
        (vm.searchInputFocused && !vm.searchLoading)

    BackHandler(vm.searchInputFocused && vm.searchExecuted && vm.searchQuery.isNotBlank()) {
        focus.clearFocus()
        keyboard?.hide()
        vm.searchInputFocused = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
        OutlinedTextField(
            value = vm.searchQuery,
            onValueChange = { vm.onSearchQueryChanged(it) },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            placeholder = { Text(stringResource(R.string.search_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (vm.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { vm.clearSearch() }) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close))
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focus.clearFocus()
                keyboard?.hide()
                vm.submitSearch()
            }),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .onFocusChanged { state ->
                    vm.searchInputFocused = state.isFocused
                },
        )

        if (vm.searchExecuted && !showSuggestionsPanel) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val tabs = listOf(
                    SearchTab.ALL to R.string.search_all,
                    SearchTab.SONGS to R.string.search_songs,
                    SearchTab.ALBUMS to R.string.search_albums,
                    SearchTab.ARTISTS to R.string.search_artists,
                    SearchTab.PLAYLISTS to R.string.search_playlists,
                )
                items(tabs) { (tab, labelRes) ->
                    FilterChip(
                        selected = vm.searchTab == tab,
                        onClick = {
                            focus.clearFocus()
                            keyboard?.hide()
                            vm.searchTab = tab
                            if (vm.searchQuery.isNotBlank()) vm.submitSearch(tab = tab)
                        },
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }
        } else {
            Spacer(Modifier.height(6.dp))
        }

        if (vm.searchLoading && !showSuggestionsPanel) {
            SearchSkeleton(tab = vm.searchTab, modifier = Modifier.weight(1f))
            return
        }

        if (showSuggestionsPanel) {
            val trimmed = vm.searchQuery.trim()
            val matchingHistory = remember(recentHistory, trimmed) {
                vm.searchHistory.matching(trimmed)
            }
            val liveQueries = remember(vm.searchSuggestions.queries, matchingHistory) {
                val histSet = matchingHistory.map { it.lowercase() }.toSet()
                vm.searchSuggestions.queries.filterNot { it.lowercase() in histSet }
            }
            val liveEntities = vm.searchSuggestions.entities

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                // 1. Recent Searches (empty box or prefix matches while typing)
                if (matchingHistory.isNotEmpty()) {
                    if (trimmed.isEmpty()) {
                        item(key = "recent_header") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.search_recent),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { vm.searchHistory.clear() }) {
                                    Text(stringResource(R.string.clear_search_history))
                                }
                            }
                        }
                    }
                    items(
                        count = matchingHistory.size,
                        key = { i -> "rh_${matchingHistory[i]}_$i" },
                        contentType = { "suggestion_history" },
                    ) { i ->
                        val q = matchingHistory[i]
                        SearchSuggestionRow(
                            text = q,
                            isHistory = true,
                            onSelect = {
                                focus.clearFocus()
                                keyboard?.hide()
                                vm.submitSearch(query = q)
                            },
                            onFill = { vm.onSearchQueryChanged(q) },
                            onDelete = if (trimmed.isEmpty()) {
                                { vm.searchHistory.remove(q) }
                            } else null,
                        )
                    }
                }

                // 2. Live YouTube Music autocomplete query completions
                if (trimmed.isNotEmpty() && liveQueries.isNotEmpty()) {
                    items(
                        count = liveQueries.size,
                        key = { i -> "sq_${liveQueries[i]}_$i" },
                        contentType = { "suggestion_query" },
                    ) { i ->
                        val q = liveQueries[i]
                        SearchSuggestionRow(
                            text = q,
                            isHistory = false,
                            onSelect = {
                                focus.clearFocus()
                                keyboard?.hide()
                                vm.submitSearch(query = q)
                            },
                            onFill = { vm.onSearchQueryChanged(q) },
                        )
                    }
                }

                // 3. Direct Entity matches while typing (1-tap straight to Artist Page or Song!)
                if (trimmed.isNotEmpty() && liveEntities.isNotEmpty()) {
                    item(key = "live_entities_div") {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    }
                    items(
                        count = liveEntities.size,
                        key = { i -> "se_${liveEntities[i].title}_$i" },
                        contentType = { "suggestion_entity" },
                    ) { i ->
                        val card = liveEntities[i]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .tactileClickable(pressedScale = 0.985f) {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    vm.searchHistory.record(card.title)
                                    vm.searchInputFocused = false
                                    onOpenCard(card)
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ArtworkBox(card.artworkUrl, Modifier.size(48.dp), cornerRadius = 8.dp, round = card.round, targetPx = 226)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(card.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (card.subtitle.isNotBlank()) {
                                    Text(
                                        card.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Icon(
                                imageVector = if (card.target is MediaTarget.Song) Icons.Default.PlayArrow else Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // 4. Quick discovery chips when search box is empty
                if (trimmed.isEmpty()) {
                    item(key = "quick_chips") {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.search_empty_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf("V-Pop", "US-UK", "Indie Việt", "Lofi", "Acoustic", "City Pop").forEach { chip ->
                                    SuggestionChip(
                                        onClick = {
                                            focus.clearFocus()
                                            keyboard?.hide()
                                            vm.submitSearch(query = chip)
                                        },
                                        label = { Text(chip) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            return
        }

        if (vm.searchError) {
            ErrorRetryBox(
                message = stringResource(R.string.network_error),
                onRetry = { vm.submitSearch() },
            )
            return
        }

        val searchListState = rememberLazyListState()
        val hasMoreSearch = vm.searchSongsContinuation != null &&
            (vm.searchTab == SearchTab.ALL || vm.searchTab == SearchTab.SONGS)
        val nearSearchEnd by remember(hasMoreSearch) {
            derivedStateOf {
                if (!hasMoreSearch) return@derivedStateOf false
                val info = searchListState.layoutInfo
                val total = info.totalItemsCount
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                total > 0 && lastVisible >= total - 4
            }
        }
        LaunchedEffect(nearSearchEnd, vm.searchLoadingMore, vm.searchLoadMoreError, vm.searchSongsContinuation) {
            if (nearSearchEnd && !vm.searchLoadingMore && !vm.searchLoadMoreError) {
                vm.loadMoreSearchSongs()
            }
        }

        LazyColumn(
            state = searchListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            val lead = vm.searchLead
            if (vm.searchTab == SearchTab.ALL && lead != null) {
                lead.correctedQuery?.let { corrected ->
                    item {
                        Text(
                            text = stringResource(R.string.search_showing_for, corrected),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
                lead.top?.let { topCard ->
                    item {
                        Text(
                            text = stringResource(R.string.search_top_result),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        val artistTarget = topCard.target as? MediaTarget.Artist
                        val loadingThisArtist = artistTarget != null && vm.artistPlayLoadingId == artistTarget.id
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .tactileClickable(pressedScale = 0.98f) {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    onOpenCard(topCard)
                                },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ArtworkBox(topCard.artworkUrl, Modifier.size(64.dp), cornerRadius = 10.dp, round = topCard.round, targetPx = 256)
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(topCard.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(topCard.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (artistTarget != null) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            enabled = !loadingThisArtist,
                                            onClick = {
                                                focus.clearFocus()
                                                keyboard?.hide()
                                                vm.playArtistCatalog(
                                                    artistId = artistTarget.id,
                                                    shuffle = false,
                                                    onReady = onPlayList,
                                                    onFailed = { vm.showToast(failedMsg) },
                                                )
                                            },
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                        ) {
                                            if (loadingThisArtist) {
                                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            } else {
                                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                            }
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.play_all))
                                        }
                                        FilledTonalButton(
                                            enabled = !loadingThisArtist,
                                            onClick = {
                                                focus.clearFocus()
                                                keyboard?.hide()
                                                vm.playArtistCatalog(
                                                    artistId = artistTarget.id,
                                                    shuffle = true,
                                                    onReady = onPlayList,
                                                    onFailed = { vm.showToast(failedMsg) },
                                                )
                                            },
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                        ) {
                                            Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.shuffle))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (lead.artists.isNotEmpty()) {
                    item {
                        CardCarouselRow(stringResource(R.string.search_artists), lead.artists, onOpenCard)
                    }
                }
                if (lead.albums.isNotEmpty()) {
                    item {
                        CardCarouselRow(stringResource(R.string.search_albums), lead.albums, onOpenCard)
                    }
                }
                if (lead.playlists.isNotEmpty()) {
                    item {
                        CardCarouselRow(stringResource(R.string.search_playlists), lead.playlists, onOpenCard)
                    }
                }
            }

            if (vm.searchTab == SearchTab.ALL || vm.searchTab == SearchTab.SONGS) {
                if (vm.searchSongs.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.search_songs),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    val clean = MusicApi.dedupeTracksByTitle(vm.searchSongs)
                                    onPlayList(clean, 0, false, null)
                                },
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(2.dp))
                                Text(stringResource(R.string.play_all))
                            }
                            IconButton(
                                onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    val clean = MusicApi.dedupeTracksByTitle(vm.searchSongs)
                                    onPlayList(clean, 0, true, null)
                                },
                            ) {
                                Icon(Icons.Default.Shuffle, contentDescription = stringResource(R.string.shuffle), modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    items(
                        count = vm.searchSongs.size,
                        key = { i -> "ss_${vm.searchSongs[i].id}_$i" },
                        contentType = { "song_row" },
                    ) { i ->
                        val track = vm.searchSongs[i]
                        SongRow(
                            track = track,
                            active = track.id == currentTrackId,
                            onClick = {
                                focus.clearFocus()
                                keyboard?.hide()
                                onPlaySong(track, null)
                            },
                            onMoreClick = { onMoreTrack(track) },
                        )
                    }
                    if (vm.searchSongsContinuation != null) {
                        item(key = "search_paging_footer", contentType = "paging_footer") {
                            if (vm.searchLoadMoreError) {
                                Box(Modifier.fillMaxWidth().padding(14.dp), contentAlignment = Alignment.Center) {
                                    OutlinedButton(onClick = { vm.loadMoreSearchSongs() }) {
                                        Text(stringResource(R.string.retry))
                                    }
                                }
                            } else {
                                SongListSkeleton(rows = 2)
                            }
                        }
                    }
                }
            } else {
                items(
                    count = vm.searchCards.size,
                    key = { i -> "sc_${vm.searchCards[i].title}_$i" },
                    contentType = { "card_row" },
                ) { i ->
                    val card = vm.searchCards[i]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenCard(card) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ArtworkBox(card.artworkUrl, Modifier.size(56.dp), cornerRadius = 8.dp, round = card.round)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(card.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (card.subtitle.isNotBlank()) {
                                Text(card.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            val nothing = vm.searchSongs.isEmpty() && vm.searchCards.isEmpty() && vm.searchLead?.top == null
            if (!vm.searchLoading && nothing) {
                item {
                    Text(
                        text = stringResource(R.string.search_no_results),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchSuggestionRow(
    text: String,
    isHistory: Boolean,
    onSelect: () -> Unit,
    onFill: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (isHistory) Icons.Default.History else Icons.Default.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onDelete != null) {
            IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.remove),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        IconButton(onClick = onFill, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Default.NorthWest,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun CardCarouselRow(title: String, cards: List<Card>, onOpenCard: (Card) -> Unit) {
    Column(modifier = Modifier.padding(top = 12.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                count = cards.size,
                key = { i -> "cc_${cards[i].title}_$i" },
                contentType = { "media_card" },
            ) { i ->
                val card = cards[i]
                MediaCardItem(card = card, onClick = { onOpenCard(card) }, width = 136.dp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    vm: AppViewModel,
    signedIn: Boolean,
    accountName: String?,
    downloadedCount: Int,
    onSignIn: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLiked: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenCard: (Card) -> Unit,
    onCreatePlaylist: () -> Unit,
) {
    LaunchedEffect(signedIn) {
        if (signedIn) vm.loadLibrary()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.tab_library), fontWeight = FontWeight.Bold) },
            actions = {
                if (signedIn) {
                    IconButton(onClick = onCreatePlaylist) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.new_playlist))
                    }
                    IconButton(onClick = { vm.loadLibrary(force = true) }) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )

        if (!signedIn) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                QuickLibraryTile(
                    icon = Icons.Default.DownloadDone,
                    label = "${stringResource(R.string.downloads)} · $downloadedCount",
                    onClick = onOpenDownloads,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Default.LibraryMusic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.sign_in_required_library),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onSignIn) {
                        Text(stringResource(R.string.sign_in_google))
                    }
                }
            }
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (vm.libraryLoading && (vm.savedPlaylists.isNotEmpty() || vm.savedAlbums.isNotEmpty())) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            }

            if (!accountName.isNullOrBlank()) {
                item {
                    Text(
                        text = accountName,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }

            // Quick shortcuts: Liked Songs, History & Downloads (always pinned above Playlists/Albums)
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        QuickLibraryTile(
                            icon = Icons.Default.Favorite,
                            label = stringResource(R.string.liked_songs),
                            onClick = onOpenLiked,
                            modifier = Modifier.weight(1f),
                        )
                        QuickLibraryTile(
                            icon = Icons.Default.History,
                            label = stringResource(R.string.listening_history),
                            onClick = onOpenHistory,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    QuickLibraryTile(
                        icon = Icons.Default.DownloadDone,
                        label = "${stringResource(R.string.downloads)} · $downloadedCount",
                        onClick = onOpenDownloads,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (vm.libraryLoading && vm.savedPlaylists.isEmpty() && vm.savedAlbums.isEmpty()) {
                item(key = "lib_skeleton") { LibrarySkeleton() }
            }

            if (vm.savedPlaylists.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.your_playlists),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onCreatePlaylist) {
                            Text(stringResource(R.string.new_playlist))
                        }
                    }
                }
                items(
                    count = vm.savedPlaylists.size,
                    key = { i -> "pl_${vm.savedPlaylists[i].title}_$i" },
                    contentType = { "playlist_row" },
                ) { i ->
                    val card = vm.savedPlaylists[i]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenCard(card) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ArtworkBox(card.artworkUrl, Modifier.size(54.dp), cornerRadius = 8.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(card.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (card.subtitle.isNotBlank()) {
                                Text(card.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            if (vm.savedAlbums.isNotEmpty()) {
                item { CardCarouselRow(stringResource(R.string.saved_albums), vm.savedAlbums, onOpenCard) }
            }

            if (vm.subscribedArtists.isNotEmpty()) {
                item { CardCarouselRow(stringResource(R.string.subscribed_artists), vm.subscribedArtists, onOpenCard) }
            }
        }
    }
}

@Composable
private fun QuickLibraryTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Text(label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
