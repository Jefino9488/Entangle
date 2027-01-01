package dev.entangle.app.features.discover.plugins

import dev.entangle.app.features.discover.CatalogueBook
import dev.entangle.app.features.discover.CataloguePage
import dev.entangle.app.features.discover.MangaPage
import dev.entangle.app.features.discover.NovelDetails
import dev.entangle.app.features.discover.RemoteChapter
import dev.entangle.app.features.discover.fixAbsoluteUrl
import dev.entangle.app.features.discover.readHttpText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.zip.ZipInputStream

internal data class PluginRepositorySnapshot(
    val repos: List<PluginRepo> = emptyList(),
    val installed: List<InstalledPlugin> = emptyList(),
    val available: List<RemotePluginListing> = emptyList(),
)

internal class PluginRepository(
    baseDir: File,
    private val runtime: PluginRuntime,
    private val fetcher: suspend (String) -> String = { url ->
        withContext(Dispatchers.IO) { readHttpText(url) }
    },
) {
    private val rootDir = File(baseDir, "plugins").apply { mkdirs() }
    private val scriptsDir = File(rootDir, "scripts").apply { mkdirs() }
    private val reposFile = File(rootDir, "repos.json")
    private val installedFile = File(rootDir, "installed.json")
    private val ioMutex = Mutex()
    private val descriptorCache = HashMap<String, PluginDescriptor>()

    private val mutableSnapshot =
        MutableStateFlow(
            PluginRepositorySnapshot(
                repos = readReposFromDisk(),
                installed = readInstalledFromDisk(),
            ),
        )
    val snapshot = mutableSnapshot.asStateFlow()

    suspend fun addRepository(rawUrl: String): List<RemotePluginListing> {
        val cleanUrl = validateRemoteUrl(rawUrl)
        val jsonText = fetcher(cleanUrl)
        val parsed = parseRepoManifest(cleanUrl, jsonText)
        val repoName = parsed.first
        val listings = parsed.second
        val now = System.currentTimeMillis()
        ioMutex.withLock {
            val currentRepos = readReposFromDisk().filterNot { it.url == cleanUrl }
            val updatedRepos = listOf(PluginRepo(cleanUrl, repoName, addedAt = now, lastSyncedAt = now)) + currentRepos
            writeReposToDisk(updatedRepos)
            val currentAvailable = mutableSnapshot.value.available.filterNot { it.repoUrl == cleanUrl }
            val allAvailable = (listings + currentAvailable).distinctBy { "${it.repoUrl}|${it.id}" }
            val refreshedInstalled = recomputeAvailableVersions(readInstalledFromDisk(), allAvailable)
            writeInstalledToDisk(refreshedInstalled)
            mutableSnapshot.value = PluginRepositorySnapshot(updatedRepos, refreshedInstalled, allAvailable)
        }
        return listings
    }

    suspend fun removeRepository(repoUrl: String) {
        ioMutex.withLock {
            val updatedRepos = readReposFromDisk().filterNot { it.url == repoUrl }
            writeReposToDisk(updatedRepos)
            val remainingAvailable = mutableSnapshot.value.available.filterNot { it.repoUrl == repoUrl }
            val refreshedInstalled = recomputeAvailableVersions(readInstalledFromDisk(), remainingAvailable)
            writeInstalledToDisk(refreshedInstalled)
            mutableSnapshot.value = PluginRepositorySnapshot(updatedRepos, refreshedInstalled, remainingAvailable)
        }
    }

    suspend fun refreshRepositories(): Int {
        val repos = ioMutex.withLock { readReposFromDisk() }
        if (repos.isEmpty()) return 0
        val collectedListings = mutableListOf<RemotePluginListing>()
        val updatedRepos = mutableListOf<PluginRepo>()
        val now = System.currentTimeMillis()
        for (repo in repos) {
            val synced =
                runCatching {
                    val body = fetcher(repo.url)
                    val parsed = parseRepoManifest(repo.url, body)
                    collectedListings += parsed.second
                    repo.copy(name = parsed.first.ifBlank { repo.name }, lastSyncedAt = now)
                }.getOrElse { repo }
            updatedRepos += synced
        }
        ioMutex.withLock {
            writeReposToDisk(updatedRepos)
            val refreshedInstalled = recomputeAvailableVersions(readInstalledFromDisk(), collectedListings)
            writeInstalledToDisk(refreshedInstalled)
            mutableSnapshot.value = PluginRepositorySnapshot(updatedRepos, refreshedInstalled, collectedListings)
            return refreshedInstalled.count { it.hasUpdate }
        }
    }

    suspend fun installFromListing(listing: RemotePluginListing): InstalledPlugin {
        val scriptUrl = validateRemoteUrl(listing.scriptUrl)
        val script = downloadScriptChecked(scriptUrl)
        val descriptor = runtime.inspectDescriptor(script)
        val pluginId = descriptor.id.ifBlank { listing.id }.ifBlank { error("Plugin has no identifier.") }
        val kind = if (descriptor.kind == PluginKind.MANGA) PluginKind.MANGA else listing.kind
        val record =
            InstalledPlugin(
                id = pluginId,
                name = descriptor.name.ifBlank { listing.name },
                version = descriptor.version.ifBlank { listing.version },
                site = descriptor.site.ifBlank { listing.site },
                lang = descriptor.lang.ifBlank { listing.lang },
                kind = kind,
                iconUrl = listing.iconUrl ?: descriptor.iconUrl,
                repoUrl = listing.repoUrl.takeIf { it.isNotBlank() },
                scriptUrl = scriptUrl,
                enabled = true,
                installedAt = System.currentTimeMillis(),
                latestAvailableVersion = null,
                isLocalImport = false,
            )
        savePluginAtomically(record, script, descriptor)
        return record
    }

    suspend fun updatePlugin(pluginId: String): InstalledPlugin {
        val current =
            ioMutex.withLock { readInstalledFromDisk().firstOrNull { it.id == pluginId } }
                ?: error("Source '$pluginId' is not installed.")
        val matchingListing =
            mutableSnapshot.value.available
                .filter { it.id == pluginId }
                .maxWithOrNull { a, b -> comparePluginVersions(a.version, b.version) }
        val targetUrl = validateRemoteUrl(matchingListing?.scriptUrl ?: current.scriptUrl ?: error("No update address for this source."))
        val newScript = downloadScriptChecked(targetUrl)
        val descriptor = runtime.inspectDescriptor(newScript)
        val updated =
            current.copy(
                name = descriptor.name.ifBlank { matchingListing?.name ?: current.name },
                version = descriptor.version.ifBlank { matchingListing?.version ?: current.version },
                site = descriptor.site.ifBlank { matchingListing?.site ?: current.site },
                lang = descriptor.lang.ifBlank { matchingListing?.lang ?: current.lang },
                kind =
                    if (descriptor.kind == PluginKind.MANGA ||
                        matchingListing?.kind == PluginKind.MANGA
                    ) {
                        PluginKind.MANGA
                    } else {
                        current.kind
                    },
                iconUrl = matchingListing?.iconUrl ?: descriptor.iconUrl ?: current.iconUrl,
                scriptUrl = targetUrl,
                latestAvailableVersion = null,
            )
        savePluginAtomically(updated, newScript, descriptor)
        return updated
    }

    suspend fun updateAllPlugins(): Pair<Int, Int> {
        val targets = ioMutex.withLock { readInstalledFromDisk().filter { it.hasUpdate } }
        var updatedCount = 0
        var failedCount = 0
        for (plugin in targets) {
            if (runCatching { updatePlugin(plugin.id) }.isSuccess) {
                updatedCount++
            } else {
                failedCount++
            }
        }
        return updatedCount to failedCount
    }

    suspend fun importLocalBytes(
        bytes: ByteArray,
        filename: String,
    ): InstalledPlugin {
        require(bytes.isNotEmpty()) { "Selected file is empty." }
        require(bytes.size <= MAX_ZIP_BYTES) { "Plugin package is too large (limit 5 MB)." }
        var manifestObj: JSONObject? = null
        val script: String
        if (filename.endsWith(".zip", ignoreCase = true)) {
            val extracted = extractPluginZip(bytes)
            manifestObj = extracted.first
            script = extracted.second
        } else {
            require(bytes.size <= MAX_SCRIPT_BYTES) { "Plugin script exceeds 4 MB limit." }
            script = String(bytes, Charsets.UTF_8)
        }
        val descriptor = runtime.inspectDescriptor(script)
        val fallbackSlug =
            filename
                .substringBeforeLast('.')
                .lowercase()
                .replace(Regex("[^a-z0-9._-]"), "-")
                .trim('-')
                .ifBlank { "local-source" }
        val pluginId =
            descriptor.id
                .ifBlank { manifestObj?.optString("id").orEmpty() }
                .ifBlank { "local.$fallbackSlug" }
        val manifestKind = PluginKind.fromWire(manifestObj?.optString("kind")?.ifBlank { manifestObj.optString("type") })
        val resolvedKind =
            if (descriptor.kind == PluginKind.MANGA ||
                manifestKind == PluginKind.MANGA
            ) {
                PluginKind.MANGA
            } else {
                PluginKind.NOVEL
            }
        val record =
            InstalledPlugin(
                id = pluginId,
                name = descriptor.name.ifBlank { manifestObj?.optString("name").orEmpty() }.ifBlank { filename.substringBeforeLast('.') },
                version = descriptor.version.ifBlank { manifestObj?.optString("version").orEmpty() }.ifBlank { "1.0.0" },
                site = descriptor.site.ifBlank { manifestObj?.optString("site").orEmpty() },
                lang = descriptor.lang.ifBlank { manifestObj?.optString("lang").orEmpty() }.ifBlank { "Multi" },
                kind = resolvedKind,
                iconUrl = descriptor.iconUrl ?: manifestObj?.optString("icon")?.takeIf { it.isNotBlank() },
                enabled = true,
                installedAt = System.currentTimeMillis(),
                isLocalImport = true,
            )
        savePluginAtomically(record, script, descriptor)
        return record
    }

    suspend fun setPluginEnabled(
        pluginId: String,
        enabled: Boolean,
    ) {
        ioMutex.withLock {
            val updated =
                readInstalledFromDisk().map { plugin ->
                    if (plugin.id == pluginId) plugin.copy(enabled = enabled) else plugin
                }
            writeInstalledToDisk(updated)
            mutableSnapshot.value = mutableSnapshot.value.copy(installed = updated)
        }
    }

    suspend fun uninstallPlugin(pluginId: String) {
        ioMutex.withLock {
            val updated = readInstalledFromDisk().filterNot { it.id == pluginId }
            writeInstalledToDisk(updated)
            scriptFile(pluginId).delete()
            descriptorCache.remove(pluginId)
            mutableSnapshot.value = mutableSnapshot.value.copy(installed = updated)
        }
    }

    suspend fun loadFilters(pluginId: String): List<PluginFilterDefinition> {
        descriptorCache[pluginId]?.let { return it.filters }
        val script = readScriptOrThrow(pluginId)
        val desc = runtime.inspectDescriptor(script)
        descriptorCache[pluginId] = desc
        return desc.filters
    }

    suspend fun fetchCatalogue(
        plugin: InstalledPlugin,
        query: String,
        page: Int,
        filters: Map<String, PluginFilterSelection> = emptyMap(),
    ): CataloguePage {
        val script = readScriptOrThrow(plugin.id)
        val items =
            if (query.isNotBlank()) {
                runtime.searchItems(plugin.id, script, plugin.site, query.trim(), page)
            } else {
                runtime.popularItems(plugin.id, script, plugin.site, page, showLatest = false, filterValues = filters)
            }
        val books =
            items.map { item ->
                val resolvedUrl = fixAbsoluteUrl(plugin.site, item.path) ?: item.path
                CatalogueBook(
                    title = item.name,
                    author = plugin.name,
                    cover = item.cover,
                    url = resolvedUrl,
                    metadata = listOf(plugin.name, plugin.kind.label, plugin.lang).filter { it.isNotBlank() }.joinToString(" · "),
                    kind = plugin.kind.wireValue,
                    providerId = item.path,
                )
            }
        return CataloguePage(books, hasNext = items.size >= 10)
    }

    suspend fun loadDetails(
        plugin: InstalledPlugin,
        book: CatalogueBook,
    ): NovelDetails {
        val script = readScriptOrThrow(plugin.id)
        val path = book.providerId.ifBlank { book.url }
        val details = runtime.parseNovelDetails(plugin.id, script, plugin.site, path)
        return NovelDetails(
            novelId = details.path.ifBlank { path },
            description = details.summary,
            chapters =
                details.chapters.mapIndexed { idx, ch ->
                    val fullUrl = fixAbsoluteUrl(plugin.site, ch.path) ?: ch.path
                    RemoteChapter(
                        id = ch.path,
                        title = ch.name,
                        url = fullUrl,
                        number = ch.chapterNumber.ifBlank { "${idx + 1}" },
                        dateOfRelease = ch.releaseTime,
                    )
                },
            author = details.author.ifBlank { book.author },
            coverUrl = details.cover ?: book.cover,
            status = details.status,
            tags = details.genres,
        )
    }

    suspend fun fetchNovelChapterBody(
        pluginId: String,
        chapter: RemoteChapter,
    ): String {
        val script = readScriptOrThrow(pluginId)
        val chapterPath = chapter.id.ifBlank { chapter.url }
        return runtime.parseNovelChapter(pluginId, script, chapterPath)
    }

    suspend fun fetchMangaPages(
        pluginId: String,
        chapter: RemoteChapter,
    ): List<MangaPage> {
        val script = readScriptOrThrow(pluginId)
        val chapterPath = chapter.id.ifBlank { chapter.url }
        return runtime.parseMangaPages(pluginId, script, chapterPath)
    }

    private suspend fun downloadScriptChecked(url: String): String {
        val script = fetcher(url)
        require(script.toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT_BYTES) {
            "Plugin script exceeds 4 MB limit."
        }
        return script
    }

    private suspend fun readScriptOrThrow(pluginId: String): String =
        withContext(Dispatchers.IO) {
            val file = scriptFile(pluginId)
            if (!file.isFile) throw IOException("Source script missing for '$pluginId'. Try reinstalling.")
            file.readText(Charsets.UTF_8)
        }

    private suspend fun savePluginAtomically(
        record: InstalledPlugin,
        script: String,
        descriptor: PluginDescriptor,
    ) {
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val target = scriptFile(record.id)
                val tmp = File(scriptsDir, "${target.name}.tmp")
                tmp.writeText(script, Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
            val current = readInstalledFromDisk().filterNot { it.id == record.id }
            val updatedList = (listOf(record) + current).sortedBy { it.name.lowercase() }
            writeInstalledToDisk(updatedList)
            descriptorCache[record.id] = descriptor
            mutableSnapshot.value = mutableSnapshot.value.copy(installed = updatedList)
        }
    }

    private fun scriptFile(pluginId: String): File {
        val safeName = pluginId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(scriptsDir, "$safeName.js")
    }

    private fun readReposFromDisk(): List<PluginRepo> {
        if (!reposFile.isFile) return emptyList()
        val arr = runCatching { JSONArray(reposFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url").takeIf { it.isNotBlank() } ?: continue
                add(
                    PluginRepo(
                        url = url,
                        name = o.optString("name", url),
                        addedAt = o.optLong("addedAt", 0L),
                        lastSyncedAt = o.optLong("lastSyncedAt", 0L),
                    ),
                )
            }
        }
    }

    private fun writeReposToDisk(repos: List<PluginRepo>) {
        val arr = JSONArray()
        repos.forEach { repo ->
            arr.put(
                JSONObject()
                    .put("url", repo.url)
                    .put("name", repo.name)
                    .put("addedAt", repo.addedAt)
                    .put("lastSyncedAt", repo.lastSyncedAt),
            )
        }
        reposFile.writeText(arr.toString(), Charsets.UTF_8)
    }

    private fun readInstalledFromDisk(): List<InstalledPlugin> {
        if (!installedFile.isFile) return emptyList()
        val arr = runCatching { JSONArray(installedFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                add(
                    InstalledPlugin(
                        id = id,
                        name = o.optString("name", id),
                        version = o.optString("version", "1.0.0"),
                        site = o.optString("site"),
                        lang = o.optString("lang"),
                        kind = PluginKind.fromWire(o.optString("kind")),
                        iconUrl = o.optString("iconUrl").takeIf { it.isNotBlank() },
                        repoUrl = o.optString("repoUrl").takeIf { it.isNotBlank() },
                        scriptUrl = o.optString("scriptUrl").takeIf { it.isNotBlank() },
                        enabled = o.optBoolean("enabled", true),
                        installedAt = o.optLong("installedAt", 0L),
                        latestAvailableVersion = o.optString("latestAvailableVersion").takeIf { it.isNotBlank() },
                        isLocalImport = o.optBoolean("isLocalImport", false),
                    ),
                )
            }
        }
    }

    private fun writeInstalledToDisk(plugins: List<InstalledPlugin>) {
        val arr = JSONArray()
        plugins.forEach { p ->
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("version", p.version)
                    .put("site", p.site)
                    .put("lang", p.lang)
                    .put("kind", p.kind.wireValue)
                    .put("iconUrl", p.iconUrl ?: "")
                    .put("repoUrl", p.repoUrl ?: "")
                    .put("scriptUrl", p.scriptUrl ?: "")
                    .put("enabled", p.enabled)
                    .put("installedAt", p.installedAt)
                    .put("latestAvailableVersion", p.latestAvailableVersion ?: "")
                    .put("isLocalImport", p.isLocalImport),
            )
        }
        installedFile.writeText(arr.toString(), Charsets.UTF_8)
    }

    companion object {
        private const val MAX_SCRIPT_BYTES = 4 * 1024 * 1024
        private const val MAX_ZIP_BYTES = 5 * 1024 * 1024

        internal fun validateRemoteUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val url = runCatching { URL(trimmed) }.getOrNull() ?: throw IllegalArgumentException("Enter a valid web address.")
            val scheme = url.protocol?.lowercase()
            require(scheme == "https" || scheme == "http") { "Source links must start with https:// or http://." }
            require(!url.host.isNullOrBlank()) { "Source link is missing a host." }
            return trimmed
        }

        internal fun parseRepoManifest(
            repoUrl: String,
            jsonText: String,
        ): Pair<String, List<RemotePluginListing>> {
            val trimmed = jsonText.trim()
            val defaultName =
                runCatching { URL(repoUrl).host?.removePrefix("www.") ?: "Source list" }
                    .getOrDefault("Source list")
            val array: JSONArray
            var repoName = defaultName
            if (trimmed.startsWith("[")) {
                array = JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                repoName = root.optString("name").ifBlank { defaultName }
                array = root.optJSONArray("plugins") ?: root.optJSONArray("sources") ?: JSONArray()
            }
            val listings =
                buildList {
                    for (i in 0 until array.length()) {
                        val o = array.optJSONObject(i) ?: continue
                        val id = o.optString("id").trim()
                        val name = o.optString("name").trim()
                        val rawScript = o.optString("url").ifBlank { o.optString("file") }.trim()
                        if (id.isEmpty() || name.isEmpty() || rawScript.isEmpty()) continue
                        val scriptUrl = resolveRepoRelativeUrl(repoUrl, rawScript) ?: continue
                        val rawIcon = o.optString("iconUrl").ifBlank { o.optString("icon") }.trim()
                        val iconUrl = if (rawIcon.isNotBlank()) resolveRepoRelativeUrl(repoUrl, rawIcon) else null
                        val kind = PluginKind.fromWire(o.optString("kind").ifBlank { o.optString("type") })
                        add(
                            RemotePluginListing(
                                id = id,
                                name = name,
                                version = o.optString("version", "1.0.0"),
                                site = o.optString("site"),
                                lang = o.optString("lang"),
                                scriptUrl = scriptUrl,
                                iconUrl = iconUrl,
                                kind = kind,
                                repoUrl = repoUrl,
                                nsfw = o.optBoolean("nsfw", false),
                            ),
                        )
                    }
                }
            return repoName to listings
        }

        private fun resolveRepoRelativeUrl(
            repoUrl: String,
            target: String,
        ): String? =
            runCatching {
                val resolved = URL(URL(repoUrl), target)
                val scheme = resolved.protocol?.lowercase()
                if ((scheme == "https" || scheme == "http") && !resolved.host.isNullOrBlank()) {
                    resolved.toString()
                } else {
                    null
                }
            }.getOrNull()

        private fun recomputeAvailableVersions(
            installed: List<InstalledPlugin>,
            available: List<RemotePluginListing>,
        ): List<InstalledPlugin> =
            installed.map { plugin ->
                if (plugin.isLocalImport) {
                    plugin
                } else {
                    val bestRemote =
                        available
                            .filter { it.id == plugin.id }
                            .maxWithOrNull { a, b -> comparePluginVersions(a.version, b.version) }
                    val updateVer =
                        bestRemote
                            ?.version
                            ?.takeIf { comparePluginVersions(it, plugin.version) > 0 }
                    plugin.copy(latestAvailableVersion = updateVer)
                }
            }

        private fun extractPluginZip(bytes: ByteArray): Pair<JSONObject?, String> {
            var manifestObj: JSONObject? = null
            var mainEntryHint: String? = null
            var indexJs: String? = null
            var firstJs: String? = null
            var totalBytes = 0
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.substringAfterLast('/')
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    while (true) {
                        val read = zip.read(buf)
                        if (read < 0) break
                        totalBytes += read
                        require(totalBytes <= MAX_ZIP_BYTES) { "Extracted plugin package exceeds 5 MB." }
                        out.write(buf, 0, read)
                    }
                    val content = String(out.toByteArray(), Charsets.UTF_8)
                    when {
                        name.equals("manifest.json", ignoreCase = true) -> {
                            manifestObj = runCatching { JSONObject(content) }.getOrNull()
                            mainEntryHint = manifestObj?.optString("main")?.takeIf { it.isNotBlank() }
                        }
                        name.endsWith(".js", ignoreCase = true) -> {
                            if (mainEntryHint != null && entry.name.endsWith(mainEntryHint!!, ignoreCase = true)) {
                                indexJs = content
                            } else if (name.equals("index.js", ignoreCase = true) && indexJs == null) {
                                indexJs = content
                            } else if (firstJs == null) {
                                firstJs = content
                            }
                        }
                    }
                }
            }
            val script = indexJs ?: firstJs ?: error("No plugin script (.js) found inside archive.")
            return manifestObj to script
        }
    }
}
