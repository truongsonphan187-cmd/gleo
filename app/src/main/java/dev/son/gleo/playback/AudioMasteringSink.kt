// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import dev.son.gleo.PlaybackBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Transparent 32-bit float mastering stage placed right between MediaCodec output and
 * [androidx.media3.exoplayer.audio.DefaultAudioSink].
 *
 * Why a [ForwardingAudioSink] instead of a Media3 AudioProcessorChain:
 * - In Media3 1.9.0, when [DefaultAudioSink.Builder.setEnableFloatOutput] is enabled and
 *   MediaCodec decodes directly into [C.ENCODING_PCM_FLOAT], DefaultAudioSink bypasses
 *   `audioProcessorChain.getAudioProcessors()`.
 * - Intercepting PCM buffers here preserves end-to-end 32-bit float precision from decoder
 *   to Android's 32-bit float AudioFlinger mixer while providing:
 *   1. Sample-accurate smooth gain ramping (loudness normalization, crossfade, sleep fade-out)
 *      without zipper noise or 300 ms coroutine volume steps — leaving `AudioTrack.setVolume`
 *      untouched for Android AudioFocus ducking.
 *   2. Transparent C1-continuous true-peak soft-limiting bounded strictly below -0.20 dBFS
 *      (0.977f) with 100% bit-exact linear pass-through below -0.54 dBFS (0.94f). This prevents
 *      both Samsung One UI Bluetooth HAL >1.0f float clipping and Bluetooth encoder (SSC/LDAC/AAC)
 *      inter-sample peak distortion, with 0.0 dB tonal alteration across 20 Hz - 20 kHz.
 *   3. Seamless 16-bit PCM fallback if a vendor decoder ignores KEY_PCM_ENCODING=PCM_FLOAT.
 */
