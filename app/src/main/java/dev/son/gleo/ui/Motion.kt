// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView

/**
 * Lightweight GPU-only tactile press scale + Material 3 ripple.
 * Uses [graphicsLayer] so pressing a card, row, or button never triggers relayout.
 */
fun Modifier.tactileClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
    boundedRipple: Boolean = true,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "pressScale",
    )
    this
        // Place clickable BEFORE graphicsLayer so hit-testing always uses the unscaled bounds —
        // holding near a card/row edge never shrinks the hit box out from under a stationary finger.
        .clickable(
            interactionSource = interactionSource,
            indication = ripple(bounded = boundedRipple),
            enabled = enabled,
            onClick = onClick,
        )
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
}

/**
 * Respects Samsung One UI & Android system touch-vibration settings automatically.
 */
class GleoHaptics(private val view: android.view.View) {
    fun tick() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun click() {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }
}

@Composable
fun rememberGleoHaptics(): GleoHaptics {
    val view = LocalView.current
    return remember(view) { GleoHaptics(view) }
}
