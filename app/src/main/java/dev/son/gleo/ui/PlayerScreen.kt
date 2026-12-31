// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import dev.son.gleo.R
import dev.son.gleo.lyrics.LyricsRepository
import dev.son.gleo.model.Track
import dev.son.gleo.playback.AudioPipelineInfo
import dev.son.gleo.playback.SleepTimerMode
import dev.son.gleo.playback.SleepTimerState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

@Composable
fun MiniPlayerBar(
    track: Track,
    playing: Boolean,
    loading: Boolean,
    hasError: Boolean,
    hasPrev: Boolean,
    hasNext: Boolean,
    signedIn: Boolean,
    isLiked: Boolean,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
) {
    val haptics = rememberGleoHaptics()
    val density = LocalDensity.current
    val swipeSkipPx = with(density) { 56.dp.toPx() }
    val swipeUpPx = with(density) { 36.dp.toPx() }
    val maxDragPx = with(density) { 110.dp.toPx() }
    var isPressed by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var dragTargetX by remember { mutableFloatStateOf(0f) }
    val pressScale = animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
        label = "miniPressScale",
    )
    val animatedDragX = animateFloatAsState(
        targetValue = dragTargetX,
        animationSpec = if (isDragging) snap() else spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
        label = "miniDragX",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Keep swipe/tap gesture handling strictly on the track-info area so the action
                // buttons (Like / Play-Pause / Next) remain 100% pure native IconButtons that
                // never shift or drop quick thumb taps.
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .graphicsLayer {
                            val s = pressScale.value
                            scaleX = s
                            scaleY = s
                        }
                        .pointerInput(hasPrev, hasNext) {
                            val slop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                isPressed = true
                                var axis = 0 // 0=tap, 1=horizontal skip, 2=vertical expand
                                var totalX = 0f
                                var expanded = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    val dx = change.position.x - down.position.x
                                    val dy = change.position.y - down.position.y
                                    if (axis == 0 && hypot(dx, dy) > slop) {
                                        axis = if (abs(dx) >= abs(dy)) 1 else 2
                                        isPressed = false
                                        isDragging = true
                                    }
                                    if (axis == 1) {
                                        change.consume()
                                        val resistance = if ((dx < 0 && !hasNext) || (dx > 0 && !hasPrev)) 0.25f else 1f
                                        totalX = (dx * resistance).coerceIn(-maxDragPx, maxDragPx)
                                        dragTargetX = totalX
                                    } else if (axis == 2 && !expanded && dy <= -swipeUpPx) {
                                        expanded = true
                                        change.consume()
                                        haptics.click()
                                        onExpand()
                                    }
                                }
                                isPressed = false
                                isDragging = false
                                if (axis == 0) {
                                    haptics.tick()
                                    onExpand()
                                } else if (axis == 1) {
                                    if (totalX <= -swipeSkipPx && hasNext) {
                                        haptics.tick()
                                        onNext()
                                    } else if (totalX >= swipeSkipPx && hasPrev) {
                                        haptics.tick()
                                        onPrev()
                                    }
                                }
                                dragTargetX = 0f
                            }
                        }
                        .padding(vertical = 2.dp),
                ) {
                    AnimatedContent(
                        targetState = track,
                        contentKey = { it.id },
                        transitionSpec = {
                            fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                val dx = animatedDragX.value
                                translationX = dx
                                alpha = (1f - abs(dx) / (maxDragPx * 1.9f)).coerceIn(0.45f, 1f)
                            },
                        label = "miniTrack",
                    ) { t ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ArtworkBox(t.artworkFor(226), Modifier.size(44.dp), cornerRadius = 8.dp, targetPx = 226)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = t.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (hasError) stringResource(R.string.playback_error) else t.artistText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (signedIn) {
                    LikeHeartButton(isLiked = isLiked, onClick = {
                        haptics.tick()
                        onToggleLike()
                    })
                }
                IconButton(
                    onClick = {
                        haptics.click()
                        onTogglePlay()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = when {
                            hasError -> Icons.Default.Refresh
                            playing -> Icons.Default.Pause
                            else -> Icons.Default.PlayArrow
                        },
                        contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                    )
                }
                IconButton(
                    onClick = {
                        haptics.tick()
                        onNext()
                    },
                    enabled = hasNext,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_track))
                }
            }
        }
    }
}

