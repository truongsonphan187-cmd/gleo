// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo

import dev.son.gleo.api.InnerTubeClient
import dev.son.gleo.api.MusicApi
import dev.son.gleo.auth.InMemorySessionStore
import dev.son.gleo.model.Link
import dev.son.gleo.model.MediaTarget
import dev.son.gleo.model.Track
import dev.son.gleo.playback.InactivityGuard
import dev.son.gleo.playback.PersistedQueue
import dev.son.gleo.playback.QueueMode
import dev.son.gleo.playback.QueuePersistence
import dev.son.gleo.storage.SearchHistoryStore
import dev.son.gleo.ui.QueueEntry
import dev.son.gleo.ui.moveEntry
import dev.son.gleo.ui.reconcileQueueEntries
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class MusicParserAndQueueTest {

    @Test
    fun parsesHomeChipsSkippingPodcasts() {
        val json = JSONObject(
            """{
              "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{
                "header":{"chipCloudRenderer":{"chips":[
                  {"chipCloudChipRenderer":{"text":{"runs":[{"text":"Relax"}]},"isSelected":false,"navigationEndpoint":{"browseEndpoint":{"params":"abc"}}}},
                  {"chipCloudChipRenderer":{"text":{"runs":[{"text":"Podcasts"}]},"isSelected":false,"navigationEndpoint":{"browseEndpoint":{"params":"ggNCSgQIDBAD"}}}}
                ]}},
                "contents":[
                  {"musicCarouselShelfRenderer":{
                    "header":{"musicCarouselShelfBasicHeaderRenderer":{"title":{"runs":[{"text":"Quick picks"}]}}},
                    "contents":[
                      {"musicResponsiveListItemRenderer":{
                        "playlistItemData":{"videoId":"abcdefghijk"},
                        "flexColumns":[
                          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Có Em Chờ"}]}}},
                          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"MIN","navigationEndpoint":{"browseEndpoint":{"browseId":"UC123","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}},{"text":" • "},{"text":"3:52"}]}}}
                        ]
                      }}
                    ]
                  }}
                ]
              }}}}]}}
            }"""
        )
        val home = MusicApi.parseHome(json)
        assertEquals(1, home.chips.size)
        assertEquals("Relax", home.chips.first().title)
        assertEquals(1, home.shelves.size)
        assertEquals("Quick picks", home.shelves.first().title)
        val track = home.shelves.first().songs.first()
        assertEquals("abcdefghijk", track.id)
        assertEquals("MIN", track.artistText)
        assertEquals(232, track.durationSec)
    }

    @Test
    fun parsesBrandChannelsForActiveAccountOnly() {
        val json = JSONObject(
            """{
              "actions":[{"getMultiPageMenuAction":{"menu":{"multiPageMenuRenderer":{"sections":[
                {"accountSectionListRenderer":{"contents":[
                  {"accountItemSectionRenderer":{"contents":[
                    {"accountItem":{
                      "accountName":{"simpleText":"Main User"},
                      "isSelected":true,
                      "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[
                        {"datasyncIdToken":{"datasyncIdToken":"USER_1||"}}
                      ]}}
                    }},
                    {"accountItem":{
                      "accountName":{"simpleText":"Music Brand"},
                      "channelHandle":{"simpleText":"@musicbrand"},
                      "isSelected":false,
                      "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[
                        {"datasyncIdToken":{"datasyncIdToken":"BRAND_A||USER_1"}},
                        {"pageIdToken":{"pageId":"111222333"}}
                      ]}}
                    }},
                    {"accountItem":{
                      "accountName":{"simpleText":"Other Google Brand"},
                      "isSelected":false,
                      "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[
                        {"datasyncIdToken":{"datasyncIdToken":"BRAND_B||USER_2"}},
                        {"pageIdToken":{"pageId":"999888777"}}
                      ]}}
                    }}
                  ]}}
                ]}}
              ]}}}}]
            }"""
        )
        val channels = MusicApi.parseChannels(json)
        assertEquals(2, channels.size)
        assertEquals("Main User", channels[0].name)
        assertNull(channels[0].pageId)
        assertEquals("Music Brand", channels[1].name)
        assertEquals("111222333", channels[1].pageId)
        assertEquals("@musicbrand", channels[1].handle)
    }

    @Test
    fun rejectsAdShelvesAndAdBadgedItems() {
        val adShelf = JSONObject("""{"adSlotRenderer":{"fulfillmentContent":{}}}""")
        assertTrue(MusicApi.isAdNode(adShelf))

        val adBadgedRow = JSONObject(
            """{
              "playlistItemData":{"videoId":"abcdefghijk"},
              "badges":[{"adBadgeRenderer":{"label":"Ad"}}],
              "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Sponsored Song"}]}}}]
            }"""
        )
        assertNull(MusicApi.parseListItem(adBadgedRow))

        val adCard = JSONObject(
            """{
              "title":{"runs":[{"text":"Buy Now"}]},
              "subtitle":{"runs":[{"text":"Sponsored"}]},
              "subtitleBadges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_AD"}}],
              "navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk"}}
            }"""
        )
        assertNull(MusicApi.parseTwoRow(adCard))
    }

    @Test
    fun queuePersistenceRoundTrip() {
        val tmp = File.createTempFile("queue_test", ".json")
        try {
            val persistence = QueuePersistence(tmp)
            val tracks = listOf(
                Track("abcdefghijk", "Bài 1", listOf(Link("Vũ.", "UC1")), Link("Album A", "MPREb_1"), 210, "https://img/1.jpg"),
                Track("1234567890a", "Bài 2", listOf(Link("MIN")), null, 195, "https://img/2.jpg"),
                Track("0987654321b", "Bài 3", listOf(Link("Wren Evans")), null, 180, "https://img/3.jpg"),
            )
            val saved = PersistedQueue(
                tracks = tracks,
                modes = listOf(QueueMode.RADIO, QueueMode.MIX, QueueMode.LIST),
                index = 1,
                positionMs = 42_500L,
                shuffle = true,
                repeatMode = 2,
            )
            persistence.save(saved)
            val loaded = persistence.load()
            assertNotNull(loaded)
            assertEquals(saved, loaded)
            persistence.clear()
            assertNull(persistence.load())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun searchHistoryStoreDeduplicatesOrdersAndMatchesPrefix() {
        var list = emptyList<String>()
        list = SearchHistoryStore.recordInto(list, "  Michael Jackson  ")
        list = SearchHistoryStore.recordInto(list, "Sơn Tùng M-TP")
        list = SearchHistoryStore.recordInto(list, "michael jackson")
        assertEquals(listOf("michael jackson", "Sơn Tùng M-TP"), list)

        val matched = SearchHistoryStore.filterMatching(list, "mic")
        assertEquals(listOf("michael jackson"), matched)
        assertEquals(list, SearchHistoryStore.filterMatching(list, ""))
    }

    @Test
    fun dedupeTracksByTitleRemovesDuplicateAlbumVersions() {
        val tracks = listOf(
            Track("7CTJcHjkq0E", "Billie Jean", listOf(Link("Michael Jackson"))),
            Track("Kr4EQDVETuA", "Billie Jean", listOf(Link("Michael Jackson"))),
            Track("oRdxUFDoQe0", "Beat It (Official Audio)", listOf(Link("Michael Jackson"))),
            Track("kOnqjkJTMaA", "Beat It", listOf(Link("Michael Jackson"))),
            Track("h_D3VFfhvs4", "Smooth Criminal", listOf(Link("Michael Jackson"))),
        )
        val deduped = MusicApi.dedupeTracksByTitle(tracks)
        assertEquals(listOf("7CTJcHjkq0E", "oRdxUFDoQe0", "h_D3VFfhvs4"), deduped.map { it.id })
    }

    @Test
    fun queueReorderMoveAndReconcilePreservesStableRowUids() {
        val t1 = Track("id_a", "Billie Jean", listOf(Link("Michael Jackson")))
        val t2 = Track("id_b", "Beat It", listOf(Link("Michael Jackson")))
        val t3 = Track("id_c", "Thriller", listOf(Link("Michael Jackson")))
        val t4 = Track("id_a", "Billie Jean", listOf(Link("Michael Jackson"))) // duplicate track id
        var uid = 1L
        val initial = reconcileQueueEntries(emptyList(), listOf(t1, t2, t3, t4)) { uid++ }
        assertEquals(listOf(1L, 2L, 3L, 4L), initial.map { it.uid })

        val mutable = initial.toMutableList()
        mutable.moveEntry(2, 0) // Thriller moved to top
        assertEquals(listOf("id_c", "id_a", "id_b", "id_a"), mutable.map { it.track.id })
        assertEquals(listOf(3L, 1L, 2L, 4L), mutable.map { it.uid })

        mutable.moveEntry(0, 3) // Thriller moved to bottom
        assertEquals(listOf("id_a", "id_b", "id_a", "id_c"), mutable.map { it.track.id })
        assertEquals(listOf(1L, 2L, 4L, 3L), mutable.map { it.uid })

        // Reconciling after player commits the new order preserves every surviving UID with zero flicker
        val afterCommit = reconcileQueueEntries(mutable, listOf(t1, t2, t4, t3)) { uid++ }
        assertEquals(listOf(1L, 2L, 4L, 3L), afterCommit.map { it.uid })

        // Removing id_b preserves UIDs of all remaining tracks
        val afterRemove = reconcileQueueEntries(afterCommit, listOf(t1, t4, t3)) { uid++ }
        assertEquals(listOf(1L, 4L, 3L), afterRemove.map { it.uid })
    }

    @Test
    fun inactivityGuardTriggersAfterOneHourWithoutActivityAndResetsOnInteraction() {
        val oneHour = InactivityGuard.DEFAULT_TIMEOUT_MS
        val guard = InactivityGuard(timeoutMs = oneHour)
        var t = 1_000L

        // Initial tick establishes baseline without triggering
        assertFalse(guard.onPlayingTick(t, enabled = true, sleepTimerActive = false))

        // 50 minutes continuous playback -> still below 1 hour
        repeat(100) {
            t += 30_000L
            assertFalse(guard.onPlayingTick(t, enabled = true, sleepTimerActive = false))
        }
        assertEquals(50L * 60_000L, guard.elapsedContinuousMs)

        // User interacts (e.g. skips song or touches app) -> resets completely to 0
        guard.noteUserActivity(t)
        assertEquals(0L, guard.elapsedContinuousMs)

        // 30 minutes playing, then paused for 45 minutes -> paused time must NOT count!
        repeat(60) {
            t += 30_000L
            assertFalse(guard.onPlayingTick(t, enabled = true, sleepTimerActive = false))
        }
        guard.onPlaybackStopped()
        t += 45L * 60_000L
        assertFalse(guard.onPlayingTick(t, enabled = true, sleepTimerActive = false))
        assertEquals(30L * 60_000L, guard.elapsedContinuousMs)

        // 29.5 more minutes playing -> still not triggered; final 30s hits 60 min -> triggers!
        repeat(59) {
            t += 30_000L
            assertFalse(guard.onPlayingTick(t, enabled = true, sleepTimerActive = false))
        }
        t += 30_000L
        assertTrue(guard.onPlayingTick(t, enabled = true, sleepTimerActive = false))
        assertEquals(0L, guard.elapsedContinuousMs)

        // Disabled setting or active sleep timer must never auto-pause
        repeat(150) {
            t += 30_000L
            assertFalse(guard.onPlayingTick(t, enabled = false, sleepTimerActive = false))
            assertFalse(guard.onPlayingTick(t, enabled = true, sleepTimerActive = true))
        }
    }

    @Test
    fun exploreCountryDetectionAnd4060BlendInterleavesCleanly() {
        assertEquals("VN", InnerTubeClient.extractCountryFromHtml("""{"GL":"VN","HL":"en"}"""))
        assertEquals("KR", InnerTubeClient.extractCountryFromHtml("""{"INNERTUBE_CONTEXT_GL":"kr"}"""))
        assertNull(InnerTubeClient.normalizeCountryCode("ZZ"))

        val local = (1..12).map { i -> Track("vn_$i", "Vietnam Hit $i", listOf(Link("V-Artist $i"))) }
        val global = listOf(Track("vn_1", "Vietnam Hit 1", listOf(Link("V-Artist 1")))) +
            (1..15).map { i -> Track("gl_$i", "Global Hit $i", listOf(Link("G-Artist $i"))) }

        val (blended, localIds) = MusicApi.blendLocalAndGlobalTracks(local, global, total = 20, localRatio = 0.40)
        assertEquals(20, blended.size)
        assertEquals(8, localIds.size) // Exact 40% spotlight for account country!
        assertEquals(20, blended.map { it.id }.toSet().size) // Zero duplicates even when vn_1 is in both
        // Verify 2 Local : 3 Global repeating interleave pattern
        assertEquals(listOf("vn_1", "vn_2", "gl_1", "gl_2", "gl_3", "vn_3", "vn_4"), blended.take(7).map { it.id })
    }

    @Test
    fun liveSearchSuggestionsAndMichaelJacksonFullCatalog() {
        assumeTrue(System.getenv("LIVE_MUSIC_TEST") == "1")
        val api = MusicApi(InnerTubeClient(InMemorySessionStore()) { "en" to "US" })

        val sug = api.searchSuggestions("michael jack")
        assertTrue("Expected live autocomplete queries", sug.queries.isNotEmpty())
        assertTrue("Expected Michael Jackson entity in live suggestions", sug.entities.any { it.target is MediaTarget.Artist })

        val lead = api.searchLead("michael jackson")
        val topArtist = lead.top?.target as? MediaTarget.Artist
        assertNotNull("Expected Michael Jackson as Top Result Artist", topArtist)
        assertTrue("Expected related playlists/artists in search lead", lead.playlists.isNotEmpty() || lead.artists.isNotEmpty())

        val artist = api.artist(topArtist!!.id)
        assertNotNull("Expected topPlaylistId for all Michael Jackson songs", artist.topPlaylistId)
        val fullCatalog = api.playlist(artist.topPlaylistId!!, limit = 200)
        assertTrue(
            "Expected >= 50 official Michael Jackson tracks, got ${fullCatalog.tracks.size}",
            fullCatalog.tracks.size >= 50,
        )

        val albumsShelf = artist.releases.firstOrNull { !it.moreBrowseId.isNullOrBlank() }
        assertNotNull("Expected See-all albums link on Michael Jackson page", albumsShelf)
        val (_, allAlbums) = api.artistReleases(albumsShelf!!.moreBrowseId!!, albumsShelf.moreParams)
        assertTrue("Expected >= 15 Michael Jackson albums, got ${allAlbums.size}", allAlbums.size >= 15)
    }
}
