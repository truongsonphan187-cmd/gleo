// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import dev.son.ytmmobile.R
import dev.son.ytmmobile.lyrics.LyricsRepository
import dev.son.ytmmobile.model.Track
import dev.son.ytmmobile.playback.SleepTimerMode
import dev.son.ytmmobile.playback.SleepTimerState
import kotlinx.coroutines.delay

@Composable
fun MiniPlayerBar(
    track: Track,
    playing: Boolean,
    loading: Boolean,
    hasError: Boolean,
    hasNext: Boolean,
    signedIn: Boolean,
    isLiked: Boolean,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onExpand),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
    ) {
        Column {
            if (loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkBox(track.artworkFor(226), Modifier.size(44.dp), cornerRadius = 8.dp, targetPx = 226)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (hasError) stringResource(R.string.playback_error) else track.artistText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (signedIn) {
                    IconButton(onClick = onToggleLike) {
                        Icon(
                            imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = stringResource(if (isLiked) R.string.unlike else R.string.like),
                            tint = if (isLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onTogglePlay) {
                    Icon(
                        imageVector = when {
                            hasError -> Icons.Default.Refresh
                            playing -> Icons.Default.Pause
                            else -> Icons.Default.PlayArrow
                        },
                        contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                    )
                }
                IconButton(onClick = onNext, enabled = hasNext) {
                    Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_track))
                }
            }
        }
    }
}

