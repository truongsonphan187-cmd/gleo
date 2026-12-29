// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.Closeable

/**
 * Tracks Gleo's *actual* active Android audio output route with zero extra permissions,
 * built specifically to handle Samsung One UI's Media Output switcher and Separate App Sound:
 *
 * 1. **Primary (exact per-track truth):** Attaches [AudioRouting.OnRoutingChangedListener] directly
 *    to Media3's live [AudioTrack] via [attachAudioTrack], reading `AudioTrack.routedDevice`.
 *    This catches switches made in Samsung One UI's Quick Panel "Media Output" (Bluetooth <->
 *    Speaker without disconnecting Bluetooth) as well as Samsung "Separate App Sound".
 * 2. **Baseline / idle fallback:** Queries [AudioManager.getAudioDevicesForAttributes] (API 33+)
 *    paired with [AudioDeviceCallback] so the route is already accurate before the first
 *    AudioTrack starts or when headphones connect/disconnect while paused.
 */
class AudioOutputRouteMonitor(
    context: Context,
    private val onRouteChanged: (AudioOutputRoute) -> Unit,
) : Closeable {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    @Volatile
    private var closed = false
    private var lastReported: AudioOutputRoute? = null
    private var trackedAudioTrack: AudioTrack? = null

    private val routingListener = AudioRouting.OnRoutingChangedListener { routing ->
        if (closed) return@OnRoutingChangedListener
        val routed = runCatching { routing.routedDevice }.getOrNull()
        val next = if (routed != null) {
            AudioOutputRoute.fromDeviceType(routed.type)
        } else {
            querySystemMediaRoute()
        }
        publish(next)
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (!closed) refreshRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (!closed) refreshRoute()
        }
    }

    init {
        runCatching {
            audioManager?.registerAudioDeviceCallback(deviceCallback, mainHandler)
        }
        publish(querySystemMediaRoute())
    }

    /**
     * Hooks directly onto Gleo's live Media3 [AudioTrack] to receive exact AudioFlinger routing
     * notifications. Safe to call from Media3's playback thread.
     */
    fun attachAudioTrack(track: AudioTrack) {
        if (closed) return
        mainHandler.post {
            if (closed) return@post
            if (trackedAudioTrack === track) {
                refreshRoute()
                return@post
            }
            detachCurrentTrackLocked()
            trackedAudioTrack = track
            runCatching { track.addOnRoutingChangedListener(routingListener, mainHandler) }
            val routed = runCatching { track.routedDevice }.getOrNull()
            publish(
                if (routed != null) AudioOutputRoute.fromDeviceType(routed.type)
                else querySystemMediaRoute()
            )
        }
    }

    fun detachAudioTrack() {
        mainHandler.post {
            detachCurrentTrackLocked()
            if (!closed) publish(querySystemMediaRoute())
        }
    }

    private fun detachCurrentTrackLocked() {
        val prev = trackedAudioTrack ?: return
        trackedAudioTrack = null
        runCatching { prev.removeOnRoutingChangedListener(routingListener) }
    }

    private fun refreshRoute() {
        val routed = runCatching { trackedAudioTrack?.routedDevice }.getOrNull()
        val next = if (routed != null) {
            AudioOutputRoute.fromDeviceType(routed.type)
        } else {
            querySystemMediaRoute()
        }
        publish(next)
    }

    private fun querySystemMediaRoute(): AudioOutputRoute {
        val am = audioManager ?: return AudioOutputRoute.BLUETOOTH
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val active = runCatching { am.getAudioDevicesForAttributes(mediaAttrs) }.getOrNull()
            if (!active.isNullOrEmpty()) {
                return resolvePreferredRoute(active.map { it.type })
            }
        }
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
        if (!outputs.isNullOrEmpty()) {
            return resolvePreferredRoute(outputs.map { it.type })
        }
        return AudioOutputRoute.SPEAKER
    }

    private fun publish(route: AudioOutputRoute) {
        if (route == lastReported) return
        lastReported = route
        onRouteChanged(route)
    }

    override fun close() {
        closed = true
        mainHandler.post { detachCurrentTrackLocked() }
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
    }

    companion object {
        /**
         * Resolves a list of Android [AudioDeviceInfo] types into the primary [AudioOutputRoute].
         * When multiple devices are listed (e.g. API < 33 `getDevices`), active external audio
         * routes (Bluetooth / Headset / Other) take precedence over the always-present speaker.
         */
        internal fun resolvePreferredRoute(deviceTypes: List<Int>): AudioOutputRoute {
            if (deviceTypes.isEmpty()) return AudioOutputRoute.SPEAKER
            val routes = deviceTypes.map { AudioOutputRoute.fromDeviceType(it) }
            return when {
                AudioOutputRoute.BLUETOOTH in routes -> AudioOutputRoute.BLUETOOTH
                AudioOutputRoute.HEADSET in routes -> AudioOutputRoute.HEADSET
                AudioOutputRoute.OTHER in routes -> AudioOutputRoute.OTHER
                else -> AudioOutputRoute.SPEAKER
            }
        }
    }
}
