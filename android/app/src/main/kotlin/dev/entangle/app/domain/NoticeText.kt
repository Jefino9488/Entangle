package dev.entangle.app.domain

import androidx.annotation.StringRes

/**
 * A user-facing notice that stays unresolved until the UI edge.
 *
 * Resource notices carry a string id plus format arguments so non-UI layers never embed English.
 * Literal notices carry text that is inherently dynamic (an exception message).
 */
sealed interface NoticeText {
    data class Resource(
        @param:StringRes val resId: Int,
        val args: List<String> = emptyList(),
    ) : NoticeText

    data class Literal(
        val text: String,
    ) : NoticeText

    companion object {
        fun of(text: String): NoticeText = Literal(text)
    }
}

fun NoticeText(
    @StringRes resId: Int,
    args: List<String> = emptyList(),
): NoticeText = NoticeText.Resource(resId, args)
