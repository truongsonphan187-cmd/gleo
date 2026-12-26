// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile

import dev.son.ytmmobile.api.YtmApi
import dev.son.ytmmobile.model.Link
import dev.son.ytmmobile.model.Track
import dev.son.ytmmobile.playback.PersistedQueue
import dev.son.ytmmobile.playback.QueueMode
import dev.son.ytmmobile.playback.QueuePersistence
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class YtmParserAndQueueTest {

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
        val home = YtmApi.parseHome(json)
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
        val channels = YtmApi.parseChannels(json)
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
        assertTrue(YtmApi.isAdNode(adShelf))

        val adBadgedRow = JSONObject(
            """{
              "playlistItemData":{"videoId":"abcdefghijk"},
              "badges":[{"adBadgeRenderer":{"label":"Ad"}}],
              "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Sponsored Song"}]}}}]
            }"""
        )
        assertNull(YtmApi.parseListItem(adBadgedRow))

        val adCard = JSONObject(
            """{
              "title":{"runs":[{"text":"Buy Now"}]},
              "subtitle":{"runs":[{"text":"Sponsored"}]},
              "subtitleBadges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_AD"}}],
              "navigationEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk"}}
            }"""
        )
        assertNull(YtmApi.parseTwoRow(adCard))
    }

    @Test
    fun queuePersistenceRoundTrip() {
        val tmp = File.createTempFile("queue_test", ".json")
        try {
            val persistence = QueuePersistence(tmp)
            val tracks = listOf(
                Track("abcdefghijk", "Bài 1", listOf(Link("Vũ.", "UC1")), Link("Album A", "MPREb_1"), 210, "https://img/1.jpg"),
                Track("1234567890a", "Bài 2", listOf(Link("MIN")), null, 195, "https://img/2.jpg"),
            )
            val saved = PersistedQueue(
                tracks = tracks,
                modes = listOf(QueueMode.RADIO, QueueMode.LIST),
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
}
