// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.son.gleo.R
import dev.son.gleo.model.*
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: AppViewModel,
    signedIn: Boolean,
    currentTrackId: String?,
    onOpenSettings: () -> Unit,
    onSignIn: () -> Unit,
    onPlaySong: (Track, List<Track>?) -> Unit,
    onOpenCard: (Card) -> Unit,
    onMoreTrack: (Track) -> Unit,
) {
    val page = vm.homePage
    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Image(
                        painter = painterResource(R.drawable.gleo_mark_header),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                    )
                }
            },
            actions = {
                IconButton(onClick = { vm.loadHome() }) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )

        if (vm.sessionExpiredNotice) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.session_expired),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onSignIn) {
                        Text(stringResource(R.string.sign_in_google))
                    }
                }
            }
        }

        if (vm.homeLoading && page == null) {
            HomeSkeleton(signedIn = signedIn, modifier = Modifier.weight(1f))
            return
        }

        if (vm.homeError && page == null) {
            ErrorRetryBox(
                message = stringResource(R.string.home_empty),
                onRetry = { vm.loadHome() },
            )
            return
        }

        val listState = rememberLazyListState()
        val hasMoreHome = page?.continuation != null
        val nearHomeEnd by remember(hasMoreHome) {
            derivedStateOf {
                if (!hasMoreHome) return@derivedStateOf false
                val info = listState.layoutInfo
                val total = info.totalItemsCount
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                total > 0 && lastVisible >= total - 3
            }
        }
        LaunchedEffect(nearHomeEnd, vm.homeLoadingMore, vm.homeLoadMoreError, page?.continuation) {
            if (nearHomeEnd && !vm.homeLoadingMore && !vm.homeLoadMoreError) {
                vm.loadMoreHome()
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (vm.homeLoading) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            }

            if (!signedIn) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = stringResource(R.string.guest_banner_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.guest_banner_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = onSignIn) {
                                Text(stringResource(R.string.sign_in_google))
                            }
                        }
                    }
                }
            }

            val chips = page?.chips.orEmpty()
            if (chips.isNotEmpty()) {
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = chips.size,
                            key = { idx -> "chip_${chips[idx].title}_$idx" },
                            contentType = { "chip" },
                        ) { idx ->
                            val chip = chips[idx]
                            FilterChip(
                                selected = chip.selected,
                                onClick = { vm.loadHome(chip.params) },
                                label = { Text(chip.title) },
                            )
                        }
                    }
                }
            }

            val shelves = page?.shelves.orEmpty()
            items(
                count = shelves.size,
                key = { idx -> "shelf_${shelves[idx].title}_$idx" },
                contentType = { idx -> if (shelves[idx].isSongs) "song_shelf" else "card_shelf" },
            ) { index ->
                ShelfSection(
                    shelf = shelves[index],
                    currentTrackId = currentTrackId,
                    onPlaySong = onPlaySong,
                    onOpenCard = onOpenCard,
                    onMoreTrack = onMoreTrack,
                )
            }

            if (page?.continuation != null) {
                item(key = "home_paging_footer", contentType = "paging_footer") {
                    if (vm.homeLoadMoreError) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            OutlinedButton(onClick = { vm.loadMoreHome() }) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                    } else {
                        PagingShelfSkeleton()
                    }
                }
            }
        }
    }
}

