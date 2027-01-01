// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.imageLoader
import coil.memory.MemoryCache
import dev.son.gleo.api.InnerTubeClient
import dev.son.gleo.api.StreamResolver
import dev.son.gleo.api.MusicApi
import dev.son.gleo.auth.AndroidSessionStore
import dev.son.gleo.lyrics.LyricsRepository
import dev.son.gleo.playback.AudioPipelineInfo
import dev.son.gleo.playback.QueuePersistence
import dev.son.gleo.playback.SleepTimerState
import dev.son.gleo.playback.SmartPlaybackController
import dev.son.gleo.settings.AppSettings
import dev.son.gleo.storage.AudioCache
import dev.son.gleo.storage.OfflineStore
import dev.son.gleo.storage.SearchHistoryStore
import dev.son.gleo.update.AppUpdater
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

object PlaybackBridge {
    @Volatile
    var smartController: SmartPlaybackController? = null

    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

    private val _inactivityPaused = MutableStateFlow(false)
    val inactivityPaused: StateFlow<Boolean> = _inactivityPaused.asStateFlow()

    private val _recovering = MutableStateFlow(false)
    val recovering: StateFlow<Boolean> = _recovering.asStateFlow()

    private val _audioInfo = MutableStateFlow(AudioPipelineInfo())
    val audioInfo: StateFlow<AudioPipelineInfo> = _audioInfo.asStateFlow()

    fun updateSleepTimer(state: SleepTimerState) {
        _sleepTimer.value = state
    }

    fun setInactivityPaused(paused: Boolean) {
        _inactivityPaused.value = paused
    }

    fun setRecovering(active: Boolean) {
        _recovering.value = active
    }

    fun updateAudioInfo(info: AudioPipelineInfo) {
        _audioInfo.value = info
    }
}

class GleoApp : Application(), ImageLoaderFactory {
    lateinit var settings: AppSettings
        private set
    lateinit var sessions: AndroidSessionStore
        private set
    lateinit var innerTube: InnerTubeClient
        private set
    lateinit var api: MusicApi
        private set
    lateinit var streams: StreamResolver
        private set
    lateinit var lyrics: LyricsRepository
        private set
    lateinit var audioCache: AudioCache
        private set
    lateinit var offline: OfflineStore
        private set
    lateinit var queuePersistence: QueuePersistence
        private set
    lateinit var searchHistory: SearchHistoryStore
        private set
    lateinit var updater: AppUpdater
        private set

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        sessions = AndroidSessionStore(this)
        innerTube = InnerTubeClient(
            sessions = sessions,
            localeProvider = { settings.current.effectiveLocale() },
        )
        api = MusicApi(innerTube)
        streams = StreamResolver(visitorProvider = { innerTube.visitorData() })
        lyrics = LyricsRepository(
            api = api,
            cacheDir = File(filesDir, "lyrics_cache"),
            context = this,
        )
        audioCache = AudioCache(
            dir = File(filesDir, "audio_cache"),
            limitMbProvider = { settings.current.cacheLimitMb },
        )
        offline = OfflineStore(
            context = this,
            streams = streams,
            lyrics = lyrics,
            api = api,
            audioCache = audioCache,
            settings = settings,
        )
        queuePersistence = QueuePersistence(this)
        searchHistory = SearchHistoryStore(this)
        updater = AppUpdater(this)
        updater.cleanupOldApks()
        offline.syncKeptPlaylists()
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.15)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizeBytes(48L * 1024L * 1024L)
                .build()
        }
        .bitmapConfig(Bitmap.Config.RGB_565)
        .respectCacheHeaders(false)
        .build()

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::streams.isInitialized) streams.pruneExpired()
        // Keep thumbnails & current lyrics warm on quick app switches (TRIM_MEMORY_UI_HIDDEN = 20);
        // aggressively release caches only under genuine memory pressure so returning is instant.
        val underMemoryPressure =
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (underMemoryPressure) {
            runCatching { imageLoader.memoryCache?.clear() }
            if (::lyrics.isInitialized) lyrics.clearMemoryCache()
        }
    }

    companion object {
        fun from(app: Application): GleoApp = app as GleoApp
    }
}
