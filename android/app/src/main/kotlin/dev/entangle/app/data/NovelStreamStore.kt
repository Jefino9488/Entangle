package dev.entangle.app.data

import android.content.Context

/** Persists streaming-reader position, read chapters, and bookmarks per web novel, independent of the library DB. */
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
        val readIds = readChapterIds(key).toMutableSet()
        if (chapterId.isNotBlank()) readIds += chapterId
        preferences
            .edit()
            .putInt("idx:$key", chapterIndex)
            .putString("ch:$key", chapterId)
            .putInt("scroll:$key", scrollY)
            .putStringSet("read:$key", readIds)
            .apply()
    }

    fun readChapterIds(key: String): Set<String> = preferences.getStringSet("read:$key", emptySet())?.toSet() ?: emptySet()

    fun markChaptersRead(
        key: String,
        chapterIds: Collection<String>,
        read: Boolean,
    ) {
        val updated = readChapterIds(key).toMutableSet()
        if (read) updated.addAll(chapterIds) else updated.removeAll(chapterIds.toSet())
        preferences.edit().putStringSet("read:$key", updated).apply()
    }

    fun isBookmarked(key: String): Boolean = preferences.getBoolean("bm:$key", false)

    fun setBookmarked(
        key: String,
        bookmarked: Boolean,
    ) {
        preferences.edit().putBoolean("bm:$key", bookmarked).apply()
    }

    fun clear(key: String) {
        preferences
            .edit()
            .remove("idx:$key")
            .remove("ch:$key")
            .remove("scroll:$key")
            .remove("read:$key")
            .remove("bm:$key")
            .apply()
    }
}
