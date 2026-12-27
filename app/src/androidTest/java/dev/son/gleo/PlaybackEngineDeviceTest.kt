// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.test.platform.app.InstrumentationRegistry
import dev.son.gleo.api.StreamUnavailableException
import dev.son.gleo.model.Link
import dev.son.gleo.model.Track
import dev.son.gleo.playback.AutoRadio
import dev.son.gleo.playback.GleoRenderersFactory
import dev.son.gleo.playback.MediaItems
import dev.son.gleo.playback.ProgressiveRefusedException
import dev.son.gleo.playback.QueueMode
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackEngineDeviceTest {
    private val connected = AtomicBoolean(false)
    private val radioCalls = AtomicInteger()
    private val hlsCalls = AtomicInteger()
    private val seed = Track("aaaaaaaaaaa", "Seed", listOf(Link("Artist")))
    private val next = Track("bbbbbbbbbbb", "Next", listOf(Link("Artist")))

    private fun silenceWav(): ByteArray {
        val size = 12_000
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + size); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(size)
        }.array()
    }

    private fun exercise(
        unavailable: Boolean = false,
        httpStatus: Int? = null,
        hlsResolver: ((String) -> String?)? = null,
        block: suspend ExoPlayer.() -> Unit,
    ) = runBlocking(Dispatchers.Main) {
        radioCalls.set(0)
        hlsCalls.set(0)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val factory = DataSource.Factory {
            val data = ByteArrayDataSource(silenceWav())
            object : DataSource by data {
                override fun open(dataSpec: DataSpec): Long {
                    if (dataSpec.uri.scheme == "https") {
                        return data.open(dataSpec)
                    }
                    if (unavailable) throw StreamUnavailableException("UNPLAYABLE", "Refused")
                    if (httpStatus == 403 && dataSpec.uri.lastPathSegment == seed.id) {
                        throw ProgressiveRefusedException()
                    }
                    if (httpStatus != null && dataSpec.uri.lastPathSegment == seed.id) {
                        throw HttpDataSource.InvalidResponseCodeException(
                            httpStatus, null, null, emptyMap(), dataSpec, byteArrayOf()
                        )
                    }
                    return data.open(dataSpec)
                }
            }
        }
        val renderersFactory = GleoRenderersFactory(context)
        val player = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(factory)
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            )
            .build()
        val radio = AutoRadio(
            player = player,
            connected = connected::get,
            recommendations = { id, _ ->
                radioCalls.incrementAndGet()
                if (!connected.get()) throw IOException("Offline")
                if (id == seed.id) listOf(seed, next, next) else emptyList()
            },
            hlsResolver = hlsResolver?.let { fn ->
                { id ->
                    hlsCalls.incrementAndGet()
                    fn(id)
                }
            },
        )
        player.addListener(radio)
        try {
            withTimeout(15_000L) { player.block() }
        } finally {
            radio.close()
            player.release()
        }
    }

    private suspend fun ExoPlayer.until(predicate: () -> Boolean) {
        while (!predicate()) {
            playerError?.let { throw it }
            delay(25L)
        }
    }

    @Test
    fun offlineFinishThenReconnectAdvancesOnce() = exercise {
        connected.set(false)
        setMediaItem(MediaItems.fromTrack(seed, QueueMode.RADIO))
        prepare()
        play()
        until { playbackState == Player.STATE_ENDED }
        assertEquals(1, radioCalls.get())
        connected.set(true)
        until { currentMediaItemIndex == 1 && isPlaying }
        assertEquals(2, mediaItemCount)
        assertEquals(next.id, currentMediaItem?.mediaId)
    }

    @Test
    fun listModeNeverRequestsAutoRadio() = exercise {
        connected.set(true)
        setMediaItem(MediaItems.fromTrack(seed, QueueMode.LIST))
        prepare()
        play()
        until { playbackState == Player.STATE_ENDED }
        assertEquals(0, radioCalls.get())
        assertEquals(1, mediaItemCount)
    }

    @Test
    fun radioStopsAfterTwoConsecutiveUnavailableSkips() = exercise(unavailable = true) {
        connected.set(true)
        setMediaItems(List(4) { MediaItems.fromTrack(seed.copy(id = "aaaaaaaaaa$it"), QueueMode.RADIO) })
        prepare()
        play()
        while (currentMediaItemIndex < 2 || playerError == null) delay(25L)
        delay(1800L)
        assertEquals(2, currentMediaItemIndex)
        assertNotNull(playerError)
    }

    @Test
    fun http403AttemptsHlsBeforeAdvancingRadio() = exercise(
        httpStatus = 403,
        hlsResolver = { null },
    ) {
        connected.set(true)
        setMediaItems(listOf(seed, next).map { MediaItems.fromTrack(it, QueueMode.RADIO) })
        prepare()
        play()
        while (currentMediaItemIndex != 1 || !isPlaying) delay(25L)
        assertEquals(1, hlsCalls.get())
        assertEquals(next.id, currentMediaItem?.mediaId)
    }

    @Test
    fun temporary503DoesNotSkip() = exercise(httpStatus = 503) {
        connected.set(true)
        setMediaItems(listOf(seed, next).map { MediaItems.fromTrack(it, QueueMode.RADIO) })
        prepare()
        play()
        while (playerError == null) delay(25L)
        delay(1800L)
        assertEquals(0, currentMediaItemIndex)
        assertNotNull(playerError)
    }

    @Test
    fun gleoFloatMasteringPipelinePlays48kStereoCleanly() = runBlocking(Dispatchers.Main) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sampleRate = 48_000
        val frames = sampleRate / 2 // 500 ms stereo float WAV (IEEE float format tag = 3)
        val dataBytes = frames * 2 * 4
        val wav = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(3) // WAVE_FORMAT_IEEE_FLOAT
            putShort(2) // stereo
            putInt(sampleRate)
            putInt(sampleRate * 2 * 4)
            putShort(8)
            putShort(32)
            put("data".toByteArray()); putInt(dataBytes)
            // Feed hot >1.0f peaks to exercise the float soft-limiter end-to-end on real AudioFlinger
            repeat(frames) { i ->
                val v = if ((i / 64) % 2 == 0) 1.25f else -1.25f
                putFloat(v * 0.05f) // quiet enough for emulator, plus occasional hot peaks
                putFloat(v * 0.05f)
            }
        }.array()

        val renderersFactory = GleoRenderersFactory(context)
        val player = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(DataSource.Factory { ByteArrayDataSource(wav) })
            )
            .build()
        try {
            val sink = renderersFactory.masteringSink
            assertNotNull("GleoRenderersFactory must expose AudioMasteringSink", sink)
            sink?.setHfrxEnabled(true)
            sink?.snapGain(0.25f)
            sink?.setTargetGain(0.85f, durationMs = 250L)
            player.setMediaItem(MediaItems.fromTrack(seed, QueueMode.LIST))
            player.prepare()
            player.play()
            withTimeout(10_000L) {
                while (player.playbackState != Player.STATE_ENDED) {
                    player.playerError?.let { throw it }
                    delay(25L)
                }
            }
            assertNull(player.playerError)
        } finally {
            player.release()
        }
    }
}
