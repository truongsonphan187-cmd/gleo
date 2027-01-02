// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared left-to-right shimmer clock (0f..1f) read strictly inside Draw phase (`drawWithCache`)
 * so skeleton screens run at locked 60/120 fps with zero recompositions and zero allocations.
 */
private val LocalShimmerProgress = compositionLocalOf<State<Float>> {
    mutableFloatStateOf(0.5f)
}

@Composable
fun ShimmerHost(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val transition = rememberInfiniteTransition(label = "gleoShimmer")
    val progress = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerLtr",
    )
    CompositionLocalProvider(LocalShimmerProgress provides progress) {
        Box(modifier = modifier) {
            content()
        }
    }
}

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    translucent: Boolean = false,
) {
    val progressState = LocalShimmerProgress.current
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val onSurface = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surface
    val isDark = surfaceHigh.luminance() < 0.35f

    val baseColor = if (translucent) {
        onSurface.copy(alpha = if (isDark) 0.11f else 0.09f)
    } else {
        surfaceHigh
    }
    val highlightColor = if (translucent) {
        onSurface.copy(alpha = if (isDark) 0.24f else 0.20f)
    } else if (isDark) {
        onSurface.copy(alpha = 0.095f)
    } else {
        surface.copy(alpha = 0.78f)
    }

    Box(
        modifier = modifier
            .clip(shape)
            .drawWithCache {
                val bandW = maxOf(size.width * 0.75f, 180f)
                val sheenBrush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, highlightColor, Color.Transparent),
                    start = Offset(0f, 0f),
                    end = Offset(bandW, bandW * 0.18f),
                )
                onDrawBehind {
                    drawRect(baseColor)
                    val p = progressState.value
                    val startX = -bandW + p * (size.width + bandW * 2f)
                    withTransform({ translate(left = startX) }) {
                        drawRect(
                            brush = sheenBrush,
                            topLeft = Offset.Zero,
                            size = androidx.compose.ui.geometry.Size(bandW, size.height),
                        )
                    }
                }
            }
    )
}

// -----------------------------------------------------------------------------
// Layout-matched skeleton building blocks ("01 Match the real content")
// -----------------------------------------------------------------------------

@Composable
private fun SongRowSkeletonItem(
    titleFraction: Float = 0.62f,
    subtitleFraction: Float = 0.38f,
    roundArt: Boolean = false,
    artSize: Dp = 52.dp,
    showMoreHint: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShimmerBox(
            modifier = Modifier.size(artSize),
            shape = if (roundArt) CircleShape else RoundedCornerShape(8.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            ShimmerBox(
                modifier = Modifier.fillMaxWidth(titleFraction).height(15.dp),
                shape = RoundedCornerShape(6.dp),
            )
            ShimmerBox(
                modifier = Modifier.fillMaxWidth(subtitleFraction).height(12.dp),
                shape = RoundedCornerShape(6.dp),
            )
        }
        if (showMoreHint) {
            Box(
                modifier = Modifier.size(width = 36.dp, height = 40.dp),
                contentAlignment = Alignment.Center,
            ) {
                ShimmerBox(
                    modifier = Modifier.size(width = 4.dp, height = 14.dp),
                    shape = RoundedCornerShape(2.dp),
                )
            }
        }
    }
}

/**
 * Mirrors real `LazyRow` + `MediaCardItem` pixel-for-pixel (`contentPadding = 12.dp`,
 * `spacedBy(8.dp)`, card inner `padding(4.dp)`). Using a non-scrollable `LazyRow` ensures
 * cards past the right screen edge peek naturally at full square proportions instead of
 * getting squished into narrow vertical bars.
 */
