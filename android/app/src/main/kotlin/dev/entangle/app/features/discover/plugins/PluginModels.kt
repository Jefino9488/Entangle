package dev.entangle.app.features.discover.plugins

internal enum class PluginKind(
    val wireValue: String,
    val label: String,
) {
    NOVEL("novel", "Novel"),
    MANGA("manga", "Manga"),
    ;

    companion object {
        fun fromWire(value: String?): PluginKind =
            if (value.equals("manga", ignoreCase = true) || value.equals("comic", ignoreCase = true)) {
                MANGA
            } else {
                NOVEL
            }
    }
}

internal data class PluginRepo(
    val url: String,
    val name: String,
    val addedAt: Long,
    val lastSyncedAt: Long = 0L,
)

internal data class RemotePluginListing(
    val id: String,
    val name: String,
    val version: String,
    val site: String,
    val lang: String,
    val scriptUrl: String,
    val iconUrl: String? = null,
    val kind: PluginKind = PluginKind.NOVEL,
    val repoUrl: String = "",
    val nsfw: Boolean = false,
)

internal data class InstalledPlugin(
    val id: String,
    val name: String,
    val version: String,
    val site: String,
    val lang: String,
    val kind: PluginKind = PluginKind.NOVEL,
    val iconUrl: String? = null,
    val repoUrl: String? = null,
    val scriptUrl: String? = null,
    val enabled: Boolean = true,
    val installedAt: Long = 0L,
    val latestAvailableVersion: String? = null,
    val isLocalImport: Boolean = false,
) {
    val hasUpdate: Boolean
        get() = latestAvailableVersion != null && comparePluginVersions(latestAvailableVersion, version) > 0
}

internal enum class PluginFilterType {
    TEXT_INPUT,
    PICKER,
    CHECKBOX_GROUP,
    SWITCH,
    EXCLUDABLE_CHECKBOX_GROUP,
}

internal data class PluginFilterOption(
    val label: String,
    val value: String,
)

internal data class PluginFilterDefinition(
    val key: String,
    val label: String,
    val type: PluginFilterType,
    val defaultValue: Any? = null,
    val options: List<PluginFilterOption> = emptyList(),
)

internal sealed class PluginFilterSelection {
    data class Text(
        val value: String,
    ) : PluginFilterSelection()

    data class Picker(
        val value: String,
    ) : PluginFilterSelection()

    data class Switch(
        val value: Boolean,
    ) : PluginFilterSelection()

    data class CheckboxGroup(
        val included: List<String> = emptyList(),
        val excluded: List<String> = emptyList(),
    ) : PluginFilterSelection()
}

internal data class PluginDescriptor(
    val id: String,
    val name: String,
    val version: String,
    val site: String,
    val lang: String,
    val kind: PluginKind,
    val iconUrl: String? = null,
    val filters: List<PluginFilterDefinition> = emptyList(),
)

internal data class PluginBookItem(
    val name: String,
    val path: String,
    val cover: String? = null,
)

internal data class PluginChapterItem(
    val name: String,
    val path: String,
    val releaseTime: String = "",
    val chapterNumber: String = "",
)

internal data class PluginNovelDetails(
    val path: String,
    val name: String,
    val cover: String? = null,
    val author: String = "",
    val genres: List<String> = emptyList(),
    val summary: String = "",
    val status: String = "",
    val chapters: List<PluginChapterItem> = emptyList(),
)

internal class PluginChallengeException(
    val siteUrl: String,
    val statusCode: Int,
    message: String,
) : Exception(message)

internal fun comparePluginVersions(
    candidate: String,
    current: String,
): Int {
    val a =
        candidate
            .trim()
            .removePrefix("v")
            .split(Regex("[.-]"))
            .map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    val b =
        current
            .trim()
            .removePrefix("v")
            .split(Regex("[.-]"))
            .map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    val count = maxOf(a.size, b.size)
    for (i in 0 until count) {
        val av = a.getOrElse(i) { 0 }
        val bv = b.getOrElse(i) { 0 }
        if (av != bv) return av.compareTo(bv)
    }
    return candidate.trim().compareTo(current.trim())
}