private enum class ExploreScope { ALL, LOCAL, GLOBAL }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    vm: AppViewModel,
    currentTrackId: String?,
    onOpenSettings: () -> Unit,
    onPlaySong: (Track, List<Track>?) -> Unit,
    onPlayList: (tracks: List<Track>, startIndex: Int, shuffle: Boolean, mixId: String?) -> Unit,
    onOpenCard: (Card) -> Unit,
    onOpenMood: (Mood) -> Unit,
    onMoreTrack: (Track) -> Unit,
) {
    LaunchedEffect(Unit) { vm.ensureExploreLoaded() }
    val feed = vm.exploreFeed
    val settingsState by vm.settings.state.collectAsState()
    val displayLocale = remember(settingsState.language) {
        val (hl, gl) = settingsState.effectiveLocale()
        Locale.Builder().setLanguage(hl).setRegion(gl).build()
    }
    val countryName = remember(feed?.countryCode, displayLocale) {
        val code = feed?.countryCode ?: return@remember ""
        runCatching { Locale.Builder().setRegion(code).build().getDisplayCountry(displayLocale) }
            .getOrDefault(code)
            .ifBlank { code }
    }
    var scope by rememberSaveable { mutableStateOf(ExploreScope.ALL) }
    var showAllTopTracks by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(feed?.countryCode) {
        scope = ExploreScope.ALL
        showAllTopTracks = false
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.tab_explore), fontWeight = FontWeight.Bold) },
            actions = {
                IconButton(onClick = { vm.ensureExploreLoaded(force = true) }) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh))
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )

        if (vm.exploreLoading && feed == null) {
            ExploreSkeleton(modifier = Modifier.weight(1f))
            return
        }

        if (vm.exploreError && feed == null) {
            ErrorRetryBox(
                message = stringResource(R.string.network_error),
                onRetry = { vm.ensureExploreLoaded(force = true) },
            )
            return
        }

        val activeFeed = feed ?: return
        val hasLocalData = countryName.isNotBlank() &&
            (activeFeed.localCharts.isNotEmpty() || activeFeed.localArtists.isNotEmpty() || activeFeed.localTracks.isNotEmpty())
        val effectiveScope = if (hasLocalData) scope else ExploreScope.ALL

        val displayedCharts = when (effectiveScope) {
            ExploreScope.ALL -> activeFeed.charts
            ExploreScope.LOCAL -> activeFeed.localCharts
            ExploreScope.GLOBAL -> activeFeed.globalCharts
        }
        val displayedArtists = when (effectiveScope) {
            ExploreScope.ALL -> activeFeed.artists
            ExploreScope.LOCAL -> activeFeed.localArtists
            ExploreScope.GLOBAL -> activeFeed.globalArtists
        }
        val displayedTracks = when (effectiveScope) {
            ExploreScope.ALL -> activeFeed.topTracks
            ExploreScope.LOCAL -> activeFeed.localTracks
            ExploreScope.GLOBAL -> activeFeed.globalTracks
        }
        val visibleTracks = if (showAllTopTracks) displayedTracks else displayedTracks.take(10)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (vm.exploreLoading) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            }

            // Clean, subtle scope chips: All (organic local+global weave) · Country · Global
            if (hasLocalData) {
                item(key = "explore_scope_chips") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "scope_all") {
                            FilterChip(
                                selected = effectiveScope == ExploreScope.ALL,
                                onClick = {
                                    scope = ExploreScope.ALL
                                    showAllTopTracks = false
                                },
                                label = { Text(stringResource(R.string.explore_scope_all)) },
                            )
                        }
                        item(key = "scope_local") {
                            FilterChip(
                                selected = effectiveScope == ExploreScope.LOCAL,
                                onClick = {
                                    scope = ExploreScope.LOCAL
                                    showAllTopTracks = false
                                },
                                label = { Text(countryName) },
                            )
                        }
                        item(key = "scope_global") {
                            FilterChip(
                                selected = effectiveScope == ExploreScope.GLOBAL,
                                onClick = {
                                    scope = ExploreScope.GLOBAL
                                    showAllTopTracks = false
                                },
                                label = { Text(stringResource(R.string.explore_scope_global)) },
                            )
                        }
                    }
                }
            }

            // 1. Unified Charts Carousel (naturally weaves local & global charts in All mode)
            if (displayedCharts.isNotEmpty()) {
                item(key = "explore_charts_carousel") {
                    SectionHeading(stringResource(R.string.explore_section_charts))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = displayedCharts.size,
                            key = { idx -> "ch_${effectiveScope.name}_${displayedCharts[idx].title}_$idx" },
                            contentType = { "media_card" },
                        ) { idx ->
                            val card = displayedCharts[idx]
                            MediaCardItem(card = card, onClick = { onOpenCard(card) })
                        }
                    }
                }
            }

            // 2. Unified Top Artists Carousel (organically weaves local & global artists in All mode)
            if (displayedArtists.isNotEmpty()) {
                item(key = "explore_artists_carousel") {
                    SectionHeading(stringResource(R.string.explore_section_artists))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = displayedArtists.size,
                            key = { idx -> "ar_${effectiveScope.name}_${displayedArtists[idx].title}_$idx" },
                            contentType = { "artist_card" },
                        ) { idx ->
                            val card = displayedArtists[idx]
                            MediaCardItem(card = card, onClick = { onOpenCard(card) }, width = 124.dp)
                        }
                    }
                }
            }

            // 3. Top Songs (organically interwoven in All mode; 10 visible with Show more)
            if (displayedTracks.isNotEmpty()) {
                item(key = "top_songs_hdr") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.explore_charts),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onPlayList(displayedTracks, 0, false, null) }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(2.dp))
                            Text(stringResource(R.string.play_all))
                        }
                        IconButton(onClick = { onPlayList(displayedTracks, 0, true, null) }) {
                            Icon(Icons.Default.Shuffle, contentDescription = stringResource(R.string.shuffle), modifier = Modifier.size(20.dp))
                        }
                    }
                }
                items(
                    count = visibleTracks.size,
                    key = { idx -> "song_${effectiveScope.name}_${visibleTracks[idx].id}_$idx" },
                    contentType = { "song_row" },
                ) { idx ->
                    val track = visibleTracks[idx]
                    SongRow(
                        track = track,
                        active = track.id == currentTrackId,
                        onClick = { onPlaySong(track, displayedTracks) },
                        trailing = {
                            IconButton(onClick = { onMoreTrack(track) }) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.more),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
                }
                if (displayedTracks.size > 10) {
                    item(key = "top_songs_toggle") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            TextButton(onClick = { showAllTopTracks = !showAllTopTracks }) {
                                Text(
                                    text = stringResource(
                                        if (showAllTopTracks) R.string.show_less else R.string.show_more
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // 4. New Releases (hidden only when explicitly filtered to local-only)
            if (effectiveScope != ExploreScope.LOCAL && activeFeed.newReleases.isNotEmpty()) {
                item(key = "explore_new_releases") {
                    SectionHeading(stringResource(R.string.explore_new_releases))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = activeFeed.newReleases.size,
                            key = { idx -> "nr_${activeFeed.newReleases[idx].title}_$idx" },
                            contentType = { "media_card" },
                        ) { idx ->
                            val card = activeFeed.newReleases[idx]
                            MediaCardItem(card = card, onClick = { onOpenCard(card) })
                        }
                    }
                }
            }

            // 5. Moods & Genres
            if (activeFeed.moodGroups.isNotEmpty()) {
                item(key = "moods_hdr") { SectionHeading(stringResource(R.string.explore_moods)) }
                activeFeed.moodGroups.forEachIndexed { gIdx, group ->
                    item(key = "mg_${group.title}_$gIdx", contentType = "mood_group") {
                        Text(
                            text = group.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(
                                count = group.moods.size,
                                key = { mIdx -> "mood_${group.moods[mIdx].params}_$mIdx" },
                                contentType = { "mood_tile" },
                            ) { mIdx ->
                                val mood = group.moods[mIdx]
                                MoodTile(mood = mood, onClick = { onOpenMood(mood) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun MoodTile(mood: Mood, onClick: () -> Unit) {
    val stripe = if (mood.colorArgb != 0L) Color(mood.colorArgb.toInt()) else MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .tactileClickable(pressedScale = 0.96f, onClick = onClick)
            .height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(6.dp)
                .fillMaxHeight()
                .background(stripe)
        )
        Text(
            text = mood.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp),
        )
    }
}
