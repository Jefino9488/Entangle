package dev.entangle.app.features.discover.plugins

import android.content.Context
import android.webkit.CookieManager
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.AsyncFunctionBinding
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.ObjectBindingScope
import com.dokar.quickjs.binding.define
import dev.entangle.app.features.discover.MangaPage
import dev.entangle.app.features.discover.fixAbsoluteUrl
import dev.entangle.app.features.discover.sanitizeNovelChapterBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

internal fun interface PluginHttpTransport {
    suspend fun execute(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: ByteArray?,
    ): HttpResponse
}

internal data class HttpResponse(
    val status: Int,
    val finalUrl: String,
    val headers: Map<String, String>,
    val body: String,
)

/**
 * Sandboxed JavaScript plugin evaluator backed by QuickJS + Jsoup. Supports
 * compiled LNReader v3 novel plugins and compatible manga JS plugins without
 * filesystem, dynamic code-loading (Dex), or arbitrary OS access.
 */
internal class PluginRuntime(
    private val storageBackend: PluginKeyValueStorage = InMemoryPluginStorage(),
    private val cookieProvider: (String) -> String? = { url ->
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    },
    private val transport: PluginHttpTransport = DefaultPluginHttpTransport,
) {
    suspend fun inspectDescriptor(scriptSource: String): PluginDescriptor =
        runInSandbox(pluginId = "_inspect", scriptSource = scriptSource) { qjs, _ ->
            val raw = qjs.evaluate<String>("globalThis.__entangleLoadPlugin(${JSONObject.quote(scriptSource)})")
            parseDescriptor(JSONObject(raw))
        }

    suspend fun popularItems(
        pluginId: String,
        scriptSource: String,
        siteUrl: String,
        page: Int,
        showLatest: Boolean = false,
        filterValues: Map<String, PluginFilterSelection> = emptyMap(),
    ): List<PluginBookItem> =
        runInSandbox(pluginId, scriptSource) { qjs, getChallenge ->
            val descJson = JSONObject(qjs.evaluate<String>("globalThis.__entangleLoadPlugin(${JSONObject.quote(scriptSource)})"))
            val optionsJson = buildPopularOptionsJson(descJson, showLatest, filterValues)
            val raw = evalAsyncString(qjs, "globalThis.__entanglePopular($page, ${JSONObject.quote(optionsJson)})", getChallenge)
            parseBookList(raw, siteUrl)
        }

    suspend fun searchItems(
        pluginId: String,
        scriptSource: String,
        siteUrl: String,
        query: String,
        page: Int,
    ): List<PluginBookItem> =
        runInSandbox(pluginId, scriptSource) { qjs, getChallenge ->
            qjs.evaluate<String>("globalThis.__entangleLoadPlugin(${JSONObject.quote(scriptSource)})")
            val raw = evalAsyncString(qjs, "globalThis.__entangleSearch(${JSONObject.quote(query)}, $page)", getChallenge)
            parseBookList(raw, siteUrl)
        }

    suspend fun parseNovelDetails(
        pluginId: String,
        scriptSource: String,
        siteUrl: String,
        path: String,
    ): PluginNovelDetails =
        runInSandbox(pluginId, scriptSource) { qjs, getChallenge ->
            qjs.evaluate<String>("globalThis.__entangleLoadPlugin(${JSONObject.quote(scriptSource)})")
            val raw = evalAsyncString(qjs, "globalThis.__entangleParseDetails(${JSONObject.quote(path)})", getChallenge)
            parseDetails(JSONObject(raw), siteUrl)
        }

    suspend fun parseNovelChapter(
        pluginId: String,
        scriptSource: String,
        chapterPath: String,
    ): String =
        runInSandbox(pluginId, scriptSource) { qjs, getChallenge ->
            qjs.evaluate<String>("globalThis.__entangleLoadPlugin(${JSONObject.quote(scriptSource)})")
            val raw = evalAsyncString(qjs, "globalThis.__entangleParseChapter(${JSONObject.quote(chapterPath)}, 'novel')", getChallenge)
            sanitizeNovelChapterBody(raw)
        }

    suspend fun parseMangaPages(
        pluginId: String,
        scriptSource: String,
        chapterPath: String,
    ): List<MangaPage> =
        runInSandbox(pluginId, scriptSource) { qjs, getChallenge ->
            qjs.evaluate<String>("globalThis.__entangleLoadPlugin(${JSONObject.quote(scriptSource)})")
            val raw = evalAsyncString(qjs, "globalThis.__entangleParseChapter(${JSONObject.quote(chapterPath)}, 'manga')", getChallenge)
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    if (url.isEmpty()) continue
                    val hdrsObj = obj.optJSONObject("headers")
                    val hdrs =
                        buildMap {
                            if (hdrsObj != null) {
                                hdrsObj.keys().forEach { k -> put(k, hdrsObj.optString(k)) }
                            }
                        }
                    add(MangaPage(url = url, headers = hdrs))
                }
            }
        }

    private suspend fun <T> runInSandbox(
        pluginId: String,
        @Suppress("UNUSED_PARAMETER") scriptSource: String,
        block: suspend (QuickJs, () -> PluginChallengeException?) -> T,
    ): T =
        withContext(Dispatchers.Default) {
            withTimeout(EVAL_TIMEOUT_MS) {
                val quickJs = QuickJs.create(Dispatchers.Default)
                quickJs.memoryLimit = 48L * 1024L * 1024L
                quickJs.maxStackSize = 1024L * 1024L
                val dom = CheerioJsoupSession()
                var pendingChallenge: PluginChallengeException? = null
                try {
                    quickJs.define("__bridge") {
                        fn("domParse") { args ->
                            val (docId, rootId) = dom.parse(args[0]?.toString().orEmpty())
                            JSONObject().put("docId", docId).put("rootId", rootId).toString()
                        }
                        fn("domSelect") { args ->
                            val docId = args[0].toString().toInt()
                            val ctxIds = parseIntArray(args[1].toString())
                            val sel = args[2].toString()
                            JSONArray(dom.select(docId, ctxIds, sel)).toString()
                        }
                        fn("domFind") { args ->
                            val ids = parseIntArray(args[0].toString())
                            JSONArray(dom.find(ids, args[1].toString())).toString()
                        }
                        fn("domFilter") { args ->
                            val ids = parseIntArray(args[0].toString())
                            JSONArray(dom.filter(ids, args[1].toString())).toString()
                        }
                        fn("domNot") { args ->
                            val ids = parseIntArray(args[0].toString())
                            JSONArray(dom.not(ids, args[1].toString())).toString()
                        }
                        fn("domIs") { args ->
                            val ids = parseIntArray(args[0].toString())
                            if (dom.isMatch(ids, args[1].toString())) "1" else "0"
                        }
                        fn("domParent") { args ->
                            JSONArray(dom.parent(parseIntArray(args[0].toString()), args[1].toString())).toString()
                        }
                        fn("domParents") { args ->
                            JSONArray(dom.parents(parseIntArray(args[0].toString()), args[1].toString())).toString()
                        }
                        fn("domClosest") { args ->
                            JSONArray(dom.closest(parseIntArray(args[0].toString()), args[1].toString())).toString()
                        }
                        fn("domChildren") { args ->
                            JSONArray(dom.children(parseIntArray(args[0].toString()), args[1].toString())).toString()
                        }
                        fn("domNext") { args ->
                            JSONArray(dom.next(parseIntArray(args[0].toString()), args[1].toString())).toString()
                        }
                        fn("domPrev") { args ->
                            JSONArray(dom.prev(parseIntArray(args[0].toString()), args[1].toString())).toString()
                        }
                        fn("domSiblings") { args ->
                            JSONArray(dom.siblings(parseIntArray(args[0].toString()), args[1].toString())).toString()
                        }
                        fn("domText") { args ->
                            dom.text(parseIntArray(args[0].toString()))
                        }
                        fn("domHtml") { args ->
                            dom.html(parseIntArray(args[0].toString()))
                        }
                        fn("domOuterHtml") { args ->
                            dom.outerHtml(parseIntArray(args[0].toString()))
                        }
                        fn("domAttr") { args ->
                            val value = dom.attr(parseIntArray(args[0].toString()), args[1].toString())
                            if (value == null) {
                                """{"has":false}"""
                            } else {
                                JSONObject().put("has", true).put("val", value).toString()
                            }
                        }
                        fn("domSetAttr") { args ->
                            dom.setAttr(parseIntArray(args[0].toString()), args[1].toString(), args[2].toString())
                        }
                        fn("domHasClass") { args ->
                            if (dom.hasClass(parseIntArray(args[0].toString()), args[1].toString())) "1" else "0"
                        }
                        fn("domRemove") { args ->
                            dom.remove(parseIntArray(args[0].toString()))
                        }
                        fn("domEmpty") { args ->
                            dom.empty(parseIntArray(args[0].toString()))
                        }
                        fn("domAppend") { args ->
                            dom.append(parseIntArray(args[0].toString()), args[1].toString())
                        }
                        fn("domPrepend") { args ->
                            dom.prepend(parseIntArray(args[0].toString()), args[1].toString())
                        }
                        fn("domSax") { args ->
                            dom.saxEventsJson(args[0]?.toString().orEmpty())
                        }
                        fn("domMeta") { args ->
                            val meta = dom.nodeMeta(args[0].toString().toInt()) ?: return@fn "{}"
                            val attrsObj = JSONObject()
                            meta.attrs.forEach { (k, v) -> attrsObj.put(k, v) }
                            val childrenArr = JSONArray()
                            meta.childNodes.forEach { child ->
                                when (child) {
                                    is CheerioJsoupSession.ChildNodeRef.ElementRef ->
                                        childrenArr.put(JSONObject().put("kind", "e").put("id", child.id))
                                    is CheerioJsoupSession.ChildNodeRef.TextRef ->
                                        childrenArr.put(JSONObject().put("kind", "t").put("data", child.data))
                                }
                            }
                            JSONObject()
                                .put("id", meta.id)
                                .put("tagName", meta.tagName)
                                .put("attrs", attrsObj)
                                .put("children", childrenArr)
                                .toString()
                        }
                        fn("base64Encode") { args ->
                            Base64.getEncoder().encodeToString(args[0].toString().toByteArray(Charsets.UTF_8))
                        }
                        fn("base64Decode") { args ->
                            String(Base64.getDecoder().decode(args[0].toString()), Charsets.UTF_8)
                        }
                        fn("resolveUrl") { args ->
                            val raw = args[0].toString()
                            val base = args[1].toString()
                            if (base.isNotBlank()) {
                                URL(URL(base), raw).toString()
                            } else {
                                raw
                            }
                        }
                        fn("storageGet") { args -> storageBackend.get(pluginId, args[0].toString()) ?: "" }
                        fn("storageSet") { args -> storageBackend.set(pluginId, args[0].toString(), args[1].toString()) }
                        fn("storageDelete") { args -> storageBackend.delete(pluginId, args[0].toString()) }
                        fn("storageKeys") { _ -> JSONArray(storageBackend.keys(pluginId)).toString() }
                        asyncFn("httpFetch") { args ->
                            val rawUrl = args[0].toString()
                            val parsed =
                                runCatching { URL(rawUrl) }.getOrNull()
                                    ?: throw IOException("Blocked invalid plugin URL")
                            if (parsed.protocol?.lowercase() !in setOf("http", "https")) {
                                throw IOException("Plugins may only access HTTP or HTTPS resources.")
                            }
                            if (isBlockedHost(parsed.host.orEmpty())) {
                                throw IOException("Blocked private network URL.")
                            }
                            val reqObj = JSONObject(args[1].toString())
                            val method = reqObj.optString("method", "GET")
                            val headersMap = LinkedHashMap<String, String>()
                            headersMap["User-Agent"] = DEFAULT_USER_AGENT
                            val hdrs = reqObj.optJSONObject("headers")
                            if (hdrs != null) {
                                hdrs.keys().forEach { key -> headersMap[key] = hdrs.optString(key) }
                            }
                            cookieProvider(rawUrl)?.takeIf { it.isNotBlank() }?.let { cookies ->
                                if (headersMap.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                                    headersMap["Cookie"] = cookies
                                }
                            }
                            val bodyBytes =
                                if (!reqObj.isNull("body")) {
                                    reqObj.optString("body").toByteArray(Charsets.UTF_8)
                                } else {
                                    null
                                }
                            val resp = transport.execute(rawUrl, method, headersMap, bodyBytes)
                            if (resp.status in setOf(403, 503) && looksLikeChallenge(resp.body)) {
                                val ex =
                                    PluginChallengeException(
                                        siteUrl = rawUrl,
                                        statusCode = resp.status,
                                        message = "This source requires browser verification. Open Verify in browser and retry.",
                                    )
                                pendingChallenge = ex
                                throw ex
                            }
                            val respHeaders = JSONObject()
                            resp.headers.forEach { (k, v) -> respHeaders.put(k, v) }
                            JSONObject()
                                .put("ok", resp.status in 200..299)
                                .put("status", resp.status)
                                .put("url", resp.finalUrl)
                                .put("headers", respHeaders)
                                .put("body", resp.body)
                                .toString()
                        }
                    }
                    quickJs.evaluate<Any?>(loadShimScript())
                    block(quickJs) { pendingChallenge }
                } finally {
                    quickJs.close()
                }
            }
        }

    private suspend fun evalAsyncString(
        qjs: QuickJs,
        expr: String,
        getPendingChallenge: () -> PluginChallengeException?,
    ): String {
        qjs.evaluate<Any?>(
            """
            globalThis.__entangleOut = "";
            globalThis.__entangleErr = "";
            (async () => {
              try {
                const v = await ($expr);
                globalThis.__entangleOut = typeof v === "string" ? v : JSON.stringify(v);
              } catch (e) {
                globalThis.__entangleErr = String(e && e.message ? e.message : e);
              }
            })();
            """.trimIndent(),
        )
        getPendingChallenge()?.let { throw it }
        val err = qjs.evaluate<String>("globalThis.__entangleErr || ''")
        if (err.isNotEmpty()) {
            if (looksLikeChallengeErrorMessage(err)) {
                throw PluginChallengeException(siteUrl = "", statusCode = 403, message = err)
            }
            throw IOException(err)
        }
        return qjs.evaluate<String>("globalThis.__entangleOut || ''")
    }

    companion object {
        private const val EVAL_TIMEOUT_MS = 25_000L
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        @Volatile
        private var cachedShim: String? = null

        private fun loadShimScript(): String =
            cachedShim ?: run {
                val stream =
                    PluginRuntime::class.java.classLoader?.getResourceAsStream("entangle_plugin_runtime/shim.js")
                        ?: error("Missing entangle_plugin_runtime/shim.js resource")
                val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                cachedShim = text
                text
            }

        private fun parseIntArray(json: String): List<Int> {
            val arr = JSONArray(json)
            return List(arr.length()) { idx -> arr.optInt(idx) }
        }

        private fun isBlockedHost(host: String): Boolean {
            val lower = host.lowercase().trim()
            if (lower.isBlank()) return true
            return lower == "localhost" ||
                lower == "127.0.0.1" ||
                lower == "0.0.0.0" ||
                lower == "::1" ||
                lower.startsWith("10.") ||
                lower.startsWith("169.254.") ||
                lower.startsWith("192.168.") ||
                lower.startsWith("fc") ||
                lower.startsWith("fd") ||
                lower.startsWith("fe80:")
        }

        private fun looksLikeChallenge(body: String): Boolean {
            val lower = body.lowercase()
            return lower.contains("cf-browser-verification") ||
                lower.contains("just a moment...") ||
                lower.contains("challenge-platform") ||
                lower.contains("ddos-guard")
        }

        private fun looksLikeChallengeErrorMessage(message: String): Boolean {
            val lower = message.lowercase()
            return lower.contains("security check") ||
                lower.contains("webview") ||
                lower.contains("captcha") ||
                lower.contains("cloudflare")
        }

        private fun parseDescriptor(obj: JSONObject): PluginDescriptor {
            val filtersArr = obj.optJSONArray("filters") ?: JSONArray()
            val filters =
                buildList {
                    for (i in 0 until filtersArr.length()) {
                        val f = filtersArr.optJSONObject(i) ?: continue
                        val typeStr = f.optString("type")
                        val type =
                            when (typeStr) {
                                "Picker" -> PluginFilterType.PICKER
                                "Checkbox" -> PluginFilterType.CHECKBOX_GROUP
                                "Switch" -> PluginFilterType.SWITCH
                                "XCheckbox" -> PluginFilterType.EXCLUDABLE_CHECKBOX_GROUP
                                else -> PluginFilterType.TEXT_INPUT
                            }
                        val optsArr = f.optJSONArray("options") ?: JSONArray()
                        val options =
                            buildList {
                                for (j in 0 until optsArr.length()) {
                                    val opt = optsArr.optJSONObject(j) ?: continue
                                    add(PluginFilterOption(opt.optString("label"), opt.optString("value")))
                                }
                            }
                        add(
                            PluginFilterDefinition(
                                key = f.optString("key"),
                                label = f.optString("label"),
                                type = type,
                                defaultValue = f.opt("value"),
                                options = options,
                            ),
                        )
                    }
                }
            return PluginDescriptor(
                id = obj.optString("id"),
                name = obj.optString("name"),
                version = obj.optString("version", "1.0.0"),
                site = obj.optString("site"),
                lang = obj.optString("lang"),
                kind = PluginKind.fromWire(obj.optString("kind")),
                iconUrl = obj.optString("icon").takeIf { it.isNotBlank() },
                filters = filters,
            )
        }

        private fun buildPopularOptionsJson(
            descJson: JSONObject,
            showLatest: Boolean,
            userFilters: Map<String, PluginFilterSelection>,
        ): String {
            val filtersObj = JSONObject()
            val defs = descJson.optJSONArray("filters") ?: JSONArray()
            for (i in 0 until defs.length()) {
                val def = defs.optJSONObject(i) ?: continue
                val key = def.optString("key")
                val entry = JSONObject().put("type", def.optString("type"))
                when (val sel = userFilters[key]) {
                    is PluginFilterSelection.Text -> entry.put("value", sel.value)
                    is PluginFilterSelection.Picker -> entry.put("value", sel.value)
                    is PluginFilterSelection.Switch -> entry.put("value", sel.value)
                    is PluginFilterSelection.CheckboxGroup -> {
                        val valueObj =
                            if (def.optString("type") == "XCheckbox") {
                                JSONObject()
                                    .put("include", JSONArray(sel.included))
                                    .put("exclude", JSONArray(sel.excluded))
                            } else {
                                JSONArray(sel.included)
                            }
                        entry.put("value", valueObj)
                    }
                    null -> entry.put("value", def.opt("value"))
                }
                filtersObj.put(key, entry)
            }
            return JSONObject()
                .put("showLatestNovels", showLatest)
                .put("filters", filtersObj)
                .toString()
        }

        private fun parseBookList(
            raw: String,
            siteUrl: String,
        ): List<PluginBookItem> {
            val arr = JSONArray(raw)
            return buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").trim()
                    val path = o.optString("path").trim()
                    if (name.isEmpty() || path.isEmpty()) continue
                    val cover = o.optString("cover").takeIf { it.isNotBlank() }?.let { fixAbsoluteUrl(siteUrl, it) ?: it }
                    add(PluginBookItem(name = name, path = path, cover = cover))
                }
            }
        }

        private fun parseDetails(
            obj: JSONObject,
            siteUrl: String,
        ): PluginNovelDetails {
            val genresArr = obj.optJSONArray("genres") ?: JSONArray()
            val genres = List(genresArr.length()) { i -> genresArr.optString(i).trim() }.filter { it.isNotBlank() }
            val chaptersArr = obj.optJSONArray("chapters") ?: JSONArray()
            val chapters =
                buildList {
                    for (i in 0 until chaptersArr.length()) {
                        val c = chaptersArr.optJSONObject(i) ?: continue
                        val name = c.optString("name").trim().ifBlank { "Chapter ${i + 1}" }
                        val path = c.optString("path").trim()
                        if (path.isEmpty()) continue
                        add(
                            PluginChapterItem(
                                name = name,
                                path = path,
                                releaseTime = c.optString("releaseTime"),
                                chapterNumber = c.optString("chapterNumber", "${i + 1}"),
                            ),
                        )
                    }
                }
            return PluginNovelDetails(
                path = obj.optString("path"),
                name = obj.optString("name"),
                cover = obj.optString("cover").takeIf { it.isNotBlank() }?.let { fixAbsoluteUrl(siteUrl, it) ?: it },
                author = obj.optString("author"),
                genres = genres,
                summary = obj.optString("summary"),
                status = obj.optString("status"),
                chapters = chapters,
            )
        }
    }
}