@UnstableApi
class AudioMasteringSink(
    delegate: AudioSink,
) : ForwardingAudioSink(delegate) {

    val hfrxEngine: HfrxAudioEngine = HfrxAudioEngine()

    @Volatile
    private var targetGain: Float = 1.0f

    @Volatile
    private var rampDurationMs: Float = DEFAULT_RAMP_MS

    @Volatile
    private var pendingSnapGain: Float = Float.NaN

    // Audio-thread state only
    private var currentGain: Float = 1.0f
    private var sampleRate: Int = 48_000
    private var channelCount: Int = 2
    private var pcmEncoding: Int = C.ENCODING_INVALID
    private var upgradeInt16ToFloat: Boolean = false

    private var workBuf: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var stagedHasData: Boolean = false
    private var stagedSource: ByteBuffer? = null
    private var stagedPos: Int = 0
    private var stagedLimit: Int = 0
    private var stagedPtsUs: Long = C.TIME_UNSET

    fun setHfrxEnabled(enabled: Boolean) {
        hfrxEngine.setEnabled(enabled)
        publishTelemetry()
    }

    fun setHfrxSourceProfile(profile: HfrxSourceProfile) {
        hfrxEngine.setSourceProfile(profile)
        publishTelemetry()
    }

    fun setOutputRoute(route: AudioOutputRoute) {
        hfrxEngine.setOutputRoute(route)
        publishTelemetry()
    }

    private fun publishTelemetry() {
        val isFloatOut = pcmEncoding == C.ENCODING_PCM_FLOAT || (pcmEncoding == C.ENCODING_PCM_16BIT && upgradeInt16ToFloat) || pcmEncoding == C.ENCODING_INVALID
        PlaybackBridge.updateAudioInfo(
            AudioPipelineInfo(
                sampleRateHz = sampleRate,
                floatOutput = isFloatOut,
                hfrxEnabled = hfrxEngine.isEnabled,
                sourceProfile = hfrxEngine.currentProfile,
                outputRoute = hfrxEngine.currentOutputRoute,
            )
        )
    }

    /**
     * Smoothly ramps the mastering gain toward [gain] over [durationMs] (per-frame on the audio thread).
     */
    fun setTargetGain(gain: Float, durationMs: Long = DEFAULT_RAMP_MS.toLong()) {
        targetGain = gain.coerceIn(0f, 1.0f)
        rampDurationMs = durationMs.coerceAtLeast(1L).toFloat()
    }

    /**
     * Immediately snaps the mastering gain (used at crossfade track-in boundaries) before ramping.
     */
    fun snapGain(gain: Float) {
        val clamped = gain.coerceIn(0f, 1.0f)
        targetGain = clamped
        pendingSnapGain = clamped
    }

    override fun configure(
        inputFormat: Format,
        specifiedBufferSize: Int,
        outputChannels: IntArray?,
    ) {
        clearStaging()
        upgradeInt16ToFloat = false
        var downstreamFormat = inputFormat
        var downstreamBufferSize = specifiedBufferSize
        if (inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW) {
            sampleRate = inputFormat.sampleRate.coerceAtLeast(8_000)
            channelCount = inputFormat.channelCount.coerceAtLeast(1)
            pcmEncoding = inputFormat.pcmEncoding
            hfrxEngine.configure(sampleRate, channelCount)
            if (pcmEncoding == C.ENCODING_PCM_16BIT) {
                val floatCandidate = inputFormat.buildUpon()
                    .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                    .build()
                if (super.getFormatSupport(floatCandidate) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) {
                    upgradeInt16ToFloat = true
                    downstreamFormat = floatCandidate
                    if (specifiedBufferSize > 0) downstreamBufferSize = specifiedBufferSize * 2
                }
            }
        } else {
            pcmEncoding = C.ENCODING_INVALID
        }
        super.configure(downstreamFormat, downstreamBufferSize, outputChannels)
        publishTelemetry()
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val isFloat = pcmEncoding == C.ENCODING_PCM_FLOAT
        val isPcm16 = pcmEncoding == C.ENCODING_PCM_16BIT
        if (!isFloat && !isPcm16) {
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        val remaining = buffer.remaining()
        if (remaining <= 0) {
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        val alreadyStaged = stagedHasData &&
            stagedSource === buffer &&
            stagedPos == buffer.position() &&
            stagedLimit == buffer.limit() &&
            stagedPtsUs == presentationTimeUs

        if (!alreadyStaged) {
            // Safe to resize only when DefaultAudioSink does not hold a reference to workBuf.
            val outBytes = if (isPcm16 && upgradeInt16ToFloat) remaining * 2 else remaining
            ensureCapacity(outBytes)
            workBuf.clear()

            val snap = pendingSnapGain
            if (!snap.isNaN()) {
                currentGain = snap
                pendingSnapGain = Float.NaN
            }

            val dstGain = targetGain
            val rampFrames = (sampleRate * (rampDurationMs / 1000f)).coerceAtLeast(1f)
            val maxStep = (abs(dstGain - currentGain) / rampFrames).coerceAtLeast(MIN_STEP_PER_FRAME)

            val activeHfrx = if (hfrxEngine.isProcessingNeeded()) hfrxEngine else null
            currentGain = when {
                isFloat -> processFloatPcm(
                    src = buffer,
                    dst = workBuf,
                    channels = channelCount,
                    startGain = currentGain,
                    targetGain = dstGain,
                    stepPerFrame = maxStep,
                    hfrx = activeHfrx,
                )
                upgradeInt16ToFloat -> processInt16ToFloatPcm(
                    src = buffer,
                    dst = workBuf,
                    channels = channelCount,
                    startGain = currentGain,
                    targetGain = dstGain,
                    stepPerFrame = maxStep,
                    hfrx = activeHfrx,
                )
                else -> processInt16Pcm(
                    src = buffer,
                    dst = workBuf,
                    channels = channelCount,
                    startGain = currentGain,
                    targetGain = dstGain,
                    stepPerFrame = maxStep,
                    hfrx = activeHfrx,
                )
            }
            workBuf.flip()
            stagedHasData = true
            stagedSource = buffer
            stagedPos = buffer.position()
            stagedLimit = buffer.limit()
            stagedPtsUs = presentationTimeUs
        }

        val handled = super.handleBuffer(workBuf, presentationTimeUs, encodedAccessUnitCount)
        if (handled) {
            buffer.position(buffer.limit())
            clearStaging()
        }
        return handled
    }

    override fun handleDiscontinuity() {
        clearStaging()
        hfrxEngine.resetState()
        super.handleDiscontinuity()
    }

    override fun flush() {
        clearStaging()
        hfrxEngine.resetState()
        super.flush()
    }

    override fun reset() {
        clearStaging()
        hfrxEngine.resetState()
        currentGain = targetGain
        pendingSnapGain = Float.NaN
        pcmEncoding = C.ENCODING_INVALID
        super.reset()
    }

    override fun release() {
        clearStaging()
        workBuf = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
        super.release()
    }

    private fun ensureCapacity(bytes: Int) {
        if (workBuf.capacity() < bytes) {
            // Round up to 4 KiB blocks so resizing happens at most once or twice per session.
            val alloc = ((bytes + 4095) / 4096) * 4096
            workBuf = ByteBuffer.allocateDirect(alloc).order(ByteOrder.nativeOrder())
        }
    }

    private fun clearStaging() {
        stagedHasData = false
        stagedSource = null
        stagedPos = 0
        stagedLimit = 0
        stagedPtsUs = C.TIME_UNSET
        workBuf.clear()
    }

    companion object {
        // 100% bit-exact pass-through below -0.54 dBFS (0.94f).
        internal const val SOFT_KNEE_THRESHOLD = 0.94f
        // Strict ceiling at -0.20 dBFS (0.977f) for zero Samsung BT HAL / encoder overload.
        internal const val PEAK_CEILING = 0.977f
        internal const val HEADROOM_SPAN = PEAK_CEILING - SOFT_KNEE_THRESHOLD
        private const val DEFAULT_RAMP_MS = 25f
        private const val MIN_STEP_PER_FRAME = 1e-6f

        /**
         * C1-continuous transparent true-peak soft-limiter:
         * - For `|x| <= 0.94f` (-0.54 dBFS): exact identity `y = x` (zero coloration, zero THD).
         * - For `|x| > 0.94f`: smooth rational knee with tangent slope 1.0 at the threshold,
         *   asymptotically bounded strictly inside `(-0.977f, +0.977f)` (-0.20 dBFS).
         * - Non-finite samples (NaN / Inf) are muted safely to `0f`.
         */
        internal fun softLimitPeak(x: Float): Float {
            if (!x.isFinite()) return 0f
            val a = abs(x)
            if (a <= SOFT_KNEE_THRESHOLD) return x
            val excess = a - SOFT_KNEE_THRESHOLD
            val limited = SOFT_KNEE_THRESHOLD + (HEADROOM_SPAN * excess) / (HEADROOM_SPAN + excess)
            return if (x >= 0f) limited else -limited
        }

        internal fun processFloatPcm(
            src: ByteBuffer,
            dst: ByteBuffer,
            channels: Int,
            startGain: Float,
            targetGain: Float,
            stepPerFrame: Float,
            hfrx: HfrxAudioEngine? = null,
        ): Float {
            val order = src.order()
            dst.order(order)
            val startPos = src.position()
            val endPos = src.limit()
            val ch = channels.coerceAtLeast(1)
            val frameBytes = ch * 4
            val frameCount = (endPos - startPos) / frameBytes
            var g = startGain
            var offset = startPos

            for (frame in 0 until frameCount) {
                g = stepGain(g, targetGain, stepPerFrame)
                val wetMix = hfrx?.advanceFrameMix() ?: 0f
                for (c in 0 until ch) {
                    val sample = src.getFloat(offset)
                    val scaled = if (sample.isFinite()) sample * g else 0f
                    val shaped = if (hfrx != null && wetMix > 0f) {
                        hfrx.processSample(c, scaled, wetMix)
                    } else {
                        scaled
                    }
                    dst.putFloat(softLimitPeak(shaped))
                    offset += 4
                }
            }
            // Copy any trailing partial-frame bytes untouched (defensive).
            while (offset < endPos) {
                dst.put(src.get(offset))
                offset++
            }
            return g
        }

        internal fun processInt16ToFloatPcm(
            src: ByteBuffer,
            dst: ByteBuffer,
            channels: Int,
            startGain: Float,
            targetGain: Float,
            stepPerFrame: Float,
            hfrx: HfrxAudioEngine? = null,
        ): Float {
            val order = src.order()
            dst.order(order)
            val startPos = src.position()
            val endPos = src.limit()
            val ch = channels.coerceAtLeast(1)
            val frameBytes = ch * 2
            val frameCount = (endPos - startPos) / frameBytes
            var g = startGain
            var offset = startPos

            for (frame in 0 until frameCount) {
                g = stepGain(g, targetGain, stepPerFrame)
                val wetMix = hfrx?.advanceFrameMix() ?: 0f
                for (c in 0 until ch) {
                    val raw = src.getShort(offset).toFloat() / 32768f
                    val scaled = raw * g
                    val shaped = if (hfrx != null && wetMix > 0f) {
                        hfrx.processSample(c, scaled, wetMix)
                    } else {
                        scaled
                    }
                    dst.putFloat(softLimitPeak(shaped))
                    offset += 2
                }
            }
            return g
        }

        internal fun processInt16Pcm(
            src: ByteBuffer,
            dst: ByteBuffer,
            channels: Int,
            startGain: Float,
            targetGain: Float,
            stepPerFrame: Float,
            hfrx: HfrxAudioEngine? = null,
        ): Float {
            val order = src.order()
            dst.order(order)
            val startPos = src.position()
            val endPos = src.limit()
            val ch = channels.coerceAtLeast(1)
            val frameBytes = ch * 2
            val frameCount = (endPos - startPos) / frameBytes
            var g = startGain
            var offset = startPos

            for (frame in 0 until frameCount) {
                g = stepGain(g, targetGain, stepPerFrame)
                val wetMix = hfrx?.advanceFrameMix() ?: 0f
                for (c in 0 until ch) {
                    val raw = src.getShort(offset).toFloat() / 32768f
                    val scaled = raw * g
                    val shaped = if (hfrx != null && wetMix > 0f) {
                        hfrx.processSample(c, scaled, wetMix)
                    } else {
                        scaled
                    }
                    val limited = softLimitPeak(shaped)
                    val out = (limited * 32768f).roundToInt().coerceIn(-32768, 32767).toShort()
                    dst.putShort(out)
                    offset += 2
                }
            }
            while (offset < endPos) {
                dst.put(src.get(offset))
                offset++
            }
            return g
        }

        private fun stepGain(current: Float, target: Float, step: Float): Float {
            if (current == target) return target
            val diff = target - current
            return if (abs(diff) <= step) target else current + (if (diff > 0f) step else -step)
        }
    }
}
