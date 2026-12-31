// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.son.gleo.R
import dev.son.gleo.model.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

internal data class QueueEntry(
    val uid: Long,
    val track: Track,
)

/**
 * Reconciles a new track list against existing [QueueEntry] items while preserving stable
 * per-row UIDs for surviving tracks (preventing Compose LazyColumn key flicker during
 * drag-and-drop commits and swipe removals).
 */
internal fun reconcileQueueEntries(
    existing: List<QueueEntry>,
    incoming: List<Track>,
    nextUid: () -> Long,
): List<QueueEntry> {
    if (existing.size == incoming.size &&
        existing.indices.all { existing[it].track.id == incoming[it].id }
    ) {
        return existing.mapIndexed { i, entry ->
            if (entry.track == incoming[i]) entry else entry.copy(track = incoming[i])
        }
    }
    val pool = HashMap<String, ArrayDeque<Long>>(existing.size)
    for (entry in existing) {
        pool.getOrPut(entry.track.id) { ArrayDeque() }.addLast(entry.uid)
    }
    return incoming.map { track ->
        val reused = pool[track.id]?.removeFirstOrNull()
        QueueEntry(uid = reused ?: nextUid(), track = track)
    }
}

internal fun <T> MutableList<T>.moveEntry(from: Int, to: Int) {
    if (from == to || from !in indices || to !in indices) return
    val item = removeAt(from)
    add(to, item)
}