internal interface PluginKeyValueStorage {
    fun get(
        pluginId: String,
        key: String,
    ): String?

    fun set(
        pluginId: String,
        key: String,
        value: String,
    )

    fun delete(
        pluginId: String,
        key: String,
    )

    fun keys(pluginId: String): List<String>
}

internal class InMemoryPluginStorage : PluginKeyValueStorage {
    private val store = HashMap<String, HashMap<String, String>>()

    override fun get(
        pluginId: String,
        key: String,
    ): String? = store[pluginId]?.get(key)

    override fun set(
        pluginId: String,
        key: String,
        value: String,
    ) {
        store.getOrPut(pluginId) { HashMap() }[key] = value
    }

    override fun delete(
        pluginId: String,
        key: String,
    ) {
        store[pluginId]?.remove(key)
    }

    override fun keys(pluginId: String): List<String> = store[pluginId]?.keys?.toList().orEmpty()
}

internal class SharedPrefsPluginStorage(
    context: Context,
) : PluginKeyValueStorage {
    private val prefs = context.getSharedPreferences("entangle_plugin_kv", Context.MODE_PRIVATE)

    override fun get(
        pluginId: String,
        key: String,
    ): String? = prefs.getString("$pluginId:$key", null)

    override fun set(
        pluginId: String,
        key: String,
        value: String,
    ) {
        prefs.edit().putString("$pluginId:$key", value).apply()
    }

    override fun delete(
        pluginId: String,
        key: String,
    ) {
        prefs.edit().remove("$pluginId:$key").apply()
    }

    override fun keys(pluginId: String): List<String> {
        val prefix = "$pluginId:"
        return prefs.all.keys
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
    }
}

