package dev.entangle.app.data

import android.content.Context
import dev.entangle.app.domain.BookFolder
import dev.entangle.app.domain.ReadingSettings

class ReadingPreferences(
    context: Context,
) {
    private val preferences = context.getSharedPreferences("reading", Context.MODE_PRIVATE)

    fun read() =
        ReadingSettings(
            theme = preferences.getString("theme", "paper") ?: "paper",
            fontSize = preferences.getFloat("fontSize", 18f).coerceIn(14f, 28f),
            lineSpacing = preferences.getFloat("lineSpacing", 1.6f).coerceIn(1.2f, 2f),
            serif = preferences.getBoolean("serif", true),
            keepScreenOn = preferences.getBoolean("keepScreenOn", true),
            originalPdf = preferences.getBoolean("originalPdf", true),
            showConnections = preferences.getBoolean("showConnections", true),
            pageFold = preferences.getBoolean("pageFold", true),
            otherBooksOnly = preferences.getBoolean("otherBooksOnly", true),
            onboardingCompleted = preferences.getBoolean("onboardingCompleted", false),
            activeDomainId = preferences.getString("activeDomainId", "general") ?: "general",
            aiOptInEnabled = preferences.getBoolean("aiOptInEnabled", false),
            hapticsEnabled = preferences.getBoolean("hapticsEnabled", true),
            semanticRetrievalMode = preferences.getString("semanticRetrievalMode", "FP32_EXACT") ?: "FP32_EXACT",
            justifyText = preferences.getBoolean("justifyText", true),
            pdfNightInvert = preferences.getBoolean("pdfNightInvert", true),
            onlineCatalogLookup = preferences.getBoolean("onlineCatalogLookup", true),
            epubScrollMode = preferences.getString("epubScrollMode", "horizontal") ?: "horizontal",
            fontFace = preferences.getString("fontFace", "merriweather") ?: "merriweather",
            fontWeight = preferences.getInt("fontWeight", 400).coerceIn(300, 600),
            textAlign = preferences.getString("textAlign", "original") ?: "original",
            twoPageLandscape = preferences.getBoolean("twoPageLandscape", true),
            pageMargins = preferences.getString("pageMargins", "standard") ?: "standard",
            ttsEnginePreference = preferences.getString("ttsEnginePreference", "auto") ?: "auto",
            ttsPhononVoiceId = preferences.getString("ttsPhononVoiceId", "freya") ?: "freya",
            ttsKokoroVoiceId = preferences.getString("ttsKokoroVoiceId", "af_heart") ?: "af_heart",
            ttsNarrationProfile = preferences.getString("ttsNarrationProfile", "natural") ?: "natural",
            ttsSpeed = preferences.getFloat("ttsSpeed", 1.0f).coerceIn(0.75f, 2.0f),
            ttsAllowKokoroCpuAdvanced = preferences.getBoolean("ttsAllowKokoroCpuAdvanced", false),
        )

    fun save(settings: ReadingSettings) {
        preferences
            .edit()
            .putString("theme", settings.theme)
            .putFloat("fontSize", settings.fontSize)
            .putFloat("lineSpacing", settings.lineSpacing)
            .putBoolean("serif", settings.serif)
            .putBoolean("keepScreenOn", settings.keepScreenOn)
            .putBoolean("originalPdf", settings.originalPdf)
            .putBoolean("showConnections", settings.showConnections)
            .putBoolean("pageFold", settings.pageFold)
            .putBoolean("otherBooksOnly", settings.otherBooksOnly)
            .putBoolean("onboardingCompleted", settings.onboardingCompleted)
            .putString("activeDomainId", settings.activeDomainId)
            .putBoolean("aiOptInEnabled", settings.aiOptInEnabled)
            .putBoolean("hapticsEnabled", settings.hapticsEnabled)
            .putString("semanticRetrievalMode", settings.semanticRetrievalMode)
            .putBoolean("justifyText", settings.justifyText)
            .putBoolean("pdfNightInvert", settings.pdfNightInvert)
            .putBoolean("onlineCatalogLookup", settings.onlineCatalogLookup)
            .putString("epubScrollMode", settings.epubScrollMode)
            .putString("fontFace", settings.fontFace)
            .putInt("fontWeight", settings.fontWeight.coerceIn(300, 600))
            .putString("textAlign", settings.textAlign)
            .putBoolean("twoPageLandscape", settings.twoPageLandscape)
            .putString("pageMargins", settings.pageMargins)
            .putString("ttsEnginePreference", settings.ttsEnginePreference)
            .putString("ttsPhononVoiceId", settings.ttsPhononVoiceId)
            .putString("ttsKokoroVoiceId", settings.ttsKokoroVoiceId)
            .putString("ttsNarrationProfile", settings.ttsNarrationProfile)
            .putFloat("ttsSpeed", settings.ttsSpeed.coerceIn(0.75f, 2.0f))
            .putBoolean("ttsAllowKokoroCpuAdvanced", settings.ttsAllowKokoroCpuAdvanced)
            .apply()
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
        preferences.edit().putStringSet("bookFolders", next).apply()
    }

    fun removeFolder(uri: String) {
        val next =
            preferences
                .getStringSet("bookFolders", emptySet())
                .orEmpty()
                .filterNot { it.startsWith("$uri\t") || it == uri }
                .toSet()
        preferences.edit().putStringSet("bookFolders", next).apply()
    }

    fun importedSourceKeys(): Set<String> = preferences.getStringSet("importedSourceKeys", emptySet()).orEmpty()

    fun markSourceImported(key: String) {
        val next = importedSourceKeys().toMutableSet()
        next.add(key)
        preferences.edit().putStringSet("importedSourceKeys", next).apply()
    }
}