@Composable
private fun LikeHeartButton(
    isLiked: Boolean,
    onClick: () -> Unit,
) {
    val popScale = remember { Animatable(1f) }
    val ringProgress = remember { Animatable(1f) }
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(isLiked) {
        if (!initialized) {
            initialized = true
            return@LaunchedEffect
        }
        if (isLiked) {
            popScale.snapTo(0.82f)
            ringProgress.snapTo(0f)
            coroutineScope {
                launch {
                    popScale.animateTo(1.26f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium))
                    popScale.animateTo(1f, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow))
                }
                launch {
                    ringProgress.animateTo(1f, tween(durationMillis = 360))
                }
            }
        }
    }
    val pulseColor = MaterialTheme.colorScheme.primary
    IconButton(
        onClick = onClick,
        modifier = Modifier.drawBehind {
            val p = ringProgress.value
            if (p in 0.01f..0.99f) {
                val radius = size.minDimension * (0.28f + 0.34f * p)
                val alpha = (1f - p) * 0.52f
                drawCircle(
                    color = pulseColor.copy(alpha = alpha),
                    radius = radius,
                    style = Stroke(width = (2.4f * (1f - p) + 0.8f).dp.toPx()),
                )
            }
        },
    ) {
        Icon(
            imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            contentDescription = stringResource(if (isLiked) R.string.unlike else R.string.like),
            tint = if (isLiked) pulseColor else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer {
                scaleX = popScale.value
                scaleY = popScale.value
            },
        )
    }
}

