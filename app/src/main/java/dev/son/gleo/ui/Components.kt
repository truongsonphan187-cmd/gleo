// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import dev.son.gleo.R
import dev.son.gleo.model.*

fun formatSeconds(sec: Int): String = "%d:%02d".format(sec / 60, sec % 60)

fun formatMillis(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

@Composable
fun ArtworkBox(
    url: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    round: Boolean = false,
    targetPx: Int = 360,
    highQuality: Boolean = false,
) {
    val shape = if (round) CircleShape else RoundedCornerShape(cornerRadius)
    val c1 = MaterialTheme.colorScheme.surfaceContainerHigh
    val c2 = MaterialTheme.colorScheme.primaryContainer
    val placeholder = remember(c1, c2) { Brush.linearGradient(listOf(c1, c2)) }
    val context = LocalContext.current
    val resolvedUrl = remember(url, targetPx) { ArtworkUrls.sized(url, targetPx) }
    val request = remember(context, resolvedUrl, highQuality) {
        if (resolvedUrl.isBlank()) null
        else ImageRequest.Builder(context)
            .data(resolvedUrl)
            .crossfade(150)
            .apply {
                if (highQuality) bitmapConfig(Bitmap.Config.ARGB_8888)
            }
            .build()
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(placeholder),
        contentAlignment = Alignment.Center,
    ) {
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.gleo_placeholder_mark),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f),
                modifier = Modifier.fillMaxSize(0.42f),
            )
        }
    }
}

