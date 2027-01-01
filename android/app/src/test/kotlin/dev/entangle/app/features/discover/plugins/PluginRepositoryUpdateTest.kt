package dev.entangle.app.features.discover.plugins

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginRepositoryUpdateTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makePluginScript(
        id: String,
        name: String,
        version: String,
        marker: String,
    ): String =
        """
        exports.default = {
          id: "$id",
          name: "$name",
          version: "$version",
          site: "https://demo.example.com",
          lang: "English",
          popularNovels: async () => [{ name: "$marker", path: "/book/1", cover: "" }],
          searchNovels: async () => [],
          parseNovel: async () => ({ path: "/book/1", name: "$marker", chapters: [] }),
          parseChapter: async () => "<p>$marker</p>"
        };
        """.trimIndent()

    @Test
    fun addsRepoInstallsPluginDetectsAndAppliesUpdateAndHandlesBrokenRollback(): Unit =
        runBlocking {
            var remoteVersion = "1.0.0"
            var remoteScript = makePluginScript("demo.src", "Demo Source", "1.0.0", "First Version")
            val fetcher: suspend (String) -> String = { url ->
                when (url) {
                    "https://repo.example.com/plugins.min.json" ->
                        """
                        [
                          {
                            "id": "demo.src",
                            "name": "Demo Source",
                            "version": "$remoteVersion",
                            "site": "https://demo.example.com",
                            "lang": "English",
                            "url": "./scripts/demo.js"
                          }
                        ]
                        """.trimIndent()
                    "https://repo.example.com/scripts/demo.js" -> remoteScript
                    else -> error("Unexpected URL $url")
                }
            }
            val repo =
                PluginRepository(
                    baseDir = tempFolder.newFolder("plugin_root"),
                    runtime = PluginRuntime(storageBackend = InMemoryPluginStorage(), cookieProvider = { null }),
                    fetcher = fetcher,
                )

            val listings = repo.addRepository("https://repo.example.com/plugins.min.json")
            assertEquals(1, listings.size)
            assertEquals("https://repo.example.com/scripts/demo.js", listings.first().scriptUrl)

            val installed = repo.installFromListing(listings.first())
            assertEquals("1.0.0", installed.version)
            assertFalse(installed.hasUpdate)

            // Publish v1.2.0 upstream and check for updates
            remoteVersion = "1.2.0"
            remoteScript = makePluginScript("demo.src", "Demo Source", "1.2.0", "Updated Book")
            val updatesCount = repo.refreshRepositories()
            assertEquals(1, updatesCount)
            assertTrue(
                repo.snapshot.value.installed
                    .single()
                    .hasUpdate,
            )
            assertEquals(
                "1.2.0",
                repo.snapshot.value.installed
                    .single()
                    .latestAvailableVersion,
            )

            // Attempt broken update -> rolls back safely without overwriting v1.0.0
            remoteScript = "this is invalid js {{{ without exports"
            val failedAttempt = runCatching { repo.updateAllPlugins() }.getOrElse { 0 to 1 }
            assertEquals(0, failedAttempt.first)
            assertEquals(
                "1.0.0",
                repo.snapshot.value.installed
                    .single()
                    .version,
            )

            // Publish valid v1.2.0 -> updateAll succeeds cleanly
            remoteScript = makePluginScript("demo.src", "Demo Source", "1.2.0", "Updated Book")
            val (updated, failed) = repo.updateAllPlugins()
            assertEquals(1, updated)
            assertEquals(0, failed)
            val afterUpdate =
                repo.snapshot.value.installed
                    .single()
            assertEquals("1.2.0", afterUpdate.version)
            assertFalse(afterUpdate.hasUpdate)

            val page = repo.fetchCatalogue(afterUpdate, query = "", page = 1)
            assertEquals("Updated Book", page.books.single().title)
        }

    @Test
    fun importsLocalJsAndZipPluginPackages(): Unit =
        runBlocking {
            val repo =
                PluginRepository(
                    baseDir = tempFolder.newFolder("plugin_local"),
                    runtime = PluginRuntime(storageBackend = InMemoryPluginStorage(), cookieProvider = { null }),
                )
            val localJs = makePluginScript("local.novel", "Local Novel", "1.0.0", "From JS")
            val jsPlugin = repo.importLocalBytes(localJs.toByteArray(), "local-novel.js")
            assertEquals("local.novel", jsPlugin.id)
            assertTrue(jsPlugin.isLocalImport)

            val zipBytes =
                ByteArrayOutputStream().use { out ->
                    ZipOutputStream(out).use { zip ->
                        zip.putNextEntry(ZipEntry("manifest.json"))
                        zip.write("""{"id":"local.manga","kind":"manga","version":"2.1.0"}""".toByteArray())
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry("index.js"))
                        zip.write(makePluginScript("local.manga", "Local Manga", "2.1.0", "Comic Issue").toByteArray())
                        zip.closeEntry()
                    }
                    out.toByteArray()
                }
            val zipPlugin = repo.importLocalBytes(zipBytes, "local-manga.zip")
            assertEquals("local.manga", zipPlugin.id)
            assertEquals(PluginKind.MANGA, zipPlugin.kind)
            assertEquals("2.1.0", zipPlugin.version)
        }
}
