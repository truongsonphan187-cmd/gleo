// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.ui.theme

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.get
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import dev.son.ytmmobile.settings.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val DefaultDarkAccent = Color(0xFFFF6B57)
private val DefaultLightAccent = Color(0xFFD94432)

/**
 * Extracts a vivid accent color from a small sampled version of the current album artwork.
 * Pure Kotlin, lightweight (~32x32 sample), zero extra library overhead.
 */
@Composable
fun rememberArtworkAccent(artworkUrl: String?, darkTheme: Boolean): Color {
    val context = LocalContext.current
    val fallback = if (darkTheme) DefaultDarkAccent else DefaultLightAccent
    var rawColor by remember { mutableStateOf(fallback) }

    LaunchedEffect(artworkUrl, darkTheme) {
        if (artworkUrl.isNullOrBlank()) {
            rawColor = fallback
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(artworkUrl)
                    .size(48)
                    .allowHardware(false)
                    .build()
                val result = context.imageLoader.execute(request) as? SuccessResult ?: return@runCatching null
                val bmp = result.drawable.toBitmap(32, 32, Bitmap.Config.ARGB_8888)
                try {
                    dominantAccent(bmp, darkTheme)
                } finally {
                    bmp.recycle()
                }
            }.getOrNull()
        }
        rawColor = extracted ?: fallback
    }

    val animated by animateColorAsState(
        targetValue = rawColor,
        animationSpec = tween(durationMillis = 450),
        label = "artworkAccent",
    )
    return animated
}

private fun dominantAccent(bitmap: Bitmap, darkTheme: Boolean): Color? {
    var bestColor: Int? = null
    var bestScore = 0f
    val hsv = FloatArray(3)
    for (y in 0 until bitmap.height step 2) {
        for (x in 0 until bitmap.width step 2) {
            val pixel = bitmap[x, y]
            if ((pixel ushr 24) < 200) continue
            android.graphics.Color.colorToHSV(pixel, hsv)
            val sat = hsv[1]
            val valBright = hsv[2]
            if (sat < 0.22f || valBright < 0.2f || valBright > 0.96f) continue
            val score = sat * 1.6f + (1f - kotlin.math.abs(valBright - 0.62f))
            if (score > bestScore) {
                bestScore = score
                bestColor = pixel
            }
        }
    }
    val chosen = bestColor ?: return null
    android.graphics.Color.colorToHSV(chosen, hsv)
    if (darkTheme) {
        hsv[1] = hsv[1].coerceIn(0.45f, 0.78f)
        hsv[2] = hsv[2].coerceIn(0.72f, 0.95f)
    } else {
        hsv[1] = hsv[1].coerceIn(0.50f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.42f, 0.65f)
    }
    return Color(android.graphics.Color.HSVToColor(hsv))
}

@Composable
fun YtmTheme(
    mode: ThemeMode,
    artworkUrl: String?,
    content: @Composable (darkTheme: Boolean, accent: Color) -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val accent = rememberArtworkAccent(artworkUrl, dark)
    val scheme = remember(dark, accent) {
        if (dark) {
            val bg = Color(0xFF0E0F14)
            val surf = Color(0xFF161821)
            val surfHigh = Color(0xFF202330)
            darkColorScheme(
                primary = accent,
                onPrimary = if (accent.luminance() > 0.45f) Color(0xFF101116) else Color.White,
                primaryContainer = lerp(surfHigh, accent, 0.24f),
                onPrimaryContainer = Color.White,
                secondary = lerp(Color(0xFFB6BACB), accent, 0.35f),
                background = bg,
                onBackground = Color(0xFFF3F4F8),
                surface = bg,
                onSurface = Color(0xFFF3F4F8),
                surfaceVariant = surf,
                onSurfaceVariant = Color(0xFFA6AABF),
                surfaceContainerLowest = bg,
                surfaceContainerLow = Color(0xFF13151D),
                surfaceContainer = surf,
                surfaceContainerHigh = surfHigh,
                surfaceContainerHighest = Color(0xFF292D3E),
                outline = Color(0xFF34384B),
                outlineVariant = Color(0xFF252836),
            )
        } else {
            val bg = Color(0xFFF7F7FA)
            val surf = Color(0xFFFFFFFF)
            lightColorScheme(
                primary = accent,
                onPrimary = Color.White,
                primaryContainer = lerp(Color.White, accent, 0.16f),
                onPrimaryContainer = Color(0xFF1A1B22),
                secondary = lerp(Color(0xFF55596B), accent, 0.3f),
                background = bg,
                onBackground = Color(0xFF14151C),
                surface = bg,
                onSurface = Color(0xFF14151C),
                surfaceVariant = Color(0xFFECEEF4),
                onSurfaceVariant = Color(0xFF5A5E72),
                surfaceContainerLowest = surf,
                surfaceContainerLow = Color(0xFFF3F4F8),
                surfaceContainer = Color(0xFFECEEF4),
                surfaceContainerHigh = Color(0xFFE4E6EF),
                surfaceContainerHighest = Color(0xFFDADDE8),
                outline = Color(0xFFC5C9D8),
                outlineVariant = Color(0xFFDCE0EC),
            )
        }
    }

    MaterialTheme(colorScheme = scheme) {
        content(dark, accent)
    }
}