@Composable
fun NowPlayingScreen(
    player: Player,
    track: Track,
    lyricsRepo: LyricsRepository,
    targetLang: String,
    darkTheme: Boolean,
    accent: Color,
    playing: Boolean,
    loading: Boolean,
    hasError: Boolean,
    hasPrev: Boolean,
    hasNext: Boolean,
    shuffleEnabled: Boolean,
    smartShuffleEnabled: Boolean,
    repeatMode: Int,
    sleepTimer: SleepTimerState,
    signedIn: Boolean,
    isLiked: Boolean,
    isAutoRadio: Boolean,
    onCollapse: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCycleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSetSleepTimerMinutes: (Int) -> Unit,
    onSetSleepTimerEndOfTrack: () -> Unit,
    onCancelSleepTimer: () -> Unit,
    onToggleLike: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onStartRadio: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var sleepSheetOpen by remember { mutableStateOf(false) }

    if (sleepSheetOpen) {
        SleepTimerSheet(
            current = sleepTimer,
            onDismiss = { sleepSheetOpen = false },
            onSelectMinutes = { mins ->
                onSetSleepTimerMinutes(mins)
                sleepSheetOpen = false
            },
            onSelectEndOfTrack = {
                onSetSleepTimerEndOfTrack()
                sleepSheetOpen = false
            },
            onCancel = {
                onCancelSleepTimer()
                sleepSheetOpen = false
            },
        )
    }

    val bgColor = MaterialTheme.colorScheme.background
    val staticBg = remember(accent, bgColor) {
        Brush.verticalGradient(
            listOf(
                accent.copy(alpha = 0.24f),
                bgColor,
                bgColor,
            )
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (showLyrics) {
            AmbientLyricsBackdrop(accent = accent, darkTheme = darkTheme)
        } else {
            Box(modifier = Modifier.fillMaxSize().background(staticBg))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 20.dp),
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCollapse) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.collapse_player))
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (showLyrics) track.title else stringResource(R.string.now_playing),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val badge = when {
                        sleepTimer.mode == SleepTimerMode.MINUTES -> formatMillis(sleepTimer.remainingMs)
                        sleepTimer.mode == SleepTimerMode.END_OF_TRACK -> stringResource(R.string.sleep_timer_end_track)
                        smartShuffleEnabled -> stringResource(R.string.smart_shuffle)
                        isAutoRadio -> stringResource(R.string.radio_badge)
                        else -> null
                    }
                    if (badge != null) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
                IconButton(onClick = { sleepSheetOpen = true }) {
                    Icon(
                        imageVector = Icons.Default.Bedtime,
                        contentDescription = stringResource(R.string.sleep_timer),
                        tint = if (sleepTimer.active) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onOpenQueue) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = stringResource(R.string.queue))
                }
            }

            if (showLyrics) {
                KaraokeLyricsPanel(
                    player = player,
                    track = track,
                    repo = lyricsRepo,
                    targetLang = targetLang,
                    accent = accent,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.height(6.dp))
                key(track.id) { SeekBar(player) }
                CompactLyricsControls(
                    playing = playing,
                    hasError = hasError,
                    hasPrev = hasPrev,
                    hasNext = hasNext,
                    onTogglePlay = onTogglePlay,
                    onPrev = onPrev,
                    onNext = onNext,
                    onCloseLyrics = { showLyrics = false },
                )
                Spacer(Modifier.height(8.dp))
            } else {
                BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    val isLandscape = maxWidth > maxHeight && maxWidth >= 480.dp
                    if (isLandscape) {
                        val artSide = minOf(maxHeight - 16.dp, maxWidth * 0.42f)
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ArtworkBox(
                                url = track.artworkFor(720),
                                modifier = Modifier.size(artSide),
                                cornerRadius = 20.dp,
                                targetPx = 720,
                                highQuality = true,
                            )
                            Spacer(Modifier.width(24.dp))
                            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                                PlayerControlsBlock(
                                    player = player,
                                    track = track,
                                    playing = playing,
                                    loading = loading,
                                    hasError = hasError,
                                    hasPrev = hasPrev,
                                    hasNext = hasNext,
                                    shuffleEnabled = shuffleEnabled,
                                    smartShuffleEnabled = smartShuffleEnabled,
                                    repeatMode = repeatMode,
                                    signedIn = signedIn,
                                    isLiked = isLiked,
                                    onTogglePlay = onTogglePlay,
                                    onPrev = onPrev,
                                    onNext = onNext,
                                    onCycleShuffle = onCycleShuffle,
                                    onCycleRepeat = onCycleRepeat,
                                    onToggleLike = onToggleLike,
                                    onAddToPlaylist = onAddToPlaylist,
                                    onOpenLyrics = { showLyrics = true },
                                    onStartRadio = onStartRadio,
                                    onOpenQueue = onOpenQueue,
                                )
                            }
                        }
                    } else {
                        val artSide = minOf(maxWidth - 16.dp, maxHeight * 0.45f)
                        Column(
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Spacer(Modifier.height(10.dp))
                            ArtworkBox(
                                url = track.artworkFor(720),
                                modifier = Modifier.size(artSide),
                                cornerRadius = 20.dp,
                                targetPx = 720,
                                highQuality = true,
                            )
                            Spacer(Modifier.height(22.dp))
                            PlayerControlsBlock(
                                player = player,
                                track = track,
                                playing = playing,
                                loading = loading,
                                hasError = hasError,
                                hasPrev = hasPrev,
                                hasNext = hasNext,
                                shuffleEnabled = shuffleEnabled,
                                smartShuffleEnabled = smartShuffleEnabled,
                                repeatMode = repeatMode,
                                signedIn = signedIn,
                                isLiked = isLiked,
                                onTogglePlay = onTogglePlay,
                                onPrev = onPrev,
                                onNext = onNext,
                                onCycleShuffle = onCycleShuffle,
                                onCycleRepeat = onCycleRepeat,
                                onToggleLike = onToggleLike,
                                onAddToPlaylist = onAddToPlaylist,
                                onOpenLyrics = { showLyrics = true },
                                onStartRadio = onStartRadio,
                                onOpenQueue = onOpenQueue,
                            )
                            Spacer(Modifier.height(14.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactLyricsControls(
    playing: Boolean,
    hasError: Boolean,
    hasPrev: Boolean,
    hasNext: Boolean,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCloseLyrics: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCloseLyrics) {
            Icon(Icons.Default.Album, contentDescription = stringResource(R.string.now_playing))
        }
        IconButton(onClick = onPrev, enabled = hasPrev) {
            Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.prev_track), modifier = Modifier.size(30.dp))
        }
        FilledIconButton(
            onClick = onTogglePlay,
            modifier = Modifier.size(56.dp),
            shape = CircleShape,
        ) {
            Icon(
                imageVector = when {
                    hasError -> Icons.Default.Refresh
                    playing -> Icons.Default.Pause
                    else -> Icons.Default.PlayArrow
                },
                contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                modifier = Modifier.size(28.dp),
            )
        }
        IconButton(onClick = onNext, enabled = hasNext) {
            Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_track), modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.size(48.dp))
    }
}

