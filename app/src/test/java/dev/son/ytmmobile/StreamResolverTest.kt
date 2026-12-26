// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile

import dev.son.ytmmobile.api.InnerTubeClient
import dev.son.ytmmobile.api.StreamResolver
import dev.son.ytmmobile.api.StreamUnavailableException
import dev.son.ytmmobile.api.YtmApi
import dev.son.ytmmobile.auth.InMemorySessionStore
import dev.son.ytmmobile.model.ArtworkUrls
import dev.son.ytmmobile.model.StreamInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class StreamResolverTest {

    @Test
    fun originalAudioXtagsBeatsDubbedDefault() {
        // Real xtags from ytm-rs/src/innertube.rs test: acont=dubbed vs acont=original
        val dub = "Cg8KBWFjb250EgZkdWJiZWQKCgoEbGFuZxICYXI"
        val original = "ChEKBWFjb250EghvcmlnaW5hbAoNCgRsYW5nEgVlbi1VUw"
        assertTrue(StreamResolver.isOriginalAudio(original))
        assertFalse(StreamResolver.isOriginalAudio(dub))
        assertFalse(StreamResolver.isOriginalAudio("not-valid-base64!"))

        val resp = JSONObject(
            """{
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/test.m3u8",
                "adaptiveFormats":[
                  {"itag":251,"xtags":"$dub","contentLength":"12345","url":"https://rr1.googlevideo.com/dub","audioTrack":{"id":"ar.3","audioIsDefault":true}},
                  {"itag":251,"xtags":"$original","contentLength":"12345","url":"https://rr1.googlevideo.com/orig","loudnessDb":-1.5,"audioTrack":{"id":"en-US.4","audioIsDefault":false}},
                  {"itag":140,"contentLength":"9999","url":"https://rr1.googlevideo.com/aac"}
                ]
              }
            }"""
        )
        val picked = StreamResolver.pickAudio(resp)
        assertEquals("https://rr1.googlevideo.com/orig", picked.url)
        assertEquals(251, picked.itag)
        assertEquals(-1.5f, picked.loudnessDb!!, 0.01f)
        assertEquals("en-US.4", picked.audioTrackId)
        assertNotNull(picked.hlsManifestUrl)
    }

    @Test
    fun rejectsForeignHostsAndHandlesUnavailable() {
        val badHost = JSONObject(
            """{
              "playabilityStatus":{"status":"OK"},
              "streamingData":{"adaptiveFormats":[
                {"itag":251,"contentLength":"999","url":"https://a.googlevideo.com.evil.org/bad"},
                {"itag":140,"contentLength":"999","url":"https://a.googlevideo.com/aac"}
              ]}
            }"""
        )
        val picked = StreamResolver.pickAudio(badHost)
        assertEquals("https://a.googlevideo.com/aac", picked.url)
        assertEquals(140, picked.itag)

        assertThrows(StreamUnavailableException::class.java) {
            StreamResolver.pickAudio(JSONObject("""{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in"}}"""))
        }
    }

    @Test
    fun parsesHlsAudioPlaylistMatchingOriginalTrack() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="Muxed"
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/234/ar.m3u8",TYPE=AUDIO,GROUP-ID="234",LANGUAGE="ar",YT-EXT-AUDIO-CONTENT-ID="ar.3",DEFAULT=NO
            #EXT-X-MEDIA:URI="https://m.googlevideo.com/234/en.m3u8",TYPE=AUDIO,GROUP-ID="234",LANGUAGE="en-US",YT-EXT-AUDIO-CONTENT-ID="en-US.4",DEFAULT=NO
        """.trimIndent()
        assertEquals(
            "https://m.googlevideo.com/234/en.m3u8",
            StreamResolver.parseHlsAudioPlaylist(master, "234", "en-US.4"),
        )
        assertEquals(
            "https://m.googlevideo.com/234/ar.m3u8",
            StreamResolver.parseHlsAudioPlaylist(master, "234", null),
        )
    }

    @Test
    fun artworkUrlsUpgradesThumbnailsToSharpResolution() {
        val base = "https://lh3.googleusercontent.com/abc"
        assertEquals(
            "$base=w720-h720-l90-rj",
            ArtworkUrls.sized("$base=w120-h120-l90-rj", 720),
        )
        assertEquals(
            "$base=w720-h720-p-l90-rj",
            ArtworkUrls.sized("$base=w120-h120-p-l90-rj", 720),
        )
        assertEquals(
            "$base=w360-h360-p-l90-rj",
            ArtworkUrls.sized("$base=s88-c-k-c0x00ffffff-no-rj", 360),
        )
        assertEquals(
            "$base=w720-h720-l90-rj",
            ArtworkUrls.sized("$base=w1440-h600-p-l90-rj", 720),
        )
        assertEquals("file:///data/user/0/art.jpg", ArtworkUrls.sized("file:///data/user/0/art.jpg", 720))
    }

    @Test
    fun streamBlocksAndFreshnessWork() {
        val info = StreamInfo("https://a.googlevideo.com/v", 300_000L, 180_000L, fetchedAtMs = 1_000L)
        assertEquals(500L..262_643L, info.block(500L, 300_000L))
        assertEquals(262_644L..299_999L, info.block(262_644L, 300_000L))
        assertTrue(info.isFresh(nowMs = 10_000L))
        assertFalse(info.isFresh(nowMs = 40L * 60_000L))
    }

    @Test
    fun liveNetworkEndToEndGuestSmoke() {
        assumeTrue(System.getenv("LIVE_MUSIC_TEST") == "1")
        val client = InnerTubeClient(InMemorySessionStore()) { "vi" to "VN" }
        val api = YtmApi(client)
        val resolver = StreamResolver { client.visitorData() }

        val home = api.home(auth = false)
        assertTrue("Home shelves empty", home.shelves.isNotEmpty())

        val search = api.searchSongs("Có em chờ", auth = false)
        assertTrue("Search empty", search.tracks.isNotEmpty())
        val enClient = InnerTubeClient(InMemorySessionStore()) { "en" to "US" }
        val enSearch = YtmApi(enClient).searchSongs("Indie Việt", auth = false)
        assertTrue("en/US searchSongs Indie Việt empty", enSearch.tracks.isNotEmpty())
        val seed = search.tracks.first()

        val radio = api.radio(seed.id, auth = false, limit = 20)
        assertTrue("Radio too short (${radio.size})", radio.size >= 5)
        assertFalse(radio.any { it.id == seed.id })

        val stream1 = resolver.resolve(seed.id)
        val stream2 = resolver.resolve(seed.id)
        assertSame("StreamInfo should be served from cache on second call", stream1, stream2)

        val conn = URL("${stream1.url}&range=0-8191").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", StreamResolver.VISIONOS_UA)
            assertTrue("Audio HTTP ${conn.responseCode}", conn.responseCode in 200..206)
            assertTrue("Expected audio/*, got ${conn.contentType}", conn.contentType.orEmpty().startsWith("audio/"))
            val bytes = conn.inputStream.use { it.readNBytes(8192) }
            assertEquals(8192, bytes.size)
        } finally {
            conn.disconnect()
        }

        // Verify HLS fallback playlist (if provided by VISIONOS) is pure googlevideo audio without SSAI ad breaks
        if (!stream1.hlsManifestUrl.isNullOrBlank()) {
            val hlsUrl = resolver.resolveHlsPlaylistUrl(seed.id)
            assertTrue("HLS URL must be googlevideo.com", URL(hlsUrl).host.endsWith(".googlevideo.com"))
            val hlsConn = URL(hlsUrl).openConnection() as HttpURLConnection
            try {
                hlsConn.connectTimeout = 10_000
                hlsConn.readTimeout = 15_000
                hlsConn.setRequestProperty("User-Agent", StreamResolver.VISIONOS_UA)
                assertTrue("HLS HTTP ${hlsConn.responseCode}", hlsConn.responseCode in 200..299)
                val playlistText = hlsConn.inputStream.bufferedReader().use { it.readText() }
                assertTrue("HLS playlist missing #EXTM3U", playlistText.startsWith("#EXTM3U"))
                assertFalse("HLS playlist contains SSAI ad cue!", playlistText.contains("EXT-X-CUE-OUT"))
                assertFalse("HLS playlist contains SCTE35 ad marker!", playlistText.contains("SCTE35"))
            } finally {
                hlsConn.disconnect()
            }
        }
    }
}