@Composable
private fun TactilePlayButton(
    playing: Boolean,
    hasError: Boolean,
    size: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    val haptics = rememberGleoHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "playPress",
    )
    val cornerRadius by animateDpAsState(
        targetValue = if (playing && !hasError) size * 0.30f else size * 0.5f,
        animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
        label = "playCorner",
    )
    FilledIconButton(
        onClick = {
            haptics.click()
            onClick()
        },
        interactionSource = interactionSource,
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            },
        shape = RoundedCornerShape(cornerRadius),
    ) {
        Icon(
            imageVector = when {
                hasError -> Icons.Default.Refresh
                playing -> Icons.Default.Pause
                else -> Icons.Default.PlayArrow
            },
            contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun SwipeableArtwork(
    track: Track,
    playing: Boolean,
    hasPrev: Boolean,
    hasNext: Boolean,
    slideDir: Int,
    size: Dp,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onDragDownDelta: (Float) -> Unit,
    onDragDownRelease: () -> Unit,
) {
    val haptics = rememberGleoHaptics()
    val density = LocalDensity.current
    val swipeSkipPx = with(density) { 72.dp.toPx() }
    val maxDragPx = with(density) { 170.dp.toPx() }
    var isDragging by remember { mutableStateOf(false) }
    var dragTargetX by remember { mutableFloatStateOf(0f) }
    val animatedDragX = animateFloatAsState(
        targetValue = dragTargetX,
        animationSpec = if (isDragging) snap() else spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
        label = "artworkDragX",
    )

    val playScale = animateFloatAsState(
        targetValue = if (playing) 1f else 0.93f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 340f),
        label = "artworkPlayScale",
    )

    Box(
        modifier = Modifier
            .size(size)
            .pointerInput(hasPrev, hasNext) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var axis = 0 // 0=undecided, 1=horizontal skip, 2=vertical dismiss, -1=pass to scroll
                    var totalX = 0f
                    var lastY = down.position.y
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        val stepY = change.position.y - lastY
                        lastY = change.position.y
                        if (axis == 0 && hypot(dx, dy) > slop) {
                            axis = when {
                                abs(dx) >= abs(dy) -> 1
                                dy > 0f -> 2
                                else -> -1
                            }
                            if (axis == 1) isDragging = true
                        }
                        if (axis == 1) {
                            change.consume()
                            val resistance = if ((dx < 0 && !hasNext) || (dx > 0 && !hasPrev)) 0.28f else 1f
                            totalX = (dx * resistance).coerceIn(-maxDragPx, maxDragPx)
                            dragTargetX = totalX
                        } else if (axis == 2) {
                            change.consume()
                            onDragDownDelta(stepY)
                        }
                    }
                    isDragging = false
                    if (axis == 1) {
                        if (totalX <= -swipeSkipPx && hasNext) {
                            haptics.tick()
                            onNext()
                        } else if (totalX >= swipeSkipPx && hasPrev) {
                            haptics.tick()
                            onPrev()
                        }
                        dragTargetX = 0f
                    } else if (axis == 2) {
                        onDragDownRelease()
                    }
                }
            }
            .graphicsLayer {
                val dx = animatedDragX.value
                val ps = playScale.value
                translationX = dx
                rotationZ = (dx / 48f).coerceIn(-4f, 4f)
                scaleX = ps
                scaleY = ps
                alpha = (1f - abs(dx) / (maxDragPx * 2.4f)).coerceIn(0.6f, 1f)
            },
    ) {
        AnimatedContent(
            targetState = track.artworkFor(720),
            transitionSpec = {
                val dir = if (slideDir >= 0) 1 else -1
                (slideInHorizontally(tween(240)) { dir * (it / 5) } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(180)) { -dir * (it / 6) } + fadeOut(tween(140)))
            },
            label = "artworkTransition",
        ) { artUrl ->
            ArtworkBox(
                url = artUrl,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 20.dp,
                targetPx = 720,
                highQuality = true,
            )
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
    canShuffle: Boolean,
    shuffleEnabled: Boolean,
    smartShuffleEnabled: Boolean,
    repeatMode: Int,
    sleepTimer: SleepTimerState,
    signedIn: Boolean,
    isLiked: Boolean,
    audioInfo: AudioPipelineInfo = AudioPipelineInfo(),
    onToggleHfrx: () -> Unit = {},
    onCollapse: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onSwipePrev: () -> Unit = onPrev,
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
    onOpenArtist: () -> Unit = {},
    onOpenMore: () -> Unit = {},
) {
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var sleepSheetOpen by remember { mutableStateOf(false) }
    var slideDir by remember { mutableIntStateOf(1) }
    val haptics = rememberGleoHaptics()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    var isCollapsingDrag by remember { mutableStateOf(false) }
    var collapseTargetY by remember { mutableFloatStateOf(0f) }
    val animatedCollapseY = animateFloatAsState(
        targetValue = collapseTargetY,
        animationSpec = if (isCollapsingDrag) snap() else spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
        label = "collapseY",
    )

    fun handleDragDownDelta(dy: Float) {
        isCollapsingDrag = true
        collapseTargetY = (collapseTargetY + dy).coerceAtLeast(0f)
    }

    fun handleDragDownRelease() {
        isCollapsingDrag = false
        if (collapseTargetY >= dismissThresholdPx) {
            haptics.tick()
            onCollapse()
        }
        collapseTargetY = 0f
    }

    val triggerPrev = {
        slideDir = -1
        onPrev()
    }
    val triggerSwipePrev = {
        slideDir = -1
        onSwipePrev()
    }
    val triggerNext = {
        slideDir = 1
        onNext()
    }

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

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val cy = animatedCollapseY.value
                translationY = cy
                alpha = (1f - cy / 1500f).coerceIn(0.65f, 1f)
            },
        color = bgColor,
    ) {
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
                // Drag handle + Top bar (swipe down anywhere on header collapses player smoothly)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            val slop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var draggingDown = false
                                var lastY = down.position.y
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    val dy = change.position.y - down.position.y
                                    val stepY = change.position.y - lastY
                                    lastY = change.position.y
                                    if (!draggingDown && dy > slop && abs(dy) > abs(change.position.x - down.position.x)) {
                                        draggingDown = true
                                    }
                                    if (draggingDown) {
                                        change.consume()
                                        handleDragDownDelta(stepY)
                                    }
                                }
                                if (draggingDown) handleDragDownRelease()
                            }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp, bottom = 2.dp)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {
                        haptics.tick()
                        onCollapse()
                    }) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.collapse_player))
                    }
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (showLyrics) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (track.artistText.isNotBlank()) {
                                Text(
                                    text = track.artistText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            // Single clean audio pipeline pill — tap to A/B toggle Default <-> Gleo HFR-X
                            val speakerLabel = stringResource(R.string.audio_route_speaker)
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable {
                                        haptics.tick()
                                        onToggleHfrx()
                                    },
                                color = when {
                                    audioInfo.hfrxActive -> MaterialTheme.colorScheme.primaryContainer
                                    audioInfo.hfrxEnabled -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)
                                },
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text(
                                    text = audioInfo.badgeText(speakerLabel = speakerLabel),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (audioInfo.hfrxActive) FontWeight.SemiBold else FontWeight.Normal,
                                    color = when {
                                        audioInfo.hfrxActive -> MaterialTheme.colorScheme.onPrimaryContainer
                                        audioInfo.hfrxEnabled -> MaterialTheme.colorScheme.onSecondaryContainer
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                            if (sleepTimer.active) {
                                Text(
                                    text = if (sleepTimer.mode == SleepTimerMode.MINUTES) {
                                        formatMillis(sleepTimer.remainingMs)
                                    } else {
                                        stringResource(R.string.sleep_timer_end_track)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                    IconButton(onClick = { sleepSheetOpen = true }) {
                        Icon(
                            imageVector = Icons.Default.Bedtime,
                            contentDescription = stringResource(R.string.sleep_timer),
                            tint = if (sleepTimer.active) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = showLyrics,
                transitionSpec = {
                    (fadeIn(tween(220)) + scaleIn(initialScale = 0.97f, animationSpec = tween(220))) togetherWith
                        fadeOut(tween(150))
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "playerLyricsSwitch",
            ) { lyricsVisible ->
                if (lyricsVisible) {
                    Column(modifier = Modifier.fillMaxSize()) {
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
                            hasNext = hasNext,
                            onTogglePlay = onTogglePlay,
                            onPrev = triggerPrev,
                            onNext = triggerNext,
                            onCloseLyrics = { showLyrics = false },
                            onOpenQueue = onOpenQueue,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                } else {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val isLandscape = maxWidth > maxHeight && maxWidth >= 480.dp
                        if (isLandscape) {
                            val artSide = minOf(maxHeight - 16.dp, maxWidth * 0.42f)
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SwipeableArtwork(
                                    track = track,
                                    playing = playing,
                                    hasPrev = hasPrev,
                                    hasNext = hasNext,
                                    slideDir = slideDir,
                                    size = artSide,
                                    onPrev = triggerSwipePrev,
                                    onNext = triggerNext,
                                    onDragDownDelta = ::handleDragDownDelta,
                                    onDragDownRelease = ::handleDragDownRelease,
                                )
                                Spacer(Modifier.width(24.dp))
                                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                                    PlayerControlsBlock(
                                        player = player,
                                        track = track,
                                        playing = playing,
                                        loading = loading,
                                        hasError = hasError,
                                        hasNext = hasNext,
                                        canShuffle = canShuffle,
                                        shuffleEnabled = shuffleEnabled,
                                        smartShuffleEnabled = smartShuffleEnabled,
                                        repeatMode = repeatMode,
                                        signedIn = signedIn,
                                        isLiked = isLiked,
                                        onTogglePlay = onTogglePlay,
                                        onPrev = triggerPrev,
                                        onNext = triggerNext,
                                        onCycleShuffle = onCycleShuffle,
                                        onCycleRepeat = onCycleRepeat,
                                        onToggleLike = onToggleLike,
                                        onAddToPlaylist = onAddToPlaylist,
                                        onOpenLyrics = { showLyrics = true },
                                        onStartRadio = onStartRadio,
                                        onOpenQueue = onOpenQueue,
                                        onOpenArtist = onOpenArtist,
                                        onOpenMore = onOpenMore,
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
                                SwipeableArtwork(
                                    track = track,
                                    playing = playing,
                                    hasPrev = hasPrev,
                                    hasNext = hasNext,
                                    slideDir = slideDir,
                                    size = artSide,
                                    onPrev = triggerSwipePrev,
                                    onNext = triggerNext,
                                    onDragDownDelta = ::handleDragDownDelta,
                                    onDragDownRelease = ::handleDragDownRelease,
                                )
                                Spacer(Modifier.height(22.dp))
                                PlayerControlsBlock(
                                    player = player,
                                    track = track,
                                    playing = playing,
                                    loading = loading,
                                    hasError = hasError,
                                    hasNext = hasNext,
                                    canShuffle = canShuffle,
                                    shuffleEnabled = shuffleEnabled,
                                    smartShuffleEnabled = smartShuffleEnabled,
                                    repeatMode = repeatMode,
                                    signedIn = signedIn,
                                    isLiked = isLiked,
                                    onTogglePlay = onTogglePlay,
                                    onPrev = triggerPrev,
                                    onNext = triggerNext,
                                    onCycleShuffle = onCycleShuffle,
                                    onCycleRepeat = onCycleRepeat,
                                    onToggleLike = onToggleLike,
                                    onAddToPlaylist = onAddToPlaylist,
                                    onOpenLyrics = { showLyrics = true },
                                    onStartRadio = onStartRadio,
                                    onOpenQueue = onOpenQueue,
                                    onOpenArtist = onOpenArtist,
                                    onOpenMore = onOpenMore,
                                )
                                Spacer(Modifier.height(14.dp))
                            }
                        }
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
    hasNext: Boolean,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCloseLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCloseLyrics) {
            Icon(Icons.Default.Album, contentDescription = stringResource(R.string.now_playing))
        }
        IconButton(onClick = onPrev) {
            Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.prev_track), modifier = Modifier.size(30.dp))
        }
        TactilePlayButton(
            playing = playing,
            hasError = hasError,
            size = 56.dp,
            iconSize = 28.dp,
            onClick = onTogglePlay,
        )
        IconButton(onClick = onNext, enabled = hasNext) {
            Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_track), modifier = Modifier.size(30.dp))
        }
        IconButton(onClick = onOpenQueue) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = stringResource(R.string.queue))
        }
    }
}

@Composable
private fun PlayerControlsBlock(
    player: Player,
    track: Track,
    playing: Boolean,
    loading: Boolean,
    hasError: Boolean,
    hasNext: Boolean,
    canShuffle: Boolean,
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
    onOpenArtist: () -> Unit,
    onOpenMore: () -> Unit,
) {
    val haptics = rememberGleoHaptics()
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
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            haptics.tick()
                            onOpenArtist()
                        }
                        .padding(vertical = 2.dp),
                )
            }
        }
        if (signedIn) {
            LikeHeartButton(isLiked = isLiked, onClick = {
                haptics.tick()
                onToggleLike()
            })
            IconButton(onClick = onAddToPlaylist) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = stringResource(R.string.add_to_playlist))
            }
        }
        IconButton(onClick = {
            haptics.tick()
            onOpenMore()
        }) {
            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more))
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
        IconButton(
            enabled = canShuffle,
            onClick = {
                haptics.tick()
                onCycleShuffle()
            },
        ) {
            Icon(
                imageVector = if (smartShuffleEnabled) Icons.Default.AutoAwesome else Icons.Default.Shuffle,
                contentDescription = stringResource(if (smartShuffleEnabled) R.string.smart_shuffle else R.string.shuffle),
                tint = when {
                    !canShuffle -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)
                    shuffleEnabled || smartShuffleEnabled -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        // Always enabled so tapping Previous on track #1 cleanly restarts from 0:00
        IconButton(
            onClick = {
                haptics.tick()
                onPrev()
            },
        ) {
            Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.prev_track), modifier = Modifier.size(34.dp))
        }
        TactilePlayButton(
            playing = playing,
            hasError = hasError,
            size = 68.dp,
            iconSize = 34.dp,
            onClick = onTogglePlay,
        )
        IconButton(
            onClick = {
                haptics.tick()
                onNext()
            },
            enabled = hasNext,
        ) {
            Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_track), modifier = Modifier.size(34.dp))
        }
        IconButton(onClick = {
            haptics.tick()
            onCycleRepeat()
        }) {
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
                val queueListState = rememberLazyListState(
                    initialFirstVisibleItemIndex = (currentIndex - 1).coerceAtLeast(0),
                )
                LazyColumn(state = queueListState, contentPadding = PaddingValues(bottom = 24.dp)) {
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
                            modifier = Modifier.animateItem(),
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
