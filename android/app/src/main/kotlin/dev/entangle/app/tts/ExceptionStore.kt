package dev.entangle.app.tts

import android.content.Context
import java.io.InputStream
import java.util.Locale

internal enum class ExceptionScope {
    ALL,
    PHONON,
    KOKORO,
    ;

    fun matches(engineKind: SpeechEngineKind): Boolean =
        when (this) {
            ALL -> true
            PHONON -> engineKind == SpeechEngineKind.PHONON_31M
            KOKORO -> engineKind == SpeechEngineKind.KOKORO_82M
        }

    companion object {
        fun parse(raw: String): ExceptionScope =
            when (raw.trim().lowercase(Locale.US)) {
                "phonon" -> PHONON
                "kokoro" -> KOKORO
                else -> ALL
            }
    }
}

internal data class ExceptionOverride(
    val term: String,
    val spokenText: String,
    val scope: ExceptionScope,
    val ipaOverride: String? = null,
)

/**
 * Compact verified override store backed by `assets/tts/pronunciation_en.tsv`.
 * Stores only empirically verified mispronunciations and technical acronyms rather than
 * maintaining broad pronunciation dictionaries.
 */
internal class ExceptionStore(
    initialEntries: Map<String, ExceptionOverride> = emptyMap(),
) {
    private val entries = LinkedHashMap(initialEntries)

    fun lookup(
        term: String,
        engineKind: SpeechEngineKind,
    ): ExceptionOverride? {
        val entry = entries[term.lowercase(Locale.US)] ?: return null
        return entry.takeIf { it.scope.matches(engineKind) }
    }

    fun size(): Int = entries.size

    companion object {
        fun fromStream(input: InputStream): ExceptionStore {
            val map = linkedMapOf<String, ExceptionOverride>()
            input.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { rawLine ->
                    val line = rawLine.trim()
                    if (line.isEmpty() || line.startsWith("#")) return@forEach
                    val parts = line.split('\t')
                    if (parts.size < 2) return@forEach
                    val term = parts[0].trim().lowercase(Locale.US)
                    val spoken = parts[1].trim()
                    val scope = ExceptionScope.parse(parts.getOrElse(2) { "all" })
                    val ipa = parts.getOrNull(3)?.trim()?.ifEmpty { null }
                    if (term.isNotEmpty() && spoken.isNotEmpty()) {
                        map[term] = ExceptionOverride(term, spoken, scope, ipa)
                    }
                }
            }
            return ExceptionStore(map)
        }

        fun fromAssets(context: Context): ExceptionStore =
            runCatching {
                context.assets.open("tts/pronunciation_en.tsv").use(::fromStream)
            }.getOrElse { ExceptionStore(emptyMap()) }
    }
}