@Stable
private class QueueReorderState(
    val listState: LazyListState,
    private val onCommitMove: (from: Int, to: Int) -> Unit,
    private val onHapticGrab: () -> Unit,
    private val onHapticSwap: () -> Unit,
) {
    private var uidCounter = 1L
    val entries = mutableStateListOf<QueueEntry>()

    var draggingUid by mutableStateOf<Long?>(null)
        private set
    var dragOffsetY by mutableFloatStateOf(0f)
        private set
    var activeUidDuringDrag by mutableStateOf<Long?>(null)
        private set

    private var dragStartIndex = -1
    private var dragCurrentIndex = -1
    private var expectedOrderAfterCommit: List<String>? = null

    val isDragging: Boolean get() = draggingUid != null

    fun syncFromExternal(tracks: List<Track>) {
        if (isDragging) return
        val pending = expectedOrderAfterCommit
        if (pending != null) {
            if (tracks.map { it.id } == pending) {
                expectedOrderAfterCommit = null
            } else {
                // Player timeline hasn't caught up yet; wait for the matching emission unless size changed unexpectedly.
                if (tracks.size == pending.size) return
                expectedOrderAfterCommit = null
            }
        }
        val reconciled = reconcileQueueEntries(entries.toList(), tracks) { uidCounter++ }
        entries.clear()
        entries.addAll(reconciled)
    }

    fun startDrag(uid: Long, currentPlayingIndex: Int) {
        if (entries.size <= 1) return
        val idx = entries.indexOfFirst { it.uid == uid }
        if (idx < 0) return
        expectedOrderAfterCommit = null
        draggingUid = uid
        dragStartIndex = idx
        dragCurrentIndex = idx
        dragOffsetY = 0f
        activeUidDuringDrag = entries.getOrNull(currentPlayingIndex)?.uid
        onHapticGrab()
    }

    fun onDragDelta(deltaY: Float) {
        if (draggingUid == null) return
        dragOffsetY += deltaY
        checkForSwap()
    }

    fun adjustForAutoScroll(scrolledPx: Float) {
        if (draggingUid == null || scrolledPx == 0f) return
        dragOffsetY += scrolledPx
        checkForSwap()
    }

    fun checkForSwap() {
        val uid = draggingUid ?: return
        val layoutInfo = listState.layoutInfo
        val currentInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == uid } ?: return
        // Wait for Compose to commit layout after the previous swap before testing another swap (0 jitter).
        if (currentInfo.index != dragCurrentIndex) return
        val draggedCenterY = currentInfo.offset + dragOffsetY + currentInfo.size / 2f

        if (dragOffsetY > 0f) {
            val nextIdx = dragCurrentIndex + 1
            if (nextIdx in entries.indices) {
                val targetInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == nextIdx }
                if (targetInfo != null && draggedCenterY > targetInfo.offset + targetInfo.size / 2f) {
                    swapAt(dragCurrentIndex, nextIdx, offsetCompensation = -targetInfo.size.toFloat())
                }
            }
        } else if (dragOffsetY < 0f) {
            val prevIdx = dragCurrentIndex - 1
            if (prevIdx in entries.indices) {
                val targetInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == prevIdx }
                if (targetInfo != null && draggedCenterY < targetInfo.offset + targetInfo.size / 2f) {
                    swapAt(dragCurrentIndex, prevIdx, offsetCompensation = targetInfo.size.toFloat())
                }
            }
        }
    }

    private fun swapAt(from: Int, to: Int, offsetCompensation: Float) {
        val firstVisible = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        entries.moveEntry(from, to)
        dragCurrentIndex = to
        dragOffsetY += offsetCompensation
        // Prevent LazyColumn from jumping the viewport when swapping the top visible anchor item.
        if (from == firstVisible || to == firstVisible || from == 0 || to == 0) {
            listState.requestScrollToItem(firstVisible, firstOffset)
        }
        onHapticSwap()
    }

    fun finishDrag() {
        val start = dragStartIndex
        val end = dragCurrentIndex
        val moved = draggingUid != null && start >= 0 && end >= 0 && start != end
        if (moved) {
            expectedOrderAfterCommit = entries.map { it.track.id }
        }
        draggingUid = null
        dragOffsetY = 0f
        dragStartIndex = -1
        dragCurrentIndex = -1
        activeUidDuringDrag = null
        if (moved) {
            onCommitMove(start, end)
        }
    }

    fun cancelDrag() {
        val start = dragStartIndex
        val end = dragCurrentIndex
        if (draggingUid != null && start >= 0 && end >= 0 && start != end) {
            entries.moveEntry(end, start)
        }
        draggingUid = null
        dragOffsetY = 0f
        dragStartIndex = -1
        dragCurrentIndex = -1
        activeUidDuringDrag = null
    }

    fun removeLocally(uid: Long): Pair<Int, Track>? {
        val idx = entries.indexOfFirst { it.uid == uid }
        if (idx < 0) return null
        val removed = entries.removeAt(idx)
        expectedOrderAfterCommit = entries.map { it.track.id }
        return idx to removed.track
    }

    fun computeAutoScrollStep(edgeZonePx: Float, maxSpeedPx: Float): Float {
        val uid = draggingUid ?: return 0f
        val layoutInfo = listState.layoutInfo
        val info = layoutInfo.visibleItemsInfo.firstOrNull { it.key == uid } ?: return 0f
        val top = info.offset + dragOffsetY
        val bottom = top + info.size
        val viewStart = layoutInfo.viewportStartOffset.toFloat()
        val viewEnd = layoutInfo.viewportEndOffset.toFloat()
        return when {
            bottom > viewEnd - edgeZonePx && listState.canScrollForward -> {
                val depth = ((bottom - (viewEnd - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1.5f)
                maxSpeedPx * depth
            }
            top < viewStart + edgeZonePx && listState.canScrollBackward -> {
                val depth = (((viewStart + edgeZonePx) - top) / edgeZonePx).coerceIn(0f, 1.5f)
                -maxSpeedPx * depth
            }
            else -> 0f
        }
    }
}

private data class RemovedQueueItem(
    val index: Int,
    val track: Track,
    val token: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    tracks: List<Track>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onJumpTo: (Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onRemove: (Int) -> Unit,
    onRestoreAt: (index: Int, track: Track) -> Unit,
    onClear: () -> Unit,
) {
    val haptics = rememberGleoHaptics()
    val density = LocalDensity.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val queueListState = rememberLazyListState(
        initialFirstVisibleItemIndex = (currentIndex - 1).coerceAtLeast(0),
    )

    val latestOnMove by rememberUpdatedState(onMove)
    val latestCurrentIndex by rememberUpdatedState(currentIndex)
    val reorderState = remember(queueListState) {
        QueueReorderState(
            listState = queueListState,
            onCommitMove = { from, to -> latestOnMove(from, to) },
            onHapticGrab = { haptics.click() },
            onHapticSwap = { haptics.tick() },
        )
    }

    LaunchedEffect(tracks) {
        reorderState.syncFromExternal(tracks)
    }
    // Ensure initial frame already has tracks populated on first composition
    if (reorderState.entries.isEmpty() && tracks.isNotEmpty() && !reorderState.isDragging) {
        reorderState.syncFromExternal(tracks)
    }

    // Smooth auto-scroll when dragging a row near the top or bottom edge of the sheet
    LaunchedEffect(reorderState.draggingUid) {
        if (reorderState.draggingUid == null) return@LaunchedEffect
        val edgePx = with(density) { 68.dp.toPx() }
        val maxSpeedPx = with(density) { 16.dp.toPx() }
        while (reorderState.isDragging) {
            val step = reorderState.computeAutoScrollStep(edgePx, maxSpeedPx)
            if (step != 0f) {
                val consumed = queueListState.scrollBy(step)
                if (consumed != 0f) {
                    reorderState.adjustForAutoScroll(consumed)
                }
            }
            delay(16L)
        }
    }

    var undoItem by remember { mutableStateOf<RemovedQueueItem?>(null) }
    var undoToken by remember { mutableLongStateOf(0L) }
    LaunchedEffect(undoItem?.token) {
        if (undoItem != null) {
            delay(4_000L)
            undoItem = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !reorderState.isDragging,
    ) {
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.82f)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${stringResource(R.string.queue)} · ${reorderState.entries.size}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    if (reorderState.entries.size > 1) {
                        Text(
                            text = stringResource(R.string.queue_gestures_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (reorderState.entries.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text(stringResource(R.string.clear_queue))
                    }
                }
            }

            AnimatedVisibility(
                visible = undoItem != null,
                enter = expandVertically(tween(180)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
            ) {
                undoItem?.let { removed ->
                    Surface(
                        color = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.queue_removed_track, removed.track.title),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    haptics.tick()
                                    onRestoreAt(removed.index, removed.track)
                                    undoItem = null
                                },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.inversePrimary,
                                ),
                            ) {
                                Text(stringResource(R.string.undo), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            if (reorderState.entries.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.queue_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    state = queueListState,
                    userScrollEnabled = !reorderState.isDragging,
                    contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(
                        items = reorderState.entries,
                        key = { _, entry -> entry.uid },
                        contentType = { _, _ -> "queue_row" },
                    ) { index, entry ->
                        val isDragged = reorderState.draggingUid == entry.uid
                        val isActive = if (reorderState.isDragging) {
                            entry.uid == reorderState.activeUidDuringDrag
                        } else {
                            index == currentIndex
                        }
                        val rowModifier = if (isDragged) {
                            Modifier.zIndex(2f)
                        } else {
                            Modifier.animateItem(
                                placementSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMedium,
                                )
                            )
                        }
                        DraggableQueueRow(
                            entry = entry,
                            isActive = isActive,
                            isDragged = isDragged,
                            anyDragging = reorderState.isDragging,
                            dragOffsetY = if (isDragged) reorderState.dragOffsetY else 0f,
                            modifier = rowModifier,
                            onTapPlay = {
                                if (!reorderState.isDragging) {
                                    haptics.tick()
                                    val liveIdx = reorderState.entries.indexOfFirst { it.uid == entry.uid }
                                    if (liveIdx >= 0) onJumpTo(liveIdx)
                                }
                            },
                            onStartDrag = { reorderState.startDrag(entry.uid, latestCurrentIndex) },
                            onDragDelta = { dy -> reorderState.onDragDelta(dy) },
                            onFinishDrag = { reorderState.finishDrag() },
                            onCancelDrag = { reorderState.cancelDrag() },
                            onSwipeRemove = {
                                val removed = reorderState.removeLocally(entry.uid)
                                if (removed != null) {
                                    haptics.click()
                                    onRemove(removed.first)
                                    undoToken += 1L
                                    undoItem = RemovedQueueItem(removed.first, removed.second, undoToken)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DraggableQueueRow(
    entry: QueueEntry,
    isActive: Boolean,
    isDragged: Boolean,
    anyDragging: Boolean,
    dragOffsetY: Float,
    modifier: Modifier = Modifier,
    onTapPlay: () -> Unit,
    onStartDrag: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onFinishDrag: () -> Unit,
    onCancelDrag: () -> Unit,
    onSwipeRemove: () -> Unit,
) {
    val haptics = rememberGleoHaptics()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val deleteThresholdPx = with(density) { 96.dp.toPx() }
    val maxSwipePx = with(density) { 260.dp.toPx() }

    val swipeOffsetX = remember(entry.uid) { Animatable(0f) }
    var swiping by remember(entry.uid) { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isDragged) 1.022f else 1f,
        animationSpec = if (isDragged) spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium) else snap(),
        label = "queueDragScale",
    )
    val elevation by animateDpAsState(
        targetValue = if (isDragged) 10.dp else 0.dp,
        animationSpec = tween(140),
        label = "queueDragElev",
    )

    val latestAnyDragging by rememberUpdatedState(anyDragging)
    val latestOnSwipeRemove by rememberUpdatedState(onSwipeRemove)
    val latestOnStartDrag by rememberUpdatedState(onStartDrag)
    val latestOnDragDelta by rememberUpdatedState(onDragDelta)
    val latestOnFinishDrag by rememberUpdatedState(onFinishDrag)
    val latestOnCancelDrag by rememberUpdatedState(onCancelDrag)

    val track = entry.track
    val swipeProgress = (-swipeOffsetX.value / deleteThresholdPx).coerceIn(0f, 1.25f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .graphicsLayer {
                translationY = dragOffsetY
                scaleX = scale
                scaleY = scale
            },
    ) {
        // Red swipe-to-remove reveal background (only drawn when actually swiped)
        if (swipeOffsetX.value < -2f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        MaterialTheme.colorScheme.errorContainer.copy(
                            alpha = (0.35f + 0.65f * swipeProgress.coerceAtMost(1f)),
                        )
                    )
                    .padding(end = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = stringResource(R.string.remove),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.graphicsLayer {
                        val s = 0.78f + 0.32f * swipeProgress.coerceAtMost(1f)
                        scaleX = s
                        scaleY = s
                    },
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = when {
                isDragged -> MaterialTheme.colorScheme.surfaceContainerHighest
                isActive -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                else -> MaterialTheme.colorScheme.surfaceContainerLow
            },
            tonalElevation = if (isDragged) 6.dp else 0.dp,
            shadowElevation = elevation,
            border = if (isDragged) {
                BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
            } else {
                null
            },
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = swipeOffsetX.value
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Main track info area: Tap to jump, Swipe left to remove, Long-press to drag!
                var bodyCoords by remember(entry.uid) { mutableStateOf<LayoutCoordinates?>(null) }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .onGloballyPositioned { bodyCoords = it }
                        .clickable(enabled = !anyDragging && !swiping, onClick = onTapPlay)
                        .pointerInput(entry.uid) {
                            var lastRootY = 0f
                            detectDragGesturesAfterLongPress(
                                onDragStart = { startLocal ->
                                    if (!swiping) {
                                        lastRootY = (bodyCoords?.takeIf { it.isAttached }?.localToRoot(startLocal) ?: startLocal).y
                                        latestOnStartDrag()
                                    }
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val curRootY = (bodyCoords?.takeIf { it.isAttached }?.localToRoot(change.position) ?: change.position).y
                                    val dy = curRootY - lastRootY
                                    lastRootY = curRootY
                                    if (dy != 0f) latestOnDragDelta(dy)
                                },
                                onDragEnd = { latestOnFinishDrag() },
                                onDragCancel = { latestOnCancelDrag() },
                            )
                        }
                        .pointerInput(entry.uid) {
                            val slop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (latestAnyDragging) return@awaitEachGesture
                                val startRoot = bodyCoords?.takeIf { it.isAttached }?.localToRoot(down.position) ?: down.position
                                var lockedHorizontal = false
                                var crossedThreshold = false
                                var lastDx = 0f
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    if (latestAnyDragging) {
                                        if (lockedHorizontal) {
                                            swiping = false
                                            scope.launch { swipeOffsetX.snapTo(0f) }
                                        }
                                        return@awaitEachGesture
                                    }
                                    val curRoot = bodyCoords?.takeIf { it.isAttached }?.localToRoot(change.position) ?: change.position
                                    val dx = curRoot.x - startRoot.x
                                    val dy = curRoot.y - startRoot.y
                                    if (!lockedHorizontal && hypot(dx, dy) > slop) {
                                        if (dx < 0f && abs(dx) > abs(dy) * 1.15f) {
                                            lockedHorizontal = true
                                            swiping = true
                                        } else {
                                            return@awaitEachGesture
                                        }
                                    }
                                    if (lockedHorizontal) {
                                        change.consume()
                                        val clamped = dx.coerceIn(-maxSwipePx, 0f)
                                        lastDx = clamped
                                        scope.launch { swipeOffsetX.snapTo(clamped) }
                                        val nowCrossed = clamped <= -deleteThresholdPx
                                        if (nowCrossed != crossedThreshold) {
                                            crossedThreshold = nowCrossed
                                            if (nowCrossed) haptics.tick()
                                        }
                                    }
                                }
                                if (lockedHorizontal) {
                                    swiping = false
                                    if (lastDx <= -deleteThresholdPx) {
                                        scope.launch {
                                            swipeOffsetX.animateTo(-maxSwipePx * 1.4f, tween(150))
                                            latestOnSwipeRemove()
                                        }
                                    } else {
                                        scope.launch {
                                            swipeOffsetX.animateTo(
                                                0f,
                                                spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.size(48.dp)) {
                        ArtworkBox(
                            url = track.artworkFor(226),
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 8.dp,
                            targetPx = 226,
                        )
                        if (isActive) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.45f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = stringResource(R.string.now_playing),
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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
                }

                // Instant 0-ms drag handle on the right — tracks root-window Y so holding still never vibrates.
                var handleCoords by remember(entry.uid) { mutableStateOf<LayoutCoordinates?>(null) }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .onGloballyPositioned { handleCoords = it }
                        .pointerInput(entry.uid) {
                            var lastRootY = 0f
                            detectDragGestures(
                                onDragStart = { startLocal ->
                                    lastRootY = (handleCoords?.takeIf { it.isAttached }?.localToRoot(startLocal) ?: startLocal).y
                                    latestOnStartDrag()
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val curRootY = (handleCoords?.takeIf { it.isAttached }?.localToRoot(change.position) ?: change.position).y
                                    val dy = curRootY - lastRootY
                                    lastRootY = curRootY
                                    if (dy != 0f) latestOnDragDelta(dy)
                                },
                                onDragEnd = { latestOnFinishDrag() },
                                onDragCancel = { latestOnCancelDrag() },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.DragHandle,
                        contentDescription = stringResource(R.string.queue_drag_handle),
                        tint = if (isDragged) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                        },
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}
