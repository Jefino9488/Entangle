package dev.entangle.app.telemetry

import java.security.MessageDigest

/**
 * Deterministic pseudonymization and strict pre-submission redaction layer.
 * Ensures secrets, OAuth credentials, PII, filenames, filesystem paths,
 * raw queries, and copyrighted/private book passages are scrubbed BEFORE leaving Entangle.
 */
object TelemetryRedactor {
    private const val REDACTED = "[REDACTED]"
    private const val MAX_STRING_LEN = 240

    private val forbiddenKeys: Set<String> =
        setOf(
            "text",
            "passage_text",
            "source_text",
            "target_text",
            "excerpt",
            "excerpt_quote",
            "quote",
            "snippet",
            "context",
            "paragraph",
            "sentence",
            "query",
            "raw_query",
            "search_query",
            "dictionary_query",
            "headword",
            "definition",
            "definitions",
            "title",
            "document_title",
            "source_document_title",
            "target_document_title",
            "book_title",
            "file_name",
            "filename",
            "drive_file_name",
            "local_path",
            "file_path",
            "path",
            "uri",
            "url",
            "email",
            "user_email",
            "account",
            "account_name",
            "google_account",
            "display_name",
            "name",
            "advertising_id",
            "ad_id",
            "aaid",
            "access_token",
            "refresh_token",
            "id_token",
            "auth_code",
            "authorization_code",
            "authorization",
            "bearer",
            "token",
            "secret",
            "client_secret",
            "password",
            "cookie",
            "set_cookie",
            "raw_citation",
            "cited_title",
            "cited_authors",
        )

    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val oauthBearerRegex = Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+")
    private val googleTokenRegex = Regex("(ya29\\.[A-Za-z0-9_-]+|1//[A-Za-z0-9_-]+|AIza[0-9A-Za-z_-]{10,}|GOCSPX-[A-Za-z0-9_-]+)")
    private val unixPathRegex = Regex("(?:file://|content://|/(?:data|storage|sdcard|home|Users|mnt|var|tmp)/)[^\\s,\"']+")
    private val windowsPathRegex = Regex("[A-Za-z]:\\\\[^\\s,\"']+")

    fun documentRef(documentId: String?): String {
        val trimmed = documentId?.trim().orEmpty()
        if (trimmed.isEmpty()) return "doc_unknown"
        return "doc_${sha256Hex16("entangle:doc:v1:$trimmed")}"
    }

    fun passageRef(passageId: String?): String {
        val trimmed = passageId?.trim().orEmpty()
        if (trimmed.isEmpty()) return "psg_unknown"
        return "psg_${sha256Hex16("entangle:psg:v1:$trimmed")}"
    }

    fun driveFileRef(driveFileId: String?): String {
        val trimmed = driveFileId?.trim().orEmpty()
        if (trimmed.isEmpty()) return "drv_unknown"
        return "drv_${sha256Hex16("entangle:drv:v1:$trimmed")}"
    }

    fun connectionId(
        sourcePassageId: String,
        targetPassageId: String,
        channel: String,
        relationshipType: String? = null,
    ): String {
        val relPart = relationshipType?.trim().orEmpty()
        val payload = "entangle:conn:v1:$sourcePassageId|$targetPassageId|$channel|$relPart"
        return "conn_${sha256Hex16(payload)}"
    }

    fun statementId(
        connectionId: String,
        assertionIds: List<String>,
        relationshipType: String,
        rank: Int,
    ): String {
        val sortedEvidence =
            assertionIds
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .joinToString(",")
        val basis = if (sortedEvidence.isNotEmpty()) sortedEvidence else "$relationshipType#$rank"
        return "stmt_${sha256Hex16("entangle:stmt:v1:$connectionId|$basis")}"
    }

    /**
     * Pseudonymous dictionary term identifier and coarse safe lexical bucket (never raw word text).
     */
    fun dictionaryTermRef(term: String): String {
        val normalized = term.trim().lowercase()
        if (normalized.isEmpty()) return "term_empty"
        return "term_${sha256Hex16("entangle:term:v1:$normalized")}"
    }

