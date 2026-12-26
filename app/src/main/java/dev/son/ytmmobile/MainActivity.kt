// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.son.ytmmobile.auth.LoginActivity
import dev.son.ytmmobile.auth.LoginHandoff
import dev.son.ytmmobile.model.Track
import dev.son.ytmmobile.playback.MediaItems
import dev.son.ytmmobile.playback.PlaybackService
import dev.son.ytmmobile.playback.QueueMode
import dev.son.ytmmobile.settings.AppLanguage
import dev.son.ytmmobile.ui.*
import dev.son.ytmmobile.ui.theme.YtmTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm by viewModels<AppViewModel>()
    private var controller by mutableStateOf<MediaController?>(null)
    private var controllerFailed by mutableStateOf(false)

    private val connection by lazy {
        MediaController.Builder(
            this,
            SessionToken(this, ComponentName(this, PlaybackService::class.java)),
        ).buildAsync()
    }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional media notification permission on API 33+ */ }

    override fun attachBaseContext(newBase: Context) {
        val prefs = newBase.getSharedPreferences("ytm_settings", MODE_PRIVATE)
        val lang = runCatching {
            AppLanguage.valueOf(prefs.getString("language", AppLanguage.SYSTEM.name)!!)
        }.getOrDefault(AppLanguage.SYSTEM)
        val wrapped = when (lang) {
            AppLanguage.VI -> wrapLocale(newBase, Locale.Builder().setLanguage("vi").setRegion("VN").build())
            AppLanguage.EN -> wrapLocale(newBase, Locale.US)
            AppLanguage.SYSTEM -> newBase
        }
        super.attachBaseContext(wrapped)
    }

    private fun wrapLocale(base: Context, locale: Locale): Context {
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(locale)
        return base.createConfigurationContext(cfg)
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        connection.addListener({
            if (!isDestroyed) {
                runCatching { connection.get() }
                    .onSuccess { controller = it }
                    .onFailure { controllerFailed = true }
            }
        }, mainExecutor)

        setContent {
            val settingsState by vm.settings.state.collectAsState()
            val session by vm.sessions.session.collectAsState()
            val player = controller

            var queueTracks by remember { mutableStateOf(emptyList<Track>()) }
            var currentIndex by remember { mutableIntStateOf(-1) }
            var isPlaying by remember { mutableStateOf(false) }
            var isBuffering by remember { mutableStateOf(false) }
            var rawError by remember { mutableStateOf(false) }
            var shuffleOn by remember { mutableStateOf(false) }
            var repeatMode by remember { mutableIntStateOf(Player.REPEAT_MODE_OFF) }
            var isAutoRadio by remember { mutableStateOf(false) }
            val isRecovering by PlaybackBridge.recovering.collectAsState()

            DisposableEffect(player) {
                if (player == null) return@DisposableEffect onDispose {}
                fun sync(rebuildQueue: Boolean) {
                    if (rebuildQueue) {
                        queueTracks = List(player.mediaItemCount) { MediaItems.toTrack(player.getMediaItemAt(it)) }
                    }
                    currentIndex = player.currentMediaItemIndex
                    isPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED
                    isBuffering = player.playbackState == Player.STATE_BUFFERING
                    rawError = player.playerError != null
                    shuffleOn = player.shuffleModeEnabled
                    repeatMode = player.repeatMode
                    isAutoRadio = MediaItems.queueMode(player.currentMediaItem) == QueueMode.RADIO
                }
                val listener = object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (events.containsAny(
                                Player.EVENT_TIMELINE_CHANGED,
                                Player.EVENT_MEDIA_ITEM_TRANSITION,
                                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                                Player.EVENT_PLAYBACK_STATE_CHANGED,
                                Player.EVENT_IS_PLAYING_CHANGED,
                                Player.EVENT_PLAYER_ERROR,
                                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                                Player.EVENT_REPEAT_MODE_CHANGED,
                            )
                        ) {
                            sync(rebuildQueue = events.contains(Player.EVENT_TIMELINE_CHANGED))
                        }
                    }
                }
                player.addListener(listener)
                sync(rebuildQueue = true)
                onDispose { player.removeListener(listener) }
            }

            // Suppress transient error flashes while AutoRadio silently switches to HLS or retries.
            var hasError by remember { mutableStateOf(false) }
            LaunchedEffect(rawError, isRecovering) {
                if (rawError && !isRecovering) {
                    delay(450L)
                    hasError = true
                } else {
                    hasError = false
                }
            }
            val isLoading = isBuffering || isRecovering || (rawError && !hasError)

            val currentTrack = queueTracks.getOrNull(currentIndex)

            YtmTheme(
                mode = settingsState.themeMode,
                artworkUrl = currentTrack?.artworkFor(120),
            ) { darkTheme, accent ->
                LaunchedEffect(darkTheme) {
                    val style = if (darkTheme) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }

                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (player == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (controllerFailed) {
                                Text(stringResource(R.string.action_failed))
                            } else {
                                CircularProgressIndicator()
                            }
                        }
                    } else {
                        MainShell(
                            vm = vm,
                            player = player,
                            session = session,
                            darkTheme = darkTheme,
                            accent = accent,
                            queueTracks = queueTracks,
                            currentIndex = currentIndex,
                            currentTrack = currentTrack,
                            isPlaying = isPlaying,
                            isLoading = isLoading,
                            hasError = hasError,
                            shuffleOn = shuffleOn,
                            repeatMode = repeatMode,
                            isAutoRadio = isAutoRadio,
                            onFirstPlay = ::ensureNotificationPermission,
                            onRecreateForLocale = ::recreate,
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        MediaController.releaseFuture(connection)
        super.onDestroy()
    }
}