@Composable
private fun MediaCardSkeletonRow(
    cardWidth: Dp = 150.dp,
    count: Int = 4,
    round: Boolean = false,
    showSubtitle: Boolean = true,
) {
    LazyRow(
        userScrollEnabled = false,
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(count) { idx ->
            Column(
                modifier = Modifier
                    .width(cardWidth)
                    .padding(4.dp),
            ) {
                ShimmerBox(
                    modifier = Modifier.size(cardWidth - 8.dp),
                    shape = if (round) CircleShape else RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(8.dp))
                ShimmerBox(
                    modifier = Modifier.fillMaxWidth(if (idx % 2 == 0) 0.84f else 0.68f).height(14.dp),
                    shape = RoundedCornerShape(5.dp),
                )
                if (showSubtitle) {
                    Spacer(Modifier.height(5.dp))
                    ShimmerBox(
                        modifier = Modifier.fillMaxWidth(0.56f).height(11.dp),
                        shape = RoundedCornerShape(5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfHeadingSkeleton(
    titleWidth: Dp,
    straplineWidth: Dp? = null,
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (straplineWidth != null) {
            ShimmerBox(
                modifier = Modifier.width(straplineWidth).height(11.dp),
                shape = RoundedCornerShape(4.dp),
            )
            Spacer(Modifier.height(4.dp))
        }
        ShimmerBox(
            modifier = Modifier.width(titleWidth).height(22.dp),
            shape = RoundedCornerShape(6.dp),
        )
    }
}

@Composable
private fun CardShelfSkeleton(
    titleWidth: Dp,
    straplineWidth: Dp? = null,
    cardWidth: Dp = 150.dp,
    count: Int = 4,
    showSubtitle: Boolean = true,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        ShelfHeadingSkeleton(titleWidth = titleWidth, straplineWidth = straplineWidth)
        Spacer(Modifier.height(4.dp))
        MediaCardSkeletonRow(cardWidth = cardWidth, count = count, showSubtitle = showSubtitle)
    }
}

@Composable
private fun SongShelfSkeleton(
    titleWidth: Dp,
    straplineWidth: Dp? = null,
    rows: Int = 4,
) {
    val widths = listOf(0.66f to 0.40f, 0.54f to 0.34f, 0.72f to 0.44f, 0.58f to 0.36f)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        ShelfHeadingSkeleton(titleWidth = titleWidth, straplineWidth = straplineWidth)
        Spacer(Modifier.height(4.dp))
        repeat(rows) { i ->
            val (t, s) = widths[i % widths.size]
            SongRowSkeletonItem(titleFraction = t, subtitleFraction = s)
        }
    }
}

// -----------------------------------------------------------------------------
// Full-screen & inline skeletons matching every Gleo screen 1:1
// Every full-screen skeleton uses `LazyColumn(userScrollEnabled = false)` so
// bottom-edge items measure at their true height and clip cleanly at the viewport
// boundary instead of getting squished vertically into flat pills.
// -----------------------------------------------------------------------------

@Composable
fun HomeSkeleton(
    signedIn: Boolean = true,
    modifier: Modifier = Modifier,
) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // Guest sign-in banner card (exact geometry of real HomeScreen guest card)
            if (!signedIn) {
                item(key = "sk_guest") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            ShimmerBox(modifier = Modifier.fillMaxWidth(0.64f).height(18.dp), shape = RoundedCornerShape(6.dp))
                            Spacer(Modifier.height(7.dp))
                            ShimmerBox(modifier = Modifier.fillMaxWidth(0.92f).height(12.dp), shape = RoundedCornerShape(5.dp))
                            Spacer(Modifier.height(5.dp))
                            ShimmerBox(modifier = Modifier.fillMaxWidth(0.68f).height(12.dp), shape = RoundedCornerShape(5.dp))
                            Spacer(Modifier.height(12.dp))
                            ShimmerBox(modifier = Modifier.width(166.dp).height(40.dp), shape = RoundedCornerShape(20.dp))
                        }
                    }
                }
            }

            // Mood filter chips row (matches FilterChip 32dp height + 8dp M3 vertical touch margin + 6dp LazyRow padding)
            item(key = "sk_chips") {
                LazyRow(
                    userScrollEnabled = false,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val chipWidths = listOf(84.dp, 94.dp, 72.dp, 88.dp, 82.dp)
                    items(chipWidths.size) { i ->
                        ShimmerBox(modifier = Modifier.width(chipWidths[i]).height(32.dp), shape = RoundedCornerShape(8.dp))
                    }
                }
            }

            if (signedIn) {
                // Signed-in YouTube Music Home: Listen again (124dp speed dial) -> Quick picks (songs) -> Mixes (150dp)
                item(key = "sk_speed_dial") {
                    CardShelfSkeleton(
                        titleWidth = 148.dp,
                        straplineWidth = 104.dp,
                        cardWidth = 124.dp,
                        count = 5,
                        showSubtitle = false,
                    )
                }
                item(key = "sk_quick_picks") {
                    SongShelfSkeleton(
                        titleWidth = 132.dp,
                        straplineWidth = 136.dp,
                        rows = 4,
                    )
                }
                item(key = "sk_mixes") {
                    CardShelfSkeleton(
                        titleWidth = 164.dp,
                        cardWidth = 150.dp,
                        count = 4,
                    )
                }
            } else {
                // Guest YouTube Music Home: Featured carousel (with strapline) -> Song mixes carousel -> Songs
                item(key = "sk_guest_shelf1") {
                    CardShelfSkeleton(
                        titleWidth = 176.dp,
                        straplineWidth = 138.dp,
                        cardWidth = 150.dp,
                        count = 4,
                    )
                }
                item(key = "sk_guest_shelf2") {
                    CardShelfSkeleton(
                        titleWidth = 152.dp,
                        cardWidth = 150.dp,
                        count = 4,
                    )
                }
                item(key = "sk_guest_shelf3") {
                    SongShelfSkeleton(
                        titleWidth = 128.dp,
                        rows = 4,
                    )
                }
            }
        }
    }
}

