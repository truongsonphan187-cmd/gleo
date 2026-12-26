// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import dev.son.ytmmobile.R
import dev.son.ytmmobile.lyrics.*
import dev.son.ytmmobile.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight drifting ambient backdrop for the Karaoke Lyrics screen.
 * Pre-allocates both radial gradient shaders in drawWithCache and translates them on GPU
 * so animation frames perform zero heap/shader allocations.
 */
@Composable
fun AmbientLyricsBackdrop(
    accent: Color,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "ambientBackdrop")
    val phaseState = transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "driftPhase",
    )
    val baseBg = MaterialTheme.colorScheme.background
    val blobAlpha = if (darkTheme) 0.28f else 0.16f

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val r1 = size.maxDimension * 0.62f
                val r2 = size.maxDimension * 0.56f
                val brush1 = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = blobAlpha), Color.Transparent),
                    center = Offset.Zero,
                    radius = r1,
                )
                val brush2 = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = blobAlpha * 0.72f), Color.Transparent),
                    center = Offset.Zero,
                    radius = r2,
                )
                onDrawBehind {
                    val phase = phaseState.value
                    drawRect(baseBg)
                    val cx1 = size.width * (0.35f + 0.18f * cos(phase))
                    val cy1 = size.height * (0.28f + 0.12f * sin(phase))
                    withTransform({ translate(cx1, cy1) }) {
                        drawCircle(brush = brush1, radius = r1, center = Offset.Zero)
                    }
                    val cx2 = size.width * (0.68f + 0.16f * sin(phase * 0.8f))
                    val cy2 = size.height * (0.72f + 0.14f * cos(phase * 0.8f))
                    withTransform({ translate(cx2, cy2) }) {
                        drawCircle(brush = brush2, radius = r2, center = Offset.Zero)
                    }
                }
            }
    )
}

