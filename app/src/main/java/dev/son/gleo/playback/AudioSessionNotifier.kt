// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * Broadcasts standard Android audio effect control session lifecycle intents
 * ([AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION] / CLOSE) with
 * [AudioEffect.CONTENT_TYPE_MUSIC] so Samsung One UI's SoundAlive, Adapt Sound,
 * SoundAssistant, and system-wide audio utilities (e.g. Wavelet) cleanly bind to
 * Gleo's active music session.
 */
@UnstableApi
class AudioSessionNotifier(
    context: Context,
    private val player: ExoPlayer,
) : Player.Listener {

    private val appContext = context.applicationContext
    private var openedSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    init {
        player.addListener(this)
        if (player.isPlaying) {
            openSession(player.audioSessionId)
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            openSession(player.audioSessionId)
        } else {
            closeSession()
        }
    }

    override fun onAudioSessionIdChanged(audioSessionId: Int) {
        if (player.isPlaying) {
            openSession(audioSessionId)
        } else if (openedSessionId != audioSessionId) {
            closeSession()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            closeSession()
        }
    }

    private fun openSession(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
        if (openedSessionId == sessionId) return
        closeSession()
        runCatching {
            appContext.sendBroadcast(
                Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, appContext.packageName)
                    putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                }
            )
            openedSessionId = sessionId
        }
    }

    private fun closeSession() {
        val current = openedSessionId
        if (current == C.AUDIO_SESSION_ID_UNSET || current <= 0) return
        openedSessionId = C.AUDIO_SESSION_ID_UNSET
        runCatching {
            appContext.sendBroadcast(
                Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, current)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, appContext.packageName)
                }
            )
        }
    }

    fun close() {
        player.removeListener(this)
        closeSession()
    }
}