@Composable
fun ExploreSkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // Subtle scope chips row (All · Country · Global) matching FilterChip 32dp + 8dp touch margin
            item(key = "exp_scope") {
                LazyRow(
                    userScrollEnabled = false,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val widths = listOf(56.dp, 84.dp, 72.dp)
                    items(widths.size) { i ->
                        ShimmerBox(modifier = Modifier.width(widths[i]).height(32.dp), shape = RoundedCornerShape(8.dp))
                    }
                }
            }
            // Unified Charts carousel
            item(key = "exp_charts") {
                CardShelfSkeleton(titleWidth = 96.dp, cardWidth = 148.dp, count = 4)
            }
            // Unified Top Artists round carousel
            item(key = "exp_artists") {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    ShelfHeadingSkeleton(titleWidth = 128.dp)
                    Spacer(Modifier.height(4.dp))
                    MediaCardSkeletonRow(cardWidth = 124.dp, count = 5, round = true)
                }
            }
            // Top Songs list
            item(key = "exp_top") {
                SongShelfSkeleton(titleWidth = 118.dp, rows = 5)
            }
        }
    }
}

@Composable
fun MoodCategorySkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        ) {
            item(key = "mc_1") { CardShelfSkeleton(titleWidth = 162.dp, cardWidth = 150.dp, count = 4) }
            item(key = "mc_2") { CardShelfSkeleton(titleWidth = 140.dp, cardWidth = 150.dp, count = 4) }
            item(key = "mc_3") { SongShelfSkeleton(titleWidth = 124.dp, rows = 4) }
        }
    }
}

@Composable
fun SearchSkeleton(tab: SearchTab, modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        ) {
            if (tab == SearchTab.ALL) {
                item(key = "sr_top") {
                    ShimmerBox(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(104.dp).height(18.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ShimmerBox(modifier = Modifier.size(64.dp), shape = RoundedCornerShape(10.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ShimmerBox(modifier = Modifier.fillMaxWidth(0.64f).height(17.dp), shape = RoundedCornerShape(6.dp))
                                ShimmerBox(modifier = Modifier.fillMaxWidth(0.46f).height(13.dp), shape = RoundedCornerShape(6.dp))
                            }
                        }
                    }
                }
                item(key = "sr_carousel") {
                    Spacer(Modifier.height(14.dp))
                    ShimmerBox(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).width(92.dp).height(17.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    MediaCardSkeletonRow(cardWidth = 136.dp, count = 4)
                }
                item(key = "sr_songs") {
                    Spacer(Modifier.height(10.dp))
                    ShimmerBox(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).width(78.dp).height(17.dp),
                        shape = RoundedCornerShape(6.dp),
                    )
                    val songWidths = listOf(0.66f to 0.42f, 0.56f to 0.36f, 0.72f to 0.44f, 0.60f to 0.38f)
                    songWidths.forEach { (t, s) -> SongRowSkeletonItem(titleFraction = t, subtitleFraction = s) }
                }
            } else {
                val isSongs = tab == SearchTab.SONGS
                val round = tab == SearchTab.ARTISTS
                val artSize = if (isSongs) 52.dp else 56.dp
                val widths = listOf(
                    0.68f to 0.44f,
                    0.56f to 0.36f,
                    0.74f to 0.48f,
                    0.60f to 0.38f,
                    0.66f to 0.42f,
                    0.52f to 0.34f,
                    0.64f to 0.40f,
                )
                items(widths.size) { i ->
                    val (t, s) = widths[i]
                    SongRowSkeletonItem(
                        titleFraction = t,
                        subtitleFraction = s,
                        roundArt = round,
                        artSize = artSize,
                        showMoreHint = isSongs,
                    )
                }
            }
        }
    }
}

@Composable
fun ArtistDetailSkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "art_hdr") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ShimmerBox(modifier = Modifier.size(156.dp), shape = CircleShape)
                    Spacer(Modifier.height(12.dp))
                    ShimmerBox(modifier = Modifier.width(190.dp).height(24.dp), shape = RoundedCornerShape(7.dp))
                    Spacer(Modifier.height(6.dp))
                    ShimmerBox(modifier = Modifier.width(148.dp).height(13.dp), shape = RoundedCornerShape(6.dp))
                    Spacer(Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ShimmerBox(modifier = Modifier.width(106.dp).height(40.dp), shape = RoundedCornerShape(20.dp))
                        ShimmerBox(modifier = Modifier.width(98.dp).height(40.dp), shape = RoundedCornerShape(20.dp))
                        ShimmerBox(modifier = Modifier.width(86.dp).height(40.dp), shape = RoundedCornerShape(20.dp))
                    }
                }
            }
            item(key = "art_songs") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShimmerBox(modifier = Modifier.width(104.dp).height(18.dp), shape = RoundedCornerShape(6.dp))
                    ShimmerBox(modifier = Modifier.width(72.dp).height(15.dp), shape = RoundedCornerShape(6.dp))
                }
                val widths = listOf(0.64f to 0.40f, 0.56f to 0.36f, 0.72f to 0.42f, 0.60f to 0.34f, 0.66f to 0.38f)
                widths.forEach { (t, s) -> SongRowSkeletonItem(titleFraction = t, subtitleFraction = s) }
            }
            item(key = "art_albums") {
                CardShelfSkeleton(titleWidth = 96.dp, cardWidth = 148.dp, count = 4)
            }
        }
    }
}

