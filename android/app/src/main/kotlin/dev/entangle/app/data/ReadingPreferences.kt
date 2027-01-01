package dev.entangle.app.data

import android.content.Context
import androidx.core.content.edit
import dev.entangle.app.domain.BookFolder
import dev.entangle.app.domain.ReadingSettings

class ReadingPreferences(
    context: Context,
) {
    private val preferences = context.getSharedPreferences("reading", Context.MODE_PRIVATE)

    fun read(): ReadingSettings {
        val defaults = ReadingSettings()
        return ReadingSettings(
            theme = preferences.getString("theme", defaults.theme) ?: defaults.theme,
            fontSize = preferences.getFloat("fontSize", defaults.fontSize),
            lineSpacing = preferences.getFloat("lineSpacing", defaults.lineSpacing),
            serif = preferences.getBoolean("serif", defaults.serif),
            keepScreenOn = preferences.getBoolean("keepScreenOn", defaults.keepScreenOn),
            originalPdf = preferences.getBoolean("originalPdf", defaults.originalPdf),
            showConnections = preferences.getBoolean("showConnections", defaults.showConnections),
            pageFold = preferences.getBoolean("pageFold", defaults.pageFold),
            otherBooksOnly = preferences.getBoolean("otherBooksOnly", defaults.otherBooksOnly),
            onboardingCompleted = preferences.getBoolean("onboardingCompleted", defaults.onboardingCompleted),
            activeDomainId = preferences.getString("activeDomainId", defaults.activeDomainId) ?: defaults.activeDomainId,
            aiOptInEnabled = preferences.getBoolean("aiOptInEnabled", defaults.aiOptInEnabled),
            hapticsEnabled = preferences.getBoolean("hapticsEnabled", defaults.hapticsEnabled),
            semanticRetrievalMode =
                preferences.getString("semanticRetrievalMode", defaults.semanticRetrievalMode)
                    ?: defaults.semanticRetrievalMode,
            justifyText = preferences.getBoolean("justifyText", defaults.justifyText),
            pdfNightInvert = preferences.getBoolean("pdfNightInvert", defaults.pdfNightInvert),
            onlineCatalogLookup = preferences.getBoolean("onlineCatalogLookup", defaults.onlineCatalogLookup),
            epubScrollMode = preferences.getString("epubScrollMode", defaults.epubScrollMode) ?: defaults.epubScrollMode,
            fontFace = preferences.getString("fontFace", defaults.fontFace) ?: defaults.fontFace,
            fontWeight = preferences.getInt("fontWeight", defaults.fontWeight),
            textAlign = preferences.getString("textAlign", defaults.textAlign) ?: defaults.textAlign,
            twoPageLandscape = preferences.getBoolean("twoPageLandscape", defaults.twoPageLandscape),
            pageMargins = preferences.getString("pageMargins", defaults.pageMargins) ?: defaults.pageMargins,
            ttsEnginePreference =
                preferences.getString("ttsEnginePreference", defaults.ttsEnginePreference)
                    ?: defaults.ttsEnginePreference,
            ttsPhononVoiceId =
                preferences.getString("ttsPhononVoiceId", defaults.ttsPhononVoiceId) ?: defaults.ttsPhononVoiceId,
            ttsKokoroVoiceId =
                preferences.getString("ttsKokoroVoiceId", defaults.ttsKokoroVoiceId) ?: defaults.ttsKokoroVoiceId,
            ttsNarrationProfile =
                preferences.getString("ttsNarrationProfile", defaults.ttsNarrationProfile)
                    ?: defaults.ttsNarrationProfile,
            ttsSpeed = preferences.getFloat("ttsSpeed", defaults.ttsSpeed),
            ttsAllowKokoroCpuAdvanced =
                preferences.getBoolean("ttsAllowKokoroCpuAdvanced", defaults.ttsAllowKokoroCpuAdvanced),
            developerOptionsEnabled =
                preferences.getBoolean("developerOptionsEnabled", defaults.developerOptionsEnabled),
            libraryViewMode =
                preferences.getString("libraryViewMode", defaults.libraryViewMode) ?: defaults.libraryViewMode,
            yearlyBookGoal = preferences.getInt("yearlyBookGoal", defaults.yearlyBookGoal),
        ).normalized()
    }

    fun save(settings: ReadingSettings) {
        val normalized = settings.normalized()
        preferences.edit {
            putString("theme", normalized.theme)
            putFloat("fontSize", normalized.fontSize)
            putFloat("lineSpacing", normalized.lineSpacing)
            putBoolean("serif", normalized.serif)
            putBoolean("keepScreenOn", normalized.keepScreenOn)
            putBoolean("originalPdf", normalized.originalPdf)
            putBoolean("showConnections", normalized.showConnections)
            putBoolean("pageFold", normalized.pageFold)
            putBoolean("otherBooksOnly", normalized.otherBooksOnly)
            putBoolean("onboardingCompleted", normalized.onboardingCompleted)
            putString("activeDomainId", normalized.activeDomainId)
            putBoolean("aiOptInEnabled", normalized.aiOptInEnabled)
            putBoolean("hapticsEnabled", normalized.hapticsEnabled)
            putString("semanticRetrievalMode", normalized.semanticRetrievalMode)
            putBoolean("justifyText", normalized.justifyText)
            putBoolean("pdfNightInvert", normalized.pdfNightInvert)
            putBoolean("onlineCatalogLookup", normalized.onlineCatalogLookup)
            putString("epubScrollMode", normalized.epubScrollMode)
            putString("fontFace", normalized.fontFace)
            putInt("fontWeight", normalized.fontWeight)
            putString("textAlign", normalized.textAlign)
            putBoolean("twoPageLandscape", normalized.twoPageLandscape)
            putString("pageMargins", normalized.pageMargins)
            putString("ttsEnginePreference", normalized.ttsEnginePreference)
            putString("ttsPhononVoiceId", normalized.ttsPhononVoiceId)
            putString("ttsKokoroVoiceId", normalized.ttsKokoroVoiceId)
            putString("ttsNarrationProfile", normalized.ttsNarrationProfile)
            putFloat("ttsSpeed", normalized.ttsSpeed)
            putBoolean("ttsAllowKokoroCpuAdvanced", normalized.ttsAllowKokoroCpuAdvanced)
            putBoolean("developerOptionsEnabled", normalized.developerOptionsEnabled)
            putString("libraryViewMode", normalized.libraryViewMode)
            putInt("yearlyBookGoal", normalized.yearlyBookGoal)
        }
    }

    fun readFolders(): List<BookFolder> {
        val raw = preferences.getStringSet("bookFolders", emptySet()).orEmpty()
        return raw
            .mapNotNull { entry ->
                val parts = entry.split("\t", limit = 2)
                if (parts.first().isBlank()) null else BookFolder(parts[0], parts.getOrElse(1) { parts[0] })
            }.sortedBy { it.label.lowercase() }
    }

    fun addFolder(
        uri: String,
        label: String,
    ) {
        val next =
            preferences
                .getStringSet("bookFolders", emptySet())
                .orEmpty()
                .filterNot { it.startsWith("$uri\t") }
                .toMutableSet()
        next.add("$uri\t${label.ifBlank { uri }}")
        preferences.edit { putStringSet("bookFolders", next) }
    }

    fun removeFolder(uri: String) {
        val next =
            preferences
                .getStringSet("bookFolders", emptySet())
                .orEmpty()
                .filterNot { it.startsWith("$uri\t") || it == uri }
                .toSet()
        preferences.edit { putStringSet("bookFolders", next) }
    }

    fun importedSourceKeys(): Set<String> = preferences.getStringSet("importedSourceKeys", emptySet()).orEmpty()

    fun markSourceImported(key: String) {
        val next = importedSourceKeys().toMutableSet()
        next.add(key)
        preferences.edit { putStringSet("importedSourceKeys", next) }
    }
}
