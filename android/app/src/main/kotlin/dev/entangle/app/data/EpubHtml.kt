package dev.entangle.app.data

import dev.entangle.app.features.discover.sanitizeNovelChapterBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal data class EpubChapter(
    val anchor: String,
    val title: String,
)

internal data class EpubRendition(
    val htmlPath: String,
    val chapters: List<EpubChapter>,
)

/**
 * Renders an EPUB as a clean, pre-sanitized HTML document + TOC sidecar.
 * Spine order and internal links are preserved, XHTML self-closing non-void
 * tags are expanded for HTML5, and local images resolve via relative
 * `epub-asset?path=...` URLs streamed directly from the EPUB archive (avoiding
 * multi-megabyte base64 bloat and Chromium's loadDataWithBaseURL size cap).
 */
internal object EpubHtml {
    private const val MAX_XHTML_BYTES = 64 * 1024 * 1024
    private const val CACHE_VERSION = "v5"

    private val NON_VOID_SELF_CLOSING_REGEX =
        Regex(
            """<(a|abbr|address|article|aside|b|bdi|bdo|blockquote|caption|cite|code|dd|del|details|dfn|div|dl|dt|em|figcaption|figure|footer|h[1-6]|header|i|ins|kbd|label|li|main|mark|nav|ol|p|pre|q|s|samp|section|small|span|strong|sub|summary|sup|table|tbody|td|tfoot|th|thead|title|tr|u|ul|var)(\b[^>]*?)\s*/>""",
            RegexOption.IGNORE_CASE,
        )

