// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo

import dev.son.gleo.api.InnerTubeClient
import dev.son.gleo.api.MusicApi
import dev.son.gleo.api.TasteGenre
import dev.son.gleo.api.TasteProfile
import dev.son.gleo.api.TasteSignals
import dev.son.gleo.auth.InMemorySessionStore
import dev.son.gleo.model.Card
import dev.son.gleo.model.Link
import dev.son.gleo.model.MediaTarget
import dev.son.gleo.model.Mood
import dev.son.gleo.model.MoodGroup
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
    fun exploreCountryDetectionAndOrganicBlendAvoidsClumpingAndDuplicates() {
        assertEquals("VN", InnerTubeClient.extractCountryFromHtml("""{"GL":"VN","HL":"en"}"""))
        assertEquals("KR", InnerTubeClient.extractCountryFromHtml("""{"INNERTUBE_CONTEXT_GL":"kr"}"""))
        assertNull(InnerTubeClient.normalizeCountryCode("ZZ"))

        // Include duplicate artists in local to test artist-spacing lookahead, plus cross-pool overlap vn_1
        val local = listOf(
            Track("vn_1", "Vietnam Hit 1", listOf(Link("Artist A"))),
            Track("vn_2", "Vietnam Hit 2", listOf(Link("Artist A"))), // same artist back-to-back in raw chart
            Track("vn_3", "Vietnam Hit 3", listOf(Link("Artist B"))),
            Track("vn_4", "Vietnam Hit 4", listOf(Link("Artist C"))),
            Track("vn_5", "Vietnam Hit 5", listOf(Link("Artist D"))),
            Track("vn_6", "Vietnam Hit 6", listOf(Link("Artist E"))),
            Track("vn_7", "Vietnam Hit 7", listOf(Link("Artist F"))),
            Track("vn_8", "Vietnam Hit 8", listOf(Link("Artist G"))),
            Track("vn_9", "Vietnam Hit 9", listOf(Link("Artist H"))),
        )
        val global = listOf(Track("vn_1", "Vietnam Hit 1", listOf(Link("Artist A")))) +
            (1..15).map { i -> Track("gl_$i", "Global Hit $i", listOf(Link("G-Artist $i"))) }

        for (seed in 0L..5L) {
            val (blended, localIds) = MusicApi.blendLocalAndGlobalTracks(
                local = local,
                global = global,
                total = 20,
                localRatio = 0.40,
                seed = seed,
            )
            assertEquals("size for seed=$seed", 20, blended.size)
            assertEquals("exact 40% local count for seed=$seed", 8, localIds.size)
            assertEquals("no duplicates for seed=$seed", 20, blended.map { it.id }.toSet().size)

            // Anti-clumping: NEVER 2 local tracks back-to-back, NEVER 3+ global tracks back-to-back!
            var localStreak = 0
            var globalStreak = 0
            for (t in blended) {
                if (t.id in localIds) {
                    localStreak++
                    globalStreak = 0
                    assertTrue("local must not clump for seed=$seed: ${blended.map { it.id }}", localStreak <= 1)
                } else {
                    globalStreak++
                    localStreak = 0
                    assertTrue("global must not clump >=3 for seed=$seed: ${blended.map { it.id }}", globalStreak <= 2)
                }
            }

            // Every 5-track viewport window contains natural mix (1..3 local, never 0 or 4+)
            for (w in 0 until 20 step 5) {
                val localsInWindow = blended.subList(w, w + 5).count { it.id in localIds }
                assertTrue("window $w must feel balanced (got $localsInWindow)", localsInWindow in 1..3)
            }

            // Artist spacing: Artist A's two tracks must not be placed consecutively or within 3 slots
            val aPositions = blended.mapIndexedNotNull { idx, t -> if (t.artists.first().name == "Artist A") idx else null }
            assertEquals(2, aPositions.size)
            assertTrue("same artist should be spaced apart (positions=$aPositions)", aPositions[1] - aPositions[0] >= 4)
        }

        // Charts carousel blend (3 local + 2 global) alternates smoothly with zero clumping
        val localCards = (1..3).map { Card("VN Chart $it", "", "", MediaTarget.Playlist("vl_vn_$it")) }
        val globalCards = (1..2).map { Card("Global Chart $it", "", "", MediaTarget.Playlist("vl_gl_$it")) }
        val (chartsBlended, localChartIds) = MusicApi.organicBlend(
            local = localCards,
            global = globalCards,
            total = 5,
            localRatio = 0.45,
            seed = 1L,
            idOf = { (it.target as MediaTarget.Playlist).id },
        )
        assertEquals(5, chartsBlended.size)
        assertEquals(listOf(true, false, true, false, true), chartsBlended.map { (it.target as MediaTarget.Playlist).id in localChartIds })
    }

    @Test
    fun tasteProfileInfersMarketsGenresSeedsAndFiltersUnrelatedNoise() {
        // 1. Vietnamese + US-UK R&B/Pop listener (never listened to Indian music)
        val vnPopProfile = TasteProfile.analyze(
            TasteSignals(
                accountCountry = "VN",
                historyTracks = listOf(
                    Track("mj_1", "Billie Jean", listOf(Link("Michael Jackson", id = "UCmj"))),
                    Track("vn_1", "Chạy Ngay Đi", listOf(Link("Sơn Tùng M-TP", id = "UCst"))),
                    Track("wk_1", "Blinding Lights", listOf(Link("The Weeknd", id = "UCwk"))),
                ),
                recentSearches = listOf("michael jackson"),
            )
        )
        assertEquals("VN", vnPopProfile.accountCountry)
        assertTrue("Expected GB/US mainstream intl, not IN/ZZ", vnPopProfile.preferredIntlCountries.first() in setOf("GB", "US"))
        assertFalse("Must never suggest IN when user has zero Indian listening", "IN" in vnPopProfile.preferredIntlCountries)
        assertEquals("vn_1", vnPopProfile.seedLocalTrackId)
        assertEquals("mj_1", vnPopProfile.seedIntlTrackId)
        assertEquals("UCst", vnPopProfile.seedLocalArtistId)
        assertEquals("UCmj", vnPopProfile.seedIntlArtistId)
        assertTrue(TasteGenre.RNB_SOUL in vnPopProfile.preferredGenres)
        assertFalse(vnPopProfile.matchesTasteContent("Alka Yagnik", "2.39M subscribers"))
        assertFalse(vnPopProfile.matchesTasteContent("Arijit Singh", "6.68M subscribers"))
        assertFalse(vnPopProfile.matchesTasteContent("SPIRIT Pre-Teaser (Telugu)", "T-Series Telugu"))
        assertTrue(vnPopProfile.matchesTasteContent("Prince", "1.2M subscribers"))
        assertTrue(vnPopProfile.matchesTasteContent("Quốc Thiên", "382K subscribers"))

        // Matching genre charts & mood prioritization
        val genreCards = listOf(
            Card("Top 50 Country & Americana Music Videos United States", "", "", MediaTarget.Playlist("p1")),
            Card("Top 50 Pop Music Videos United States", "", "", MediaTarget.Playlist("p2")),
            Card("Top 50 Hard Rock & Metal Music Videos United States", "", "", MediaTarget.Playlist("p3")),
        )
        val pickedGenres = TasteProfile.selectMatchingGenreCharts(genreCards, vnPopProfile, limit = 2)
        assertEquals(listOf("Top 50 Pop Music Videos United States"), pickedGenres.map { it.title })

        val moods = listOf(
            MoodGroup(
                "Genres",
                listOf(
                    Mood("Country", "p_c"),
                    Mood("Metal", "p_m"),
                    Mood("R&B & Soul", "p_rnb"),
                    Mood("Pop", "p_pop"),
                )
            )
        )
        val prioritized = TasteProfile.prioritizeMoodGroups(moods, vnPopProfile).first().moods.map { it.title }
        assertTrue("R&B & Soul or Pop should float to top, got $prioritized", prioritized.first() in setOf("R&B & Soul", "Pop"))

        // 2. Vietnamese + K-Pop listener -> promotes KR to top international market
        val kpopProfile = TasteProfile.analyze(
            TasteSignals(
                accountCountry = "VN",
                historyTracks = listOf(
                    Track("kr_1", "Supernova", listOf(Link("aespa", id = "UCae"))),
                    Track("kr_2", "밤양갱", listOf(Link("BIBI", id = "UCbi"))),
                    Track("vn_2", "Tìm Em", listOf(Link("Quốc Thiên", id = "UCqt"))),
                ),
            )
        )
        assertEquals("KR", kpopProfile.preferredIntlCountries.first())
        assertTrue(TasteGenre.KPOP in kpopProfile.preferredGenres)
        assertFalse(kpopProfile.matchesTasteContent("Alka Yagnik"))

        // 3. Vietnamese + J-Pop listener -> promotes JP
        val jpopProfile = TasteProfile.analyze(
            TasteSignals(
                accountCountry = "VN",
                historyTracks = listOf(
                    Track("jp_1", "アイドル", listOf(Link("YOASOBI", id = "UCyo"))),
                    Track("jp_2", "Kick Back", listOf(Link("Kenshi Yonezu", id = "UCky"))),
                ),
            )
        )
        assertEquals("JP", jpopProfile.preferredIntlCountries.first())
        assertTrue(TasteGenre.JPOP in jpopProfile.preferredGenres)

        // 4. Genuine Bollywood listener -> welcomes Indian music naturally
        val bollywoodProfile = TasteProfile.analyze(
            TasteSignals(
                accountCountry = "VN",
                historyTracks = listOf(
                    Track("in_1", "Tum Hi Ho", listOf(Link("Arijit Singh", id = "UCar"))),
                    Track("in_2", "केसरिया", listOf(Link("Pritam", id = "UCpr"))),
                ),
            )
        )
        assertEquals("IN", bollywoodProfile.preferredIntlCountries.first())
        assertTrue(bollywoodProfile.matchesTasteContent("Arijit Singh"))

        // 5. Holiday track capping prevents seasonal floods while keeping normal tracks intact
        val mixedSeasonal = listOf(
            Track("h1", "Last Christmas", listOf(Link("Wham!"))),
            Track("h2", "All I Want for Christmas Is You", listOf(Link("Mariah Carey"))),
            Track("h3", "Merry Christmas Everyone", listOf(Link("Shakin' Stevens"))),
            Track("h4", "Rockin' Around The Christmas Tree", listOf(Link("Brenda Lee"))),
        ) + (1..8).map { i -> Track("n$i", "Regular Hit $i", listOf(Link("Pop Artist $i"))) }
        val capped = MusicApi.capHolidayTracks(mixedSeasonal, maxHoliday = 2)
        assertEquals(10, capped.size)
        assertEquals(2, capped.count { TasteProfile.isHolidayTrack(it.title) })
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
