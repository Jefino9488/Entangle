package dev.entangle.app.data

import android.content.Context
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
            otherBooksOnly = preferences.getBoolean("otherBooksOnly", false),
            onboardingCompleted = preferences.getBoolean("onboardingCompleted", false),
            activeDomainId = preferences.getString("activeDomainId", "general") ?: "general",
            aiOptInEnabled = preferences.getBoolean("aiOptInEnabled", false),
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
            .apply()
    }
}
