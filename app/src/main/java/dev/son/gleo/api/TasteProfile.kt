// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.api

import dev.son.gleo.model.*
import java.util.Locale

enum class TasteGenre(
    val chartKeywords: List<String>,
    val moodKeywords: List<String>,
) {
    POP(listOf("pop"), listOf("pop", "v-pop", "hits", "party", "feel good")),
    HIP_HOP(listOf("hip hop", "hip-hop", "rap"), listOf("hip-hop", "hip hop", "rap", "trap", "workout")),
    RNB_SOUL(listOf("pop", "r&b", "soul"), listOf("r&b", "soul", "chill", "romance", "late night")),
    DANCE_EDM(listOf("dance", "electronic"), listOf("dance", "electronic", "edm", "club", "party", "energize")),
    ROCK_INDIE(listOf("rock", "indie", "metal"), listOf("rock", "indie", "alternative", "metal")),
    JAZZ_LOFI(listOf("jazz"), listOf("jazz", "lo-fi", "lofi", "focus", "chill", "sleep")),
    BALLAD_ACOUSTIC(listOf("pop"), listOf("romance", "sad", "acoustic", "folk", "chill", "ballad", "v-pop")),
    KPOP(listOf("pop"), listOf("k-pop", "kpop", "korean", "pop")),
    JPOP(listOf("pop", "rock"), listOf("j-pop", "jpop", "japanese", "anime")),
    LATIN(listOf("latin"), listOf("latin", "reggaeton")),
}

/**
 * Local & account taste inputs gathered from signals Gleo already has (Google YouTube Music
 * History / Liked Songs / Subscribed Artists / Home shelves + local Queue / Offline / Searches).
 */
data class TasteSignals(
    val accountCountry: String = "US",
    val historyTracks: List<Track> = emptyList(),
    val likedTracks: List<Track> = emptyList(),
    val subscribedArtists: List<Card> = emptyList(),
    val homeShelves: List<Shelf> = emptyList(),
    val queueTracks: List<Track> = emptyList(),
    val currentTrack: Track? = null,
    val offlineTracks: List<Track> = emptyList(),
    val recentSearches: List<String> = emptyList(),
)

/**
 * Lightweight, on-device user taste summary computed in ~1 ms with zero extra RAM or ML models.
 * Guides Explore toward markets, genres, similar artists, and fresh Radio discoveries the user
 * actually listens to — eliminating unrequested regional floods (e.g., raw ZZ Bollywood skew).
 */
