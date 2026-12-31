// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.son.gleo.R
import dev.son.gleo.model.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    route: DetailRoute,
    vm: AppViewModel,
    signedIn: Boolean,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayList: (tracks: List<Track>, startIndex: Int, shuffle: Boolean, mixId: String?) -> Unit,
    onStartRadio: (Track) -> Unit,
    onOpenCard: (Card) -> Unit,
    onMoreTrack: (Track, Boolean) -> Unit,
) {
    var editingPlaylist by remember { mutableStateOf(false) }
    var deletingPlaylist by remember { mutableStateOf(false) }
    var confirmingClearDownloads by remember { mutableStateOf(false) }
    var reordering by remember { mutableStateOf(false) }
    val offlineState by vm.offline.state.collectAsState()
    val failedMsg = stringResource(R.string.action_failed)
    val downloadStartedMsg = stringResource(R.string.download_started)
    val wifiBlockedMsg = stringResource(R.string.wifi_only_blocked)

    val topTitle = when (route) {
        is DetailRoute.LikedSongs -> stringResource(R.string.liked_songs)
        is DetailRoute.History -> stringResource(R.string.listening_history)
        is DetailRoute.Downloads -> stringResource(R.string.downloads)
        is DetailRoute.MoodCategory -> vm.detailMood?.title?.ifBlank { route.title } ?: route.title
        is DetailRoute.Album -> vm.detailCollection?.title.orEmpty()
        is DetailRoute.Playlist -> vm.detailCollection?.title?.ifBlank { route.titleHint } ?: route.titleHint
        is DetailRoute.Artist -> vm.detailArtist?.name.orEmpty()
        is DetailRoute.ArtistReleases -> route.title.ifBlank { vm.detailReleaseGrid?.first.orEmpty() }
        is DetailRoute.Settings -> stringResource(R.string.settings)
    }

    if (confirmingClearDownloads) {
        AlertDialog(
            onDismissRequest = { confirmingClearDownloads = false },
            title = { Text(stringResource(R.string.clear_all_downloads)) },
            text = { Text(stringResource(R.string.clear_downloads_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingClearDownloads = false
                    vm.offline.clearAll()
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClearDownloads = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    val col = vm.detailCollection
    if (editingPlaylist && col != null && col.owned) {
        CreatePlaylistDialog(
            initialTitle = col.title,
            initialDescription = col.description.orEmpty(),
            isEdit = true,
            onDismiss = { editingPlaylist = false },
            onConfirm = { newTitle, newDesc ->
                editingPlaylist = false
                vm.editCurrentPlaylist(newTitle, newDesc) { vm.showToast(failedMsg) }
            },
        )
    }
    if (deletingPlaylist && col != null && col.owned) {
        AlertDialog(
            onDismissRequest = { deletingPlaylist = false },
            title = { Text(stringResource(R.string.delete_playlist)) },
            text = { Text(stringResource(R.string.delete_playlist_confirm, col.title)) },
            confirmButton = {
                TextButton(onClick = {
                    deletingPlaylist = false
                    vm.deleteCurrentPlaylist(onDeleted = {}, onFailed = { vm.showToast(failedMsg) })
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingPlaylist = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                }
            },
            title = { Text(topTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold) },
            actions = {
                if (route is DetailRoute.Downloads && offlineState.tracks.isNotEmpty()) {
                    TextButton(onClick = { confirmingClearDownloads = true }) {
                        Text(stringResource(R.string.clear_all_downloads))
                    }
                }
                if (col != null && col.owned) {
                    IconButton(onClick = { reordering = !reordering }) {
                        Icon(
                            Icons.Default.SwapVert,
                            contentDescription = stringResource(R.string.move_up),
                            tint = if (reordering) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(onClick = { editingPlaylist = true }) {
                        Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit_playlist))
                    }
                    IconButton(onClick = { deletingPlaylist = true }) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.delete_playlist))
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            windowInsets = WindowInsets(0),
        )

        if (route !is DetailRoute.Downloads && vm.detailLoading) {
            when (route) {
                is DetailRoute.Artist -> ArtistDetailSkeleton(modifier = Modifier.weight(1f))
                is DetailRoute.Album, is DetailRoute.Playlist, is DetailRoute.LikedSongs ->
                    CollectionDetailSkeleton(modifier = Modifier.weight(1f))
                is DetailRoute.ArtistReleases -> GridReleasesSkeleton(modifier = Modifier.weight(1f))
                is DetailRoute.History -> SongListSkeleton(rows = 9, modifier = Modifier.weight(1f))
                is DetailRoute.MoodCategory -> MoodCategorySkeleton(modifier = Modifier.weight(1f))
                is DetailRoute.Downloads, is DetailRoute.Settings -> Unit
            }
            return
        }

        if (route !is DetailRoute.Downloads && vm.detailError) {
            ErrorRetryBox(
                message = stringResource(R.string.network_error),
                onRetry = { vm.loadDetail(route) },
            )
            return
        }

        when (route) {
            is DetailRoute.Downloads -> {
                if (offlineState.tracks.isEmpty() && offlineState.activeProgress.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(R.string.offline_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    return
                }
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (offlineState.activeProgress.isNotEmpty()) {
                        item {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = "${stringResource(R.string.downloading)} (${offlineState.activeProgress.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (offlineState.tracks.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(onClick = { onPlayList(offlineState.tracks, 0, false, null) }) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.play_all))
                                }
                                FilledTonalButton(onClick = { onPlayList(offlineState.tracks, 0, true, null) }) {
                                    Icon(Icons.Default.Shuffle, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.shuffle))
                                }
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = "%.1f MB".format(offlineState.totalBytes / (1024.0 * 1024.0)),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (offlineState.keptPlaylists.isNotEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.kept_playlists_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                        }
                        items(
                            count = offlineState.keptPlaylists.size,
                            key = { i -> "kp_${offlineState.keptPlaylists[i].id}" },
                            contentType = { "kept_playlist" },
                        ) { i ->
                            val kp = offlineState.keptPlaylists[i]
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Sync, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(kp.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        stringResource(R.string.tracks_count, kp.trackIds.size),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { vm.offline.unkeepPlaylist(kp.id) }) {
                                    Text(stringResource(R.string.stop_sync))
                                }
                            }
                        }
                        item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
                    }
                    items(
                        count = offlineState.tracks.size,
                        key = { index -> "dl_${offlineState.tracks[index].id}" },
                        contentType = { "song_row" },
                    ) { index ->
                        val track = offlineState.tracks[index]
                        SongRow(
                            track = track,
                            active = track.id == currentTrackId,
                            downloaded = true,
                            onClick = { onPlayList(offlineState.tracks, index, false, null) },
                            trailing = {
                                IconButton(onClick = { vm.offline.removeTrack(track.id) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.remove_download))
                                }
                            },
                        )
                    }
                }
            }

            is DetailRoute.History -> {
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(
                        count = vm.detailHistory.size,
                        key = { i -> "hist_${vm.detailHistory[i].id}_$i" },
                        contentType = { "song_row" },
                    ) { i ->
                        val track = vm.detailHistory[i]
                        SongRow(
                            track = track,
                            active = track.id == currentTrackId,
                            onClick = { onPlayList(vm.detailHistory, i, false, null) },
                            onMoreClick = { onMoreTrack(track, false) },
                        )
                    }
                }
            }

            is DetailRoute.MoodCategory -> {
                val mood = vm.detailMood ?: return
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(
                        count = mood.shelves.size,
                        key = { i -> "ms_${mood.shelves[i].title}_$i" },
                        contentType = { "shelf" },
                    ) { i ->
                        ShelfSection(
                            shelf = mood.shelves[i],
                            currentTrackId = currentTrackId,
                            onPlaySong = { track, _ -> onStartRadio(track) },
                            onOpenCard = onOpenCard,
                            onMoreTrack = { onMoreTrack(it, false) },
                        )
                    }
                }
            }

            is DetailRoute.Artist -> {
                val artist = vm.detailArtist ?: return
                val allArtistTracks = vm.detailArtistAllTracks
                val catalogLoading = vm.artistPlayLoadingId == artist.id
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ArtworkBox(artist.bannerUrl, Modifier.size(156.dp), round = true, targetPx = 720, highQuality = true)
                            Spacer(Modifier.height(12.dp))
                            Text(artist.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            val metaLine = buildString {
                                artist.subscribers?.let { append(it) }
                                if (allArtistTracks.size > artist.topTracks.size) {
                                    if (isNotEmpty()) append(" • ")
                                    append(stringResource(R.string.tracks_count, allArtistTracks.size))
                                }
                            }
                            if (metaLine.isNotBlank()) {
                                Text(metaLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(14.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (artist.topTracks.isNotEmpty() || artist.topPlaylistId != null) {
                                    Button(
                                        enabled = !catalogLoading,
                                        onClick = {
                                            vm.playArtistCatalog(
                                                artistId = artist.id,
                                                shuffle = false,
                                                onReady = onPlayList,
                                                onFailed = { vm.showToast(failedMsg) },
                                            )
                                        },
                                    ) {
                                        if (catalogLoading) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        } else {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.play_all))
                                    }
                                    FilledTonalButton(
                                        enabled = !catalogLoading,
                                        onClick = {
                                            vm.playArtistCatalog(
                                                artistId = artist.id,
                                                shuffle = true,
                                                onReady = onPlayList,
                                                onFailed = { vm.showToast(failedMsg) },
                                            )
                                        },
                                    ) {
                                        Icon(Icons.Default.Shuffle, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.shuffle))
                                    }
                                }
                                if (artist.topTracks.isNotEmpty() && artist.mixId != null) {
                                    OutlinedButton(onClick = { onPlayList(artist.topTracks, 0, false, artist.mixId) }) {
                                        Icon(Icons.Default.Radio, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.artist_radio))
                                    }
                                }
                                if (signedIn && artist.channelId != null) {
                                    OutlinedButton(onClick = { vm.toggleSubscribeArtist { vm.showToast(failedMsg) } }) {
                                        Text(stringResource(if (artist.subscribed) R.string.subscribed else R.string.subscribe))
                                    }
                                }
                            }
                        }
                    }

                    if (artist.topTracks.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.artist_top_songs),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                val topPl = artist.topPlaylistId
                                if (!topPl.isNullOrBlank()) {
                                    TextButton(
                                        onClick = {
                                            vm.openDetail(
                                                DetailRoute.Playlist(
                                                    id = topPl,
                                                    titleHint = artist.name,
                                                )
                                            )
                                        },
                                    ) {
                                        Text(
                                            if (allArtistTracks.size > artist.topTracks.size) {
                                                stringResource(R.string.see_all_count, allArtistTracks.size)
                                            } else {
                                                stringResource(R.string.see_all)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        items(
                            count = artist.topTracks.size,
                            key = { idx -> "at_${artist.topTracks[idx].id}_$idx" },
                            contentType = { "song_row" },
                        ) { idx ->
                            val track = artist.topTracks[idx]
                            SongRow(
                                track = track,
                                active = track.id == currentTrackId,
                                downloaded = offlineState.isDownloaded(track.id),
                                onClick = {
                                    vm.playArtistCatalog(
                                        artistId = artist.id,
                                        shuffle = false,
                                        startTrackId = track.id,
                                        onReady = onPlayList,
                                        onFailed = { onPlayList(artist.topTracks, idx, false, null) },
                                    )
                                },
                                onMoreClick = { onMoreTrack(track, false) },
                            )
                        }
                    }

                    artist.releases.forEachIndexed { rIdx, shelf ->
                        item(key = "rel_${shelf.title}_$rIdx") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = shelf.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!shelf.moreBrowseId.isNullOrBlank()) {
                                    TextButton(
                                        onClick = {
                                            vm.openDetail(
                                                DetailRoute.ArtistReleases(
                                                    browseId = shelf.moreBrowseId,
                                                    params = shelf.moreParams,
                                                    title = "${artist.name} · ${shelf.title}",
                                                )
                                            )
                                        },
                                    ) {
                                        Text(stringResource(R.string.see_all))
                                    }
                                }
                            }
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(shelf.cards) { card ->
                                    MediaCardItem(card = card, onClick = { onOpenCard(card) })
                                }
                            }
                        }
                    }

                    if (artist.playlists.isNotEmpty()) {
                        item(key = "artist_playlists") {
                            Text(
                                text = stringResource(R.string.artist_featured_playlists),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(artist.playlists) { card ->
                                    MediaCardItem(card = card, onClick = { onOpenCard(card) })
                                }
                            }
                        }
                    }

                    if (artist.similar.isNotEmpty()) {
                        item(key = "artist_similar") {
                            Text(
                                text = stringResource(R.string.artist_similar),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(artist.similar) { card ->
                                    MediaCardItem(card = card, onClick = { onOpenCard(card) }, width = 130.dp)
                                }
                            }
                        }
                    }
                }
            }

            is DetailRoute.ArtistReleases -> {
                val cards = vm.detailReleaseGrid?.second.orEmpty()
                val rows = remember(cards) { cards.chunked(2) }
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        count = rows.size,
                        key = { i -> "rg_$i" },
                    ) { rowIdx ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            rows[rowIdx].forEach { card ->
                                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                                    MediaCardItem(card = card, onClick = { onOpenCard(card) }, width = 172.dp)
                                }
                            }
                            if (rows[rowIdx].size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            is DetailRoute.Album, is DetailRoute.Playlist, is DetailRoute.LikedSongs -> {
                val page = col ?: return
                val detailListState = rememberLazyListState()
                val hasMoreTracks = page.continuation != null
                val nearDetailEnd by remember(hasMoreTracks) {
                    derivedStateOf {
                        if (!hasMoreTracks) return@derivedStateOf false
                        val info = detailListState.layoutInfo
                        val total = info.totalItemsCount
                        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                        total > 0 && lastVisible >= total - 5
                    }
                }
                LaunchedEffect(nearDetailEnd, vm.detailLoadingMore, vm.detailLoadMoreError, page.continuation) {
                    if (nearDetailEnd && !vm.detailLoadingMore && !vm.detailLoadMoreError) {
                        vm.loadMoreDetailCollection()
                    }
                }
                LazyColumn(state = detailListState, contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ArtworkBox(page.artworkUrl, Modifier.size(188.dp), cornerRadius = 16.dp, targetPx = 720, highQuality = true)
                            Spacer(Modifier.height(14.dp))
                            Text(page.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            if (page.subtitle.isNotBlank()) {
                                Text(page.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(
                                text = stringResource(R.string.tracks_count, page.tracks.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(14.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                // Only RD... Mix playlists stay in MIX mode; Albums and normal Playlists play cleanly as LIST.
                                val collectionMixId = if (!page.isAlbum && page.id.startsWith("RD")) page.mixId ?: page.id else null
                                Button(
                                    enabled = page.tracks.isNotEmpty(),
                                    onClick = { onPlayList(page.tracks, 0, false, collectionMixId) },
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.play_all))
                                }
                                FilledTonalButton(
                                    enabled = page.tracks.isNotEmpty(),
                                    onClick = { onPlayList(page.tracks, 0, true, collectionMixId) },
                                ) {
                                    Icon(Icons.Default.Shuffle, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.shuffle))
                                }
                                val kept = offlineState.isKept(page.id)
                                OutlinedButton(
                                    enabled = page.tracks.isNotEmpty(),
                                    onClick = {
                                        if (kept) {
                                            vm.offline.unkeepPlaylist(page.id)
                                        } else {
                                            val ok = vm.offline.keepPlaylistSynced(
                                                collectionId = page.id,
                                                title = page.title,
                                                isAlbum = page.isAlbum,
                                                tracks = page.tracks,
                                            )
                                            vm.showToast(if (ok) downloadStartedMsg else wifiBlockedMsg)
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (kept) Icons.Default.DownloadDone else Icons.Default.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(if (kept) R.string.playlist_synced_badge else R.string.download_all))
                                }
                                if (signedIn && !page.owned && route !is DetailRoute.LikedSongs && (page.saveId != null || !page.isAlbum)) {
                                    OutlinedButton(onClick = { vm.toggleSaveCollection { vm.showToast(failedMsg) } }) {
                                        Text(stringResource(if (vm.detailSaved) R.string.saved_in_library else R.string.save_to_library))
                                    }
                                }
                            }
                        }
                    }

                    items(
                        count = page.tracks.size,
                        key = { index -> "col_${page.tracks[index].setVideoId ?: page.tracks[index].id}_$index" },
                        contentType = { "song_row" },
                    ) { index ->
                        val track = page.tracks[index]
                        val collectionMixId = if (!page.isAlbum && page.id.startsWith("RD")) page.mixId ?: page.id else null
                        SongRow(
                            track = track,
                            active = track.id == currentTrackId,
                            downloaded = offlineState.isDownloaded(track.id),
                            onClick = { onPlayList(page.tracks, index, false, collectionMixId) },
                            onMoreClick = { onMoreTrack(track, page.owned) },
                            trailing = if (reordering && page.owned) {
                                {
                                    IconButton(
                                        enabled = index > 0,
                                        onClick = { vm.moveTrackInCurrentPlaylist(index, index - 1) { vm.showToast(failedMsg) } },
                                    ) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.move_up)) }
                                    IconButton(
                                        enabled = index < page.tracks.lastIndex,
                                        onClick = { vm.moveTrackInCurrentPlaylist(index, index + 1) { vm.showToast(failedMsg) } },
                                    ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.move_down)) }
                                }
                            } else null,
                        )
                    }

                    if (page.continuation != null) {
                        item(key = "detail_paging_footer", contentType = "paging_footer") {
                            if (vm.detailLoadMoreError) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    OutlinedButton(onClick = { vm.loadMoreDetailCollection() }) {
                                        Text(stringResource(R.string.retry))
                                    }
                                }
                            } else {
                                SongListSkeleton(rows = 2)
                            }
                        }
                    }
                }
            }

            is DetailRoute.Settings -> Unit
        }
    }
}
