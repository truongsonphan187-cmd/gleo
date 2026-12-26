// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile

import dev.son.ytmmobile.api.InnerTubeClient
import dev.son.ytmmobile.api.YtmApi
import dev.son.ytmmobile.auth.InMemorySessionStore
import dev.son.ytmmobile.lyrics.LyricsParser
import dev.son.ytmmobile.lyrics.LyricsRepository
import dev.son.ytmmobile.lyrics.LyricsTranslator
import dev.son.ytmmobile.lyrics.SyncKind
import dev.son.ytmmobile.model.Link
import dev.son.ytmmobile.model.Track
import dev.son.ytmmobile.playback.AudioEnhancer
import dev.son.ytmmobile.playback.SkipSegment
import dev.son.ytmmobile.playback.SmartPlaybackController
import dev.son.ytmmobile.playback.SponsorBlockClient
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
    fun airRestoreDspKeepsBassAndVocalsStrictlyFlat() {
        val lowAndMidBands = AudioEnhancer.AIR_RESTORE_BANDS.filter { it.cutoffHz <= 6_000f }
        assertTrue("Expected bass/mid bands up to 6 kHz", lowAndMidBands.size >= 3)
        for (b in lowAndMidBands) {
            assertEquals("Band ${b.cutoffHz} Hz must stay strictly 0.0 dB", 0.0f, b.gainDb, 0.0001f)
        }
        val highBands = AudioEnhancer.AIR_RESTORE_BANDS.filter { it.cutoffHz > 6_000f }
        assertTrue(highBands.all { it.gainDb in 0.1f..2.5f })
        assertTrue(AudioEnhancer.AIR_RESTORE_HEADROOM_DB < 0f)
        assertTrue(AudioEnhancer.LIMITER_THRESHOLD_DB < 0f)
    }

    @Test
    fun liveMultiSourceKaraokeLyricsSmoke() = runBlocking {
        assumeTrue(System.getenv("LIVE_MUSIC_TEST") == "1")
        val client = InnerTubeClient(InMemorySessionStore()) { "en" to "US" }
        val api = YtmApi(client)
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