internal object DefaultPluginHttpTransport : PluginHttpTransport {
    private const val TIMEOUT_MS = 18_000

    override suspend fun execute(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: ByteArray?,
    ): HttpResponse =
        withContext(Dispatchers.IO) {
            var currentUrl = url
            var redirects = 0
            while (redirects < 6) {
                val conn = URL(currentUrl).openConnection() as HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = TIMEOUT_MS
                    conn.readTimeout = TIMEOUT_MS
                    conn.requestMethod = method
                    headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                    if (body != null && method !in setOf("GET", "HEAD")) {
                        conn.doOutput = true
                        conn.setFixedLengthStreamingMode(body.size)
                        conn.outputStream.use { it.write(body) }
                    }
                    val status = conn.responseCode
                    if (status in 300..399) {
                        val location = conn.getHeaderField("Location") ?: break
                        currentUrl = URL(URL(currentUrl), location).toString()
                        redirects++
                        continue
                    }
                    val stream = if (status >= 400) conn.errorStream else conn.inputStream
                    val responseBody =
                        stream
                            ?.use { input ->
                                val out = ByteArrayOutputStream()
                                input.copyTo(out)
                                String(out.toByteArray(), Charsets.UTF_8)
                            }.orEmpty()
                    val respHeaders =
                        buildMap {
                            conn.headerFields.forEach { (k, vals) ->
                                if (k != null && !vals.isNullOrEmpty()) {
                                    put(k.lowercase(), vals.joinToString(", "))
                                }
                            }
                        }
                    return@withContext HttpResponse(
                        status = status,
                        finalUrl = currentUrl,
                        headers = respHeaders,
                        body = responseBody,
                    )
                } finally {
                    conn.disconnect()
                }
            }
            throw IOException("Too many redirects for $url")
        }
}

private fun ObjectBindingScope.fn(
    name: String,
    block: (Array<Any?>) -> Any?,
) {
    function(
        name,
        object : FunctionBinding<Any?> {
            override fun invoke(args: Array<Any?>): Any? = block(args)
        },
    )
}

private fun ObjectBindingScope.asyncFn(
    name: String,
    block: suspend (Array<Any?>) -> Any?,
) {
    asyncFunction(
        name,
        object : AsyncFunctionBinding<Any?> {
            override suspend fun invoke(args: Array<Any?>): Any? = block(args)
        },
    )
}
