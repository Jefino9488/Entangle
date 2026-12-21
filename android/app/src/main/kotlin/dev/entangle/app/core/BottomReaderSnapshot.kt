package dev.entangle.app.core

import dev.entangle.app.domain.BottomReaderState

/**
 * Saved-state representation of the bottom reader.
 *
 * Stored as individual primitive keys instead of a raw Android `Bundle`, so the codec is pure and
 * unit-testable. Optional fields stay null so the caller can apply passage-derived defaults.
 */
internal data class BottomReaderSnapshot(
    val passageId: String,
    val sessionId: String? = null,
    val detent: String? = null,
    val page: Int? = null,
    val index: Int? = null,
) {
    fun encode(): Map<String, Any> =
        buildMap {
            put(KEY_PASSAGE, passageId)
            sessionId?.let { put(KEY_SESSION, it) }
            detent?.let { put(KEY_DETENT, it) }
            page?.let { put(KEY_PAGE, it) }
            index?.let { put(KEY_INDEX, it) }
        }

    companion object {
        const val KEY_PASSAGE = "bottomReader.passage"
        const val KEY_SESSION = "bottomReader.session"
        const val KEY_DETENT = "bottomReader.detent"
        const val KEY_PAGE = "bottomReader.page"
        const val KEY_INDEX = "bottomReader.index"
        val KEYS = listOf(KEY_PASSAGE, KEY_SESSION, KEY_DETENT, KEY_PAGE, KEY_INDEX)

        fun of(reader: BottomReaderState?): BottomReaderSnapshot? {
            val passage = reader?.openedPassage ?: return null
            return BottomReaderSnapshot(
                passageId = passage.id,
                sessionId = reader.sessionId,
                detent = reader.detent.name,
                page = reader.pdfPageIndex,
                index = reader.currentIndex,
            )
        }

        fun decode(values: Map<String, Any?>): BottomReaderSnapshot? {
            val passageId = values[KEY_PASSAGE] as? String ?: return null
            return BottomReaderSnapshot(
                passageId = passageId,
                sessionId = values[KEY_SESSION] as? String,
                detent = values[KEY_DETENT] as? String,
                page = values[KEY_PAGE] as? Int,
                index = values[KEY_INDEX] as? Int,
            )
        }
    }
}
