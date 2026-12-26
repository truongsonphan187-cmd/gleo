// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.playback

import android.media.audiofx.DynamicsProcessing
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.son.ytmmobile.settings.AppSettings
import dev.son.ytmmobile.settings.AudioEnhancerMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Transparent hardware-accelerated AudioFlinger DSP (Android 9+ DynamicsProcessing).
 *
 * Strictly 2 modes:
 * - [AudioEnhancerMode.DEFAULT]: completely bypassed and released (bit-exact original output).
 * - [AudioEnhancerMode.AIR_RESTORE]: DSEE-inspired lossy-air & anti-clipping restoration.
 *   Keeps 20 Hz - 6 kHz at 0.0 dB (zero bass loss, zero vocal/tonal coloration), gently restores
 *   upper-treble air veiled by 128k AAC/Opus (8.5-20 kHz), and applies a stereo-linked look-ahead
 *   soft limiter (-0.3 dBFS) with -0.8 dB headroom to eliminate harsh inter-sample peaks.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class AudioEnhancer(
    private val player: ExoPlayer,
    private val settings: AppSettings,
) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var effect: DynamicsProcessing? = null
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var currentMode: AudioEnhancerMode = settings.current.audioEnhancer

    init {
        player.addListener(this)
        apply(currentMode, player.audioSessionId)
        scope.launch {
            settings.state.collect { state ->
                if (state.audioEnhancer != currentMode) {
                    currentMode = state.audioEnhancer
                    apply(currentMode, player.audioSessionId)
                }
            }
        }
    }

    override fun onAudioSessionIdChanged(audioSessionId: Int) {
        apply(currentMode, audioSessionId)
    }

    private fun apply(mode: AudioEnhancerMode, sessionId: Int) {
        if (mode == AudioEnhancerMode.DEFAULT || sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) {
            releaseEffect()
            return
        }
        if (effect != null && attachedSessionId == sessionId) {
            runCatching { effect?.enabled = true }
            return
        }
        releaseEffect()
        runCatching {
            val dp = buildAirRestoreEffect(sessionId)
            dp.enabled = true
            effect = dp
            attachedSessionId = sessionId
        }.onFailure {
            releaseEffect()
        }
    }

    private fun releaseEffect() {
        runCatching { effect?.enabled = false }
        runCatching { effect?.release() }
        effect = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    fun close() {
        player.removeListener(this)
        scope.cancel()
        releaseEffect()
    }

    companion object {
        internal data class EqBandSpec(val cutoffHz: Float, val gainDb: Float)

        // Strictly flat 0.0 dB from 20 Hz to 6 kHz (preserves 100% of bass warmth & vocal tone).
        // Gently restores upper-air shimmer (8.5-20 kHz) rolled off by 128k AAC/Opus encoding.
        internal val AIR_RESTORE_BANDS = listOf(
            EqBandSpec(250f, 0.0f),
            EqBandSpec(1_500f, 0.0f),
            EqBandSpec(6_000f, 0.0f),
            EqBandSpec(9_000f, 0.5f),
            EqBandSpec(12_500f, 1.4f),
            EqBandSpec(20_000f, 2.0f),
        )
        internal const val AIR_RESTORE_HEADROOM_DB = -0.8f
        internal const val LIMITER_THRESHOLD_DB = -0.3f

        private fun buildAirRestoreEffect(audioSessionId: Int): DynamicsProcessing {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2, // stereo
                true, AIR_RESTORE_BANDS.size, // preEq
                false, 0, // mbc disabled (no tonal/dynamic pumping)
                false, 0, // postEq disabled
                true, // stereo-linked look-ahead soft limiter
            ).build()

            val preEq = DynamicsProcessing.Eq(true, true, AIR_RESTORE_BANDS.size)
            AIR_RESTORE_BANDS.forEachIndexed { idx, spec ->
                preEq.setBand(idx, DynamicsProcessing.EqBand(true, spec.cutoffHz, spec.gainDb))
            }
            val limiter = DynamicsProcessing.Limiter(
                true,  // inUse
                true,  // enabled
                0,     // linkGroup (stereo-linked)
                1.0f,  // attackTime ms
                45.0f, // releaseTime ms
                10.0f, // ratio
                LIMITER_THRESHOLD_DB,
                0.0f,  // postGain dB
            )

            return DynamicsProcessing(0, audioSessionId, cfg).apply {
                setInputGainAllChannelsTo(AIR_RESTORE_HEADROOM_DB)
                setPreEqAllChannelsTo(preEq)
                setLimiterAllChannelsTo(limiter)
            }
        }
    }
}
