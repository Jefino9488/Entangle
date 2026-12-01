package dev.entangle.app.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView

internal class EntangleHaptics(
    private val enabled: Boolean,
    private val composeHaptic: HapticFeedback,
    private val view: View,
) {
    fun tap() {
        if (!enabled) return
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun confirm() {
        if (!enabled) return
        if (!view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)) {
            composeHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun longPress() {
        if (!enabled) return
        composeHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
}

@Composable
internal fun rememberEntangleHaptics(enabled: Boolean): EntangleHaptics {
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    return remember(enabled, haptic, view) { EntangleHaptics(enabled, haptic, view) }
}
