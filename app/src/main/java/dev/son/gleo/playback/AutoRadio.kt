// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import dev.son.gleo.api.StreamUnavailableException
import dev.son.gleo.model.Track
import kotlinx.coroutines.*

class AutoRadio(
    private val player: Player,
    private val connected: () -> Boolean,
    private val recommendations: (seed: String, mixId: String?) -> List<Track>,
    private val hlsResolver: ((videoId: String) -> String?)? = null,
    private val onRecoveringChanged: ((Boolean) -> Unit)? = null,
) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pendingRadio: Job? = null
    private var recovery: Job? = null
    private var hlsJob: Job? = null
    private var skipped = 0

    private suspend fun loadRadio(seed: String, mixId: String?): List<Track>? = try {
        withContext(Dispatchers.IO) { recommendations(seed, mixId) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun close() {
        onRecoveringChanged?.invoke(false)
        player.removeListener(this)
        scope.cancel()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        recovery?.cancel()
        pendingRadio?.cancel()
        hlsJob?.cancel()
        if (player.playerError == null) onRecoveringChanged?.invoke(false)
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) skipped = 0
        val mode = MediaItems.queueMode(mediaItem)
        if (mode != QueueMode.RADIO && mode != QueueMode.MIX) return
        if (player.mediaItemCount - player.currentMediaItemIndex > 3) return
        val seed = mediaItem?.mediaId ?: return
        val mixId = MediaItems.mixId(mediaItem)
        pendingRadio = scope.launch {
            val songs = loadRadio(seed, mixId) ?: run {
                if (connected()) return@launch
                withTimeoutOrNull(60_000L) {
                    while (!connected()) delay(2_000L)
                } ?: return@launch
                loadRadio(seed, mixId) ?: return@launch
            }
            val currentMode = MediaItems.queueMode(player.currentMediaItem)
            if (player.currentMediaItem?.mediaId != seed ||
                (currentMode != QueueMode.RADIO && currentMode != QueueMode.MIX)
            ) return@launch
            val count = player.mediaItemCount
            if (count - player.currentMediaItemIndex > 3) return@launch
            val already = List(count) { player.getMediaItemAt(it).mediaId }.toMutableSet()
            val toAdd = songs.filter { already.add(it.id) }.take(40)
                .map { MediaItems.fromTrack(it, currentMode, mixId) }
            if (toAdd.isEmpty()) return@launch
            val reachedEnd = player.playbackState == Player.STATE_ENDED &&
                player.currentMediaItemIndex == count - 1 && player.playWhenReady
            player.addMediaItems(toAdd)
            if (reachedEnd && player.playWhenReady && player.currentMediaItemIndex == count - 1) {
                player.seekToDefaultPosition(count)
            }
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            skipped = 0
            onRecoveringChanged?.invoke(false)
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) {
            onRecoveringChanged?.invoke(false)
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) {
            recovery?.cancel()
            onRecoveringChanged?.invoke(false)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onPlayerError(error: PlaybackException) {
        recovery?.cancel()
        hlsJob?.cancel()

        // 1. Offline outage recovery: wait up to 60s for connectivity and retry.
        if (!connected() && player.playWhenReady) {
            onRecoveringChanged?.invoke(true)
            recovery = scope.launch {
                repeat(30) {
                    delay(2_000L)
                    if (player.playerError !== error || !player.playWhenReady) {
                        onRecoveringChanged?.invoke(false)
                        return@launch
                    }
                    if (connected()) {
                        player.prepare()
                        return@launch
                    }
                }
                onRecoveringChanged?.invoke(false)
            }
            return
        }

        val currentItem = player.currentMediaItem ?: return
        val causeChain = generateSequence<Throwable>(error) { it.cause }.toList()
        val is403 = causeChain.any {
            it is ProgressiveRefusedException ||
                (it is HttpDataSource.InvalidResponseCodeException && it.responseCode == 403)
        }
        val isUnavailable = causeChain.any { it is StreamUnavailableException }

        // 2. If progressive stream got HTTP 403 (1 MiB cutoff), seamlessly switch this track to HLS itag 234!
        if (is403 && !MediaItems.isHlsFallback(currentItem) && hlsResolver != null) {
            onRecoveringChanged?.invoke(true)
            val failedIdx = player.currentMediaItemIndex
            val resumePos = player.currentPosition.coerceAtLeast(0L)
            val track = MediaItems.toTrack(currentItem)
            val mode = MediaItems.queueMode(currentItem)
            val mixId = MediaItems.mixId(currentItem)
            hlsJob = scope.launch {
                val hlsUrl = withContext(Dispatchers.IO) {
                    runCatching { hlsResolver.invoke(track.id) }.getOrNull()
                }
                if (player.currentMediaItemIndex != failedIdx || player.playerError !== error) {
                    onRecoveringChanged?.invoke(false)
                    return@launch
                }
                if (!hlsUrl.isNullOrBlank()) {
                    val replacement = MediaItems.fromTrack(track, mode, mixId, hlsUri = hlsUrl)
                    player.replaceMediaItem(failedIdx, replacement)
                    player.seekTo(failedIdx, resumePos)
                    player.prepare()
                    onRecoveringChanged?.invoke(false)
                    return@launch
                }
                onRecoveringChanged?.invoke(false)
                maybeSkipRadio(error, failedIdx)
            }
            return
        }

        onRecoveringChanged?.invoke(false)
        // 3. Only refused tracks in Radio auto-advance (up to 2 consecutive skips).
        if (is403 || isUnavailable) {
            maybeSkipRadio(error, player.currentMediaItemIndex)
        }
    }

    private fun maybeSkipRadio(error: PlaybackException, failedIdx: Int) {
        val mode = MediaItems.queueMode(player.currentMediaItem)
        if (mode != QueueMode.RADIO && mode != QueueMode.MIX) return
        if (!player.playWhenReady || !player.hasNextMediaItem() || skipped >= 2) return
        skipped++
        scope.launch {
            delay(1_200L)
            if (player.currentMediaItemIndex == failedIdx &&
                player.playerError === error &&
                player.playWhenReady &&
                player.hasNextMediaItem()
            ) {
                player.seekToNextMediaItem()
                player.prepare()
            }
        }
    }
}
