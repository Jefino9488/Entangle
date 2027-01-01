package dev.entangle.app.features.discover.plugins

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LivePluginCompatibilityProbeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testsRealLnReaderRepoSyncAndLivePlugins(): Unit =
        runBlocking {
            assumeTrue(System.getProperty("entangleLivePluginTest") == "true")
            System.setProperty("java.net.preferIPv4Stack", "true")
            val repoUrl = "https://raw.githubusercontent.com/LNReader/lnreader-plugins/plugins/v3.0.0/.dist/plugins.min.json"
            val runtime = PluginRuntime(storageBackend = InMemoryPluginStorage(), cookieProvider = { null })
            val repo = PluginRepository(baseDir = tempFolder.newFolder("live_plugins"), runtime = runtime)

            val listings =
                runCatching { repo.addRepository(repoUrl) }
                    .getOrElse { repo.addRepository(repoUrl) }
            println("LIVE_REPO_COUNT=${listings.size}")
            assertTrue("Expected >300 plugins in LNReader repo", listings.size > 300)

            val candidates =
                listOf(
                    "wuxiaclick",
                    "readnovelfull",
                    "royalroad",
                    "scribblehub",
                    "novelbin",
                    "chrysanthemumgarden",
                    "mvlempyr.com",
                    "novelhall",
                )
            var succeeded = 0
            for (cid in candidates) {
                val listing = listings.firstOrNull { it.id == cid }
                if (listing == null) {
                    println("PLUGIN $cid -> NOT_IN_REPO")
                    continue
                }
                val installed =
                    runCatching { repo.installFromListing(listing) }
                        .onFailure { println("PLUGIN $cid INSTALL_ERR=${it::class.simpleName}: ${it.message}") }
                        .getOrNull()
                        ?: continue
                println("PLUGIN $cid INSTALLED id=${installed.id} name=${installed.name} v=${installed.version}")
                val pop =
                    runCatching { repo.fetchCatalogue(installed, query = "", page = 1) }
                        .onFailure { println("PLUGIN $cid POPULAR_ERR=${it::class.simpleName}: ${it.message}") }
                        .getOrNull()
                if (pop != null && pop.books.isNotEmpty()) {
                    println("PLUGIN $cid POPULAR_OK count=${pop.books.size} first='${pop.books.first().title}'")
                    val searchRes =
                        runCatching { repo.fetchCatalogue(installed, query = "sword", page = 1) }
                            .onFailure { println("PLUGIN $cid SEARCH_ERR=${it::class.simpleName}: ${it.message}") }
                            .getOrNull()
                    if (searchRes != null) {
                        println("PLUGIN $cid SEARCH_OK count=${searchRes.books.size}")
                    }
                    val first = pop.books.first()
                    val details =
                        runCatching { repo.loadDetails(installed, first) }
                            .onFailure { println("PLUGIN $cid DETAILS_ERR=${it::class.simpleName}: ${it.message}") }
                            .getOrNull()
                    if (details != null && details.chapters.isNotEmpty()) {
                        println("PLUGIN $cid DETAILS_OK chapters=${details.chapters.size} first='${details.chapters.first().title}'")
                        val chText =
                            runCatching { repo.fetchNovelChapterBody(installed.id, details.chapters.first()) }
                                .onFailure { println("PLUGIN $cid CHAPTER_ERR=${it::class.simpleName}: ${it.message}") }
                                .getOrNull()
                        if (!chText.isNullOrBlank()) {
                            println("PLUGIN $cid CHAPTER_OK len=${chText.length}")
                            succeeded++
                        }
                    }
                }
            }
            println("LIVE_SUCCEEDED_COUNT=$succeeded")
            assertTrue("At least one live LNReader plugin must work end-to-end", succeeded >= 1)
        }
}