@Composable
fun SongRow(
    track: Track,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    downloaded: Boolean = false,
    onMoreClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .tactileClickable(pressedScale = 0.985f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkBox(
            url = track.artworkFor(226),
            modifier = Modifier.size(52.dp),
            cornerRadius = 8.dp,
            targetPx = 226,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (track.explicit) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(4.dp),
                    ) {
                        Text(
                            text = "E",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
                if (downloaded) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.OfflinePin,
                        contentDescription = stringResource(R.string.downloaded),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
            val sub = buildString {
                if (track.artistText.isNotBlank()) append(track.artistText)
                track.durationSec?.let {
                    if (isNotEmpty()) append(" • ")
                    append(formatSeconds(it))
                }
            }
            if (sub.isNotBlank()) {
                Text(
                    text = sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            trailing()
        } else if (onMoreClick != null) {
            IconButton(onClick = onMoreClick) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.more),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun MediaCardItem(
    card: Card,
    onClick: () -> Unit,
    width: Dp = 148.dp,
) {
    Column(
        modifier = Modifier
            .width(width)
            .clip(RoundedCornerShape(12.dp))
            .tactileClickable(pressedScale = 0.96f, onClick = onClick)
            .padding(4.dp),
    ) {
        ArtworkBox(
            url = card.artworkUrl,
            modifier = Modifier.size(width - 8.dp),
            cornerRadius = 12.dp,
            round = card.round,
            targetPx = 360,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = card.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (card.subtitle.isNotBlank()) {
            Text(
                text = card.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ShelfSection(
    shelf: Shelf,
    currentTrackId: String?,
    onPlaySong: (Track, List<Track>?) -> Unit,
    onOpenCard: (Card) -> Unit,
    onMoreTrack: (Track) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            if (!shelf.strapline.isNullOrBlank()) {
                Text(
                    text = shelf.strapline.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = shelf.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        if (shelf.isSongs) {
            shelf.songs.take(8).forEach { track ->
                SongRow(
                    track = track,
                    active = track.id == currentTrackId,
                    onClick = { onPlaySong(track, null) },
                    onMoreClick = { onMoreTrack(track) },
                )
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    count = shelf.cards.size,
                    key = { idx -> "${shelf.cards[idx].title}_$idx" },
                    contentType = { "media_card" },
                ) { idx ->
                    val card = shelf.cards[idx]
                    MediaCardItem(
                        card = card,
                        onClick = { onOpenCard(card) },
                        width = if (shelf.speedDial) 124.dp else 150.dp,
                    )
                }
            }
        }
    }
}

@Composable
fun ErrorRetryBox(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        FilledTonalButton(onClick = onRetry) {
            Text(stringResource(R.string.retry))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionsSheet(
    track: Track,
    signedIn: Boolean,
    isLiked: Boolean,
    isDownloaded: Boolean = false,
    ownedPlaylist: Boolean = false,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onStartRadio: () -> Unit,
    onToggleDownload: () -> Unit = {},
    onToggleLike: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onGoToAlbum: ((String) -> Unit)? = null,
    onGoToArtist: ((String) -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkBox(track.displayArtwork, Modifier.size(52.dp), cornerRadius = 8.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        track.artistText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            SheetActionItem(Icons.AutoMirrored.Filled.PlaylistPlay, stringResource(R.string.play_next)) {
                onPlayNext(); onDismiss()
            }
            SheetActionItem(Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.add_to_queue)) {
                onAddToQueue(); onDismiss()
            }
            SheetActionItem(Icons.Default.Radio, stringResource(R.string.start_radio)) {
                onStartRadio(); onDismiss()
            }
            SheetActionItem(
                icon = if (isDownloaded) Icons.Default.DownloadDone else Icons.Default.Download,
                label = stringResource(if (isDownloaded) R.string.remove_download else R.string.download_track),
            ) {
                onToggleDownload(); onDismiss()
            }
            if (signedIn) {
                SheetActionItem(
                    icon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    label = stringResource(if (isLiked) R.string.unlike else R.string.like),
                ) {
                    onToggleLike(); onDismiss()
                }
                SheetActionItem(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.add_to_playlist)) {
                    onDismiss(); onAddToPlaylist()
                }
            }
            val albumId = track.album?.id
            if (albumId != null && onGoToAlbum != null) {
                SheetActionItem(Icons.Default.Album, stringResource(R.string.go_to_album)) {
                    onDismiss(); onGoToAlbum(albumId)
                }
            }
            val artistId = track.artists.firstOrNull { !it.id.isNullOrBlank() }?.id
            if (artistId != null && onGoToArtist != null) {
                SheetActionItem(Icons.Default.Person, stringResource(R.string.go_to_artist)) {
                    onDismiss(); onGoToArtist(artistId)
                }
            }
            if (ownedPlaylist && onRemoveFromPlaylist != null) {
                SheetActionItem(Icons.Default.DeleteOutline, stringResource(R.string.remove_from_playlist)) {
                    onDismiss(); onRemoveFromPlaylist()
                }
            }
        }
    }
}

@Composable
private fun SheetActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
fun AddToPlaylistDialog(
    playlists: List<Card>,
    onDismiss: () -> Unit,
    onPick: (playlistId: String, title: String) -> Unit,
    onCreateNew: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_to_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onCreateNew) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.new_playlist))
                }
                HorizontalDivider()
                playlists.forEach { card ->
                    val pid = (card.target as? MediaTarget.Playlist)?.id ?: return@forEach
                    if (pid == "LM") return@forEach
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onPick(pid, card.title) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ArtworkBox(card.artworkUrl, Modifier.size(38.dp), cornerRadius = 6.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(card.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
fun CreatePlaylistDialog(
    initialTitle: String = "",
    initialDescription: String = "",
    isEdit: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (title: String, description: String) -> Unit,
) {
    var title by remember { mutableStateOf(initialTitle) }
    var desc by remember { mutableStateOf(initialDescription) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isEdit) R.string.edit_playlist else R.string.new_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.playlist_name_hint)) },
                )
                if (isEdit) {
                    OutlinedTextField(
                        value = desc,
                        onValueChange = { desc = it },
                        maxLines = 3,
                        label = { Text(stringResource(R.string.playlist_description_hint)) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.trim().isNotEmpty(),
                onClick = { onConfirm(title.trim(), desc.trim()) },
            ) {
                Text(stringResource(if (isEdit) R.string.save else R.string.create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