    private val IMG_TAG_REGEX =
        Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)

    private val SVG_IMAGE_TAG_REGEX =
        Regex("""<image\b[^>]*>""", RegexOption.IGNORE_CASE)

    private val ATTR_SRC_REGEX =
        Regex("""\bsrc\s*=\s*(["'])([^"']+)\1""", RegexOption.IGNORE_CASE)

    private val ATTR_XLINK_OR_HREF_REGEX =
        Regex("""\b(?:xlink:)?href\s*=\s*(["'])([^"']+)\1""", RegexOption.IGNORE_CASE)

    private val ATTR_HREF_REGEX =
        Regex("""\bhref\s*=\s*(["'])([^"']+)\1""", RegexOption.IGNORE_CASE)

    /** Generates (or reuses) the cached HTML rendition + chapters; null when conversion fails. */
    suspend fun generateRenditionIfNeeded(
        epubFile: File,
        cacheDir: File,
        cacheKey: String,
    ): EpubRendition? =
        withContext(Dispatchers.IO) {
            runCatching {
                val versionedKey = "${cacheKey}_$CACHE_VERSION"
                val dir = File(cacheDir, "epub_html").apply { mkdirs() }
                val out = File(dir, "$versionedKey.html")
                val tocFile = File(dir, "$versionedKey.toc.json")
                if (out.isFile && out.length() > 0 && tocFile.isFile) {
                    val cachedChapters = readTocSidecar(tocFile)
                    return@withContext EpubRendition(out.absolutePath, cachedChapters)
                }
                val rendition = convert(epubFile) ?: return@withContext null
                val tmpHtml = File(dir, "$versionedKey.html.tmp")
                tmpHtml.writeText(rendition.html, Charsets.UTF_8)
                if (!tmpHtml.renameTo(out)) {
                    out.writeText(rendition.html, Charsets.UTF_8)
                    tmpHtml.delete()
                }
                val tmpToc = File(dir, "$versionedKey.toc.tmp")
                writeTocSidecar(tmpToc, rendition.chapters)
                if (!tmpToc.renameTo(tocFile)) {
                    writeTocSidecar(tocFile, rendition.chapters)
                    tmpToc.delete()
                }
                EpubRendition(out.absolutePath, rendition.chapters)
            }.getOrNull()
        }

    /** Convenience wrapper returning just the cached HTML path. */
    suspend fun generateIfNeeded(
        epubFile: File,
        cacheDir: File,
        cacheKey: String,
    ): String? = generateRenditionIfNeeded(epubFile, cacheDir, cacheKey)?.htmlPath

    internal fun opfSpine(opfXml: String): Pair<Map<String, String>, List<String>> {
        val manifest = mutableMapOf<String, String>()
        Regex("""<(?:[\w.-]+:)?item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opfXml).forEach { tag ->
            val id = attr(tag.value, "id") ?: return@forEach
            val href = attr(tag.value, "href") ?: return@forEach
            manifest[id] = href
        }
        val spineIds =
            Regex("""<(?:[\w.-]+:)?itemref\b[^>]*>""", RegexOption.IGNORE_CASE)
                .findAll(opfXml)
                .mapNotNull { attr(it.value, "idref") }
                .toList()
        return manifest to spineIds
    }

    internal fun rootFilePath(containerXml: String): String? =
        Regex("""<(?:[\w.-]+:)?rootfile\b[^>]*>""", RegexOption.IGNORE_CASE)
            .find(containerXml)
            ?.let { attr(it.value, "full-path") }
            ?.let(::percentDecode)
            ?.trimStart('/')

    internal fun expandSelfClosingHtmlTags(html: String): String =
        NON_VOID_SELF_CLOSING_REGEX.replace(html) { match ->
            "<${match.groupValues[1]}${match.groupValues[2]}></${match.groupValues[1]}>"
        }

    internal fun extractNavChapters(
        navXml: String,
        navDir: String,
    ): Map<String, List<Pair<String, String>>> {
        val result = linkedMapOf<String, MutableList<Pair<String, String>>>()
        val tocSection =
            Regex(
                """<nav\b[^>]*epub:type\s*=\s*["'][^"']*\btoc\b[^"']*["'][^>]*>(.*?)</nav>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            ).find(navXml)
                ?.groupValues
                ?.get(1)
                ?: navXml
        Regex("""<a\b[^>]*\bhref\s*=\s*(["'])([^"']+)\1[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(tocSection)
            .forEach { m ->
                val rawHref = decodeEntities(m.groupValues[2]).trim()
                val label = cleanTagText(m.groupValues[3])
                if (label.isBlank() || rawHref.isBlank() || rawHref.startsWith("http")) return@forEach
                val filePart = rawHref.substringBefore('#')
                val frag = rawHref.substringAfter('#', "")
                val resolved = if (filePart.isNotEmpty()) resolveZipPath(navDir, filePart) else null
                if (resolved != null) {
                    result.getOrPut(resolved) { mutableListOf() }.add(frag to label)
                }
            }
        return result
    }

    internal fun extractNcxChapters(
        ncxXml: String,
        ncxDir: String,
    ): Map<String, List<Pair<String, String>>> {
        val result = linkedMapOf<String, MutableList<Pair<String, String>>>()
        val pointRegex =
            Regex(
                """<navLabel\b[^>]*>\s*<text\b[^>]*>(.*?)</text>\s*</navLabel>\s*<content\b[^>]*\bsrc\s*=\s*(["'])([^"']+)\2""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            )
        pointRegex.findAll(ncxXml).forEach { m ->
            val label = cleanTagText(m.groupValues[1])
            val rawSrc = decodeEntities(m.groupValues[3]).trim()
            if (label.isBlank() || rawSrc.isBlank()) return@forEach
            val filePart = rawSrc.substringBefore('#')
            val frag = rawSrc.substringAfter('#', "")
            val resolved = resolveZipPath(ncxDir, filePart) ?: return@forEach
            result.getOrPut(resolved) { mutableListOf() }.add(frag to label)
        }
        return result
    }

    private fun attr(
        tag: String,
        name: String,
    ): String? =
        Regex("""(?:^|\s)$name\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(tag)
            ?.groupValues
            ?.get(1)

    /** Resolves [href] relative to [baseDir] (zip-style paths), or null when it escapes the archive. */
    internal fun resolveZipPath(
        baseDir: String,
        href: String,
    ): String? {
        val cleanHref = href.substringBefore('#').substringBefore('?')
        val decoded = percentDecode(cleanHref)
        val parts = (baseDir + decoded).replace('\\', '/').split('/')
        val stack = mutableListOf<String>()
        for (part in parts) {
            when (part) {
                "", "." -> Unit
                ".." -> {
                    if (stack.isEmpty()) return null
                    stack.removeAt(stack.lastIndex)
                }
                else -> stack.add(part)
            }
        }
        return stack.joinToString("/")
    }

    internal fun percentDecode(input: String): String {
        if ('%' !in input) return input
        val bytes = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '%' && i + 2 < input.length) {
                val hex = input.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.write(hex)
                    i += 3
                    continue
                }
            }
            if (c.code < 128) {
                bytes.write(c.code)
            } else {
                bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            }
            i++
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    internal fun findZipEntry(
        zip: ZipFile,
        path: String,
    ): ZipEntry? {
        val trimmed = path.trimStart('/')
        zip.getEntry(trimmed)?.takeIf { !it.isDirectory }?.let { return it }
        zip.getEntry(path)?.takeIf { !it.isDirectory }?.let { return it }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val candidate = entries.nextElement()
            if (!candidate.isDirectory && candidate.name.trimStart('/').equals(trimmed, ignoreCase = true)) {
                return candidate
            }
        }
        return null
    }

    internal fun mimeTypeForAsset(path: String): String =
        when (path.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "bmp" -> "image/bmp"
            else -> "image/jpeg"
        }

    private data class ConvertedResult(
        val html: String,
        val chapters: List<EpubChapter>,
    )

    private fun convert(epub: File): ConvertedResult? {
        ZipFile(epub).use { zip ->
            val containerEntry = findZipEntry(zip, "META-INF/container.xml") ?: return null
            val containerXml = decodeXmlBytes(zip.getInputStream(containerEntry).readBytes())
            val opfPath = rootFilePath(containerXml) ?: return null
            val opfEntry = findZipEntry(zip, opfPath) ?: return null
            val opfXml = decodeXmlBytes(zip.getInputStream(opfEntry).readBytes())
            val (manifest, spineIds) = opfSpine(opfXml)
            if (spineIds.isEmpty()) return null
            val title =
                Regex(
                    """<(?:[\w.-]+:)?title[^>]*>(.*?)</(?:[\w.-]+:)?title>""",
                    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
                ).find(opfXml)
                    ?.groupValues
                    ?.get(1)
                    ?.let(::cleanTagText)
                    .orEmpty()
            if (hasEncryptedChapters(zip)) {
                val msg =
                    """
                    <!DOCTYPE html><html lang="en"><head><meta charset="utf-8"/>
                    <title>${escapeHtml(title.ifBlank { "DRM-Protected EPUB" })}</title></head>
                    <body><section class="entangle-chapter">
                    <h2>DRM-Protected EPUB</h2>
                    <p>This EPUB file is encrypted with Readium LCP or Adobe DRM and cannot be decrypted or read here. Try a DRM-free EPUB or PDF copy instead.</p>
                    </section></body></html>
                    """.trimIndent()
                return ConvertedResult(msg, emptyList())
            }
            val opfDir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

            // Locate cover image and TOC (EPUB 3 nav or EPUB 2 NCX) from manifest items.
            var navPath: String? = null
            var ncxPath: String? = null
            var coverPath: String? = null
            val metaCoverId =
                Regex("""<meta\b[^>]*\bname\s*=\s*["']cover["'][^>]*>""", RegexOption.IGNORE_CASE)
                    .find(opfXml)
                    ?.let { attr(it.value, "content") }
                    ?: Regex("""<meta\b[^>]*\bcontent\s*=\s*["']([^"']+)["'][^>]*\bname\s*=\s*["']cover["']""", RegexOption.IGNORE_CASE)
                        .find(opfXml)
                        ?.groupValues
                        ?.get(1)
            Regex("""<(?:[\w.-]+:)?item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opfXml).forEach { tag ->
                val id = attr(tag.value, "id").orEmpty()
                val href = attr(tag.value, "href").orEmpty()
                val props = attr(tag.value, "properties").orEmpty().lowercase()
                val mediaType = attr(tag.value, "media-type").orEmpty().lowercase()
                val resolved = resolveZipPath(opfDir, href) ?: return@forEach
                if ("nav" in props.split(' ') && navPath == null) navPath = resolved
                if (mediaType == "application/x-dtbncx+xml" && ncxPath == null) ncxPath = resolved
                if (("cover-image" in props.split(' ') || (metaCoverId != null && id == metaCoverId)) &&
                    mediaType.startsWith("image/") &&
                    coverPath == null
                ) {
                    coverPath = resolved
                }
            }

            val tocByFile: Map<String, List<Pair<String, String>>> =
                navPath
                    ?.let { path ->
                        findZipEntry(zip, path)?.let { entry ->
                            val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                            extractNavChapters(decodeXmlBytes(zip.getInputStream(entry).readBytes()), dir)
                        }
                    }?.takeIf { it.isNotEmpty() }
                    ?: ncxPath
                        ?.let { path ->
                            findZipEntry(zip, path)?.let { entry ->
                                val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                                extractNcxChapters(decodeXmlBytes(zip.getInputStream(entry).readBytes()), dir)
                            }
                        }.orEmpty()

            // Chapter anchor per spine file so internal cross-references keep working.
            val anchors = mutableMapOf<String, String>()
            spineIds.forEachIndexed { idx, id ->
                val href = manifest[id] ?: return@forEachIndexed
                val resolved = resolveZipPath(opfDir, href) ?: return@forEachIndexed
                anchors[resolved] = "ch-$idx"
            }

            var totalBytes = 0
            val body = StringBuilder()
            val chapters = mutableListOf<EpubChapter>()
            var firstChapterHasImage = false

            spineIds.forEachIndexed { idx, id ->
                val href = manifest[id] ?: return@forEachIndexed
                val resolved = resolveZipPath(opfDir, href) ?: return@forEachIndexed
                val entry = findZipEntry(zip, resolved) ?: return@forEachIndexed
                val raw = zip.getInputStream(entry).readBytes()
                totalBytes += raw.size
                if (totalBytes > MAX_XHTML_BYTES) return null

                var chapter = decodeXmlBytes(raw)
                val headTitle =
                    Regex("""<title\b[^>]*>(.*?)</title\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                        .find(chapter)
                        ?.groupValues
                        ?.get(1)
                        ?.let(::cleanTagText)
                        .orEmpty()
                chapter =
                    chapter
                        .replace(Regex("""^\s*<\?xml[^>]*\?>""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""<!DOCTYPE[^>]*(\[[^\]]*\])?>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
                        .replace(Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""</html\s*>""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""<head\b[^>]*>.*?</head\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
                        .replace(Regex("""<head\s*/>""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""<body\b[^>]*>""", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("""</body\s*>""", RegexOption.IGNORE_CASE), "")
                chapter = sanitizeNovelChapterBody(chapter)
                chapter = expandSelfClosingHtmlTags(chapter)
                if (isGarbledBinaryHtml(chapter)) {
                    chapter = "<p><em>[This section could not be decoded — it may be DRM-encrypted.]</em></p>"
                }

                val chapterDir = resolved.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                chapter =
                    IMG_TAG_REGEX.replace(chapter) { tagMatch ->
                        ATTR_SRC_REGEX.replace(tagMatch.value) { attrMatch ->
                            val quote = attrMatch.groupValues[1]
                            val src = decodeEntities(attrMatch.groupValues[2])
                            if (src.startsWith("data:") || src.startsWith("http:") || src.startsWith("https:")) {
                                return@replace attrMatch.value
                            }
                            val imgPath = resolveZipPath(chapterDir, src) ?: return@replace attrMatch.value
                            val assetEntry = findZipEntry(zip, imgPath) ?: return@replace attrMatch.value
                            "src=${quote}epub-asset?path=${URLEncoder.encode(assetEntry.name, "UTF-8")}$quote"
                        }
                    }
                chapter =
                    SVG_IMAGE_TAG_REGEX.replace(chapter) { tagMatch ->
                        ATTR_XLINK_OR_HREF_REGEX.replace(tagMatch.value) { attrMatch ->
                            val quote = attrMatch.groupValues[1]
                            val src = decodeEntities(attrMatch.groupValues[2])
                            if (src.startsWith("data:") || src.startsWith("http:") || src.startsWith("https:")) {
                                return@replace attrMatch.value
                            }
                            val imgPath = resolveZipPath(chapterDir, src) ?: return@replace attrMatch.value
                            val assetEntry = findZipEntry(zip, imgPath) ?: return@replace attrMatch.value
                            "href=${quote}epub-asset?path=${URLEncoder.encode(assetEntry.name, "UTF-8")}$quote"
                        }
                    }
                if (idx == 0 && (chapter.contains("<img", ignoreCase = true) || chapter.contains("<image", ignoreCase = true))) {
                    firstChapterHasImage = true
                }

                chapter =
                    ATTR_HREF_REGEX.replace(chapter) { match ->
                        val quote = match.groupValues[1]
                        val rawHref = decodeEntities(match.groupValues[2])
                        if (rawHref.startsWith("#") ||
                            rawHref.startsWith("http:") ||
                            rawHref.startsWith("https:") ||
                            rawHref.startsWith("mailto:")
                        ) {
                            return@replace match.value
                        }
                        val filePart = rawHref.substringBefore('#')
                        if (filePart.isEmpty()) return@replace match.value
                        val target = resolveZipPath(chapterDir, filePart) ?: return@replace match.value
                        val anchor = anchors[target] ?: return@replace match.value
                        val frag = rawHref.substringAfter('#', "")
                        if (frag.isBlank()) "href=$quote#$anchor$quote" else "href=$quote#$frag$quote"
                    }

                val anchor = "ch-$idx"
                val heading =
                    Regex("""<h[1-3]\b[^>]*>(.*?)</h[1-3]>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                        .find(chapter)
                        ?.groupValues
                        ?.get(1)
                        ?.let(::cleanTagText)
                        .orEmpty()
                val tocEntries = tocByFile[resolved]
                if (!tocEntries.isNullOrEmpty()) {
                    tocEntries.forEach { (frag, label) ->
                        val targetAnchor =
                            if (frag.isNotBlank() &&
                                (chapter.contains("id=\"$frag\"") || chapter.contains("id='$frag'"))
                            ) {
                                frag
                            } else {
                                anchor
                            }
                        chapters += EpubChapter(targetAnchor, label)
                    }
                } else {
                    val fallbackTitle =
                        heading.ifBlank {
                            headTitle.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }.orEmpty()
                        }
                    if (fallbackTitle.isNotBlank() || chapter.length > 80) {
                        chapters += EpubChapter(anchor, fallbackTitle.ifBlank { "Section ${idx + 1}" })
                    }
                }
                body.append("""<section id="$anchor" class="entangle-chapter">$chapter</section>""")
            }
            if (body.isEmpty()) return null
            val coverMarkup =
                if (!firstChapterHasImage && coverPath != null) {
                    findZipEntry(zip, coverPath!!)
                        ?.let { assetEntry ->
                            """<figure class="entangle-cover"><img src="epub-asset?path=${URLEncoder.encode(
                                assetEntry.name,
                                "UTF-8",
                            )}" alt="Cover"/></figure>"""
                        }.orEmpty()
                } else {
                    ""
                }
            val titleHeader =
                if (title.isNotBlank()) {
                    """<header class="entangle-book-header">$coverMarkup<h1 class="entangle-book-title">${escapeHtml(
                        title,
                    )}</h1></header>"""
                } else {
                    coverMarkup
                }
            val html =
                """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                <meta charset="utf-8"/>
                <meta name="viewport" content="width=device-width, initial-scale=1.0"/>
                <title>${escapeHtml(title.ifBlank { "EPUB Book" })}</title>
                </head>
                <body>
                $titleHeader
                $body
                </body>
                </html>
                """.trimIndent()
            return ConvertedResult(html, chapters)
        }
    }

    private fun hasEncryptedChapters(zip: ZipFile): Boolean {
        if (findZipEntry(zip, "META-INF/license.lcpl") != null || findZipEntry(zip, "META-INF/rights.xml") != null) {
            return true
        }
        val encEntry = findZipEntry(zip, "META-INF/encryption.xml") ?: return false
        val xml = runCatching { zip.getInputStream(encEntry).readBytes().decodeToString() }.getOrDefault("")
        val cipherRefs =
            Regex("""<CipherReference\b[^>]*URI\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .findAll(xml)
                .map { it.groupValues[1].lowercase() }
                .toList()
        if (cipherRefs.isEmpty()) return "xmlenc#" in xml
        return cipherRefs.any { uri ->
            !uri.endsWith(".ttf") && !uri.endsWith(".otf") && !uri.endsWith(".woff") && !uri.endsWith(".woff2")
        }
    }

    private fun isGarbledBinaryHtml(html: String): Boolean {
        val text = cleanTagText(html)
        if (text.length < 40) return false
        val bad = text.count { it == '\uFFFD' || (it.isISOControl() && it != '\n' && it != '\r' && it != '\t') }
        return bad * 6 > text.length
    }

    private fun decodeXmlBytes(bytes: ByteArray): String {
        val preview = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1)
        val encodingName =
            Regex("""encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(preview)
                ?.groupValues
                ?.get(1)
        val explicit = encodingName?.let { runCatching { Charset.forName(it) }.getOrNull() }
        if (explicit != null) {
            return String(bytes, explicit).removePrefix("\uFEFF")
        }
        val utf8Decoder =
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return runCatching {
            utf8Decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrElse {
            String(bytes, Charset.forName("windows-1252"))
        }.removePrefix("\uFEFF")
    }

    private fun cleanTagText(rawHtml: String): String =
        decodeEntities(rawHtml.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun decodeEntities(input: String): String {
        if ('&' !in input) return input
        return Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z]+);""").replace(input) { match ->
            val token = match.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) ->
                    token.drop(2).toIntOrNull(16)?.let { code -> String(Character.toChars(code)) } ?: match.value
                token.startsWith("#") ->
                    token.drop(1).toIntOrNull()?.let { code -> String(Character.toChars(code)) } ?: match.value
                else ->
                    when (token) {
                        "amp" -> "&"
                        "lt" -> "<"
                        "gt" -> ">"
                        "quot" -> "\""
                        "apos" -> "'"
                        "nbsp" -> " "
                        "ndash" -> "–"
                        "mdash" -> "—"
                        "lsquo" -> "‘"
                        "rsquo" -> "’"
                        "ldquo" -> "“"
                        "rdquo" -> "”"
                        "hellip" -> "…"
                        else -> match.value
                    }
            }
        }
    }

    private fun escapeHtml(input: String): String =
        input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private fun writeTocSidecar(
        file: File,
        chapters: List<EpubChapter>,
    ) {
        val text =
            chapters.joinToString("\n") { ch ->
                val a =
                    ch.anchor
                        .replace('\t', ' ')
                        .replace('\n', ' ')
                        .trim()
                val t =
                    ch.title
                        .replace('\t', ' ')
                        .replace('\n', ' ')
                        .trim()
                "$a\t$t"
            }
        file.writeText(text, Charsets.UTF_8)
    }

    private fun readTocSidecar(file: File): List<EpubChapter> {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return lines.mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab <= 0) return@mapNotNull null
            val anchor = line.substring(0, tab).trim()
            val title = line.substring(tab + 1).trim()
            if (anchor.isNotEmpty() && title.isNotEmpty()) EpubChapter(anchor, title) else null
        }
    }
}
