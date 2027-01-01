package dev.entangle.app.data

import android.content.Context
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.OpenRouterModel
import dev.entangle.app.domain.SourcePassage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class OpenRouterResponse(
    val body: String,
    val etag: String? = null,
    val notModified: Boolean = false,
)

interface OpenRouterTransport {
    suspend fun request(
        path: String,
        body: JSONObject? = null,
        apiKey: String? = null,
    ): String

    /** Conditional GET used by the model catalog; test transports default to an unconditional request. */
    suspend fun requestConditional(
        path: String,
        etag: String?,
    ): OpenRouterResponse = OpenRouterResponse(request(path))
}

/** Only the official HTTPS endpoint receives credentials; redirects and response logging are disabled. */
class OpenRouterHttpTransport : OpenRouterTransport {
    override suspend fun request(
        path: String,
        body: JSONObject?,
        apiKey: String?,
    ): String = execute(path, body, apiKey, etag = null).body

    override suspend fun requestConditional(
        path: String,
        etag: String?,
    ): OpenRouterResponse = execute(path, body = null, apiKey = null, etag = etag)

    private suspend fun execute(
        path: String,
        body: JSONObject?,
        apiKey: String?,
        etag: String?,
    ): OpenRouterResponse =
        suspendCancellableCoroutine { continuation ->
            require(path == "key" || path == "chat/completions" || path.startsWith("models?"))
            val connection = URL("https://openrouter.ai/api/v1/$path").openConnection() as HttpsURLConnection
            continuation.invokeOnCancellation {
                // Closing a socket must not block the caller's cancellation or the UI deadline.
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { connection.disconnect() })
            }
            Dispatchers.IO.dispatch(
                EmptyCoroutineContext,
                Runnable {
                    if (!continuation.isActive) return@Runnable
                    try {
                        connection.instanceFollowRedirects = false
                        connection.connectTimeout = 6_000
                        connection.readTimeout = if (path == "chat/completions") 16_000 else 12_000
                        connection.setRequestProperty("Accept", "application/json")
                        connection.setRequestProperty("X-OpenRouter-Title", "Entangle")
                        if (apiKey != null) connection.setRequestProperty("Authorization", "Bearer $apiKey")
                        if (etag != null) connection.setRequestProperty("If-None-Match", etag)
                        if (body != null) {
                            connection.requestMethod = "POST"
                            connection.doOutput = true
                            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                        }
                        val status = connection.responseCode
                        if (status == HttpsURLConnection.HTTP_NOT_MODIFIED) {
                            if (continuation.isActive) {
                                continuation.resume(OpenRouterResponse(body = "", etag = etag, notModified = true))
                            }
                            return@Runnable
                        }
                        if (status !in 200..299) {
                            throw ReviewRequestException(
                                when (status) {
                                    401, 403 ->
                                        if (apiKey !=
                                            null
                                        ) {
                                            "Check your personal access key in Settings."
                                        } else {
                                            "AI helper access was denied."
                                        }
                                    402 -> "Check your account credit or choose a free helper."
                                    404 -> "This model has no available route. Choose another in Settings."
                                    429 -> "The AI helper is busy. Try again shortly."
                                    400 -> "The model rejected this review. Choose another in Settings."
                                    else -> "The AI helper returned HTTP $status."
                                },
                            )
                        }
                        val bytes =
                            connection.inputStream.use { input ->
                                val output = java.io.ByteArrayOutputStream()
                                val buffer = ByteArray(16 * 1024)
                                while (continuation.isActive) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    require(
                                        output.size() + count <= MAX_RESPONSE_BYTES,
                                    ) { "The AI helper response exceeded its size limit." }
                                    output.write(buffer, 0, count)
                                }
                                output.toByteArray()
                            }
                        if (continuation.isActive) {
                            continuation.resume(
                                OpenRouterResponse(
                                    body = String(bytes, Charsets.UTF_8),
                                    etag = connection.getHeaderField("ETag"),
                                ),
                            )
                        }
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    } finally {
                        connection.disconnect()
                    }
                },
            )
        }
}