@Composable
fun KaraokeLyricsPanel(
    player: Player,
    track: Track,
    repo: LyricsRepository,
    targetLang: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    var loading by remember(track.id) { mutableStateOf(true) }
    var sources by remember(track.id) { mutableStateOf<List<LyricsTrack>>(emptyList()) }
    var selectedIdx by remember(track.id) { mutableIntStateOf(0) }
    var offsetMs by remember(track.id) { mutableIntStateOf(repo.getOffsetMs(track.id)) }
    var showTranslate by remember { mutableStateOf(false) }
    var showRoman by remember { mutableStateOf(true) }
    var showTimingBar by remember { mutableStateOf(false) }
    var sourceMenuOpen by remember { mutableStateOf(false) }
    var extras by remember(track.id) { mutableStateOf<LyricExtras?>(null) }

    LaunchedEffect(track.id) {
        loading = true
        val dur = player.duration.coerceAtLeast(0L).toInt()
        val fetched = repo.fetch(track, dur)
        sources = fetched.sources
        selectedIdx = 0
        loading = false
    }

    val activeSource = sources.getOrNull(selectedIdx)

    // Fetch translation / romanization lazily when enabled or when source has non-Latin lines.
    LaunchedEffect(track.id, activeSource?.providerKey, showTranslate, showRoman, targetLang) {
        val src = activeSource ?: return@LaunchedEffect
        val lineTexts = src.lines.map { it.text }
        val needsRoman = showRoman && src.lines.any { it.romanization == null && LyricsTranslator.hasNonLatinScript(it.text) }
        val needsTrans = showTranslate && src.lines.any { it.translation == null }
        if (!needsRoman && !needsTrans) {
            extras = null
            return@LaunchedEffect
        }
        extras = withContext(Dispatchers.IO) {
            repo.translator.fetchExtras(
                cacheKey = "${track.id}_${src.providerKey}",
                lines = lineTexts,
                sourceLang = src.language,
                targetLang = targetLang,
                wantTranslate = needsTrans,
                wantRomanize = needsRoman,
            )
        }
    }

    // Play-aware position ticker: only ticks while playing so paused lyrics use 0 CPU.
    // Reading positionState inside derivedStateOf + ActiveWordLine avoids recomposing inactive lines.
    val positionState = remember(track.id) { mutableIntStateOf(player.currentPosition.coerceAtLeast(0L).toInt()) }
    var playerIsPlaying by remember(player) { mutableStateOf(player.isPlaying) }

    DisposableEffect(player, track.id) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playerIsPlaying = isPlaying
                positionState.intValue = player.currentPosition.coerceAtLeast(0L).toInt()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                positionState.intValue = player.currentPosition.coerceAtLeast(0L).toInt()
            }
        }
        player.addListener(listener)
        playerIsPlaying = player.isPlaying
        positionState.intValue = player.currentPosition.coerceAtLeast(0L).toInt()
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(player, track.id, activeSource?.syncKind, playerIsPlaying) {
        if (!playerIsPlaying) return@LaunchedEffect
        val tickMs = if (activeSource?.syncKind == SyncKind.SYLLABLE || activeSource?.syncKind == SyncKind.WORD) 65L else 180L
        while (true) {
            positionState.intValue = player.currentPosition.coerceAtLeast(0L).toInt()
            delay(tickMs)
        }
    }

    val lines = activeSource?.lines.orEmpty()
    val isSynced = activeSource != null && activeSource.syncKind != SyncKind.UNSYNCED
    val activeLineIdx by remember(lines, isSynced, offsetMs) {
        derivedStateOf {
            if (!isSynced || lines.isEmpty()) -1
            else {
                val eff = positionState.intValue + offsetMs
                lines.indexOfLast { it.startMs <= eff }
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(activeLineIdx) {
        if (activeLineIdx >= 0 && !listState.isScrollInProgress) {
            listState.animateScrollToItem(
                index = (activeLineIdx - 2).coerceAtLeast(0),
            )
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Lyrics quick controls strip
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (sources.isNotEmpty()) {
                Box {
                    AssistChip(
                        onClick = { if (sources.size > 1) sourceMenuOpen = true },
                        label = {
                            Text(
                                text = activeSource?.providerName.orEmpty(),
                                maxLines = 1,
                            )
                        },
                        trailingIcon = if (sources.size > 1) {
                            { Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else null,
                    )
                    DropdownMenu(expanded = sourceMenuOpen, onDismissRequest = { sourceMenuOpen = false }) {
                        sources.forEachIndexed { idx, s ->
                            DropdownMenuItem(
                                text = { Text("${s.providerName} (${s.syncKind.name.lowercase()})") },
                                onClick = {
                                    selectedIdx = idx
                                    sourceMenuOpen = false
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            IconToggleButton(checked = showRoman, onCheckedChange = { showRoman = it }) {
                Icon(
                    imageVector = Icons.Default.Spellcheck,
                    contentDescription = stringResource(R.string.lyrics_romanize),
                    tint = if (showRoman) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconToggleButton(checked = showTranslate, onCheckedChange = { showTranslate = it }) {
                Icon(
                    imageVector = Icons.Default.Translate,
                    contentDescription = stringResource(R.string.lyrics_translate),
                    tint = if (showTranslate) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isSynced) {
                IconToggleButton(checked = showTimingBar, onCheckedChange = { showTimingBar = it }) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = stringResource(R.string.lyrics_offset),
                        tint = if (showTimingBar || offsetMs != 0) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (showTimingBar && isSynced) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.lyrics_offset_value, offsetMs / 1000f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            offsetMs = (offsetMs - 100).coerceAtLeast(-5_000)
                            repo.setOffsetMs(track.id, offsetMs)
                        }) { Text("-0.1s") }
                        TextButton(onClick = {
                            offsetMs = 0
                            repo.setOffsetMs(track.id, 0)
                        }) { Text("0") }
                        TextButton(onClick = {
                            offsetMs = (offsetMs + 100).coerceAtMost(5_000)
                            repo.setOffsetMs(track.id, offsetMs)
                        }) { Text("+0.1s") }
                    }
                }
            }
        }

        when {
            loading -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            lines.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.lyrics_unavailable),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(
                        items = lines,
                        key = { index, line -> "${index}_${line.startMs}" },
                        contentType = { _, line -> if (line.instrumental) "inst" else "lyric" },
                    ) { index, line ->
                        val isActive = index == activeLineIdx
                        val isPast = isSynced && index < activeLineIdx
                        val roman = if (showRoman) line.romanization ?: extras?.romanizations?.getOrNull(index) else null
                        val trans = if (showTranslate) line.translation ?: extras?.translations?.getOrNull(index) else null

                        LyricLineItem(
                            line = line,
                            effectivePosProvider = { positionState.intValue + offsetMs },
                            isActive = isActive,
                            isPast = isPast,
                            isSynced = isSynced,
                            accent = accent,
                            romanization = roman,
                            translation = trans,
                            onSeek = {
                                if (isSynced && !line.instrumental) {
                                    val seekTarget = (line.startMs - offsetMs).coerceAtLeast(0).toLong()
                                    player.seekTo(seekTarget)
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
private fun LyricLineItem(
    line: LyricLine,
    effectivePosProvider: () -> Int,
    isActive: Boolean,
    isPast: Boolean,
    isSynced: Boolean,
    accent: Color,
    romanization: String?,
    translation: String?,
    onSeek: () -> Unit,
) {
    if (line.instrumental) {
        val dotAlpha = if (isActive) 0.9f else 0.3f
        Text(
            text = "•  •  •",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = accent.copy(alpha = dotAlpha),
            modifier = Modifier.padding(vertical = 4.dp),
        )
        return
    }

    val onSurface = MaterialTheme.colorScheme.onSurface
    val activeColor = onSurface
    val sungWordColor = accent
    val unsungWordColor = onSurface.copy(alpha = 0.48f)
    val inactiveColor = when {
        !isSynced -> onSurface.copy(alpha = 0.9f)
        isPast -> onSurface.copy(alpha = 0.42f)
        else -> onSurface.copy(alpha = 0.56f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = isSynced, onClick = onSeek)
            .padding(vertical = 4.dp, horizontal = 4.dp),
    ) {
        if (isActive && line.parts.isNotEmpty()) {
            ActiveKaraokeWordText(
                parts = line.parts,
                effectivePosProvider = effectivePosProvider,
                activeColor = activeColor,
                sungWordColor = sungWordColor,
                unsungWordColor = unsungWordColor,
            )
        } else {
            Text(
                text = line.text,
                fontSize = if (isActive) 23.sp else 19.sp,
                lineHeight = if (isActive) 31.sp else 26.sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                color = if (isActive) activeColor else inactiveColor,
            )
        }

        if (!romanization.isNullOrBlank()) {
            Text(
                text = romanization,
                style = MaterialTheme.typography.bodySmall,
                color = if (isActive) accent.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (!translation.isNullOrBlank()) {
            Text(
                text = translation,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isActive) onSurface.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ActiveKaraokeWordText(
    parts: List<LyricPart>,
    effectivePosProvider: () -> Int,
    activeColor: Color,
    sungWordColor: Color,
    unsungWordColor: Color,
) {
    val posMs = effectivePosProvider()
    val annotated = buildAnnotatedString {
        for (part in parts) {
            val color = when {
                posMs >= part.endMs -> sungWordColor
                posMs >= part.startMs -> activeColor
                else -> unsungWordColor
            }
            withStyle(
                SpanStyle(
                    color = if (part.bg) color.copy(alpha = 0.72f) else color,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (part.bg) 17.sp else 23.sp,
                )
            ) {
                append(part.text)
            }
        }
    }
    Text(text = annotated, lineHeight = 31.sp)
}
