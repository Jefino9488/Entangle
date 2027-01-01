package dev.entangle.app.data

import dev.entangle.app.ui.EntangleFormatting
import org.w3c.dom.Node
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

internal data class ExtractedBookMetadata(
    val title: String,
    val authors: List<String> = emptyList(),
    val subjects: List<String> = emptyList(),
    val isbn: String? = null,
)

internal object BookMetadataExtractor {
    private val isbnPattern = Regex("""\b(?:97[89][-\s]?)?(?:\d[-\s]?){9}[\dXx]\b""")
    private val parentheticalPattern = Regex("""\(([^)]{3,80})\)""")
    private val nonAuthorParentheticalWords =
        setOf(
            "a",
            "an",
            "and",
            "book",
            "complete",
            "edition",
            "for",
            "guide",
            "in",
            "novel",
            "of",
            "on",
            "or",
            "series",
            "the",
            "to",
            "vol",
            "volume",
            "with",
        )

    fun extractFromFile(
        file: File?,
        mediaType: String,
        fallbackTitle: String,
    ): ExtractedBookMetadata {
        val cleanedFallback = cleanSearchTitle(fallbackTitle)
        val fallbackIsbn = normalizeIsbn(fallbackTitle)
        if (file != null && file.isFile && mediaType == "application/epub+zip") {
            extractFromEpub(file)?.let { epubMeta ->
                val resolvedTitle =
                    epubMeta.title
                        .takeIf { it.isNotBlank() }
                        ?.let(::cleanSearchTitle)
                        ?: cleanedFallback
                return epubMeta.copy(
                    title = resolvedTitle,
                    isbn = epubMeta.isbn ?: fallbackIsbn,
                )
            }
        }
        return ExtractedBookMetadata(
            title = cleanedFallback,
            isbn = fallbackIsbn,
        )
    }

    internal fun extractFromEpub(epubFile: File): ExtractedBookMetadata? =
        runCatching {
            ZipFile(epubFile).use { zip ->
                val containerEntry = zip.getEntry("META-INF/container.xml") ?: return null
                val opfPath = zip.getInputStream(containerEntry).use(::parseContainerRootfile) ?: return null
                val opfEntry =
                    zip.getEntry(opfPath)
                        ?: zip.entries().asSequence().firstOrNull {
                            it.name.equals(opfPath, ignoreCase = true) || it.name.endsWith(".opf", ignoreCase = true)
                        }
                        ?: return null
                zip.getInputStream(opfEntry).use(::parseOpfMetadata)
            }
        }.getOrNull()

    internal fun parseContainerRootfile(input: InputStream): String? =
        runCatching {
            val doc = newSafeDocumentBuilder().parse(input)
            val nodes = doc.getElementsByTagName("*")
            for (i in 0 until nodes.length) {
                val item = nodes.item(i)
                if (localTagName(item) == "rootfile") {
                    val path =
                        item.attributes
                            ?.getNamedItem("full-path")
                            ?.nodeValue
                            ?.trim()
                    if (!path.isNullOrEmpty()) return path
                }
            }
            null
        }.getOrNull()

    internal fun parseOpfMetadata(input: InputStream): ExtractedBookMetadata? =
        runCatching {
            val doc = newSafeDocumentBuilder().parse(input)
            val nodes = doc.getElementsByTagName("*")
            var title: String? = null
            val authors = mutableListOf<String>()
            val subjects = mutableListOf<String>()
            var isbn: String? = null

            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                val local = localTagName(node).lowercase()
                val text = node.textContent?.trim().orEmpty()
                if (text.isBlank()) continue
                when (local) {
                    "title" -> if (title == null) title = text
                    "creator" -> if (text !in authors) authors += text
                    "subject" ->
                        text
                            .split(',', ';')
                            .map { it.trim() }
                            .filter { it.isNotBlank() && it !in subjects }
                            .forEach { subjects += it }
                    "identifier" -> {
                        if (isbn == null) {
                            val candidate = normalizeIsbn(text)
                            if (candidate != null) isbn = candidate
                        }
                    }
                }
            }
            ExtractedBookMetadata(
                title = title.orEmpty(),
                authors = authors,
                subjects = subjects,
                isbn = isbn,
            )
        }.getOrNull()

    internal fun cleanSearchTitle(raw: String): String {
        val base = EntangleFormatting.readableBookTitle(raw)
        var cleaned = base
        authorHintsFromTitle(base).forEach { author ->
            cleaned =
                cleaned.replace(
                    Regex("""\s*\(\s*${Regex.escape(author)}\s*\)""", RegexOption.IGNORE_CASE),
                    "",
                )
        }
        return cleaned
            .replace(
                Regex(
                    """\s*\([^)]*\b(?:z[\s-]?lib|z library|anna|libgen|pdfdrive|oceanofpdf|epub|pdf)\b[^)]*\)""",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            ).replace(Regex("""\s*\[[^\]]*]"""), "")
            .replace(isbnPattern, "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .ifBlank { base.ifBlank { raw.trim() } }
    }

    /**
     * Extracts likely author names embedded in filename parentheticals such as
     * `The Art of Being Alone (Renuka Gavrani) (z-library).pdf`.
     */
    internal fun authorHintsFromTitle(raw: String): List<String> =
        parentheticalPattern
            .findAll(raw.substringBeforeLast('.'))
            .mapNotNull { match -> authorFromParenthetical(match.groupValues[1]) }
            .distinctBy { it.lowercase() }
            .toList()

    private fun authorFromParenthetical(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.length !in 4..60 || trimmed.any(Char::isDigit)) return null
        val words = trimmed.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.size !in 2..4) return null
        if (words.any { it.lowercase() in nonAuthorParentheticalWords }) return null
        if (!words.all { word -> word.firstOrNull()?.isUpperCase() == true }) return null
        if (trimmed.any { it in ",;:/\\" }) return null
        return words.joinToString(" ")
    }

    internal fun normalizeIsbn(raw: String): String? {
        val candidates =
            isbnPattern
                .findAll(raw)
                .map { it.value }
                .toList()
                .ifEmpty { listOf(raw) }
        return candidates.firstNotNullOfOrNull { candidate ->
            val digits =
                candidate
                    .uppercase()
                    .filter { it.isDigit() || it == 'X' }
            when {
                digits.length == 13 && (digits.startsWith("978") || digits.startsWith("979")) && isValidIsbn13(digits) -> digits
                digits.length == 10 && isValidIsbn10(digits) -> digits
                else -> null
            }
        }
    }

    private fun isValidIsbn13(value: String): Boolean {
        val sum =
            value
                .take(12)
                .mapIndexed { index, digit ->
                    digit.digitToInt() * if (index % 2 == 0) 1 else 3
                }.sum()
        return value.last().digitToInt() == (10 - sum % 10) % 10
    }

    private fun isValidIsbn10(value: String): Boolean {
        if (!value.take(9).all(Char::isDigit)) return false
        val check = if (value.last() == 'X') 10 else value.last().digitToIntOrNull() ?: return false
        val sum =
            value
                .take(9)
                .mapIndexed { index, digit ->
                    (10 - index) * digit.digitToInt()
                }.sum()
        return (sum + check) % 11 == 0
    }

    private fun localTagName(node: Node): String {
        val raw = node.localName ?: node.nodeName
        return raw.substringAfter(':')
    }

    private fun newSafeDocumentBuilder() =
        DocumentBuilderFactory
            .newInstance()
            .apply {
                isNamespaceAware = true
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }.newDocumentBuilder()
}