@Composable
private fun MainShell(
    vm: AppViewModel,
    player: Player,
    session: dev.son.ytmmobile.auth.Session?,
    darkTheme: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    queueTracks: List<Track>,
    currentIndex: Int,
    currentTrack: Track?,
    isPlaying: Boolean,
    isLoading: Boolean,
    hasError: Boolean,
    shuffleOn: Boolean,
    repeatMode: Int,
    isAutoRadio: Boolean,
    onFirstPlay: () -> Unit,
    onRecreateForLocale: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val settingsState by vm.settings.state.collectAsState()
    val offlineState by vm.offline.state.collectAsState()
    val sleepTimer by PlaybackBridge.sleepTimer.collectAsState()
    val smartShuffleOn by PlaybackBridge.smartShuffle.collectAsState()
    val signedIn = session != null
    var cacheBytesTick by remember { mutableIntStateOf(0) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    val activeDetailForCache = vm.backStack.lastOrNull()
    LaunchedEffect(activeDetailForCache is DetailRoute.Settings, cacheBytesTick) {
        if (activeDetailForCache is DetailRoute.Settings) {
            cacheBytes = withContext(Dispatchers.IO) { vm.audioCache.usedBytes() }
        }
    }

    var expandedPlayer by rememberSaveable { mutableStateOf(false) }
    var queueSheetOpen by rememberSaveable { mutableStateOf(false) }
    var actionTrack by remember { mutableStateOf<Pair<Track, Boolean>?>(null) }
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }
    var createPlaylistForTrack by remember { mutableStateOf<Track?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }

    val snackbarHost = remember { SnackbarHostState() }
    LaunchedEffect(vm.toastMessage) {
        val msg = vm.toastMessage ?: return@LaunchedEffect
        snackbarHost.showSnackbar(msg, duration = SnackbarDuration.Short)
        vm.consumeToast()
    }

    val failedMsg = stringResource(R.string.action_failed)
    val playingNextMsg = stringResource(R.string.playing_next)
    val addedQueueMsg = stringResource(R.string.added_to_queue)
    val downloadStartedMsg = stringResource(R.string.download_started)
    val wifiBlockedMsg = stringResource(R.string.wifi_only_blocked)
    val cacheClearedMsg = stringResource(R.string.cache_cleared)
    val updateFailedMsg = stringResource(R.string.update_failed)
    val updatePermMsg = stringResource(R.string.update_install_permission)

    // Quiet automatic check against GitHub Releases (throttled to once every 6 hours)
    LaunchedEffect(Unit) {
        delay(2_500L)
        vm.checkForUpdates(manual = false)
    }

    val installPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = vm.pendingInstallApk
        if (apk != null && apk.exists() && vm.updater.canInstallPackages()) {
            vm.availableUpdate = null
            runCatching { context.startActivity(vm.updater.installApkIntent(apk)) }
                .onFailure { vm.showToast(updateFailedMsg) }
        }
    }

    fun triggerApkInstall(apk: java.io.File) {
        if (!vm.updater.canInstallPackages()) {
            vm.showToast(updatePermMsg)
            installPermLauncher.launch(vm.updater.unknownSourcesSettingsIntent())
        } else {
            vm.availableUpdate = null
            runCatching { context.startActivity(vm.updater.installApkIntent(apk)) }
                .onFailure { vm.showToast(updateFailedMsg) }
        }
    }

    val loginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val cookie = LoginHandoff.take()
            if (!cookie.isNullOrBlank()) {
                vm.completeLogin(cookie) { ok ->
                    if (!ok) vm.showToast(failedMsg)
                }
            }
        }
    }

    fun launchLogin() {
        loginLauncher.launch(Intent(context, LoginActivity::class.java))
    }

    val uiScope = rememberCoroutineScope()
    var playStartJob by remember { mutableStateOf<Job?>(null) }

    fun needsProactiveHls(trackId: String): Boolean =
        vm.streams.preferHls &&
            vm.offline.audioFile(trackId) == null &&
            vm.audioCache.fileFor(trackId) == null

    fun buildItem(track: Track, mode: QueueMode, mixId: String? = null): androidx.media3.common.MediaItem {
        val hls = if (needsProactiveHls(track.id)) vm.streams.cachedHls(track.id) else null
        return MediaItems.fromTrack(track, mode, mixId, hlsUri = hls)
    }

    fun playSingleWithRadio(track: Track) {
        onFirstPlay()
        playStartJob?.cancel()
        player.shuffleModeEnabled = false
        val cachedHls = if (needsProactiveHls(track.id)) vm.streams.cachedHls(track.id) else null
        if (!needsProactiveHls(track.id) || cachedHls != null) {
            player.setMediaItem(MediaItems.fromTrack(track, QueueMode.RADIO, hlsUri = cachedHls))
            player.prepare()
            player.play()
            return
        }
        // Stop ExoPlayer (STATE_IDLE) so setMediaItem updates UI immediately without hitting MusicDataSource,
        // then resolve HLS cleanly before calling prepare() — zero error flash, zero retry stutter.
        PlaybackBridge.setRecovering(true)
        player.stop()
        player.setMediaItem(MediaItems.fromTrack(track, QueueMode.RADIO))
        player.playWhenReady = true
        playStartJob = uiScope.launch {
            val hlsUrl = withContext(Dispatchers.IO) {
                runCatching { vm.streams.resolveHlsPlaylistUrl(track.id) }.getOrNull()
            }
            if (player.currentMediaItem?.mediaId != track.id) return@launch
            if (!hlsUrl.isNullOrBlank()) {
                player.replaceMediaItem(0, MediaItems.fromTrack(track, QueueMode.RADIO, hlsUri = hlsUrl))
            }
            player.prepare()
            player.play()
            PlaybackBridge.setRecovering(false)
        }
    }

    fun playList(tracks: List<Track>, startIndex: Int, shuffle: Boolean, mixId: String?) {
        if (tracks.isEmpty()) return
        onFirstPlay()
        playStartJob?.cancel()
        val mode = if (mixId != null) QueueMode.RADIO else QueueMode.LIST
        val idx = if (shuffle) tracks.indices.random() else startIndex.coerceIn(0, tracks.lastIndex)
        val firstTrack = tracks[idx]
        val items = tracks.map { buildItem(it, mode, mixId) }
        player.shuffleModeEnabled = shuffle
        if (!needsProactiveHls(firstTrack.id) || vm.streams.cachedHls(firstTrack.id) != null) {
            player.setMediaItems(items, idx, 0L)
            player.prepare()
            player.play()
            return
        }
        PlaybackBridge.setRecovering(true)
        player.stop()
        player.setMediaItems(items, idx, 0L)
        player.playWhenReady = true
        playStartJob = uiScope.launch {
            val hlsUrl = withContext(Dispatchers.IO) {
                runCatching { vm.streams.resolveHlsPlaylistUrl(firstTrack.id) }.getOrNull()
            }
            if (player.currentMediaItemIndex != idx || player.currentMediaItem?.mediaId != firstTrack.id) return@launch
            if (!hlsUrl.isNullOrBlank()) {
                player.replaceMediaItem(idx, MediaItems.fromTrack(firstTrack, mode, mixId, hlsUri = hlsUrl))
            }
            player.prepare()
            player.play()
            PlaybackBridge.setRecovering(false)
        }
    }

    fun togglePlay() {
        if (hasError || player.playbackState == Player.STATE_IDLE) {
            onFirstPlay()
            player.prepare()
            player.play()
        } else if (isPlaying) {
            player.pause()
        } else {
            onFirstPlay()
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
            player.play()
        }
    }

    fun moveTrack(next: Boolean) {
        val needsPrepare = player.playerError != null || player.playbackState == Player.STATE_IDLE
        if (next) player.seekToNextMediaItem()
        else if (needsPrepare) player.seekToPreviousMediaItem()
        else player.seekToPrevious()
        if (needsPrepare) player.prepare()
    }

    fun playNextTrack(track: Track) {
        val item = MediaItems.fromTrack(track, QueueMode.LIST)
        if (player.mediaItemCount == 0) {
            playSingleWithRadio(track)
        } else {
            val insertAt = (player.currentMediaItemIndex + 1).coerceAtMost(player.mediaItemCount)
            player.addMediaItem(insertAt, item)
            vm.showToast(playingNextMsg)
        }
    }

    fun appendToQueue(track: Track) {
        val item = MediaItems.fromTrack(track, QueueMode.LIST)
        if (player.mediaItemCount == 0) {
            playSingleWithRadio(track)
        } else {
            player.addMediaItem(item)
            vm.showToast(addedQueueMsg)
        }
    }

    BackHandler(expandedPlayer || vm.backStack.isNotEmpty()) {
        if (expandedPlayer) expandedPlayer = false
        else vm.popDetail()
    }

    // One-time community welcome dialog for first-time users
    if (!settingsState.onboardingSeen) {
        AlertDialog(
            onDismissRequest = { vm.settings.update { it.copy(onboardingSeen = true) } },
            icon = {
                Image(
                    painter = painterResource(R.drawable.gleo_logo),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(14.dp)),
                )
            },
            title = { Text(stringResource(R.string.welcome_title)) },
            text = { Text(stringResource(R.string.welcome_body)) },
            confirmButton = {
                Button(onClick = {
                    vm.settings.update { it.copy(onboardingSeen = true) }
                    launchLogin()
                }) { Text(stringResource(R.string.sign_in_google)) }
            },
            dismissButton = {
                TextButton(onClick = { vm.settings.update { it.copy(onboardingSeen = true) } }) {
                    Text(stringResource(R.string.welcome_guest))
                }
            },
        )
    }

    // Automatic / manual GitHub Release update dialog
    vm.availableUpdate?.let { rel ->
        if (settingsState.onboardingSeen) {
            AlertDialog(
                onDismissRequest = { vm.dismissUpdateDialog(skipVersion = false) },
                title = { Text(stringResource(R.string.update_available_title, rel.version)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (rel.apkSizeBytes > 0L) {
                            Text(
                                text = stringResource(R.string.update_size_label, rel.apkSizeBytes / (1024.0 * 1024.0)),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (vm.downloadingUpdate) {
                            LinearProgressIndicator(
                                progress = { vm.updateProgress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = stringResource(R.string.update_downloading, (vm.updateProgress * 100).toInt()),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else if (rel.releaseNotes.isNotBlank()) {
                            val summary = rel.releaseNotes
                                .lineSequence()
                                .map { it.trim() }
                                .filter { it.isNotBlank() && !it.startsWith("##") }
                                .take(6)
                                .joinToString("\n")
                            if (summary.isNotBlank()) {
                                Text(
                                    text = summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = !vm.downloadingUpdate,
                        onClick = {
                            vm.startUpdateDownload(
                                onReady = { apk -> triggerApkInstall(apk) },
                                onFailed = { vm.showToast(updateFailedMsg) },
                            )
                        },
                    ) { Text(stringResource(R.string.update_now)) }
                },
                dismissButton = {
                    Row {
                        TextButton(
                            enabled = !vm.downloadingUpdate,
                            onClick = { vm.dismissUpdateDialog(skipVersion = true) },
                        ) { Text(stringResource(R.string.update_skip)) }
                        TextButton(
                            enabled = !vm.downloadingUpdate,
                            onClick = { vm.dismissUpdateDialog(skipVersion = false) },
                        ) { Text(stringResource(R.string.update_later)) }
                    }
                },
            )
        }
    }

    // Track context bottom sheet
    actionTrack?.let { (track, ownedPlaylist) ->
        val isDownloaded = offlineState.isDownloaded(track.id)
        TrackActionsSheet(
            track = track,
            signedIn = signedIn,
            isLiked = track.likeId in vm.likedIds,
            isDownloaded = isDownloaded,
            ownedPlaylist = ownedPlaylist,
            onDismiss = { actionTrack = null },
            onPlayNext = { playNextTrack(track) },
            onAddToQueue = { appendToQueue(track) },
            onStartRadio = { playSingleWithRadio(track) },
            onToggleDownload = {
                if (isDownloaded) {
                    vm.offline.removeTrack(track.id)
                } else {
                    val ok = vm.offline.enqueueTrack(track)
                    vm.showToast(if (ok) downloadStartedMsg else wifiBlockedMsg)
                }
            },
            onToggleLike = { vm.toggleLike(track, failedMsg) },
            onAddToPlaylist = {
                vm.loadLibrary()
                addToPlaylistTrack = track
            },
            onGoToAlbum = { albumId -> vm.openDetail(DetailRoute.Album(albumId)) },
            onGoToArtist = { artistId -> vm.openDetail(DetailRoute.Artist(artistId)) },
            onRemoveFromPlaylist = if (ownedPlaylist) {
                { vm.removeTrackFromCurrentPlaylist(track) { vm.showToast(failedMsg) } }
            } else null,
        )
    }

    // Add to playlist dialog
    addToPlaylistTrack?.let { track ->
        AddToPlaylistDialog(
            playlists = vm.savedPlaylists,
            onDismiss = { addToPlaylistTrack = null },
            onPick = { pid, title ->
                addToPlaylistTrack = null
                vm.addTrackToPlaylist(
                    playlistId = pid,
                    track = track,
                    onSuccess = { vm.showToast(resources.getString(R.string.added_to_playlist, title)) },
                    onFailed = { vm.showToast(failedMsg) },
                )
            },
            onCreateNew = {
                addToPlaylistTrack = null
                createPlaylistForTrack = track
                showCreatePlaylist = true
            },
        )
    }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = {
                showCreatePlaylist = false
                createPlaylistForTrack = null
            },
            onConfirm = { title, _ ->
                val trackToInclude = createPlaylistForTrack
                showCreatePlaylist = false
                createPlaylistForTrack = null
                vm.createPlaylist(
                    title = title,
                    initialTrackId = trackToInclude?.id,
                    onCreated = { vm.showToast(resources.getString(R.string.added_to_playlist, title)) },
                    onFailed = { vm.showToast(failedMsg) },
                )
            },
        )
    }

    if (queueSheetOpen) {
        QueueSheet(
            tracks = queueTracks,
            currentIndex = currentIndex,
            onDismiss = { queueSheetOpen = false },
            onJumpTo = { idx ->
                player.seekToDefaultPosition(idx)
                player.prepare()
                player.play()
            },
            onMove = { from, to -> player.moveMediaItem(from, to) },
            onRemove = { idx -> player.removeMediaItem(idx) },
            onClear = {
                player.stop()
                player.clearMediaItems()
                queueSheetOpen = false
                expandedPlayer = false
            },
        )
    }

    if (expandedPlayer && currentTrack != null) {
        NowPlayingScreen(
            player = player,
            track = currentTrack,
            lyricsRepo = vm.lyrics,
            targetLang = settingsState.effectiveLocale().first,
            darkTheme = darkTheme,
            accent = accent,
            playing = isPlaying,
            loading = isLoading,
            hasError = hasError,
            hasPrev = currentIndex > 0,
            hasNext = currentIndex < queueTracks.lastIndex,
            shuffleEnabled = shuffleOn,
            smartShuffleEnabled = smartShuffleOn,
            repeatMode = repeatMode,
            sleepTimer = sleepTimer,
            signedIn = signedIn,
            isLiked = currentTrack.likeId in vm.likedIds,
            isAutoRadio = isAutoRadio,
            onCollapse = { expandedPlayer = false },
            onTogglePlay = ::togglePlay,
            onPrev = { moveTrack(false) },
            onNext = { moveTrack(true) },
            onCycleShuffle = {
                val ctrl = PlaybackBridge.smartController
                when {
                    !shuffleOn && !smartShuffleOn -> {
                        player.shuffleModeEnabled = true
                    }
                    shuffleOn && !smartShuffleOn -> {
                        ctrl?.setSmartShuffleEnabled(true)
                    }
                    else -> {
                        ctrl?.setSmartShuffleEnabled(false)
                        player.shuffleModeEnabled = false
                    }
                }
            },
            onCycleRepeat = {
                player.repeatMode = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            },
            onSetSleepTimerMinutes = { mins -> PlaybackBridge.smartController?.setSleepTimerMinutes(mins) },
            onSetSleepTimerEndOfTrack = { PlaybackBridge.smartController?.setSleepTimerEndOfTrack() },
            onCancelSleepTimer = { PlaybackBridge.smartController?.cancelSleepTimer() },
            onToggleLike = { vm.toggleLike(currentTrack, failedMsg) },
            onAddToPlaylist = {
                vm.loadLibrary()
                addToPlaylistTrack = currentTrack
            },
            onStartRadio = { playSingleWithRadio(currentTrack) },
            onOpenQueue = { queueSheetOpen = true },
        )
        return
    }

    val activeDetail = vm.backStack.lastOrNull()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHost) },
        bottomBar = {
            Column {
                if (currentTrack != null) {
                    MiniPlayerBar(
                        track = currentTrack,
                        playing = isPlaying,
                        loading = isLoading,
                        hasError = hasError,
                        hasNext = currentIndex < queueTracks.lastIndex,
                        signedIn = signedIn,
                        isLiked = currentTrack.likeId in vm.likedIds,
                        onExpand = { expandedPlayer = true },
                        onTogglePlay = ::togglePlay,
                        onNext = { moveTrack(true) },
                        onToggleLike = { vm.toggleLike(currentTrack, failedMsg) },
                    )
                }
                NavigationBar {
                    val items = listOf(
                        Triple(MainTab.HOME, R.string.tab_home, Icons.Default.Home),
                        Triple(MainTab.EXPLORE, R.string.tab_explore, Icons.Default.Explore),
                        Triple(MainTab.SEARCH, R.string.tab_search, Icons.Default.Search),
                        Triple(MainTab.LIBRARY, R.string.tab_library, Icons.Default.LibraryMusic),
                    )
                    items.forEach { (tab, label, icon) ->
                        NavigationBarItem(
                            selected = activeDetail == null && vm.currentTab == tab,
                            onClick = {
                                vm.backStack.clear()
                                vm.currentTab = tab
                            },
                            icon = { Icon(icon, contentDescription = stringResource(label)) },
                            label = { Text(stringResource(label), maxLines = 1) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (activeDetail != null) {
                when (activeDetail) {
                    is DetailRoute.Settings -> SettingsScreen(
                        session = session,
                        channels = vm.channels,
                        loadingAuth = vm.loadingAuth,
                        settings = settingsState,
                        offlineBytes = offlineState.totalBytes,
                        cacheBytes = cacheBytes,
                        onBack = { vm.popDetail() },
                        onSignIn = ::launchLogin,
                        onSignOut = {
                            vm.signOut()
                            player.stop()
                            player.clearMediaItems()
                        },
                        onSwitchChannel = { vm.switchChannel(it) },
                        onUpdateSettings = { vm.settings.update(it) },
                        onClearAudioCache = {
                            vm.audioCache.clear()
                            cacheBytesTick++
                            vm.showToast(cacheClearedMsg)
                        },
                        onLanguageChanged = { lang ->
                            if (settingsState.language != lang) {
                                vm.settings.update { it.copy(language = lang) }
                                onRecreateForLocale()
                            }
                        },
                        checkingUpdate = vm.checkingUpdate,
                        onCheckUpdates = {
                            vm.checkForUpdates(
                                manual = true,
                                upToDateMsg = resources.getString(R.string.up_to_date, BuildConfig.VERSION_NAME),
                                failedMsg = updateFailedMsg,
                            )
                        },
                    )
                    else -> DetailScreen(
                        route = activeDetail,
                        vm = vm,
                        signedIn = signedIn,
                        currentTrackId = currentTrack?.id,
                        onBack = { vm.popDetail() },
                        onPlayList = ::playList,
                        onStartRadio = ::playSingleWithRadio,
                        onOpenCard = { card -> vm.openTarget(card.target, ::playSingleWithRadio) },
                        onMoreTrack = { t, owned -> actionTrack = t to owned },
                    )
                }
            } else {
                when (vm.currentTab) {
                    MainTab.HOME -> HomeScreen(
                        vm = vm,
                        signedIn = signedIn,
                        currentTrackId = currentTrack?.id,
                        onOpenSettings = { vm.openDetail(DetailRoute.Settings) },
                        onSignIn = ::launchLogin,
                        onPlaySong = { track, list ->
                            if (list != null) playList(list, list.indexOfFirst { it.id == track.id }.coerceAtLeast(0), false, null)
                            else playSingleWithRadio(track)
                        },
                        onOpenCard = { card -> vm.openTarget(card.target, ::playSingleWithRadio) },
                        onMoreTrack = { actionTrack = it to false },
                    )
                    MainTab.EXPLORE -> ExploreScreen(
                        vm = vm,
                        currentTrackId = currentTrack?.id,
                        onOpenSettings = { vm.openDetail(DetailRoute.Settings) },
                        onPlaySong = { track, list ->
                            if (list != null) playList(list, list.indexOfFirst { it.id == track.id }.coerceAtLeast(0), false, null)
                            else playSingleWithRadio(track)
                        },
                        onOpenCard = { card -> vm.openTarget(card.target, ::playSingleWithRadio) },
                        onOpenMood = { mood -> vm.openDetail(DetailRoute.MoodCategory(mood.params, mood.title)) },
                        onMoreTrack = { actionTrack = it to false },
                    )
                    MainTab.SEARCH -> SearchScreen(
                        vm = vm,
                        currentTrackId = currentTrack?.id,
                        onPlaySong = { track, _ -> playSingleWithRadio(track) },
                        onOpenCard = { card -> vm.openTarget(card.target, ::playSingleWithRadio) },
                        onMoreTrack = { actionTrack = it to false },
                    )
                    MainTab.LIBRARY -> LibraryScreen(
                        vm = vm,
                        signedIn = signedIn,
                        accountName = session?.accountName,
                        downloadedCount = offlineState.tracks.size,
                        onSignIn = ::launchLogin,
                        onOpenSettings = { vm.openDetail(DetailRoute.Settings) },
                        onOpenLiked = { vm.openDetail(DetailRoute.LikedSongs) },
                        onOpenHistory = { vm.openDetail(DetailRoute.History) },
                        onOpenDownloads = { vm.openDetail(DetailRoute.Downloads) },
                        onOpenCard = { card -> vm.openTarget(card.target, ::playSingleWithRadio) },
                        onCreatePlaylist = {
                            createPlaylistForTrack = null
                            showCreatePlaylist = true
                        },
                    )
                }
            }
        }
    }
}
