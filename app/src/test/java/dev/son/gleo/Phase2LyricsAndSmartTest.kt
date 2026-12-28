// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo

import dev.son.gleo.api.InnerTubeClient
import dev.son.gleo.api.MusicApi
import dev.son.gleo.auth.InMemorySessionStore
import dev.son.gleo.lyrics.LyricsParser
import dev.son.gleo.lyrics.LyricsRepository
import dev.son.gleo.lyrics.LyricsTranslator
import dev.son.gleo.lyrics.SyncKind
import dev.son.gleo.model.Link
import dev.son.gleo.model.Track
import dev.son.gleo.playback.HfrxAudioEngine
import dev.son.gleo.playback.HfrxSourceProfile
import dev.son.gleo.playback.SkipSegment
import dev.son.gleo.playback.SmartPlaybackController
import dev.son.gleo.playback.SponsorBlockClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class Phase2LyricsAndSmartTest {

    @Test
    fun parsesEnhancedWordLrcWithOffsetAndSkipsCredits() {
        val lrc = """
            [offset:200]
            [00:01.00]作词: Test Writer
            [00:08.00]<00:08.00>Hello <00:08.50>world [bg:<00:09.00>echo]
            [00:15.50]<00:15.50>Second <00:16.00>line
        """.trimIndent()
        val (lines, hasWords) = LyricsParser.parseLrc(lrc, songMs = 30_000)
        assertTrue(hasWords)
        assertFalse("Credit line should be skipped", lines.any { it.text.contains("Test Writer") })
        assertTrue("Leading instrumental gap inserted", lines.first().instrumental)
        val firstSung = lines.first { !it.instrumental }
        assertEquals(7_800, firstSung.startMs) // 8000 - 200 offset
        assertTrue(firstSung.parts.size >= 3)
        assertTrue(firstSung.parts.last().bg)
    }

    @Test
    fun parsesAppleStyleTtmlWithWordSpansAndTranslations() {
        val ttml = """
            <tt xml:lang="ja" xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal">
              <head>
                <metadata>
                  <iTunesMetadata>
                    <translations>
                      <translation lang="en"><text for="L1">Good morning</text></translation>
                    </translations>
                    <transliterations>
                      <transliteration lang="ja-Latn"><text for="L1">Ohayou</text></transliteration>
                    </transliterations>
                  </iTunesMetadata>
                </metadata>
              </head>
              <body dur="00:30.000">
                <div>
                  <p begin="00:01.000" end="00:04.000" itunes:key="L1">
                    <span begin="00:01.000" end="00:02.000">おは</span><span begin="00:02.000" end="00:04.000">よう</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val parsed = LyricsParser.parseTtml(ttml, songMs = 30_000)
        assertTrue(parsed.wordSynced)
        assertEquals("ja", parsed.language)
        val line = parsed.lines.single()
        assertEquals("おはよう", line.text)
        assertEquals(2, line.parts.size)
        assertEquals("Good morning", line.translation)
        assertEquals("Ohayou", line.romanization)
    }

    @Test
    fun detectsNonLatinScriptsAndRomanLang() {
        assertTrue(LyricsTranslator.hasNonLatinScript("夢ならばどれほどよかったでしょう"))
        assertTrue(LyricsTranslator.hasNonLatinScript("사랑해요"))
        assertFalse(LyricsTranslator.hasNonLatinScript("Có em chờ một ngày nắng lên"))
        assertEquals("ja", LyricsTranslator.detectRomanLang(null, listOf("夢ならばどれほど")))
        assertEquals("ko", LyricsTranslator.detectRomanLang(null, listOf("사랑해요")))
    }

    @Test
    fun sponsorBlockPrefixAndSegmentParsingWork() {
        val prefix = SponsorBlockClient.sha256Prefix4("dQw4w9WgXcQ")
        assertEquals(4, prefix.length)
        val json = """
            [
              {
                "videoID": "dQw4w9WgXcQ",
                "segments": [
                  {"segment":[0.0, 14.5], "actionType":"skip", "videoDuration":212.0},
                  {"segment":[50.0, 50.2], "actionType":"skip", "videoDuration":212.0},
                  {"segment":[100.0, 120.0], "actionType":"mute", "videoDuration":212.0}
                ]
              }
            ]
        """.trimIndent()
        val segs = SponsorBlockClient.parseResponse(json, "dQw4w9WgXcQ")
        assertEquals(1, segs.size)
        assertEquals(0L, segs.first().startMs)
        assertEquals(14_500L, segs.first().endMs)
        assertTrue(segs.first().fits(212.5))
        assertFalse(segs.first().fits(180.0))
        assertTrue(SkipSegment(0.0, 10.0, 0.0).fits(250.0))
    }

    @Test
    fun loudnessNormalizationAttenuatesHotTracksOnly() {
        assertEquals(1.0f, SmartPlaybackController.computeNormalizedGain(null, true), 0.001f)
        assertEquals(1.0f, SmartPlaybackController.computeNormalizedGain(-3.0f, true), 0.001f)
        assertEquals(1.0f, SmartPlaybackController.computeNormalizedGain(6.0f, false), 0.001f)
        val gain6db = SmartPlaybackController.computeNormalizedGain(6.0f, true)
        assertTrue("Expected ~0.50 gain for +6 dB, got $gain6db", gain6db in 0.48f..0.52f)
    }

    @Test
    fun gleoHfrxAdaptsStrengthToStreamBitrate() {
        val aac128 = HfrxSourceProfile.fromItag(140)
        val hls234 = HfrxSourceProfile.fromItag(234)
        val opus251 = HfrxSourceProfile.fromItag(251)
        val premium774 = HfrxSourceProfile.fromItag(774)
        assertEquals(HfrxSourceProfile.STANDARD_AAC, aac128)
        assertEquals(HfrxSourceProfile.STANDARD_AAC, hls234)
        assertEquals(HfrxSourceProfile.STANDARD_OPUS, opus251)
        assertEquals(HfrxSourceProfile.HIGH_BITRATE, premium774)
        assertTrue(aac128.airIntensity > opus251.airIntensity)
        assertTrue(opus251.airIntensity > premium774.airIntensity)
        assertTrue(HfrxAudioEngine.AIR_HIGHPASS_HZ >= 11_000.0)
        assertTrue(HfrxAudioEngine.AIR_SHELF_HZ >= 11_500.0)
        assertTrue(HfrxAudioEngine.TRANSIENT_HIGHPASS_HZ >= 6_000.0)
    }

    @Test
    fun liveMultiSourceKaraokeLyricsSmoke() = runBlocking {
        assumeTrue(System.getenv("LIVE_MUSIC_TEST") == "1")
        val client = InnerTubeClient(InMemorySessionStore()) { "en" to "US" }
        val api = MusicApi(client)
        val repo = LyricsRepository(api)
        val track = Track(
            id = "dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artists = listOf(Link("Rick Astley")),
            durationSec = 213,
        )
        val res = repo.fetch(track, 213_000)
        assertTrue("Expected at least 1 lyrics provider for popular song", res.sources.isNotEmpty())
        assertTrue("Expected synced lyrics", res.sources.any { it.syncKind != SyncKind.UNSYNCED })
    }
}