internal sealed interface CatalogFetch {
    data class Reuse(
        val models: List<OpenRouterModel>,
    ) : CatalogFetch

    data class Parse(
        val json: String,
        val etag: String?,
    ) : CatalogFetch

    data object RetryUnconditional : CatalogFetch
}

internal fun catalogFetch(
    cached: List<OpenRouterModel>,
    response: OpenRouterResponse,
): CatalogFetch =
    when {
        !response.notModified -> CatalogFetch.Parse(response.body, response.etag)
        cached.isNotEmpty() -> CatalogFetch.Reuse(cached)
        else -> CatalogFetch.RetryUnconditional
    }

private const val MODELS_PATH = "models?output_modalities=text&endpoints=%2Fapi%2Fv1%2Fchat%2Fcompletions&limit=1000"

internal class ReviewRequestException(
    message: String,
) : Exception(message)

/** Bound on a streamed OpenRouter response body. */
private const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024

/** Reviews are cached per request fingerprint. */
private const val REVIEW_CACHE_MAX_BYTES = 64L * 1024
private const val REVIEW_CACHE_TTL_MS = 24L * 60 * 60 * 1000

class OpenRouterConnector(
    context: Context,
    private val preferences: OpenRouterPreferences,
    private val transport: OpenRouterTransport = OpenRouterHttpTransport(),
    cacheNamespace: String = "relation-reviews",
    private val reviewTimeoutMillis: Long = 18_000,
) {
    private val directory = File(context.cacheDir, cacheNamespace)

    data class ReviewResult(
        val references: List<ContextualReference>,
        val cached: Boolean,
    )

    suspend fun models(): List<OpenRouterModel> {
        val cached = preferences.models()
        val response = transport.requestConditional(MODELS_PATH, preferences.modelsEtag())
        val (json, etag) =
            when (val outcome = catalogFetch(cached, response)) {
                is CatalogFetch.Reuse -> return outcome.models
                is CatalogFetch.Parse -> outcome.json to outcome.etag
                CatalogFetch.RetryUnconditional -> {
                    val fresh = transport.requestConditional(MODELS_PATH, etag = null)
                    if (fresh.notModified) return cached
                    fresh.body to fresh.etag
                }
            }
        val models = OpenRouterProtocol.parseModels(json)
        val compact =
            JSONObject()
                .put(
                    "data",
                    JSONArray(
                        models.map { model ->
                            JSONObject()
                                .put("id", model.id)
                                .put("name", model.name)
                                .put(
                                    "pricing",
                                    JSONObject().put("prompt", model.promptPrice).put("completion", model.completionPrice).put(
                                        "request",
                                        model.requestPrice ?: "0",
                                    ),
                                ).put(
                                    "architecture",
                                    JSONObject()
                                        .put(
                                            "input_modalities",
                                            JSONArray(listOf("text")),
                                        ).put("output_modalities", JSONArray(listOf("text"))),
                                ).put("supported_parameters", JSONArray(model.supportedParameters))
                        },
                    ),
                ).toString()
        preferences.saveModels(compact, etag)
        return models
    }

    /** Assistant chat with optional tool calling; returns tool calls or final prose. */
    suspend fun chatWithTools(
        messages: List<dev.entangle.app.core.ChatMessage>,
        tools: List<dev.entangle.app.core.ToolSpec>,
        allowTools: Boolean,
    ): dev.entangle.app.core.ToolStep {
        val key = withContext(Dispatchers.IO) { preferences.key() } ?: error("Add your API key in Settings first.")
        val body = OpenRouterProtocol.chatRequest(messages, tools, toolModelId(), allowTools)
        return OpenRouterProtocol.parseToolStep(transport.request("chat/completions", body, key))
    }

    private fun toolModelId(): String {
        val settings = preferences.settings()
        if (settings.modelId.isNotBlank()) return settings.modelId
        // The router picks an available free model; individual free models are frequently
        // rate-limited (measured: several returned HTTP 429 while the router answered in 3.5 s).
        return "openrouter/free"
    }

    suspend fun testConnection() {
        val key = withContext(Dispatchers.IO) { preferences.key() } ?: error("Add your API key in Settings first.")
        JSONObject(transport.request("key", apiKey = key)).getJSONObject("data")
    }

    suspend fun review(
        source: SourcePassage,
        context: List<SourcePassage>,
        candidates: List<ContextualReference>,
    ): ReviewResult {
        val settings = preferences.settings()
        require(settings.enabled) { "Related-passage explanations are disabled." }
        val key = withContext(Dispatchers.IO) { preferences.key() } ?: error("Add your API key in Settings first.")
        val model =
            preferences.models().find { it.id == settings.modelId }
                ?: throw ReviewRequestException("Refresh models and choose a model in Settings.")
        val input = OpenRouterProtocol.ReviewInput(source, context, candidates)
        require(input.sources.any { it.id == source.id }) { "The reading passage exceeded the review budget." }
        if (input.references.isEmpty()) return ReviewResult(emptyList(), false)
        val request = OpenRouterProtocol.request(input, model, settings.freeOnly)
        require(request.toString().length <= 28_000) { "These passages exceed the review budget; choose a shorter passage." }
        val fingerprint =
            MessageDigest
                .getInstance("SHA-256")
                .digest(
                    (
                        OpenRouterProtocol.VERSION + ":" + request.toString() + ":" + input.sources.map { it.editionId } + ":" +
                            candidates.map { it.id to it.location.editionId }
                    ).toByteArray(Charsets.UTF_8),
                ).joinToString("") { "%02x".format(it) }
        val file = File(directory, "$fingerprint.json")
        val cached =
            withContext(Dispatchers.IO) {
                if (file.isFile &&
                    file.length() <= REVIEW_CACHE_MAX_BYTES &&
                    System.currentTimeMillis() - file.lastModified() < REVIEW_CACHE_TTL_MS
                ) {
                    runCatching { OpenRouterProtocol.validate(file.readText(), input, model.id) }.getOrNull()
                } else {
                    null
                }
            }
        if (cached != null) return ReviewResult(cached, true)
        val response =
            try {
                withTimeoutOrNull(reviewTimeoutMillis) { transport.request("chat/completions", request, key) }
                    ?: throw ReviewRequestException("AI review timed out.")
            } catch (_: java.net.SocketTimeoutException) {
                throw ReviewRequestException("AI review timed out.")
            } catch (_: java.io.IOException) {
                throw ReviewRequestException("Could not reach the AI helper.")
            }
        val content: String
        val validated: List<ContextualReference>
        try {
            content = OpenRouterProtocol.completionContent(response)
            validated = OpenRouterProtocol.validate(content, input, model.id)
        } catch (error: org.json.JSONException) {
            throw ReviewRequestException("The model returned an unreadable review.")
        }
        // A nonempty response whose evidence all failed is not cached as a successful empty review.
        if (JSONObject(
                content
                    .trim()
                    .removePrefix("```json")
                    .removePrefix("```")
                    .removeSuffix("```")
                    .trim(),
            ).getJSONArray("relations").length() >
            0 &&
            validated.isEmpty()
        ) {
            throw ReviewRequestException("The model returned quotes that could not be verified.")
        }
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            directory.mkdirs()
            val temporary = File(directory, "${UUID.randomUUID()}.part")
            try {
                temporary.writeText(content)
                check(temporary.renameTo(file))
            } finally {
                temporary.delete()
            }
            directory
                .listFiles()
                ?.filter { it.extension == "json" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(
                    32,
                )?.forEach { it.delete() }
        }
        return ReviewResult(validated, false)
    }

    suspend fun clearCachedReviews() =
        withContext(Dispatchers.IO) {
            directory.deleteRecursively()
            Unit
        }
}
