package dev.entangle.app.ui

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.entangle.app.R
import dev.entangle.app.domain.ReadingSettings

/**
 * Typed reader themes.
 *
 * Persisted ids stay stable for backward compatibility, while the dark/warm/paper/swatch
 * capabilities live here instead of being re-derived from string comparisons in each reader.
 */
enum class ReaderTheme(
    val id: String,
    @param:StringRes val labelRes: Int,
    private val prefersDark: Boolean,
    val sepia: Boolean = false,
    val crispWhite: Boolean = false,
    val amoled: Boolean = false,
) {
    PAPER("paper", R.string.reader_theme_paper, prefersDark = false),
    SEPIA("sepia", R.string.reader_theme_sepia, prefersDark = false, sepia = true),
    WHITE("white", R.string.reader_theme_light, prefersDark = false, crispWhite = true),
    NIGHT("night", R.string.reader_theme_night, prefersDark = true),
    AMOLED("amoled", R.string.reader_theme_amoled, prefersDark = true, amoled = true),
    SYSTEM("system", R.string.reader_theme_auto, prefersDark = false),
    ;

    fun isDark(systemInDarkTheme: Boolean): Boolean = if (this == SYSTEM) systemInDarkTheme else prefersDark

    val warmPaper: Boolean get() = this == PAPER || this == SEPIA

    @Composable
    fun swatchColor(): Color =
        when (this) {
            PAPER -> Color(0xFFFBF9F6)
            SEPIA -> Color(0xFFEDD8BA)
            WHITE -> Color.White
            NIGHT -> Color(0xFF1A1B19)
            AMOLED -> Color.Black
            SYSTEM -> MaterialTheme.colorScheme.surfaceVariant
        }

    companion object {
        fun fromId(id: String?): ReaderTheme = entries.firstOrNull { it.id == id } ?: PAPER
    }
}

internal val ReadingSettings.readerTheme: ReaderTheme get() = ReaderTheme.fromId(theme)
