package dev.entangle.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset

/**
 * Single motion vocabulary for surfaces that are not covered by [androidx.compose.material3.MotionScheme].
 *
 * Name entries by intent (navigation, tab crossfade, icon feedback) so timing changes stay in one
 * place instead of being copy-pasted into individual composables.
 */
internal object EntangleMotion {
    // Navigation between the tab host and immersive reader/research destinations.
    const val NAVIGATION_ENTER_MS: Int = 220
    const val NAVIGATION_ENTER_FADE_MS: Int = 180
    const val NAVIGATION_EXIT_FADE_MS: Int = 140
    const val NAVIGATION_POP_ENTER_FADE_MS: Int = 150
    const val NAVIGATION_POP_EXIT_MS: Int = 200
    const val NAVIGATION_POP_EXIT_FADE_MS: Int = 140

    // Crossfade between kept-alive tabs.
    const val TAB_FADE_IN_MS: Int = 120
    const val TAB_FADE_OUT_DELAY_MS: Int = 150

    // Bottom-bar icon feedback.
    const val ICON_POP_OVERSHOOT_DAMPING: Float = 0.78f
    const val ICON_POP_OVERSHOOT_STIFFNESS: Float = 780f
    const val ICON_POP_SETTLE_DAMPING: Float = 0.88f
    const val ICON_POP_SETTLE_STIFFNESS: Float = 620f
    const val ICON_POP_RESET_DAMPING: Float = 0.92f
    const val ICON_POP_RESET_STIFFNESS: Float = 780f

    val NAVIGATION_ENTER_OFFSET: FiniteAnimationSpec<IntOffset> =
        tween(NAVIGATION_ENTER_MS, easing = FastOutSlowInEasing)
    val NAVIGATION_ENTER_FADE: FiniteAnimationSpec<Float> = tween(NAVIGATION_ENTER_FADE_MS)
    val NAVIGATION_EXIT_FADE: FiniteAnimationSpec<Float> = tween(NAVIGATION_EXIT_FADE_MS)
    val NAVIGATION_POP_ENTER_FADE: FiniteAnimationSpec<Float> = tween(NAVIGATION_POP_ENTER_FADE_MS)
    val NAVIGATION_POP_EXIT_OFFSET: FiniteAnimationSpec<IntOffset> =
        tween(NAVIGATION_POP_EXIT_MS, easing = FastOutSlowInEasing)
    val NAVIGATION_POP_EXIT_FADE: FiniteAnimationSpec<Float> = tween(NAVIGATION_POP_EXIT_FADE_MS)
    val QUICK_FADE: FiniteAnimationSpec<Float> = tween(NAVIGATION_EXIT_FADE_MS)
    val TAB_FADE_IN: FiniteAnimationSpec<Float> = tween(TAB_FADE_IN_MS, easing = FastOutSlowInEasing)
    val TAB_FADE_OUT: FiniteAnimationSpec<Float> = snap(delayMillis = TAB_FADE_OUT_DELAY_MS)

    fun iconPopOvershoot(): SpringSpec<Float> = spring(ICON_POP_OVERSHOOT_DAMPING, ICON_POP_OVERSHOOT_STIFFNESS)

    fun iconPopSettle(): SpringSpec<Float> = spring(ICON_POP_SETTLE_DAMPING, ICON_POP_SETTLE_STIFFNESS)

    fun iconPopReset(): SpringSpec<Float> = spring(ICON_POP_RESET_DAMPING, ICON_POP_RESET_STIFFNESS)
}
