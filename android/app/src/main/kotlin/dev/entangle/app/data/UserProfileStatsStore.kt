package dev.entangle.app.data

import android.content.Context
import dev.entangle.app.domain.BookReadingStat
import dev.entangle.app.domain.ReadingStatsSummary
import dev.entangle.app.domain.UserProfile
import dev.entangle.app.telemetry.SharedPrefsTelemetryStorage
import dev.entangle.app.telemetry.TelemetryJson
import dev.entangle.app.telemetry.TelemetryPrefsStorage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Local-only reader profile and personal reading analytics store.
 * Keeps user display names strictly on-device while generating a non-PII, globally unique
 * [UserProfile.profileId] (`<sanitized_handle>_<install_hex4>`).
 */
class UserProfileStatsStore(
    private val storage: TelemetryPrefsStorage,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val todayProvider: () -> LocalDate = { LocalDate.now(ZoneId.systemDefault()) },
) {
    private val lock = Any()

    fun profile(installId: String): UserProfile =
        synchronized(lock) {
            val cleanName = storage.getString(KEY_DISPLAY_NAME, "").orEmpty().trim()
            val storedId = storage.getString(KEY_PROFILE_ID, null)?.trim().orEmpty()
            val resolvedId = storedId.ifEmpty { generateProfileId(cleanName, installId) }
            if (storedId != resolvedId) {
                storage.putString(KEY_PROFILE_ID, resolvedId)
            }
            val goal =
                storage
                    .getString(KEY_DAILY_GOAL_MIN, DEFAULT_DAILY_GOAL_MINUTES.toString())
                    ?.toIntOrNull()
                    ?.coerceIn(MIN_GOAL_MINUTES, MAX_GOAL_MINUTES)
                    ?: DEFAULT_DAILY_GOAL_MINUTES
            UserProfile(
                displayName = cleanName,
                profileId = resolvedId,
                installId = installId,
                dailyGoalMinutes = goal,
                createdAtIso = storage.getString(KEY_CREATED_AT, null),
            )
        }

    fun saveProfile(
        displayName: String,
        dailyGoalMinutes: Int,
        installId: String,
    ): UserProfile =
        synchronized(lock) {
            val cleanName = sanitizeDisplayName(displayName)
            val profileId = generateProfileId(cleanName, installId)
            val clampedGoal = dailyGoalMinutes.coerceIn(MIN_GOAL_MINUTES, MAX_GOAL_MINUTES)
            val createdAt = storage.getString(KEY_CREATED_AT, null) ?: Instant.ofEpochMilli(nowMs()).toString()
            storage.putString(KEY_DISPLAY_NAME, cleanName)
            storage.putString(KEY_PROFILE_ID, profileId)
            storage.putString(KEY_DAILY_GOAL_MIN, clampedGoal.toString())
            storage.putString(KEY_CREATED_AT, createdAt)
            UserProfile(
                displayName = cleanName,
                profileId = profileId,
                installId = installId,
                dailyGoalMinutes = clampedGoal,
                createdAtIso = createdAt,
            )
        }

    fun recordReadingDuration(
        documentId: String?,
        documentTitle: String?,
        deltaMs: Long,
    ): ReadingStatsSummary =
        synchronized(lock) {
            val bounded = deltaMs.coerceIn(0L, MAX_SINGLE_TICK_MS)
            if (bounded <= 0L) return buildSummaryLocked(emptyMap())
            val state = loadStateLocked()
            val today = todayProvider()
            val todayKey = today.toString()
            val currentTotal = state.totalReadingMs + bounded
            val dailyMap = state.dailyReadingMs.toMutableMap()
            dailyMap[todayKey] = (dailyMap[todayKey] ?: 0L) + bounded
            pruneOldDaysLocked(dailyMap, today)

            val books = state.books.toMutableMap()
            if (!documentId.isNullOrBlank()) {
                val existing = books[documentId] ?: BookReadingStat(documentId, documentTitle?.trim().orEmpty().ifBlank { "Untitled book" })
                books[documentId] =
                    existing.copy(
                        title = documentTitle?.trim().orEmpty().ifBlank { existing.title },
                        readingMs = existing.readingMs + bounded,
                        lastReadAtIso = Instant.ofEpochMilli(nowMs()).toString(),
                    )
            }

            val currentStreak = computeCurrentStreak(dailyMap, today)
            val longestStreak = maxOf(state.longestStreakDays, currentStreak)
            val updated =
                state.copy(
                    totalReadingMs = currentTotal,
                    longestStreakDays = longestStreak,
                    dailyReadingMs = dailyMap,
                    books = books,
                )
            persistStateLocked(updated)
            return buildSummaryLocked(updated, emptyMap(), today)
        }

    fun recordBookOpened(
        documentId: String,
        documentTitle: String,
    ) = synchronized(lock) {
        val state = loadStateLocked()
        val books = state.books.toMutableMap()
        val existing = books[documentId] ?: BookReadingStat(documentId, documentTitle.ifBlank { "Untitled book" })
        books[documentId] =
            existing.copy(
                title = documentTitle.ifBlank { existing.title },
                lastReadAtIso = Instant.ofEpochMilli(nowMs()).toString(),
            )
        val updated =
            state.copy(
                sessionsCount = state.sessionsCount + 1,
                books = books,
            )
        persistStateLocked(updated)
    }

    fun recordPageTurned(
        documentId: String,
        documentTitle: String,
    ) = synchronized(lock) {
        val state = loadStateLocked()
        val books = state.books.toMutableMap()
        val existing = books[documentId] ?: BookReadingStat(documentId, documentTitle.ifBlank { "Untitled book" })
        books[documentId] =
            existing.copy(
                title = documentTitle.ifBlank { existing.title },
                pagesVisited = existing.pagesVisited + 1,
                lastReadAtIso = Instant.ofEpochMilli(nowMs()).toString(),
            )
        val updated =
            state.copy(
                pagesTurned = state.pagesTurned + 1,
                books = books,
            )
        persistStateLocked(updated)
    }

    fun recordConnectionExplored(
        documentId: String?,
        documentTitle: String?,
    ) = synchronized(lock) {
        val state = loadStateLocked()
        val books = state.books.toMutableMap()
        if (!documentId.isNullOrBlank()) {
            val existing = books[documentId] ?: BookReadingStat(documentId, documentTitle.orEmpty().ifBlank { "Untitled book" })
            books[documentId] =
                existing.copy(
                    title = documentTitle.orEmpty().ifBlank { existing.title },
                    connectionsExplored = existing.connectionsExplored + 1,
                )
        }
        persistStateLocked(state.copy(connectionsExplored = state.connectionsExplored + 1, books = books))
    }

    fun recordFeedbackSubmitted() =
        synchronized(lock) {
            val state = loadStateLocked()
            persistStateLocked(state.copy(feedbackSubmitted = state.feedbackSubmitted + 1))
        }

    fun recordDictionaryLookup(
        documentId: String?,
        documentTitle: String?,
    ) = synchronized(lock) {
        val state = loadStateLocked()
        val books = state.books.toMutableMap()
        if (!documentId.isNullOrBlank()) {
            val existing = books[documentId] ?: BookReadingStat(documentId, documentTitle.orEmpty().ifBlank { "Untitled book" })
            books[documentId] =
                existing.copy(
                    title = documentTitle.orEmpty().ifBlank { existing.title },
                    lookupsCount = existing.lookupsCount + 1,
                )
        }
        persistStateLocked(state.copy(dictionaryLookups = state.dictionaryLookups + 1, books = books))
    }

    fun summary(liveTitlesById: Map<String, String> = emptyMap()): ReadingStatsSummary =
        synchronized(lock) {
            buildSummaryLocked(liveTitlesById)
        }

    fun resetStats(): ReadingStatsSummary =
        synchronized(lock) {
            persistStateLocked(PersistedStats())
            buildSummaryLocked(emptyMap())
        }

    private fun buildSummaryLocked(liveTitlesById: Map<String, String>): ReadingStatsSummary =
        buildSummaryLocked(loadStateLocked(), liveTitlesById, todayProvider())

    private fun buildSummaryLocked(
        state: PersistedStats,
        liveTitlesById: Map<String, String>,
        today: LocalDate,
    ): ReadingStatsSummary {
        val goal =
            storage
                .getString(KEY_DAILY_GOAL_MIN, DEFAULT_DAILY_GOAL_MINUTES.toString())
                ?.toIntOrNull()
                ?.coerceIn(MIN_GOAL_MINUTES, MAX_GOAL_MINUTES)
                ?: DEFAULT_DAILY_GOAL_MINUTES
        val todayMs = state.dailyReadingMs[today.toString()] ?: 0L
        var weekMs = 0L
        val last7Days = ArrayList<Pair<String, Long>>(7)
        val locale = Locale.getDefault()
        for (offset in 6L downTo 0L) {
            val day = today.minusDays(offset)
            val ms = state.dailyReadingMs[day.toString()] ?: 0L
            weekMs += ms
            val label = day.dayOfWeek.getDisplayName(TextStyle.SHORT, locale).take(3)
            last7Days.add(label to ms)
        }
        val currentStreak = computeCurrentStreak(state.dailyReadingMs, today)
        val topBooks =
            state.books.values
                .map { stat ->
                    val resolvedTitle = liveTitlesById[stat.documentId]?.takeIf { it.isNotBlank() } ?: stat.title
                    stat.copy(title = resolvedTitle)
                }.sortedByDescending { it.readingMs }
                .take(8)
        return ReadingStatsSummary(
            totalReadingMs = state.totalReadingMs,
            todayReadingMs = todayMs,
            thisWeekReadingMs = weekMs,
            dailyGoalMinutes = goal,
            currentStreakDays = currentStreak,
            longestStreakDays = maxOf(state.longestStreakDays, currentStreak),
            sessionsCount = state.sessionsCount,
            pagesTurned = state.pagesTurned,
            booksOpenedCount = state.books.size,
            connectionsExplored = state.connectionsExplored,
            feedbackSubmitted = state.feedbackSubmitted,
            dictionaryLookups = state.dictionaryLookups,
            topBooks = topBooks,
            last7DaysMs = last7Days,
        )
    }

    private fun computeCurrentStreak(
        dailyReadingMs: Map<String, Long>,
        today: LocalDate,
    ): Int {
        var cursor = if ((dailyReadingMs[today.toString()] ?: 0L) > 0L) today else today.minusDays(1L)
        var streak = 0
        while ((dailyReadingMs[cursor.toString()] ?: 0L) > 0L && streak < 365) {
            streak += 1
            cursor = cursor.minusDays(1L)
        }
        return streak
    }

    private fun pruneOldDaysLocked(
        dailyReadingMs: MutableMap<String, Long>,
        today: LocalDate,
    ) {
        val cutoff = today.minusDays(90L)
        val iterator = dailyReadingMs.entries.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next().key
            val date = runCatching { LocalDate.parse(key) }.getOrNull()
            if (date == null || date.isBefore(cutoff)) {
                iterator.remove()
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadStateLocked(): PersistedStats {
        val raw = storage.getString(KEY_STATS_JSON, null)?.trim().orEmpty()
        if (raw.isEmpty()) return PersistedStats()
        val obj = TelemetryJson.parseObject(raw) ?: return PersistedStats()
        val daily =
            ((obj["dailyReadingMs"] as? Map<String, Any?>) ?: emptyMap())
                .mapNotNull { (k, v) -> (v as? Number)?.toLong()?.let { k to it } }
                .toMap()
        val books = LinkedHashMap<String, BookReadingStat>()
        val rawBooks = (obj["books"] as? Map<String, Any?>) ?: emptyMap()
        for ((docId, rawStat) in rawBooks) {
            val map = rawStat as? Map<String, Any?> ?: continue
            books[docId] =
                BookReadingStat(
                    documentId = docId,
                    title = (map["title"] as? String).orEmpty().ifBlank { "Untitled book" },
                    readingMs = (map["readingMs"] as? Number)?.toLong() ?: 0L,
                    pagesVisited = (map["pagesVisited"] as? Number)?.toInt() ?: 0,
                    connectionsExplored = (map["connectionsExplored"] as? Number)?.toInt() ?: 0,
                    lookupsCount = (map["lookupsCount"] as? Number)?.toInt() ?: 0,
                    lastReadAtIso = map["lastReadAtIso"] as? String,
                )
        }
        return PersistedStats(
            totalReadingMs = (obj["totalReadingMs"] as? Number)?.toLong() ?: 0L,
            longestStreakDays = (obj["longestStreakDays"] as? Number)?.toInt() ?: 0,
            sessionsCount = (obj["sessionsCount"] as? Number)?.toInt() ?: 0,
            pagesTurned = (obj["pagesTurned"] as? Number)?.toInt() ?: 0,
            connectionsExplored = (obj["connectionsExplored"] as? Number)?.toInt() ?: 0,
            feedbackSubmitted = (obj["feedbackSubmitted"] as? Number)?.toInt() ?: 0,
            dictionaryLookups = (obj["dictionaryLookups"] as? Number)?.toInt() ?: 0,
            dailyReadingMs = daily,
            books = books,
        )
    }

    private fun persistStateLocked(state: PersistedStats) {
        val bookMap = LinkedHashMap<String, Any?>()
        for ((docId, stat) in state.books) {
            bookMap[docId] =
                linkedMapOf(
                    "title" to stat.title,
                    "readingMs" to stat.readingMs,
                    "pagesVisited" to stat.pagesVisited,
                    "connectionsExplored" to stat.connectionsExplored,
                    "lookupsCount" to stat.lookupsCount,
                    "lastReadAtIso" to stat.lastReadAtIso,
                )
        }
        val encoded =
            TelemetryJson.encode(
                linkedMapOf(
                    "totalReadingMs" to state.totalReadingMs,
                    "longestStreakDays" to state.longestStreakDays,
                    "sessionsCount" to state.sessionsCount,
                    "pagesTurned" to state.pagesTurned,
                    "connectionsExplored" to state.connectionsExplored,
                    "feedbackSubmitted" to state.feedbackSubmitted,
                    "dictionaryLookups" to state.dictionaryLookups,
                    "dailyReadingMs" to state.dailyReadingMs,
                    "books" to bookMap,
                ),
            )
        storage.putString(KEY_STATS_JSON, encoded)
    }

    private data class PersistedStats(
        val totalReadingMs: Long = 0L,
        val longestStreakDays: Int = 0,
        val sessionsCount: Int = 0,
        val pagesTurned: Int = 0,
        val connectionsExplored: Int = 0,
        val feedbackSubmitted: Int = 0,
        val dictionaryLookups: Int = 0,
        val dailyReadingMs: Map<String, Long> = emptyMap(),
        val books: Map<String, BookReadingStat> = emptyMap(),
    )

    companion object {
        private const val PREFS_NAME = "entangle_profile_stats"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_PROFILE_ID = "profile_id"
        private const val KEY_DAILY_GOAL_MIN = "daily_goal_minutes"
        private const val KEY_CREATED_AT = "created_at_iso"
        private const val KEY_STATS_JSON = "reading_stats_json"

        const val DEFAULT_DAILY_GOAL_MINUTES: Int = 30
        const val MIN_GOAL_MINUTES: Int = 5
        const val MAX_GOAL_MINUTES: Int = 360
        private const val MAX_SINGLE_TICK_MS: Long = 10L * 60L * 1000L

        fun create(context: Context): UserProfileStatsStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return UserProfileStatsStore(SharedPrefsTelemetryStorage(prefs))
        }

        fun sanitizeDisplayName(raw: String): String =
            raw
                .trim()
                .replace(Regex("\\s+"), " ")
                .take(40)

        /**
         * Derives a unique, non-PII handle+UUID profile identifier (`<handle>_<4hex>`).
         * Strips email domains if entered, keeps lowercase ASCII `[a-z0-9_-]`,
         * and pairs with the installation UUID prefix so duplicate names never collide.
         */
        fun generateProfileId(
            displayName: String,
            installId: String,
        ): String {
            val withoutDomain = displayName.trim().substringBefore('@')
            val handle =
                withoutDomain
                    .lowercase()
                    .replace(Regex("[^a-z0-9_-]+"), "_")
                    .trim('_', '-')
                    .take(16)
                    .ifBlank { "reader" }
            val hexSuffix =
                installId
                    .lowercase()
                    .filter { it in '0'..'9' || it in 'a'..'f' }
                    .take(4)
                    .padEnd(4, '0')
            return "${handle}_$hexSuffix"
        }

        fun formatReadingDuration(ms: Long): String {
            val clamped = ms.coerceAtLeast(0L)
            val totalMinutes = (clamped / 60_000L).toInt()
            if (clamped in 1L..59_999L) return "<1m"
            if (totalMinutes < 60) return "${totalMinutes}m"
            val hours = clamped.toDouble() / 3_600_000.0
            return if (hours >= 10.0) {
                "${"%.0f".format(hours)} hrs"
            } else {
                "${"%.1f".format(hours)} hrs"
            }
        }
    }
}