@Composable
private fun PlayerControlsBlock(
    player: Player,
    track: Track,
    playing: Boolean,
    loading: Boolean,
    hasError: Boolean,
    hasPrev: Boolean,
    hasNext: Boolean,
    shuffleEnabled: Boolean,
    smartShuffleEnabled: Boolean,
    repeatMode: Int,
    signedIn: Boolean,
    isLiked: Boolean,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCycleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onOpenLyrics: () -> Unit,
    onStartRadio: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (track.artistText.isNotBlank()) {
                Text(
                    text = track.artistText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (signedIn) {
            IconButton(onClick = onToggleLike) {
                Icon(
                    imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = stringResource(if (isLiked) R.string.unlike else R.string.like),
                    tint = if (isLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onAddToPlaylist) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = stringResource(R.string.add_to_playlist))
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    key(track.id) { SeekBar(player) }

    if (loading) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
    }
    if (hasError) {
        Text(
            text = stringResource(R.string.playback_error),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    Spacer(Modifier.height(10.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCycleShuffle) {
            Icon(
                imageVector = if (smartShuffleEnabled) Icons.Default.AutoAwesome else Icons.Default.Shuffle,
                contentDescription = stringResource(if (smartShuffleEnabled) R.string.smart_shuffle else R.string.shuffle),
                tint = if (shuffleEnabled || smartShuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onPrev, enabled = hasPrev) {
            Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.prev_track), modifier = Modifier.size(34.dp))
        }
        FilledIconButton(
            onClick = onTogglePlay,
            modifier = Modifier.size(68.dp),
            shape = CircleShape,
        ) {
            Icon(
                imageVector = when {
                    hasError -> Icons.Default.Refresh
                    playing -> Icons.Default.Pause
                    else -> Icons.Default.PlayArrow
                },
                contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                modifier = Modifier.size(34.dp),
            )
        }
        IconButton(onClick = onNext, enabled = hasNext) {
            Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_track), modifier = Modifier.size(34.dp))
        }
        IconButton(onClick = onCycleRepeat) {
            Icon(
                imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                contentDescription = stringResource(R.string.repeat),
                tint = if (repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Spacer(Modifier.height(14.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        TextButton(onClick = onOpenLyrics) {
            Icon(Icons.Default.Lyrics, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.lyrics))
        }
        TextButton(onClick = onStartRadio) {
            Icon(Icons.Default.Radio, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.start_radio))
        }
        TextButton(onClick = onOpenQueue) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.queue))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerSheet(
    current: SleepTimerState,
    onDismiss: () -> Unit,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfTrack: () -> Unit,
    onCancel: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                text = stringResource(R.string.sleep_timer),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            HorizontalDivider()
            listOf(15, 30, 45, 60).forEach { mins ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectMinutes(mins) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.sleep_timer_minutes, mins), style = MaterialTheme.typography.bodyLarge)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSelectEndOfTrack)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.sleep_timer_end_track), style = MaterialTheme.typography.bodyLarge)
            }
            if (current.active) {
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onCancel)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.sleep_timer_off),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun SeekBar(player: Player) {
    var pos by remember { mutableLongStateOf(player.currentPosition.coerceAtLeast(0L)) }
    var duration by remember { mutableLongStateOf(player.duration.coerceAtLeast(0L)) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var playing by remember(player) { mutableStateOf(player.isPlaying) }

    DisposableEffect(player) {
        fun snap() {
            duration = player.duration.coerceAtLeast(0L)
            pos = player.currentPosition.coerceIn(0L, duration.coerceAtLeast(0L))
            playing = player.isPlaying
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = snap()
            override fun onPlaybackStateChanged(playbackState: Int) = snap()
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) = snap()
        }
        player.addListener(listener)
        snap()
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(player, playing) {
        if (!playing) return@LaunchedEffect
        while (true) {
            duration = player.duration.coerceAtLeast(0L)
            pos = player.currentPosition.coerceIn(0L, duration.coerceAtLeast(0L))
            delay(400L)
        }
    }

    Slider(
        value = dragging ?: pos.toFloat(),
        onValueChange = { dragging = it },
        enabled = duration > 0L,
        valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
        onValueChangeFinished = {
            dragging?.let {
                pos = it.toLong()
                player.seekTo(pos)
            }
            dragging = null
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = formatMillis(dragging?.toLong() ?: pos),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = formatMillis(duration),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    tracks: List<Track>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onJumpTo: (Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onRemove: (Int) -> Unit,
    onClear: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.78f)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${stringResource(R.string.queue)} · ${tracks.size}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (tracks.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text(stringResource(R.string.clear_queue))
                    }
                }
            }
            HorizontalDivider()
            if (tracks.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.queue_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(
                        count = tracks.size,
                        key = { index -> "${tracks[index].id}_$index" },
                        contentType = { "queue_row" },
                    ) { index ->
                        val track = tracks[index]
                        SongRow(
                            track = track,
                            active = index == currentIndex,
                            onClick = { onJumpTo(index) },
                            trailing = {
                                IconButton(
                                    enabled = index > 0,
                                    onClick = { onMove(index, index - 1) },
                                ) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.move_up)) }
                                IconButton(
                                    enabled = index < tracks.lastIndex,
                                    onClick = { onMove(index, index + 1) },
                                ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.move_down)) }
                                IconButton(onClick = { onRemove(index) }) {
                                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.remove))
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
