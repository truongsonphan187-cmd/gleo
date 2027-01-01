// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.son.gleo.MainActivity
import dev.son.gleo.PlaybackBridge
import dev.son.gleo.GleoApp
import dev.son.gleo.api.StreamResolver
import dev.son.gleo.settings.AudioEnhancerMode
import kotlinx.coroutines.*

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession
    private lateinit var radio: AutoRadio
    private lateinit var historyReporter: WatchHistoryReporter
    private lateinit var smartController: SmartPlaybackController
    private lateinit var audioSessionNotifier: AudioSessionNotifier
    private lateinit var routeMonitor: AudioOutputRouteMonitor
    private var masteringSink: AudioMasteringSink? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var saveJob: Job? = null
    private var prefetchJob: Job? = null
    private var cacheDelayJob: Job? = null
    @Volatile
    private var lastOpenedStream: Pair<String, dev.son.gleo.model.StreamInfo>? = null

    override fun onCreate() {
        super.onCreate()
        val app = GleoApp.from(application)

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(StreamResolver.VISIONOS_UA)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)

        val dataSourceFactory = DataSource.Factory {
            MusicDataSource(
                http = httpFactory.createDataSource(),
                resolver = app.streams,
                localFileProvider = { videoId ->
                    app.offline.audioFile(videoId) ?: app.audioCache.fileFor(videoId)
                },
                onStreamOpened = { videoId, info ->
                    if (::smartController.isInitialized) {
                        smartController.noteLoudness(videoId, info.loudnessDb)
                    }
                    masteringSink?.setHfrxSourceProfile(HfrxSourceProfile.fromItag(info.itag))
                    lastOpenedStream = videoId to info
                },
            )
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000, // minBufferMs
                30_000, // maxBufferMs
                500,    // bufferForPlaybackMs (fast track start)
                1_000,  // bufferForPlaybackAfterRebufferMs
            )
            .setTargetBufferBytes(4 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        var latestRoute = AudioOutputRoute.BLUETOOTH
        routeMonitor = AudioOutputRouteMonitor(this) { route ->
            latestRoute = route
            masteringSink?.setOutputRoute(route)
        }

        val renderersFactory = GleoRenderersFactory(
            context = this,
            onAudioTrackCreated = { track -> routeMonitor.attachAudioTrack(track) },
            onAudioOutputReleased = { routeMonitor.detachAudioTrack() },
        )
        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(loadControl)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        masteringSink = renderersFactory.masteringSink
        masteringSink?.setOutputRoute(latestRoute)
        masteringSink?.setHfrxEnabled(app.settings.current.audioEnhancer == AudioEnhancerMode.HFR_X)

        // Explicitly disable hardware audio offload so Samsung One UI never clashes between
        // compressed offload paths, 32-bit float PCM mastering, and DynamicsProcessing DSP.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(
                        TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                    )
                    .build()
            )
            .build()

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val sessionCallback = object : MediaSession.Callback {
            override fun onPlaybackResumption(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val saved = app.queuePersistence.load()
                    ?: return Futures.immediateFailedFuture(IllegalStateException("No saved queue"))
                val items = saved.tracks.mapIndexed { i, track ->
                    MediaItems.fromTrack(track, saved.modes.getOrElse(i) { QueueMode.RADIO })
                }
                val startIdx = saved.index.coerceIn(0, items.lastIndex)
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(items, startIdx, saved.positionMs.coerceAtLeast(0L))
                )
            }
        }

        // Ensure Play from One UI's lockscreen/status-bar media pill, notification, or Bluetooth
        // headset always recovers cleanly from IDLE / ERROR / ENDED states and counts as user activity.
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun play() {
                if (::smartController.isInitialized) {
                    smartController.noteUserActivity()
                    smartController.dismissInactivityNotice()
                }
                if (playbackState == Player.STATE_ENDED) {
                    seekToDefaultPosition()
                }
                if (playbackState == Player.STATE_IDLE || playerError != null) {
                    prepare()
                }
                super.play()
            }

            override fun seekToNext() {
                if (::smartController.isInitialized) smartController.noteUserActivity()
                super.seekToNext()
            }

            override fun seekToPrevious() {
                if (::smartController.isInitialized) smartController.noteUserActivity()
                super.seekToPrevious()
            }
        }

        session = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(openAppIntent)
            .setCallback(sessionCallback)
            .build()

        val network = getSystemService(ConnectivityManager::class.java)
        val isOnline = {
            network.getNetworkCapabilities(network.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }

        radio = AutoRadio(
            player = player,
            connected = isOnline,
            recommendations = { seed, mixId ->
                app.api.radio(seed, mixId, auth = app.innerTube.isSignedIn(), limit = 40)
            },
            hlsResolver = { videoId -> app.streams.resolveHlsPlaylistUrl(videoId) },
            onRecoveringChanged = { PlaybackBridge.setRecovering(it) },
        )
        player.addListener(radio)

        historyReporter = WatchHistoryReporter(player, app.api, app.settings)
        player.addListener(historyReporter)

        smartController = SmartPlaybackController(
            player = player,
            api = app.api,
            streams = app.streams,
            settings = app.settings,
            masteringSink = renderersFactory.masteringSink,
            onInactivityAutoPaused = { postInactivityNotification(openAppIntent) },
            onInactivityCleared = { cancelInactivityNotification() },
        )
        player.addListener(smartController)
        PlaybackBridge.smartController = smartController

        audioSessionNotifier = AudioSessionNotifier(this, player)

        serviceScope.launch {
            app.settings.state.collect { state ->
                masteringSink?.setHfrxEnabled(state.audioEnhancer == AudioEnhancerMode.HFR_X)
            }
        }

        serviceScope.launch {
            smartController.sleepTimer.collect { PlaybackBridge.updateSleepTimer(it) }
        }
        serviceScope.launch {
            smartController.inactivityPaused.collect { PlaybackBridge.setInactivityPaused(it) }
        }

        // Restore persisted queue on startup (paused, with lightweight URL pre-warm for instant Play).
        restoreQueue(player, app)

        // Debounced queue persistence, next-track prefetch, and non-competing audio caching.
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                    )
                ) {
                    schedulePersist(player, app.queuePersistence)
                }
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_IS_PLAYING_CHANGED,
                    ) && player.playWhenReady
                ) {
                    schedulePrefetch(player, app)
                }
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_IS_PLAYING_CHANGED,
                    )
                ) {
                    val curItem = player.currentMediaItem
                    if (curItem != null) {
                        val profile = when {
                            MediaItems.isHlsFallback(curItem) -> HfrxSourceProfile.STANDARD_AAC
                            lastOpenedStream?.first == curItem.mediaId ->
                                HfrxSourceProfile.fromItag(lastOpenedStream!!.second.itag)
                            else -> app.streams.cached(curItem.mediaId)
                                ?.let { HfrxSourceProfile.fromItag(it.itag) }
                                ?: HfrxSourceProfile.STANDARD_OPUS
                        }
                        masteringSink?.setHfrxSourceProfile(profile)
                    }
                    scheduleDelayedCache(player, app)
                }
            }
        })
    }

    /**
     * Delays background AudioCache writes by 8s after smooth playback starts so it never competes
     * with initial track buffering or triggers parallel progressive 403 cutoffs.
     */
    private fun scheduleDelayedCache(player: Player, app: GleoApp) {
        cacheDelayJob?.cancel()
        if (!player.isPlaying || app.streams.preferHls) return
        val curId = player.currentMediaItem?.mediaId ?: return
        if (app.offline.audioFile(curId) != null || app.audioCache.fileFor(curId) != null) return
        cacheDelayJob = serviceScope.launch {
            delay(8_000L)
            if (!player.isPlaying || player.currentMediaItem?.mediaId != curId || app.streams.preferHls) return@launch
            val opened = lastOpenedStream?.takeIf { it.first == curId }?.second
                ?: app.streams.cached(curId)
                ?: return@launch
            app.audioCache.scheduleCache(curId, opened)
        }
    }

    /**
     * Pre-resolves the next 2 tracks in the queue on IO. When HLS mode is active, proactively
     * upgrades upcoming gleo:// items to ready HLS MediaItems so Next/auto-advance is instant
     * with zero error flashes.
     */
    private fun schedulePrefetch(player: Player, app: GleoApp) {
        prefetchJob?.cancel()
        val curIdx = player.currentMediaItemIndex
        val count = player.mediaItemCount
        if (curIdx < 0 || count <= 1) return
        val targets = buildList {
            for (offset in 1..2) {
                val idx = curIdx + offset
                if (idx in 0 until count) {
                    val item = player.getMediaItemAt(idx)
                    add(Triple(idx, item.mediaId, MediaItems.isHlsFallback(item)))
                }
            }
        }
        if (targets.isEmpty()) return
        prefetchJob = serviceScope.launch {
            delay(400L)
            for ((targetIdx, videoId, alreadyHls) in targets) {
                if (app.offline.audioFile(videoId) != null || app.audioCache.fileFor(videoId) != null) continue
                val hlsUrl = withContext(Dispatchers.IO) { app.streams.prefetch(videoId) }
                if (!hlsUrl.isNullOrBlank() && !alreadyHls &&
                    targetIdx < player.mediaItemCount &&
                    targetIdx != player.currentMediaItemIndex &&
                    player.getMediaItemAt(targetIdx).mediaId == videoId &&
                    !MediaItems.isHlsFallback(player.getMediaItemAt(targetIdx))
                ) {
                    val item = player.getMediaItemAt(targetIdx)
                    val replacement = MediaItems.fromTrack(
                        track = MediaItems.toTrack(item),
                        mode = MediaItems.queueMode(item),
                        mixId = MediaItems.mixId(item),
                        hlsUri = hlsUrl,
                    )
                    player.replaceMediaItem(targetIdx, replacement)
                }
            }
        }
    }

    private fun restoreQueue(player: Player, app: GleoApp) {
        val saved = app.queuePersistence.load() ?: return
        val items = saved.tracks.mapIndexed { i, track ->
            MediaItems.fromTrack(track, saved.modes.getOrElse(i) { QueueMode.RADIO })
        }
        val idx = saved.index.coerceIn(0, items.lastIndex)
        val restoredMode = saved.modes.getOrElse(idx) { QueueMode.RADIO }
        player.shuffleModeEnabled = saved.shuffle && restoredMode != QueueMode.RADIO && items.size > 1
        player.repeatMode = saved.repeatMode
        player.setMediaItems(items, idx, saved.positionMs)
        player.playWhenReady = false
        // Stay idle until the user presses Play so cold-start RAM stays minimal, while
        // pre-warming only the current track's tiny StreamInfo URL if it isn't cached locally.
        val currentId = saved.tracks[idx].id
        if (app.offline.audioFile(currentId) == null && app.audioCache.fileFor(currentId) == null) {
            serviceScope.launch(Dispatchers.IO) {
                runCatching { app.streams.resolve(currentId) }
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session.player
        if (!player.playWhenReady || player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) {
            persistNow(player, GleoApp.from(application).queuePersistence)
            pauseAllPlayersAndStopSelf()
        }
    }

    private fun schedulePersist(player: Player, persistence: QueuePersistence) {
        saveJob?.cancel()
        saveJob = serviceScope.launch {
            delay(800L)
            persistNow(player, persistence)
        }
    }

    private fun persistNow(player: Player, persistence: QueuePersistence) {
        val count = player.mediaItemCount
        if (count == 0) {
            persistence.clear()
            return
        }
        val tracks = List(count) { MediaItems.toTrack(player.getMediaItemAt(it)) }
        val modes = List(count) { MediaItems.queueMode(player.getMediaItemAt(it)) }
        val state = PersistedQueue(
            tracks = tracks,
            modes = modes,
            index = player.currentMediaItemIndex.coerceIn(0, tracks.lastIndex),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
        )
        serviceScope.launch(Dispatchers.IO) { persistence.save(state) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        val app = GleoApp.from(application)
        val player = session.player
        val count = player.mediaItemCount
        if (count > 0) {
            val tracks = List(count) { MediaItems.toTrack(player.getMediaItemAt(it)) }
            val modes = List(count) { MediaItems.queueMode(player.getMediaItemAt(it)) }
            app.queuePersistence.save(
                PersistedQueue(
                    tracks = tracks,
                    modes = modes,
                    index = player.currentMediaItemIndex.coerceIn(0, tracks.lastIndex),
                    positionMs = player.currentPosition.coerceAtLeast(0L),
                    shuffle = player.shuffleModeEnabled,
                    repeatMode = player.repeatMode,
                )
            )
        }
        PlaybackBridge.smartController = null
        PlaybackBridge.updateSleepTimer(SleepTimerState())
        PlaybackBridge.setInactivityPaused(false)
        PlaybackBridge.setRecovering(false)
        cancelInactivityNotification()
        serviceScope.cancel()
        routeMonitor.close()
        audioSessionNotifier.close()
        smartController.close()
        historyReporter.close()
        radio.close()
        session.player.release()
        session.release()
        super.onDestroy()
    }

    private fun postInactivityNotification(openAppIntent: PendingIntent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            INACTIVITY_CHANNEL_ID,
            getString(dev.son.gleo.R.string.inactivity_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
        val notification = Notification.Builder(this, INACTIVITY_CHANNEL_ID)
            .setSmallIcon(dev.son.gleo.R.drawable.gleo_placeholder_mark)
            .setContentTitle(getString(dev.son.gleo.R.string.inactivity_paused_title))
            .setContentText(getString(dev.son.gleo.R.string.inactivity_paused_notif_body))
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .build()
        nm.notify(INACTIVITY_NOTIFICATION_ID, notification)
    }

    private fun cancelInactivityNotification() {
        getSystemService(NotificationManager::class.java)?.cancel(INACTIVITY_NOTIFICATION_ID)
    }

    companion object {
        const val INACTIVITY_CHANNEL_ID = "gleo_inactivity"
        const val INACTIVITY_NOTIFICATION_ID = 4107
    }
}
