// SPDX-License-Identifier: GPL-3.0-only
// Watch history reporting & periodic cookie rotation adapted from grapedjuice/ytm-rs 6a6d49b.
package dev.son.ytmmobile.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.son.ytmmobile.api.YtmApi
import dev.son.ytmmobile.settings.AppSettings
import kotlinx.coroutines.*
import kotlin.math.abs

class WatchHistoryReporter(
    private val player: Player,
    private val api: YtmApi,
    private val settings: AppSettings,
) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var trackJob: Job? = null
    private var rotationJob: Job? = null
    private var currentTrackId: String? = null

    init {
        rotationJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(15L * 60_000L)
                if (api.client.isSignedIn()) {
                    runCatching { api.client.rotateCookies() }
                }
            }
        }
    }

    fun close() {
        player.removeListener(this)
        scope.cancel()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val nextId = mediaItem?.mediaId
        if (nextId != currentTrackId) {
            currentTrackId = nextId
            restartFor(nextId)
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        val id = player.currentMediaItem?.mediaId
        if (isPlaying && id != null && trackJob == null) {
            currentTrackId = id
            restartFor(id)
        }
    }

    private fun restartFor(videoId: String?) {
        trackJob?.cancel()
        trackJob = null
        if (videoId.isNullOrBlank()) return
        if (!api.client.isSignedIn() || !settings.current.reportHistory) return

        trackJob = scope.launch {
            // Wait until playback actually starts (not just queued/paused).
            while (isActive && (!player.isPlaying || player.currentMediaItem?.mediaId != videoId)) {
                if (player.currentMediaItem?.mediaId != videoId) return@launch
                delay(500L)
            }
            if (!settings.current.reportHistory || !api.client.isSignedIn()) return@launch
            val watchtime = withContext(Dispatchers.IO) {
                runCatching { api.reportPlay(videoId) }.getOrNull()
            } ?: return@launch

            val startedMs = System.currentTimeMillis()
            val flushIter = watchtime.flushAtSec.iterator()
            var nextDueSec = if (flushIter.hasNext()) flushIter.next() else watchtime.flushEverySec
            var fromSec = (player.currentPosition.coerceAtLeast(0L)) / 1000.0
            var atSec = fromSec

            try {
                while (isActive) {
                    delay(1_000L)
                    val sameItem = player.currentMediaItem?.mediaId == videoId
                    if (!sameItem || player.playbackState == Player.STATE_ENDED) {
                        val elapsed = (System.currentTimeMillis() - startedMs) / 1000.0
                        if (atSec > fromSec) {
                            withContext(Dispatchers.IO + NonCancellable) {
                                runCatching {
                                    api.reportWatchtime(watchtime, fromSec, atSec, elapsed, finalReport = true)
                                }
                            }
                        }
                        return@launch
                    }
                    if (!player.isPlaying) continue
                    val nowPos = (player.currentPosition.coerceAtLeast(0L)) / 1000.0
                    if (nowPos < atSec || abs(nowPos - atSec) > 5.0) {
                        fromSec = nowPos
                    }
                    atSec = nowPos
                    val elapsedSec = (System.currentTimeMillis() - startedMs) / 1000L
                    if (elapsedSec >= nextDueSec && atSec > fromSec) {
                        val f = fromSec
                        val t = atSec
                        val el = (System.currentTimeMillis() - startedMs) / 1000.0
                        fromSec = atSec
                        nextDueSec = if (flushIter.hasNext()) flushIter.next() else nextDueSec + watchtime.flushEverySec
                        if (settings.current.reportHistory && api.client.isSignedIn()) {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    api.reportWatchtime(watchtime, f, t, el, finalReport = false)
                                }
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                val elapsed = (System.currentTimeMillis() - startedMs) / 1000.0
                if (atSec > fromSec && settings.current.reportHistory && api.client.isSignedIn()) {
                    withContext(Dispatchers.IO + NonCancellable) {
                        runCatching {
                            api.reportWatchtime(watchtime, fromSec, atSec, elapsed, finalReport = true)
                        }
                    }
                }
            }
        }
    }
}