    fun normalizeTermCategory(term: String): String {
        val trimmed = term.trim()
        if (trimmed.isEmpty()) return "empty"
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val phraseKind = if (words.size > 1) "multi_word" else "single_word"
        val scriptKind =
            when {
                trimmed.all { it.isLetter() || it == '-' || it == ' ' } -> "alphabetic"
                trimmed.any { it.isDigit() } -> "alphanumeric"
                else -> "mixed_symbol"
            }
        val lengthBucket =
            when {
                trimmed.length <= 4 -> "short"
                trimmed.length <= 10 -> "medium"
                else -> "long"
            }
        return "${phraseKind}_${scriptKind}_$lengthBucket"
    }

    fun sanitizeTesterAlias(
        raw: String?,
        fallback: String = "tester_01",
    ): String {
        val cleaned =
            raw
                ?.trim()
                ?.lowercase()
                ?.replace(Regex("[^a-z0-9_-]"), "_")
                ?.trim('_')
                ?.take(32)
                .orEmpty()
        if (cleaned.isEmpty()) return fallback
        if (emailRegex.containsMatchIn(cleaned)) return fallback
        return cleaned
    }

    fun sanitizeCategoryLabel(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "Uncategorized"
        if (looksSensitiveString(trimmed)) return REDACTED
        return trimmed.take(64)
    }

    fun redactProperties(input: Map<String, Any?>): Map<String, Any> {
        val out = LinkedHashMap<String, Any>(input.size)
        for ((rawKey, rawValue) in input) {
            if (rawValue == null) continue
            val key = rawKey.trim()
            if (key.isEmpty()) continue
            if (isForbiddenKey(key)) continue
            val sanitized = sanitizeValue(rawValue)
            if (sanitized != null) {
                out[key] = sanitized
            }
        }
        return out
    }

    fun redactLogAttributes(input: Map<String, Any?>): Map<String, String> =
        redactProperties(input).mapValues { (_, value) ->
            redactString(value.toString())
        }

    fun redactString(raw: String): String {
        var result = raw.replace(oauthBearerRegex, "Bearer $REDACTED")
        result = result.replace(googleTokenRegex, REDACTED)
        result = result.replace(emailRegex, REDACTED)
        result = result.replace(unixPathRegex, REDACTED)
        result = result.replace(windowsPathRegex, REDACTED)
        return if (result.length > MAX_STRING_LEN) {
            result.take(MAX_STRING_LEN) + "..."
        } else {
            result
        }
    }

    private fun isForbiddenKey(key: String): Boolean {
        val lower = key.lowercase()
        if (lower in forbiddenKeys) return true
        return lower.endsWith("_text") ||
            lower.endsWith("_excerpt") ||
            lower.endsWith("_token") ||
            lower.endsWith("_secret") ||
            lower.endsWith("_path") ||
            lower.endsWith("_email") ||
            lower.contains("password") ||
            lower.contains("authorization") ||
            lower.contains("credential") ||
            (lower.endsWith("_title") && !lower.contains("status")) ||
            (lower.endsWith("_filename"))
    }

    private fun looksSensitiveString(value: String): Boolean =
        emailRegex.containsMatchIn(value) ||
            oauthBearerRegex.containsMatchIn(value) ||
            googleTokenRegex.containsMatchIn(value) ||
            unixPathRegex.containsMatchIn(value) ||
            windowsPathRegex.containsMatchIn(value)

    private fun sanitizeValue(value: Any): Any? =
        when (value) {
            is String -> redactString(value)
            is Number ->
                when (value) {
                    is Double -> if (value.isFinite()) value else 0.0
                    is Float -> if (value.isFinite()) value else 0.0f
                    else -> value
                }
            is Boolean -> value
            is Map<*, *> -> {
                val nested = LinkedHashMap<String, Any>()
                for ((k, v) in value) {
                    val ks = k?.toString()?.trim().orEmpty()
                    if (ks.isEmpty() || isForbiddenKey(ks) || v == null) continue
                    val sv = sanitizeValue(v)
                    if (sv != null) nested[ks] = sv
                }
                nested
            }
            is Iterable<*> -> value.mapNotNull { item -> item?.let(::sanitizeValue) }
            else -> redactString(value.toString())
        }

    fun sha256Hex16(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(16)
        for (i in 0 until 8) {
            val byteVal = digest[i].toInt() and 0xFF
            sb.append(HEX_CHARS[byteVal ushr 4])
            sb.append(HEX_CHARS[byteVal and 0x0F])
        }
        return sb.toString()
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}
