package dev.entangle.app.domain

import androidx.annotation.StringRes

/**
 * A user-facing notice kept as a resource id plus format arguments, so non-UI layers can emit
 * notices without resolving English strings and the UI localizes them at the edge.
 */
data class NoticeText(
    @param:StringRes val resId: Int,
    val args: List<String> = emptyList(),
)
