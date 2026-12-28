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
import dev.son.gleo.R
import dev.son.gleo.model.*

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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Image(
                        painter = painterResource(R.drawable.gleo_logo),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                    Text(
                        text = stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold,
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
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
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
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (vm.homeLoadMoreError) {
                            OutlinedButton(onClick = { vm.loadMoreHome() }) {
                                Text(stringResource(R.string.retry))
                            }
                        } else {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    vm: AppViewModel,
    currentTrackId: String?,
    onOpenSettings: () -> Unit,
    onPlaySong: (Track, List<Track>?) -> Unit,
    onOpenCard: (Card) -> Unit,
    onOpenMood: (Mood) -> Unit,
    onMoreTrack: (Track) -> Unit,
) {
    LaunchedEffect(Unit) { vm.ensureExploreLoaded() }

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

        if (vm.exploreLoading && vm.newReleases.isEmpty() && vm.charts == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return
        }

        if (vm.exploreError && vm.newReleases.isEmpty() && vm.charts == null) {
            ErrorRetryBox(
                message = stringResource(R.string.network_error),
                onRetry = { vm.ensureExploreLoaded(force = true) },
            )
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (vm.newReleases.isNotEmpty()) {
                item {
                    SectionHeading(stringResource(R.string.explore_new_releases))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = vm.newReleases.size,
                            key = { idx -> "nr_${vm.newReleases[idx].title}_$idx" },
                            contentType = { "media_card" },
                        ) { idx ->
                            val card = vm.newReleases[idx]
                            MediaCardItem(card = card, onClick = { onOpenCard(card) })
                        }
                    }
                }
            }

            val topTracks = vm.charts?.topTracks.orEmpty()
            if (topTracks.isNotEmpty()) {
                item { SectionHeading(stringResource(R.string.explore_charts)) }
                items(
                    count = topTracks.size,
                    key = { idx -> "chart_${topTracks[idx].id}_$idx" },
                    contentType = { "song_row" },
                ) { idx ->
                    val track = topTracks[idx]
                    SongRow(
                        track = track,
                        active = track.id == currentTrackId,
                        onClick = { onPlaySong(track, topTracks) },
                        onMoreClick = { onMoreTrack(track) },
                    )
                }
            }

            val chartPlaylists = vm.charts?.playlists.orEmpty()
            if (chartPlaylists.isNotEmpty()) {
                item {
                    SectionHeading(stringResource(R.string.explore_chart_playlists))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            count = chartPlaylists.size,
                            key = { idx -> "cp_${chartPlaylists[idx].title}_$idx" },
                            contentType = { "media_card" },
                        ) { idx ->
                            val card = chartPlaylists[idx]
                            MediaCardItem(card = card, onClick = { onOpenCard(card) })
                        }
                    }
                }
            }

            if (vm.moodGroups.isNotEmpty()) {
                item { SectionHeading(stringResource(R.string.explore_moods)) }
                vm.moodGroups.forEachIndexed { gIdx, group ->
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
