package dev.entangle.app.data

import android.content.res.AssetManager
import dev.entangle.app.domain.WordDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.zip.ZipInputStream

internal data class DictionaryLookupOutcome(
    val headword: String,
    val definitions: List<WordDefinition>,
    val detectedDomain: String,
    val provider: String,
    val onlineSource: Boolean,
    val fromCache: Boolean,
)

internal class WordDictionary(
    private val assets: AssetManager,
) {
    private val shardCache =
        object : LinkedHashMap<String, List<Entry>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Entry>>?): Boolean = size > 12
        }

    suspend fun lookup(term: String): Pair<String, List<WordDefinition>> {
        val outcome = lookupDetailed(term)
        return outcome.headword to outcome.definitions
    }

    suspend fun lookupDetailed(term: String): DictionaryLookupOutcome =
        withContext(Dispatchers.IO) {
            val key = term.lowercase(Locale.ROOT).replace('’', '\'').trim('\'')
            val prefix = key.take(2)
            val fromCache = synchronized(shardCache) { shardCache.containsKey(prefix) }
            val entries = shard(key)
            val exact = entries.filter { it.headword == key }
            val literal = exact.definitions()
            if (literal.isNotEmpty()) {
                return@withContext DictionaryLookupOutcome(
                    headword = term,
                    definitions = literal,
                    detectedDomain = inferDomain(literal),
                    provider = "wordnet31_offline",
                    onlineSource = false,
                    fromCache = fromCache,
                )
            }
            val variants = exact.filter { it.part == "=" }.flatMap { it.values }
            val corrected =
                variants.firstOrNull()
                    ?: entries
                        .asSequence()
                        .filter { it.part != "=" && oneEditApart(key, it.headword) }
                        .map { it.headword }
                        .distinct()
                        .take(2)
                        .toList()
                        .singleOrNull()
                    ?: return@withContext DictionaryLookupOutcome(
                        headword = term,
                        definitions = emptyList(),
                        detectedDomain = "general",
                        provider = "wordnet31_offline",
                        onlineSource = false,
                        fromCache = fromCache,
                    )
            val correctedEntries = if (corrected.take(2) == key.take(2)) entries else shard(corrected)
            val resolved = correctedEntries.filter { it.headword == corrected }.definitions()
            DictionaryLookupOutcome(
                headword = corrected,
                definitions = resolved,
                detectedDomain = inferDomain(resolved),
                provider = "wordnet31_offline",
                onlineSource = false,
                fromCache = fromCache,
            )
        }

    private fun inferDomain(definitions: List<WordDefinition>): String {
        val joined = definitions.joinToString(" ") { it.meaning.lowercase(Locale.ROOT) }
        return when {
            listOf("anatomy", "nerve", "artery", "muscle", "disease", "medical", "cell").any { it in joined } -> "medical"
            listOf("statute", "law", "court", "legal", "contract", "jurisdiction").any { it in joined } -> "legal"
            listOf("algorithm", "compute", "circuit", "software", "equation", "physics").any { it in joined } -> "stem"
            else -> "general"
        }
    }

    private fun shard(term: String): List<Entry> {
        val prefix = term.take(2)
        if (prefix.isBlank()) return emptyList()
        synchronized(shardCache) {
            shardCache[prefix]?.let { return it }
        }
        val parsed =
            ZipInputStream(assets.open("dictionary/wordnet31.zip")).use { archive ->
                while (true) {
                    val file = archive.nextEntry ?: break
                    if (file.name == prefix) {
                        return@use archive
                            .bufferedReader()
                            .lineSequence()
                            .mapNotNull { line ->
                                val fields = line.split('\t')
                                if (fields.size >= 3) Entry(fields[0], fields[1], fields.drop(2)) else null
                            }.toList()
                    }
                }
                emptyList()
            }
        synchronized(shardCache) {
            shardCache[prefix] = parsed
        }
        return parsed
    }

    private data class Entry(
        val headword: String,
        val part: String,
        val values: List<String>,
    )

    private fun List<Entry>.definitions(): List<WordDefinition> =
        flatMap { entry ->
            val type =
                when (entry.part) {
                    "n" -> "noun"
                    "v" -> "verb"
                    "a" -> "adjective"
                    "r" -> "adverb"
                    else -> return@flatMap emptyList()
                }
            entry.values.take(3).map {
                WordDefinition(it, type, "Princeton WordNet 3.1", "https://wordnet.princeton.edu/")
            }
        }.distinct().take(5)
}

/** Offer a spelling suggestion only when a single nearby headword matches. */
internal fun oneEditApart(
    first: String,
    second: String,
): Boolean {
    if (first.length < 5 || kotlin.math.abs(first.length - second.length) > 1 || first == second) return false
    val shorter = if (first.length <= second.length) first else second
    val longer = if (first.length <= second.length) second else first
    val mismatch = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: shorter.length
    if (shorter.length != longer.length) return shorter.substring(mismatch) == longer.substring(mismatch + 1)
    return shorter.substring(mismatch + 1) == longer.substring(mismatch + 1) ||
        (
            mismatch + 1 < shorter.length &&
                shorter[mismatch] == longer[mismatch + 1] &&
                shorter[mismatch + 1] == longer[mismatch] &&
                shorter.substring(mismatch + 2) == longer.substring(mismatch + 2)
        )
}
