// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import dev.son.gleo.api.StreamResolver
import dev.son.gleo.playback.AudioMasteringSink
import dev.son.gleo.playback.HfrxAudioEngine
import dev.son.gleo.playback.HfrxSourceProfile
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@androidx.annotation.OptIn(UnstableApi::class)
class AudioPipelineTest {

    @Test
    fun softLimitPeakIsBitExactBelowKneeAndStrictlyBoundedAbove() {
        // Exact bit-for-bit identity below -0.54 dBFS (0.94f)
        for (sample in listOf(0f, 0.1f, -0.5f, 0.93999f, -0.94f, 0.94f)) {
            assertEquals(sample, AudioMasteringSink.softLimitPeak(sample), 0f)
        }

        // Smooth, strictly monotonic, symmetric, and strictly below -0.20 dBFS (0.977f)
        var prev = AudioMasteringSink.SOFT_KNEE_THRESHOLD
        for (peak in listOf(0.96f, 1.0f, 1.15f, 1.35f, 2.0f, 8.0f)) {
            val pos = AudioMasteringSink.softLimitPeak(peak)
            val neg = AudioMasteringSink.softLimitPeak(-peak)
            assertEquals(pos, -neg, 1e-6f)
            assertTrue("Expected monotonic increase at $peak ($pos > $prev)", pos > prev)
            assertTrue("Expected strict bound < ${AudioMasteringSink.PEAK_CEILING}, got $pos", pos < AudioMasteringSink.PEAK_CEILING)
            prev = pos
        }

        // Defensive NaN / Infinity safety
        assertEquals(0f, AudioMasteringSink.softLimitPeak(Float.NaN), 0f)
        assertEquals(0f, AudioMasteringSink.softLimitPeak(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, AudioMasteringSink.softLimitPeak(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun floatMasteringPreservesStereoImageRampsSmoothlyAndProtectsHotPeaks() {
        val frames = 10
        val src = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        val dst = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        repeat(frames) {
            src.putFloat(1.25f)  // +1.94 dBFS inter-sample peak on L
            src.putFloat(-1.25f) // symmetrical peak on R
        }
        src.flip()

        val endGain = AudioMasteringSink.processFloatPcm(
            src = src,
            dst = dst,
            channels = 2,
            startGain = 0.5f,
            targetGain = 1.0f,
            stepPerFrame = 0.05f,
        )
        dst.flip()
        assertEquals(1.0f, endGain, 1e-5f)

        var lastAbs = 0f
        for (i in 0 until frames) {
            val l = dst.getFloat()
            val r = dst.getFloat()
            assertEquals("L/R stereo balance must stay identical on frame $i", l, -r, 1e-6f)
            assertTrue("Gain must ramp monotonically on frame $i", abs(l) >= lastAbs - 1e-6f)
            assertTrue("Output peak must stay below -0.20 dBFS", abs(l) < AudioMasteringSink.PEAK_CEILING)
            lastAbs = abs(l)
        }
    }

    @Test
    fun int16FallbackProcessesCleanlyWithoutOverflow() {
        val src = ByteBuffer.allocateDirect(4 * 2).order(ByteOrder.nativeOrder())
        val dst = ByteBuffer.allocateDirect(4 * 2).order(ByteOrder.nativeOrder())
        src.putShort(Short.MAX_VALUE)
        src.putShort(Short.MIN_VALUE)
        src.putShort(16_384)
        src.putShort(-16_384)
        src.flip()

        AudioMasteringSink.processInt16Pcm(
            src = src,
            dst = dst,
            channels = 2,
            startGain = 1.0f,
            targetGain = 1.0f,
            stepPerFrame = 0.1f,
        )
        dst.flip()
        val maxPos = dst.getShort().toInt()
        val maxNeg = dst.getShort().toInt()
        val midPos = dst.getShort().toInt()
        val midNeg = dst.getShort().toInt()

        assertTrue("Full-scale +1.0 must be soft-limited below 32767 ($maxPos)", maxPos in 31_000..32_100)
        assertTrue("Full-scale -1.0 must be soft-limited above -32768 ($maxNeg)", maxNeg in -32_100..-31_000)
        assertEquals(16_384, midPos)
        assertEquals(-16_384, midNeg)
    }

    @Test
    fun int16DecoderAutomaticallyUpgradesTo32BitFloatSinkWithoutRequantization() {
        val delegate = FakeAudioSink()
        val sink = AudioMasteringSink(delegate)
        sink.configure(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(48_000)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .build(),
            0,
            null,
        )
        assertEquals(
            "AudioMasteringSink should configure downstream AudioTrack in 32-bit float PCM",
            C.ENCODING_PCM_FLOAT,
            delegate.configuredFormat?.pcmEncoding,
        )
        sink.snapGain(0.5f)
        sink.setTargetGain(0.5f, durationMs = 1L)

        // 2 stereo frames of 16-bit PCM (8 bytes in -> 16 bytes 32-bit float out)
        val src = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        src.putShort(16_384)  // +0.5 -> * 0.5 = +0.25f
        src.putShort(-16_384) // -0.5 -> * 0.5 = -0.25f
        src.putShort(Short.MAX_VALUE)
        src.putShort(Short.MIN_VALUE)
        src.flip()

        assertTrue(sink.handleBuffer(src, 2_000L, 1))
        assertEquals(8, src.position())
        assertEquals(4, delegate.capturedFloats.size)
        assertEquals(0.25f, delegate.capturedFloats[0], 1e-5f)
        assertEquals(-0.25f, delegate.capturedFloats[1], 1e-5f)
        assertEquals(0.5f, delegate.capturedFloats[2], 1e-4f)
        assertEquals(-0.5f, delegate.capturedFloats[3], 1e-4f)
    }

    @Test
    fun handleBufferRetryReusesExactStagedBufferWithoutDoubleProcessing() {
        val delegate = FakeAudioSink()
        val sink = AudioMasteringSink(delegate)
        sink.configure(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(48_000)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_FLOAT)
                .build(),
            0,
            null,
        )
        sink.snapGain(0.5f)
        sink.setTargetGain(0.5f, durationMs = 1L)

        val src = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder())
        repeat(8) { src.putFloat(0.8f) }
        src.flip()

        // First call: delegate refuses (returns false)
        delegate.acceptNext = false
        assertFalse(sink.handleBuffer(src, 1_000L, 1))
        assertEquals("Source position must stay at 0 while retry pending", 0, src.position())
        val firstBufRef = delegate.lastBufferRef
        assertNotNull(firstBufRef)

        // Second call with same source: must pass the EXACT same staged ByteBuffer instance
        // and must NOT multiply by 0.5 a second time (expected 0.4f, not 0.2f).
        delegate.acceptNext = true
        assertTrue(sink.handleBuffer(src, 1_000L, 1))
        assertSame("DefaultAudioSink requires identical ByteBuffer reference on retry", firstBufRef, delegate.lastBufferRef)
        assertEquals("Source must be fully consumed after accept", src.limit(), src.position())
        assertEquals(8, delegate.capturedFloats.size)
        for (v in delegate.capturedFloats) {
            assertEquals(0.4f, v, 1e-5f)
        }
    }

    @Test
    fun selectBestHlsAudioPlaylistPrefersHighestStereoQualityAndOriginalTrack() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/233/en.m3u8",TYPE=AUDIO,GROUP-ID="233",CHANNELS="2",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=YES
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/234/ar.m3u8",TYPE=AUDIO,GROUP-ID="234",CHANNELS="2",YT-EXT-AUDIO-CONTENT-ID="ar.3",DEFAULT=YES
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/234/en.m3u8",TYPE=AUDIO,GROUP-ID="234",CHANNELS="2",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=NO
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/235/en.m3u8",TYPE=AUDIO,GROUP-ID="235",CHANNELS="2",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=NO
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/328/en.m3u8",TYPE=AUDIO,GROUP-ID="328",CHANNELS="6",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=NO
            #EXT-X-STREAM-INF:BANDWIDTH=450000,AUDIO="328"
            https://m.googlevideo.com/v328.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=280000,AUDIO="235"
            https://m.googlevideo.com/v235.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=160000,AUDIO="234"
            https://m.googlevideo.com/v234.m3u8
        """.trimIndent()

        // Should pick 235 (256k stereo) over 234 (128k stereo), 233 (48k), and 328 (5.1 surround)
        assertEquals(
            "https://m.googlevideo.com/235/en.m3u8",
            StreamResolver.selectBestHlsAudioPlaylist(master, "en-US.4"),
        )

        // When only 234 + 233 exist, picks 234 matching original trackId over default dubbed track
        val standardMaster = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/233/en.m3u8",TYPE=AUDIO,GROUP-ID="233",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=NO
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/234/ar.m3u8",TYPE=AUDIO,GROUP-ID="234",YT-EXT-AUDIO-CONTENT-ID="ar.3",DEFAULT=YES
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/234/en.m3u8",TYPE=AUDIO,GROUP-ID="234",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=NO
            #EXT-X-MEDIA:URI="https://evil.example.com/251/en.m3u8",TYPE=AUDIO,GROUP-ID="251",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=NO
        """.trimIndent()
        assertEquals(
            "https://m.googlevideo.com/234/en.m3u8",
            StreamResolver.selectBestHlsAudioPlaylist(standardMaster, "en-US.4"),
        )
    }

    @Test
    fun gleoHfrxKeepsBassAndVocalsFlatWithin005dBAndZeroSilenceHiss() {
        val fs = 48_000
        val engine = HfrxAudioEngine().apply {
            configure(fs, 2)
            setSourceProfile(HfrxSourceProfile.STANDARD_AAC)
            setEnabled(true)
            resetState()
        }

        // 1. Silence must produce strictly 0.0f (no hiss floor)
        repeat(1000) {
            val wet = engine.advanceFrameMix()
            assertEquals(0f, engine.processSample(0, 0f, wet), 0f)
            assertEquals(0f, engine.processSample(1, 0f, wet), 0f)
        }

        // 2. Measure bass (80 Hz) & core vocal (1000 Hz): RMS gain must stay within +/-0.05 dB
        for (freq in listOf(80.0, 250.0, 1_000.0)) {
            engine.resetState()
            var inSq = 0.0
            var outSq = 0.0
            val total = 4800 // 100 ms
            val skip = 1200  // skip initial filter settle
            for (n in 0 until total) {
                val x = (0.35 * sin(2.0 * PI * freq * n / fs)).toFloat()
                val wet = engine.advanceFrameMix()
                val y = engine.processSample(0, x, wet)
                if (n >= skip) {
                    inSq += x * x
                    outSq += y * y
                }
            }
            val ratio = sqrt(outSq / inSq)
            assertTrue(
                "Gleo HFR-X altered $freq Hz level by ratio=$ratio (must stay 0.994..1.006, i.e. +-0.05 dB)",
                ratio in 0.994..1.006,
            )
        }
    }

    @Test
    fun gleoHfrxRegenerates15kHzAirFrom75kHzAndTamesHarshness() {
        val fs = 48_000
        val engine = HfrxAudioEngine().apply {
            configure(fs, 2)
            setSourceProfile(HfrxSourceProfile.STANDARD_AAC)
            setEnabled(true)
            resetState()
        }

        // Feed a pure 7.5 kHz sine wave (simulating 128k audio cut off below 15 kHz)
        // and measure DFT energy at 15.0 kHz (the regenerated 2nd-harmonic upper-air!).
        val total = 4800
        val start = 2400
        val count = total - start
        var cos15 = 0.0
        var sin15 = 0.0
        var cos75 = 0.0
        var sin75 = 0.0
        for (n in 0 until total) {
            val x = (0.25 * sin(2.0 * PI * 7_500.0 * n / fs)).toFloat()
            val wet = engine.advanceFrameMix()
            val y = engine.processSample(0, x, wet)
            if (n >= start) {
                val k = n - start
                val w15 = 2.0 * PI * 15_000.0 * k / fs
                val w75 = 2.0 * PI * 7_500.0 * k / fs
                cos15 += y * cos(w15)
                sin15 += y * sin(w15)
                cos75 += y * cos(w75)
                sin75 += y * sin(w75)
            }
        }
        val mag15 = 2.0 * sqrt(cos15 * cos15 + sin15 * sin15) / count
        val mag75 = 2.0 * sqrt(cos75 * cos75 + sin75 * sin75) / count

        // Regenerated 15 kHz harmonic air should be clearly present yet tasteful (0.015..0.09)
        assertTrue("Expected regenerated 15 kHz air harmonic, got $mag15", mag15 in 0.015..0.09)
        // Dynamic De-Harsh should gently tame an isolated harsh 7.5 kHz sine while staying natural
        assertTrue("Expected Dynamic De-Harsh to tame isolated 7.5 kHz harsh spike (< 0.255), got $mag75", mag75 < 0.255)
        assertTrue("De-Harsh should remain gentle (> 0.17), got $mag75", mag75 > 0.17)
    }

    @Test
    fun gleoHfrxTransientClarityAndMultiSampleRateStability() {
        for (fs in listOf(22_050, 44_100, 48_000, 96_000)) {
            val engine = HfrxAudioEngine().apply {
                configure(fs, 2)
                setSourceProfile(HfrxSourceProfile.STANDARD_AAC)
                setEnabled(true)
                resetState()
            }
            // Feed a sharp 8 kHz percussive burst after silence and verify finite, bounded output
            var maxPeak = 0f
            for (n in 0 until (fs / 10)) {
                val x = if (n > fs / 40) (0.3 * sin(2.0 * PI * 8_000.0 * n / fs)).toFloat() else 0f
                val wet = engine.advanceFrameMix()
                val yL = engine.processSample(0, x, wet)
                val yR = engine.processSample(1, -x, wet)
                assertTrue("Non-finite output at $fs Hz", yL.isFinite() && yR.isFinite())
                maxPeak = maxOf(maxPeak, abs(yL), abs(yR))
            }
            assertTrue("Output peak runaway at $fs Hz: $maxPeak", maxPeak in 0.25f..0.70f)
        }
    }

    private class FakeAudioSink : AudioSink {
        var acceptNext = true
        var lastBufferRef: ByteBuffer? = null
        var configuredFormat: Format? = null
        val capturedFloats = mutableListOf<Float>()

        override fun setListener(listener: AudioSink.Listener) = Unit
        override fun supportsFormat(format: Format): Boolean = true
        override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            configuredFormat = inputFormat
        }
        override fun play() = Unit
        override fun handleDiscontinuity() = Unit
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            lastBufferRef = buffer
            if (!acceptNext) return false
            while (buffer.remaining() >= 4) {
                capturedFloats.add(buffer.getFloat())
            }
            return true
        }
        override fun playToEndOfStream() = Unit
        override fun isEnded(): Boolean = false
        override fun hasPendingData(): Boolean = false
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) = Unit
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) = Unit
        override fun getAudioAttributes(): AudioAttributes = AudioAttributes.DEFAULT
        override fun setAudioSessionId(audioSessionId: Int) = Unit
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit
        override fun getAudioTrackBufferSizeUs(): Long = 500_000L
        override fun enableTunnelingV21() = Unit
        override fun disableTunneling() = Unit
        override fun setOffloadMode(offloadMode: Int) = Unit
        override fun setOffloadDelayPadding(encoderDelay: Int, encoderPadding: Int) = Unit
        override fun setVolume(volume: Float) = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun reset() = Unit
    }
}