data class TasteProfile(
    val accountCountry: String,
    val preferredIntlCountries: List<String>,
    val preferredGenres: List<TasteGenre>,
    val seedLocalTrackId: String?,
    val seedIntlTrackId: String?,
    val seedLocalArtistId: String?,
    val seedIntlArtistId: String?,
    val knownTrackIds: Set<String>,
    val knownArtistIds: Set<String>,
    val allowedMarkets: Set<String>,
    val hasPersonalSignals: Boolean,
) {
    /**
     * Returns false for non-music movie teasers/trailers or tracks written in a regional script
     * (e.g., Indic / Cyrillic / Arabic / Thai) that does not match the user's account country or
     * inferred taste markets.
     */
    fun matchesTasteContent(title: String, subtitle: String = ""): Boolean {
        val combined = "$title $subtitle"
        val lower = combined.lowercase(Locale.ROOT)
        if (NON_MUSIC_NOISE_CUES.any { lower.contains(it) }) return false

        val scriptMarket = detectNonLatinScriptMarket(combined)
        if (scriptMarket != null && scriptMarket !in allowedMarkets) return false

        // Filter obvious Bollywood / South-Asian regional video uploads when IN is not in user's taste
        if ("IN" !in allowedMarkets && INDIAN_CONTENT_CUES.any { lower.contains(it) }) {
            return false
        }
        return true
    }

    companion object {
        private val VIETNAMESE_CHARS =
            "ăâđêôơưĂÂĐÊÔƠƯàáảãạằắẳẵặầấẩẫậèéẻẽẹềếểễệìíỉĩịòóỏõọồốổỗộờớởỡợùúủũụừứửữựỳýỷỹỵ" +
                "ÀÁẢÃẠẰẮẲẴẶẦẤẨẪẬÈÉẺẼẸỀẾỂỄỆÌÍỈĨỊÒÓỎÕỌỒỐỔỖỘỜỚỞỠỢÙÚỦŨỤỪỨỬỮỰỲÝỶỸỴ"
        private val VIET_SET = VIETNAMESE_CHARS.toHashSet()

        private val NON_MUSIC_NOISE_CUES = listOf(
            "pre-teaser",
            "official teaser",
            "official trailer",
            "full trailer",
            "[nhạc chế]",
            "nhạc lộn xộn",
            "siêu peak",
            "cực cuốn",
            "nghe đi nghe lại",
            "podcast",
        )

        private val INDIAN_CONTENT_CUES = listOf(
            "t-series", "bhojpuri", "punjabi", "telugu", "tamil", "bollywood", "hindi song",
            "alka yagnik", "arijit singh", "udit narayan", "shreya ghoshal", "kumar sanu",
            "sonu nigam", "shilpi raj", "lata mangeshkar", "pawan singh", "khesari lal",
            "yo yo honey singh", "pramod premi", "masoom sharma", "satinder sartaaj",
            "anirudh ravichander", "sai abhyankkar", "anuradha paudwal", "himesh reshammiya",
            "sunidhi chauhan", "pritam", "a. r. rahman", "shashwat sachdev", "rito riba",
            "diljit dosanjh", "manisha sharma",
        )

        private val KPOP_PHRASES = listOf(
            "k-pop", "kpop", "blackpink", "aespa", "newjeans", "bigbang", "g-dragon",
            "seventeen", "stray kids", "twice", "le sserafim", "illit", "babymonster",
            "jungkook", "jung kook", "rosé", "jennie", "taeyeon", "enhypen", "day6",
            "red velvet", "itzy", "nmixx", "ateez", "mamamoo", "davichi", "sung si kyung",
            "code kunst", "lim young woong", "rescene",
        )
        private val KPOP_TOKENS = setOf("bts", "ive", "iu", "nct", "exo", "njz", "bibi", "lisa")

        private val JPOP_PHRASES = listOf(
            "j-pop", "jpop", "anime", "yoasobi", "kenshi yonezu", "fujii kaze", "radwimps",
            "mrs. green apple", "vaundy", "aimer", "king gnu", "one ok rock", "utada hikaru",
            "yorushika", "back number", "official hige dandism", "chanmina", "snow man",
            "hatsune miku", "kasane teto",
        )
        private val JPOP_TOKENS = setOf("ado", "eve")

        private val CPOP_PHRASES = listOf(
            "c-pop", "cpop", "mandopop", "cantopop", "jay chou", "g.e.m.", "eric chou", "jj lin",
            "eason chan", "mayday", "jolin tsai", "lay zhang",
        )

        private val LATIN_PHRASES = listOf(
            "reggaeton", "latin", "corridos", "bad bunny", "karol g", "feid", "peso pluma",
            "j balvin", "maluma", "rauw alejandro", "anuel aa", "ozuna", "fuerza regida",
            "grupo firme", "grupo frontera", "daddy yankee", "romeo santos", "shakira",
        )

        private val VPOP_PHRASES = listOf(
            "v-pop", "vpop", "sơn tùng", "son tung", "m-tp", "hieuthuhai", "soobin", "wren evans",
            "dangrangto", "quốc thiên", "quoc thien", "justatee", "tlinh", "low g",
            "obito", "binz", "karik", "b ray", "đen vâu", "den vau", "chillies", "ngọt",
            "cá hồi hoang", "mỹ tâm", "hà anh tuấn", "trung quân", "hoàng dũng", "phan mạnh quỳnh",
            "jack - j97", "đức phúc", "hòa minzy", "bích phương", "amee", "rhyder",
            "quang hùng", "dương domic", "anh trai say hi", "masked singer vietnam",
        )
        private val VPOP_TOKENS = setOf("mck", "mono", "erik", "min")

        private val WESTERN_PHRASES = listOf(
            "michael jackson", "the weeknd", "bruno mars", "taylor swift", "billie eilish",
            "ariana grande", "ed sheeran", "coldplay", "justin bieber", "drake", "kendrick lamar",
            "lady gaga", "adele", "dua lipa", "sabrina carpenter", "charlie puth",
            "frank ocean", "eminem", "lana del rey", "linkin park", "olivia rodrigo",
            "post malone", "rihanna", "avicii", "calvin harris", "martin garrix", "kygo",
            "maroon 5", "imagine dragons", "onerepublic", "lauv", "keshi", "joji", "wham!",
            "mariah carey", "elton john", "beyoncé", "beyonce", "kanye west", "travis scott",
            "sam smith", "shawn mendes", "harry styles", "doja cat", "gracie abrams", "teddy swims",
            "chainsmokers", "dj snake", "alan walker", "marshmello", "daft punk", "radiohead",
            "nirvana", "beatles", "pink floyd", "stevie wonder", "prince", "whitney houston",
            "george michael", "madonna", "chris brown", "future", "kodak black",
        )
        private val WESTERN_TOKENS = setOf("sza", "queen")

        private val GENRE_PHRASES: Map<TasteGenre, List<String>> = mapOf(
            TasteGenre.HIP_HOP to listOf(
                "hip-hop", "hip hop", "freestyle", "cypher", "eminem",
                "drake", "kendrick", "travis scott", "kanye", "future", "lil baby", "kodak black",
                "21 savage", "polo g", "binz", "đen vâu", "low g", "obito", "b ray", "karik",
                "hieuthuhai", "dangrangto", "tlinh", "wowy", "rhymastic", "justatee",
            ),
            TasteGenre.RNB_SOUL to listOf(
                "r&b", "soul", "funk", "groove", "michael jackson", "the weeknd",
                "frank ocean", "bruno mars", "chris brown", "stevie wonder", "prince", "whitney houston",
                "justin bieber", "keshi", "joji", "daniel caesar", "giveon", "h.e.r.", "soobin",
                "wren evans", "mỹ anh", "marzuz", "tlinh", "kimmese",
            ),
            TasteGenre.DANCE_EDM to listOf(
                "remix", "house", "techno", "trance", "dubstep", "electronic",
                "avicii", "calvin harris", "martin garrix", "kygo", "alan walker",
                "marshmello", "chainsmokers", "dj snake", "david guetta", "tiësto", "daft punk",
                "vinahouse", "disco",
            ),
            TasteGenre.ROCK_INDIE to listOf(
                "rock", "indie", "alternative", "metal", "punk", "grunge",
                "linkin park", "coldplay", "imagine dragons", "radiohead", "nirvana",
                "beatles", "arctic monkeys", "the 1975", "chillies", "ngọt", "cá hồi hoang",
                "bức tường", "thịnh suy", "the cassette", "one ok rock",
            ),
            TasteGenre.JAZZ_LOFI to listOf(
                "jazz", "lo-fi", "lofi", "bossa nova", "chillhop", "instrumental",
                "blues", "chet baker", "laufey", "norah jones", "frank sinatra",
            ),
            TasteGenre.BALLAD_ACOUSTIC to listOf(
                "ballad", "acoustic", "unplugged", "piano version", "live session", "adele",
                "ed sheeran", "sam smith", "lewis capaldi", "mỹ tâm", "hà anh tuấn", "trung quân",
                "bùi anh tuấn", "quốc thiên", "hoàng dũng", "phan mạnh quỳnh", "vũ cát tường",
                "nguyên hà", "bảo anh", "hương tràm",
            ),
            TasteGenre.POP to listOf(
                "taylor swift", "ariana grande", "billie eilish", "dua lipa",
                "sabrina carpenter", "olivia rodrigo", "lady gaga", "charlie puth", "maroon 5",
                "katy perry", "rihanna", "mariah carey", "wham!", "sơn tùng", "son tung",
                "đức phúc", "hòa minzy", "bích phương", "amee", "mỹ tâm",
            ),
        )
        private val GENRE_TOKENS: Map<TasteGenre, Set<String>> = mapOf(
            TasteGenre.HIP_HOP to setOf("rap", "trap", "drill", "mck", "đen"),
            TasteGenre.RNB_SOUL to setOf("rnb", "sza"),
            TasteGenre.DANCE_EDM to setOf("edm", "club", "dance"),
            TasteGenre.ROCK_INDIE to setOf("queen", "band"),
            TasteGenre.POP to setOf("pop", "hits", "mono", "erik"),
        )
        private val TOKEN_SPLIT = Regex("""[^\p{L}\p{N}&-]+""")

        private fun tokenize(lower: String): Set<String> =
            TOKEN_SPLIT.split(lower).filterTo(HashSet()) { it.isNotEmpty() }

        private fun matchesAny(lower: String, tokens: Set<String>, phrases: List<String>, wordTokens: Set<String> = emptySet()): Boolean =
            phrases.any { lower.contains(it) } || wordTokens.any { it in tokens }

        private val HOLIDAY_CUES = listOf(
            "christmas", "xmas", "santa", "jingle bells", "sleigh ride", "mistletoe",
            "silent night", "let it snow", "winter wonderland", "feliz navidad", "snowman",
            "merry ", "christmastime", "fairytale of new york", "shrimpmas",
        )

        fun isHolidayTrack(title: String): Boolean {
            val lower = title.lowercase(Locale.ROOT)
            return HOLIDAY_CUES.any { lower.contains(it) }
        }

        fun hasVietnameseScript(text: String): Boolean = text.any { it in VIET_SET }

        fun detectNonLatinScriptMarket(text: String): String? {
            var hasHangul = false
            var hasKana = false
            var hasCjk = false
            var hasIndic = false
            var hasThai = false
            var hasCyrillic = false
            var hasArabic = false

            for (ch in text) {
                val code = ch.code
                when {
                    code in 0xAC00..0xD7A3 || code in 0x1100..0x11FF -> hasHangul = true
                    code in 0x3040..0x30FF -> hasKana = true
                    code in 0x4E00..0x9FFF -> hasCjk = true
                    code in 0x0900..0x0D7F -> hasIndic = true // Devanagari, Bengali, Gurmukhi, Gujarati, Oriya, Tamil, Telugu, Kannada, Malayalam
                    code in 0x0E00..0x0E7F -> hasThai = true
                    code in 0x0400..0x04FF -> hasCyrillic = true
                    code in 0x0600..0x06FF -> hasArabic = true
                }
            }
            return when {
                hasHangul -> "KR"
                hasKana -> "JP"
                hasIndic -> "IN"
                hasThai -> "TH"
                hasCyrillic -> "RU"
                hasArabic -> "AR"
                hasCjk -> "TW"
                else -> null
            }
        }

        /**
         * Classifies whether a text (track title + artist, or artist name) belongs to [accountCountry].
         */
        fun isLikelyLocal(text: String, accountCountry: String): Boolean {
            val lower = text.lowercase(Locale.ROOT)
            val tokens = tokenize(lower)
            val scriptMarket = detectNonLatinScriptMarket(text)
            return when (accountCountry) {
                "VN" -> hasVietnameseScript(text) || matchesAny(lower, tokens, VPOP_PHRASES, VPOP_TOKENS)
                "KR" -> scriptMarket == "KR" || matchesAny(lower, tokens, KPOP_PHRASES, KPOP_TOKENS)
                "JP" -> scriptMarket == "JP" || matchesAny(lower, tokens, JPOP_PHRASES, JPOP_TOKENS)
                "TW", "HK" -> scriptMarket == "TW" || matchesAny(lower, tokens, CPOP_PHRASES)
                "IN" -> scriptMarket == "IN" || INDIAN_CONTENT_CUES.any { lower.contains(it) }
                "TH" -> scriptMarket == "TH"
                "MX", "ES", "CO", "AR" -> matchesAny(lower, tokens, LATIN_PHRASES)
                "US", "GB", "CA", "AU" -> scriptMarket == null && !hasVietnameseScript(text)
                else -> scriptMarket == accountCountry
            }
        }

        fun analyze(signals: TasteSignals): TasteProfile {
            val country = signals.accountCountry.uppercase(Locale.ROOT).takeIf { it.length == 2 && it != "ZZ" } ?: "US"
            val marketScores = LinkedHashMap<String, Double>()
            val genreScores = LinkedHashMap<TasteGenre, Double>()

            fun addMarket(code: String, w: Double) {
                marketScores[code] = (marketScores[code] ?: 0.0) + w
            }

            fun addGenre(g: TasteGenre, w: Double) {
                genreScores[g] = (genreScores[g] ?: 0.0) + w
            }

            fun scoreText(text: String, weight: Double) {
                if (text.isBlank() || weight <= 0.0) return
                val lower = text.lowercase(Locale.ROOT)
                val tokens = tokenize(lower)
                val script = detectNonLatinScriptMarket(text)
                var matchedSpecific = false

                if (hasVietnameseScript(text) || matchesAny(lower, tokens, VPOP_PHRASES, VPOP_TOKENS)) {
                    addMarket("VN", weight)
                    matchedSpecific = true
                }
                if (script == "KR" || matchesAny(lower, tokens, KPOP_PHRASES, KPOP_TOKENS)) {
                    addMarket("KR", weight)
                    addGenre(TasteGenre.KPOP, weight)
                    matchedSpecific = true
                }
                if (script == "JP" || matchesAny(lower, tokens, JPOP_PHRASES, JPOP_TOKENS)) {
                    addMarket("JP", weight)
                    addGenre(TasteGenre.JPOP, weight)
                    matchedSpecific = true
                }
                if (script == "TW" || matchesAny(lower, tokens, CPOP_PHRASES)) {
                    addMarket("TW", weight)
                    matchedSpecific = true
                }
                if (script == "IN" || INDIAN_CONTENT_CUES.any { lower.contains(it) }) {
                    addMarket("IN", weight)
                    matchedSpecific = true
                }
                if (script == "TH" || lower.contains("t-pop")) {
                    addMarket("TH", weight)
                    matchedSpecific = true
                }
                if (script == "RU") {
                    addMarket("RU", weight)
                    matchedSpecific = true
                }
                if (script == "AR") {
                    addMarket("AR", weight)
                    matchedSpecific = true
                }
                if (matchesAny(lower, tokens, LATIN_PHRASES)) {
                    addMarket("MX", weight)
                    addGenre(TasteGenre.LATIN, weight)
                    matchedSpecific = true
                }
                if (matchesAny(lower, tokens, WESTERN_PHRASES, WESTERN_TOKENS)) {
                    addMarket("GB", weight * 0.9)
                    addMarket("US", weight * 0.9)
                    matchedSpecific = true
                } else if (!matchedSpecific && script == null) {
                    // Clean English / Latin track without regional accents leans Western international
                    addMarket("GB", weight * 0.45)
                    addMarket("US", weight * 0.45)
                }

                for ((genre, phrases) in GENRE_PHRASES) {
                    val wordTokens = GENRE_TOKENS[genre].orEmpty()
                    if (matchesAny(lower, tokens, phrases, wordTokens)) {
                        addGenre(genre, weight)
                    }
                }
            }

            fun scoreTrack(track: Track, weight: Double) {
                scoreText("${track.title} ${track.artistText}", weight)
            }

            val knownTrackIds = LinkedHashSet<String>()
            val knownArtistIds = LinkedHashSet<String>()
            var personalSignalCount = 0

            signals.currentTrack?.let {
                scoreTrack(it, 4.0)
                knownTrackIds.add(it.id)
                it.artists.mapNotNull { a -> a.id }.forEach(knownArtistIds::add)
                personalSignalCount++
            }
            signals.historyTracks.take(35).forEachIndexed { idx, t ->
                val decay = 1.0 - (idx / 60.0)
                scoreTrack(t, 3.0 * decay)
                knownTrackIds.add(t.id)
                t.artists.mapNotNull { a -> a.id }.forEach(knownArtistIds::add)
                personalSignalCount++
            }
            signals.subscribedArtists.take(40).forEach { card ->
                scoreText(card.title, 2.5)
                (card.target as? MediaTarget.Artist)?.id?.let(knownArtistIds::add)
                personalSignalCount++
            }
            signals.recentSearches.take(15).forEachIndexed { idx, q ->
                val decay = 1.0 - (idx / 30.0)
                scoreText(q, 2.5 * decay)
                personalSignalCount++
            }
            signals.offlineTracks.take(30).forEach { t ->
                scoreTrack(t, 2.2)
                knownTrackIds.add(t.id)
                t.artists.mapNotNull { a -> a.id }.forEach(knownArtistIds::add)
                personalSignalCount++
            }
            signals.likedTracks.take(40).forEach { t ->
                scoreTrack(t, 2.0)
                knownTrackIds.add(t.id)
                t.artists.mapNotNull { a -> a.id }.forEach(knownArtistIds::add)
                personalSignalCount++
            }
            signals.queueTracks.take(20).forEach { t ->
                scoreTrack(t, 1.5)
                knownTrackIds.add(t.id)
                t.artists.mapNotNull { a -> a.id }.forEach(knownArtistIds::add)
                personalSignalCount++
            }
            signals.homeShelves.take(6).forEach { shelf ->
                scoreText(shelf.title, 0.8)
                shelf.songs.take(8).forEach { scoreTrack(it, 0.9) }
                shelf.cards.take(8).forEach { scoreText("${it.title} ${it.subtitle}", 0.7) }
            }

            // Pick preferred international markets matching user taste (never raw ZZ Bollywood flood!)
            val defaultMainstream = if (country == "GB") "US" else "GB"
            val distinctForeign = marketScores.entries
                .filter { (code, score) -> code != country && code !in setOf("RU", "AR") && score >= 3.2 }
                .sortedByDescending { it.value }
                .map { it.key }

            val topSpecific = distinctForeign.firstOrNull { it !in setOf("US", "GB") }
            val prefersUsOverGb = (genreScores[TasteGenre.HIP_HOP] ?: 0.0) > (genreScores[TasteGenre.POP] ?: 0.0) * 1.15 ||
                (genreScores[TasteGenre.LATIN] ?: 0.0) >= 3.0
            val westernMarket = when {
                country == "US" -> "GB"
                country == "GB" -> "US"
                prefersUsOverGb -> "US"
                else -> defaultMainstream
            }

            val preferredIntl = buildList {
                if (topSpecific != null) add(topSpecific)
                if (westernMarket != country && westernMarket !in this) add(westernMarket)
                if (isEmpty()) add(defaultMainstream)
            }.take(2)

            val preferredGenres = genreScores.entries
                .filter { it.value >= 1.5 }
                .sortedByDescending { it.value }
                .map { it.key }
                .ifEmpty { listOf(TasteGenre.POP, TasteGenre.RNB_SOUL) }

            // Select 1 local + 1 international seed track (preferring freshest personal history/queue)
            val orderedTracks = buildList {
                signals.currentTrack?.let(::add)
                addAll(signals.historyTracks)
                addAll(signals.offlineTracks)
                addAll(signals.likedTracks)
                addAll(signals.queueTracks)
            }
            val seedLocalTrack = orderedTracks.firstOrNull { t ->
                isLikelyLocal("${t.title} ${t.artistText}", country)
            }?.id
            val seedIntlTrack = orderedTracks.firstOrNull { t ->
                !isLikelyLocal("${t.title} ${t.artistText}", country)
            }?.id

            // Select 1 local + 1 international seed artist browseId for Google's "Fans might also like"
            val candidateArtists = buildList<Pair<String, String>> {
                signals.currentTrack?.artists?.forEach { a -> a.id?.let { add(it to a.name) } }
                signals.historyTracks.take(20).forEach { t ->
                    t.artists.forEach { a -> a.id?.let { add(it to a.name) } }
                }
                signals.subscribedArtists.take(30).forEach { c ->
                    (c.target as? MediaTarget.Artist)?.id?.let { add(it to c.title) }
                }
                signals.offlineTracks.take(20).forEach { t ->
                    t.artists.forEach { a -> a.id?.let { add(it to a.name) } }
                }
                signals.likedTracks.take(25).forEach { t ->
                    t.artists.forEach { a -> a.id?.let { add(it to a.name) } }
                }
                signals.queueTracks.take(15).forEach { t ->
                    t.artists.forEach { a -> a.id?.let { add(it to a.name) } }
                }
                signals.homeShelves.take(4).forEach { shelf ->
                    shelf.songs.take(6).forEach { t ->
                        t.artists.forEach { a -> a.id?.let { add(it to a.name) } }
                    }
                    shelf.cards.take(6).forEach { c ->
                        (c.target as? MediaTarget.Artist)?.id?.let { add(it to c.title) }
                    }
                }
            }
            val seedLocalArtist = candidateArtists.firstOrNull { (_, name) -> isLikelyLocal(name, country) }?.first
            val seedIntlArtist = candidateArtists.firstOrNull { (_, name) -> !isLikelyLocal(name, country) }?.first

            val allowedMarkets = LinkedHashSet<String>().apply {
                add(country)
                addAll(preferredIntl)
                // Always permit mainstream English markets; permit specific non-Latin scripts only when present
                add("US")
                add("GB")
                marketScores.forEach { (code, sc) -> if (sc >= 2.0) add(code) }
            }

            return TasteProfile(
                accountCountry = country,
                preferredIntlCountries = preferredIntl,
                preferredGenres = preferredGenres,
                seedLocalTrackId = seedLocalTrack,
                seedIntlTrackId = seedIntlTrack,
                seedLocalArtistId = seedLocalArtist,
                seedIntlArtistId = seedIntlArtist,
                knownTrackIds = knownTrackIds,
                knownArtistIds = knownArtistIds,
                allowedMarkets = allowedMarkets,
                hasPersonalSignals = personalSignalCount > 0,
            )
        }

        fun selectMatchingGenreCharts(genrePlaylists: List<Card>, profile: TasteProfile, limit: Int = 2): List<Card> {
            if (genrePlaylists.isEmpty() || limit <= 0) return emptyList()
            val keywords = profile.preferredGenres.flatMap { it.chartKeywords }.distinct()
            val scored = genrePlaylists.mapIndexed { idx, card ->
                val lower = card.title.lowercase(Locale.ROOT)
                val matchRank = keywords.indexOfFirst { kw -> lower.contains(kw) }
                Triple(card, if (matchRank >= 0) matchRank else 999, idx)
            }
            return scored
                .filter { it.second < 999 }
                .sortedWith(compareBy<Triple<Card, Int, Int>> { it.second }.thenBy { it.third })
                .map { it.first }
                .take(limit)
                .ifEmpty {
                    genrePlaylists.filter { it.title.contains("Pop", ignoreCase = true) }.take(1)
                }
        }

        fun prioritizeMoodGroups(groups: List<MoodGroup>, profile: TasteProfile): List<MoodGroup> {
            if (groups.isEmpty() || profile.preferredGenres.isEmpty()) return groups
            val keywords = profile.preferredGenres.flatMap { it.moodKeywords }.distinct()
            return groups.map { group ->
                val sorted = group.moods.withIndex().sortedWith(
                    compareBy<IndexedValue<Mood>> { (_, mood) ->
                        val lower = mood.title.lowercase(Locale.ROOT)
                        val rank = keywords.indexOfFirst { kw -> lower.contains(kw) }
                        if (rank >= 0) rank else 999
                    }.thenBy { it.index }
                ).map { it.value }
                group.copy(moods = sorted)
            }
        }
    }
}