@Composable
fun CollectionDetailSkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "col_hdr") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ShimmerBox(modifier = Modifier.size(188.dp), shape = RoundedCornerShape(16.dp))
                    Spacer(Modifier.height(14.dp))
                    ShimmerBox(modifier = Modifier.width(204.dp).height(24.dp), shape = RoundedCornerShape(7.dp))
                    Spacer(Modifier.height(6.dp))
                    ShimmerBox(modifier = Modifier.width(142.dp).height(14.dp), shape = RoundedCornerShape(6.dp))
                    Spacer(Modifier.height(5.dp))
                    ShimmerBox(modifier = Modifier.width(78.dp).height(12.dp), shape = RoundedCornerShape(6.dp))
                    Spacer(Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ShimmerBox(modifier = Modifier.width(106.dp).height(40.dp), shape = RoundedCornerShape(20.dp))
                        ShimmerBox(modifier = Modifier.width(98.dp).height(40.dp), shape = RoundedCornerShape(20.dp))
                        ShimmerBox(modifier = Modifier.width(108.dp).height(40.dp), shape = RoundedCornerShape(20.dp))
                    }
                }
            }
            val widths = listOf(0.68f to 0.42f, 0.54f to 0.36f, 0.74f to 0.46f, 0.60f to 0.38f, 0.66f to 0.40f, 0.58f to 0.34f)
            items(widths.size) { i ->
                val (t, s) = widths[i]
                SongRowSkeletonItem(titleFraction = t, subtitleFraction = s)
            }
        }
    }
}

@Composable
fun GridReleasesSkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(4) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    repeat(2) {
                        Column(
                            modifier = Modifier.weight(1f).padding(4.dp),
                        ) {
                            ShimmerBox(
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            Spacer(Modifier.height(8.dp))
                            ShimmerBox(modifier = Modifier.fillMaxWidth(0.78f).height(14.dp), shape = RoundedCornerShape(5.dp))
                            Spacer(Modifier.height(5.dp))
                            ShimmerBox(modifier = Modifier.fillMaxWidth(0.46f).height(12.dp), shape = RoundedCornerShape(5.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SongListSkeleton(rows: Int = 8, modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            val pattern = listOf(0.66f to 0.42f, 0.54f to 0.36f, 0.72f to 0.46f, 0.60f to 0.38f)
            repeat(rows) { i ->
                val (t, s) = pattern[i % pattern.size]
                SongRowSkeletonItem(titleFraction = t, subtitleFraction = s)
            }
        }
    }
}

@Composable
fun LibrarySkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            ShimmerBox(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).width(112.dp).height(18.dp),
                shape = RoundedCornerShape(6.dp),
            )
            repeat(4) { i ->
                SongRowSkeletonItem(
                    titleFraction = if (i % 2 == 0) 0.60f else 0.48f,
                    subtitleFraction = 0.34f,
                    artSize = 54.dp,
                    showMoreHint = false,
                )
            }
            Spacer(Modifier.height(12.dp))
            ShimmerBox(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).width(128.dp).height(18.dp),
                shape = RoundedCornerShape(6.dp),
            )
            MediaCardSkeletonRow(cardWidth = 136.dp, count = 4)
        }
    }
}

@Composable
fun LyricsSkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            userScrollEnabled = false,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val fracs = listOf(0.76f, 0.54f, 0.86f, 0.46f, 0.72f, 0.62f, 0.50f, 0.80f)
            items(fracs.size) { i ->
                ShimmerBox(
                    modifier = Modifier.fillMaxWidth(fracs[i]).height(24.dp),
                    shape = RoundedCornerShape(8.dp),
                    translucent = true,
                )
            }
        }
    }
}

@Composable
fun PagingShelfSkeleton(modifier: Modifier = Modifier) {
    ShimmerHost(modifier = modifier.fillMaxWidth()) {
        CardShelfSkeleton(titleWidth = 140.dp, cardWidth = 150.dp, count = 4)
    }
}
