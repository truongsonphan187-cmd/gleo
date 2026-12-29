// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import android.content.Context
import android.media.AudioTrack
import android.media.MediaFormat
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Custom Media3 RenderersFactory tuned for Android 16/17 + Samsung One UI Bluetooth playback:
 *
 * 1. **End-to-end 32-bit float PCM:** Enables [setEnableAudioFloatOutput] so MediaCodec
 *    (Opus 48 kHz & AAC) decodes directly into `ENCODING_PCM_FLOAT`, preserving inter-sample
 *    peak headroom before [AudioMasteringSink] applies smooth gain & -0.2 dBFS peak protection
 *    and feeds Samsung AudioFlinger's native 32-bit float mixer. Automatically falls back to
 *    16-bit PCM if a device route does not support float output.
 * 2. **Disables hidden OS AAC DRC on Android 15–17:** Passes `loudnessCodecController = null`
 *    to [MediaCodecAudioRenderer] and explicitly zeroes AAC DRC keys in [MediaFormat], stopping
 *    Android's `LoudnessCodecController` from silently compressing AAC dynamic range or causing
 *    volume jumps on speaker <-> Bluetooth route changes.
 * 3. **Anti-stutter AudioTrack buffer:** Doubles the minimum PCM AudioTrack buffer from 250 ms
 *    to 500 ms (max 1000 ms, ~192 KB RAM) to eliminate screen-off Bluetooth micro-stutters when
 *    One UI downclocks background CPU cores.
 */
@UnstableApi
class GleoRenderersFactory(
    context: Context,
    private val onAudioTrackCreated: ((AudioTrack) -> Unit)? = null,
    private val onAudioOutputReleased: (() -> Unit)? = null,
) : DefaultRenderersFactory(context) {

    @Volatile
    var masteringSink: AudioMasteringSink? = null
        private set

    init {
        setEnableAudioFloatOutput(true)
        setEnableDecoderFallback(true)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParameters: Boolean,
    ): AudioSink {
        val bufferSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
            .setMinPcmBufferDurationUs(MIN_PCM_BUFFER_DURATION_US)
            .setMaxPcmBufferDurationUs(MAX_PCM_BUFFER_DURATION_US)
            .setPcmBufferMultiplicationFactor(PCM_BUFFER_MULTIPLICATION_FACTOR)
            .build()

        val baseOutputProvider = AudioTrackAudioOutputProvider.Builder(context)
            .setAudioTrackBufferSizeProvider(bufferSizeProvider)
            .build()

        val outputProvider: AudioOutputProvider = if (onAudioTrackCreated != null || onAudioOutputReleased != null) {
            RoutingAudioOutputProvider(
                delegate = baseOutputProvider,
                onAudioTrackCreated = onAudioTrackCreated,
                onReleased = onAudioOutputReleased,
            )
        } else {
            baseOutputProvider
        }

        val defaultSink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
            .setAudioOutputProvider(outputProvider)
            .build()

        return AudioMasteringSink(defaultSink).also { masteringSink = it }
    }

    /**
     * Thin public-API wrapper around [AudioTrackAudioOutputProvider] that surfaces Gleo's live
     * [AudioTrack] instance so [AudioOutputRouteMonitor] can attach an exact per-track
     * `AudioRouting.OnRoutingChangedListener` (handling One UI Media Output & Separate App Sound).
     */
    private class RoutingAudioOutputProvider(
        private val delegate: AudioTrackAudioOutputProvider,
        private val onAudioTrackCreated: ((AudioTrack) -> Unit)?,
        private val onReleased: (() -> Unit)?,
    ) : AudioOutputProvider {
        override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport =
            delegate.getFormatSupport(formatConfig)

        override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig =
            delegate.getOutputConfig(formatConfig)

        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
            val out = delegate.getAudioOutput(config)
            onAudioTrackCreated?.invoke(out.audioTrack)
            return out
        }

        override fun addListener(listener: AudioOutputProvider.Listener) = delegate.addListener(listener)
        override fun removeListener(listener: AudioOutputProvider.Listener) = delegate.removeListener(listener)
        override fun setClock(clock: Clock) = delegate.setClock(clock)
        override fun release() {
            onReleased?.invoke()
            delegate.release()
        }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        out.add(
            GleoMediaCodecAudioRenderer(
                context = context,
                codecAdapterFactory = codecAdapterFactory,
                mediaCodecSelector = mediaCodecSelector,
                enableDecoderFallback = enableDecoderFallback,
                eventHandler = eventHandler,
                eventListener = eventListener,
                audioSink = audioSink,
            )
        )
    }

    private class GleoMediaCodecAudioRenderer(
        context: Context,
        codecAdapterFactory: MediaCodecAdapter.Factory,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        audioSink: AudioSink,
    ) : MediaCodecAudioRenderer(
        context,
        codecAdapterFactory,
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        audioSink,
        /* loudnessCodecController = */ null,
    ) {
        override fun getMediaFormat(
            format: Format,
            codecMimeType: String,
            codecMaxInputSize: Int,
            codecOperatingRate: Float,
        ): MediaFormat {
            val mediaFormat = super.getMediaFormat(
                format,
                codecMimeType,
                codecMaxInputSize,
                codecOperatingRate,
            )
            if (codecMimeType == MimeTypes.AUDIO_AAC) {
                configureCleanAacDrc(mediaFormat)
            }
            return mediaFormat
        }
    }

    companion object {
        // 500 ms - 1000 ms PCM buffer (~192-384 KB RAM at 48 kHz stereo float) for zero
        // screen-off Bluetooth hiccups under One UI Doze/CPU throttling.
        internal const val MIN_PCM_BUFFER_DURATION_US = 500_000
        internal const val MAX_PCM_BUFFER_DURATION_US = 1_000_000
        internal const val PCM_BUFFER_MULTIPLICATION_FACTOR = 4

        // Disable codec-level DRC so AAC streams keep 100% original dynamic range and never
        // fight Gleo's own loudness normalization across Bluetooth / speaker route changes.
        internal fun configureCleanAacDrc(mediaFormat: MediaFormat) {
            mediaFormat.setInteger(MediaFormat.KEY_AAC_DRC_EFFECT_TYPE, 0) // NONE
            mediaFormat.setInteger(MediaFormat.KEY_AAC_DRC_HEAVY_COMPRESSION, 0)
            mediaFormat.setInteger(MediaFormat.KEY_AAC_DRC_ATTENUATION_FACTOR, 0)
            mediaFormat.setInteger(MediaFormat.KEY_AAC_DRC_BOOST_FACTOR, 0)
            mediaFormat.setInteger(MediaFormat.KEY_AAC_DRC_TARGET_REFERENCE_LEVEL, -1)
        }
    }
}
