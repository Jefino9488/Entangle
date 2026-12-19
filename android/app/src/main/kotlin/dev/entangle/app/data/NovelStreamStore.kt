package dev.entangle.app.data

import android.content.Context

/** Persists streaming-reader position per web novel, independent of the library DB. */
class NovelStreamStore(
    context: Context,
) {
    private val preferences = context.getSharedPreferences("novel_stream", Context.MODE_PRIVATE)

    data class Progress(
        val chapterIndex: Int,
        val chapterId: String,
        val scrollY: Int,
    )

    fun load(key: String): Progress? {
        val indexKey = "idx:$key"
        if (!preferences.contains(indexKey)) return null
        return Progress(
            chapterIndex = preferences.getInt(indexKey, 0),
            chapterId = preferences.getString("ch:$key", "").orEmpty(),
            scrollY = preferences.getInt("scroll:$key", 0),
        )
    }

    fun save(
        key: String,
        chapterIndex: Int,
        chapterId: String,
        scrollY: Int,
    ) {
        preferences
            .edit()
            .putInt("idx:$key", chapterIndex)
            .putString("ch:$key", chapterId)
            .putInt("scroll:$key", scrollY)
            .apply()
    }

    fun clear(key: String) {
        preferences
            .edit()
            .remove("idx:$key")
            .remove("ch:$key")
            .remove("scroll:$key")
            .apply()
    }
}
