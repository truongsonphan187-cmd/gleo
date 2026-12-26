// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.son.ytmmobile.api.StreamResolver
import dev.son.ytmmobile.api.YtmApi
import dev.son.ytmmobile.settings.AppSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

enum class SleepTimerMode { OFF, MINUTES, END_OF_TRACK }

data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val remainingMs: Long = 0L,
) {
    val active: Boolean get() = mode != SleepTimerMode.OFF
}

/**
 * Coordinates Phase 2 smart playback features inside PlaybackService:
 * - Volume normalization (from YouTube loudnessDb)
 * - Smooth Crossfade envelope at track boundaries (Gapless when 0s)
 * - SponsorBlock automatic non-music segment skipping
 * - Prefer studio Audio over Music Videos ("Songs, not music videos")
 * - Smart Shuffle recommendation interleaving
 * - Background Sleep Timer (timed countdown or end-of-track)
 */
class SmartPlaybackController(
    private val player: Player,
    private val api: YtmApi,
    private val streams: StreamResolver,
    private val settings: AppSettings,
) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sponsorBlock = SponsorBlockClient()
    private val loudnessMap = ConcurrentHashMap<String, Float>()
    private val mvChecked = ConcurrentHashMap.newKeySet<String>()

    private var activeSegments: List<SkipSegment> = emptyList()
    private var skippedSegmentIndices = mutableSetOf<Int>()
    private var monitorJob: Job? = null
    private var mvJob: Job? = null
    private var smartShuffleJob: Job? = null
    private var sleepJob: Job? = null

    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

    private val _smartShuffle = MutableStateFlow(false)
    val smartShuffle: StateFlow<Boolean> = _smartShuffle.asStateFlow()
    private val smartInjectedIds = mutableSetOf<String>()

    private var baseTrackGain = 1.0f

    init {
        if (player.isPlaying) startMonitorLoop()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            if (monitorJob?.isActive != true) startMonitorLoop()
        } else {
            monitorJob?.cancel()
            monitorJob = null
        }
    }

    fun noteLoudness(videoId: String, loudnessDb: Float?) {
        if (loudnessDb != null) {
            if (loudnessMap.size > 250) loudnessMap.clear()
            loudnessMap[videoId] = loudnessDb
            scope.launch {
                if (player.currentMediaItem?.mediaId == videoId) {
                    recomputeBaseGain(videoId)
                }
            }
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            _sleepTimer.value = SleepTimerState()
            return
        }
        val endTimeMs = System.currentTimeMillis() + minutes * 60_000L
        _sleepTimer.value = SleepTimerState(SleepTimerMode.MINUTES, minutes * 60_000L)
        sleepJob = scope.launch {
            while (isActive) {
                val left = (endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L)
                _sleepTimer.value = SleepTimerState(SleepTimerMode.MINUTES, left)
                if (left <= 0L) {
                    fadeOutAndPause()
                    _sleepTimer.value = SleepTimerState()
                    return@launch
                }
                delay(1_000L)
            }
        }
    }

    fun setSleepTimerEndOfTrack() {
        sleepJob?.cancel()
        _sleepTimer.value = SleepTimerState(SleepTimerMode.END_OF_TRACK, 0L)
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        _sleepTimer.value = SleepTimerState()
    }

    fun setSmartShuffleEnabled(enabled: Boolean) {
        smartShuffleJob?.cancel()
        _smartShuffle.value = enabled
        if (!enabled) {
            // Remove injected Smart Shuffle tracks that haven't played yet.
            val curIdx = player.currentMediaItemIndex
            for (i in player.mediaItemCount - 1 downTo 0) {
                if (i != curIdx && player.getMediaItemAt(i).mediaId in smartInjectedIds) {
                    player.removeMediaItem(i)
                }
            }
            smartInjectedIds.clear()
            return
        }
        player.shuffleModeEnabled = true
        val seed = player.currentMediaItem?.mediaId ?: return
        smartShuffleJob = scope.launch {
            val recs = withContext(Dispatchers.IO) {
                runCatching { api.radio(seed, auth = api.client.isSignedIn(), limit = 20) }.getOrDefault(emptyList())
            }
            if (!_smartShuffle.value || recs.isEmpty()) return@launch
            val existing = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }.toMutableSet()
            val fresh = recs.filter { existing.add(it.id) }.take(10)
            var insertPos = (player.currentMediaItemIndex + 2).coerceAtMost(player.mediaItemCount)
            for (track in fresh) {
                smartInjectedIds.add(track.id)
                player.addMediaItem(insertPos.coerceAtMost(player.mediaItemCount), MediaItems.fromTrack(track, QueueMode.LIST))
                insertPos = (insertPos + 3).coerceAtMost(player.mediaItemCount)
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        // Sleep timer "End of track" stops cleanly right as the track finishes.
        if (_sleepTimer.value.mode == SleepTimerMode.END_OF_TRACK &&
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        ) {
            player.pause()
            _sleepTimer.value = SleepTimerState()
        }

        activeSegments = emptyList()
        skippedSegmentIndices.clear()
        val videoId = mediaItem?.mediaId ?: return

        recomputeBaseGain(videoId)

        // Load SponsorBlock segments asynchronously
        if (settings.current.sponsorBlockEnabled) {
            scope.launch {
                val segs = withContext(Dispatchers.IO) { sponsorBlock.segments(videoId) }
                if (player.currentMediaItem?.mediaId == videoId) {
                    activeSegments = segs
                }
            }
        }

        // Prefer standard album audio over Music Video ("Songs, not music videos")
        if (mvChecked.size > 250) mvChecked.clear()
        if (settings.current.preferAudioOverMv && mvChecked.add(videoId)) {
            val track = MediaItems.toTrack(mediaItem)
            if (track.isMusicVideo || track.isVideo) {
                val idx = player.currentMediaItemIndex
                val mode = MediaItems.queueMode(mediaItem)
                val mixId = MediaItems.mixId(mediaItem)
                mvJob?.cancel()
                mvJob = scope.launch {
                    val studio = withContext(Dispatchers.IO) {
                        runCatching { api.findAudioVersion(track) }.getOrNull()
                    } ?: return@launch
                    if (player.currentMediaItemIndex == idx &&
                        player.currentMediaItem?.mediaId == videoId &&
                        player.currentPosition < 6_000L
                    ) {
                        mvChecked.add(studio.id)
                        val replacement = MediaItems.fromTrack(studio, mode, mixId)
                        player.replaceMediaItem(idx, replacement)
                        player.prepare()
                    }
                }
            }
        }
    }

    private fun recomputeBaseGain(videoId: String) {
        val norm = settings.current.volumeNormalization
        val loudnessDb = loudnessMap[videoId] ?: streams.cached(videoId)?.loudnessDb
        baseTrackGain = computeNormalizedGain(loudnessDb, norm)
        player.volume = baseTrackGain
    }

    private fun startMonitorLoop() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            while (isActive && player.isPlaying) {
                delay(300L)
                if (!player.isPlaying) break
                val posMs = player.currentPosition
                val durMs = player.duration

                // 1. SponsorBlock check
                if (settings.current.sponsorBlockEnabled && activeSegments.isNotEmpty() && durMs > 0L) {
                    val durSec = durMs / 1000.0
                    for ((idx, seg) in activeSegments.withIndex()) {
                        if (idx in skippedSegmentIndices) continue
                        if (!seg.fits(durSec)) continue
                        if (posMs in seg.startMs until (seg.endMs - 300L)) {
                            skippedSegmentIndices.add(idx)
                            if (seg.endMs >= durMs - 500L && player.hasNextMediaItem()) {
                                player.seekToNextMediaItem()
                            } else {
                                player.seekTo(seg.endMs.coerceAtMost(durMs))
                            }
                            break
                        }
                    }
                }

                // 2. Volume normalization & smooth crossfade envelope
                val videoId = player.currentMediaItem?.mediaId
                val targetBase = if (videoId != null) {
                    computeNormalizedGain(
                        loudnessMap[videoId] ?: streams.cached(videoId)?.loudnessDb,
                        settings.current.volumeNormalization,
                    )
                } else 1.0f
                baseTrackGain = targetBase

                val cfSec = settings.current.crossfadeSeconds
                if (cfSec > 0 && durMs > (cfSec * 2_500L)) {
                    val cfMs = cfSec * 1_000L
                    val remainMs = durMs - posMs
                    val fade = when {
                        remainMs in 0..cfMs && player.hasNextMediaItem() -> (remainMs.toFloat() / cfMs).coerceIn(0.08f, 1.0f)
                        posMs in 0..(cfMs / 2) -> ((posMs.toFloat() / (cfMs / 2f)).coerceIn(0.2f, 1.0f))
                        else -> 1.0f
                    }
                    player.volume = baseTrackGain * fade
                } else if (player.volume != baseTrackGain) {
                    player.volume = baseTrackGain
                }
            }
        }
    }

    private suspend fun fadeOutAndPause() {
        val startVol = player.volume
        for (step in 9 downTo 1) {
            player.volume = startVol * (step / 10f)
            delay(180L)
        }
        player.pause()
        player.volume = baseTrackGain
    }

    fun close() {
        player.removeListener(this)
        loudnessMap.clear()
        mvChecked.clear()
        smartInjectedIds.clear()
        scope.cancel()
    }

    companion object {
        /**
         * Normalizes track loudness to YouTube's -14 LUFS target by attenuating tracks louder than 0 dB
         * (zero clipping/distortion, matching PC ytm-rs loudness attenuation logic).
         */
        fun computeNormalizedGain(loudnessDb: Float?, enabled: Boolean): Float {
            if (!enabled || loudnessDb == null || loudnessDb <= 0f) return 1.0f
            return 10.0.pow((-loudnessDb / 20.0).toDouble()).toFloat().coerceIn(0.25f, 1.0f)
        }
    }
}
