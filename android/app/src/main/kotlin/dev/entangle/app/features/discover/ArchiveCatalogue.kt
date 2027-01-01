package dev.entangle.app.features.discover

import android.net.Uri
import androidx.core.net.toUri
import java.net.URI

internal val zLibraryMirrors = listOf("z-library.sk", "1lib.sk")

internal fun nextZLibraryMirror(
    currentHost: String,
    exhaustedHosts: Set<String>,
): String? {
    val tried = exhaustedHosts.map { it.lowercase() }.toSet() + currentHost.lowercase()
    return zLibraryMirrors.firstOrNull { candidate -> !tried.contains(candidate.lowercase()) }
}

internal enum class ArchiveCatalogue(
    val label: String,
    val host: String,
    val usesWebBrowser: Boolean = false,
    /** Signed-in account page for browser-based providers. */
    val accountPath: String? = null,
) {
    InternetArchive("Internet Archive", "archive.org"),
    OpenLibrary("Open Library", "openlibrary.org"),
    Gutenberg("Project Gutenberg", "www.gutenberg.org"),
    Arxiv("arXiv Papers", "export.arxiv.org"),
    ZLibrary("Z-Library", "z-library.sk", usesWebBrowser = true, accountPath = "/my"),
    ;

    fun owns(uri: Uri): Boolean {
        if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1, 443)) return false
        val cleanHost = uri.host?.removePrefix("www.")?.lowercase() ?: return false
        val normalizedHost = host.removePrefix("www.").lowercase()
        if (cleanHost == normalizedHost) return true
        if (this == ZLibrary) {
            return zLibraryMirrors.any { mirror -> cleanHost == mirror || cleanHost.endsWith(".$mirror") }
        }
        return false
    }
}

internal enum class CatalogueLanguage(
    val label: String,
    val iso2: String,
    val iso3: String,
) {
    Any("All languages", "", ""),
    English("English", "en", "eng"),
    French("French", "fr", "fre"),
    Spanish("Spanish", "es", "spa"),
    German("German", "de", "ger"),
    Hindi("Hindi", "hi", "hin"),
}

internal data class CatalogueRequest(
    val provider: ArchiveCatalogue,
    val query: String = "",
    val language: CatalogueLanguage = CatalogueLanguage.Any,
    val subject: String = "",
    val page: Int = 1,
    val hostOverride: String? = null,
) {
    fun effectiveHost(): String = hostOverride?.trim()?.takeIf { it.isNotEmpty() } ?: provider.host

    fun siteUri(): Uri {
        val terms = query.trim()
        val base = Uri.Builder().scheme("https").authority(effectiveHost())
        when (provider) {
            ArchiveCatalogue.InternetArchive -> base.appendPath("search").appendQueryParameter("query", archiveQuery())
            ArchiveCatalogue.ZLibrary -> {
                if (subject.isNotEmpty()) base.appendPath("category").appendPath(zSubjects.getValue(subject))
                if (terms.isNotEmpty() || language != CatalogueLanguage.Any || subject.isNotEmpty()) {
                    base.appendPath("s").appendPath(terms)
                } else {
                    base.appendPath("")
                }
                if (language != CatalogueLanguage.Any) base.appendQueryParameter("languages[]", language.label.lowercase())
            }
            ArchiveCatalogue.Gutenberg -> {
                base.appendPath("ebooks").appendPath("search").appendPath("")
                if (terms.isNotEmpty()) base.appendQueryParameter("query", terms)
            }
            ArchiveCatalogue.OpenLibrary -> {
                base.appendPath("search")
                if (terms.isNotEmpty()) base.appendQueryParameter("q", terms) else base.appendQueryParameter("q", "subject:fiction")
            }
            ArchiveCatalogue.Arxiv -> {
                base.authority("arxiv.org").appendPath("search")
                if (terms.isNotEmpty()) base.appendQueryParameter("query", terms)
            }
        }
        if (page > 1 && provider in setOf(ArchiveCatalogue.InternetArchive, ArchiveCatalogue.ZLibrary)) {
            base.appendQueryParameter("page", page.toString())
        }
        return base.build()
    }

    fun archiveQuery(): String {
        val clauses = mutableListOf("mediatype:texts", "(collection:gutenberg OR collection:standardebooks)")
        query.split(Regex("""\s+""")).filter(String::isNotBlank).forEach {
            clauses += "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }
        if (language != CatalogueLanguage.Any) clauses += "language:" + language.iso3
        if (subject.isNotEmpty()) clauses += "subject:\"$subject\""
        return clauses.joinToString(" AND ")
    }
}

internal val zSubjects = mapOf("Fiction" to "14", "Medicine" to "24", "Science" to "33", "History" to "17", "Poetry" to "28")

internal fun directFileUri(input: String): Uri? {
    val url = runCatching { URI(input.trim()) }.getOrNull() ?: return null
    if (!url.scheme.equals("https", true) || url.host.isNullOrBlank() || url.rawUserInfo != null) return null
    val uri = url.toASCIIString().toUri().normalizeScheme()
    val host =
        url.host
            .lowercase()
            .removePrefix("www.")
            .removeSuffix(".")
    val first = uri.pathSegments.firstOrNull().orEmpty()
    if ((zLibraryMirrors.any { host == it || host.endsWith(".$it") }) && first in setOf("", "book", "s", "users")) return null
    return uri
}

internal fun usableFilename(input: String): Boolean =
    input.isNotBlank() &&
        input == input.trim() &&
        !input.startsWith('.') &&
        input.substringAfterLast('.', "").let { suffix -> suffix.isNotEmpty() && suffix.all(Char::isLetterOrDigit) } &&
        input.toByteArray().size <= 255 &&
        input.none { it.isISOControl() || it in "/\\:*?\"<>|" }
