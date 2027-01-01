package dev.entangle.app.features.discover.plugins

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRuntimeCompatibilityTest {
    private val sampleLnReaderNovelPlugin =
        """
        "use strict";
        Object.defineProperty(exports, "__esModule", { value: true });
        const fetch_1 = require("@libs/fetch");
        const cheerio_1 = require("cheerio");
        const novelStatus_1 = require("@libs/novelStatus");
        const filterInputs_1 = require("@libs/filterInputs");
        const isAbs_1 = require("@libs/isAbsoluteUrl");
        const storage_1 = require("@libs/storage");
        const dayjs = require("dayjs");
        const urlencode = require("urlencode");

        class DemoNovelPlugin {
          constructor() {
            this.id = "demo.novel";
            this.name = "Demo Novels";
            this.version = "1.2.3";
            this.site = "https://novels.example.com";
            this.lang = "English";
            this.filters = {
              sort: {
                label: "Order",
                type: filterInputs_1.FilterTypes.Picker,
                value: "popular",
                options: [{ label: "Popular", value: "popular" }, { label: "Latest", value: "latest" }]
              },
              completedOnly: {
                label: "Completed only",
                type: filterInputs_1.FilterTypes.Switch,
                value: false
              }
            };
          }
          async popularNovels(pageNo, options) {
            const sort = (options && options.filters && options.filters.sort && options.filters.sort.value) || "popular";
            const res = await (0, fetch_1.fetchApi)(this.site + "/list?sort=" + sort + "&page=" + pageNo);
            const body = await res.text();
            const $ = (0, cheerio_1.load)(body);
            const items = [];
            $(".book-card").each(function (_, el) {
              const cardEl = $(el);
              items.push({
                name: cardEl.find("h3").text().trim(),
                path: el.attribs.href || cardEl.find("a").attr("href"),
                cover: cardEl.find("img").attr("data-src") || cardEl.find("img").attr("src")
              });
            });
            storage_1.storage.set("lastSort", sort);
            return items;
          }
          async searchNovels(term, pageNo) {
            const params = new URLSearchParams();
            params.set("q", term);
            const text = await (0, fetch_1.fetchText)(this.site + "/search", {
              method: "POST",
              body: params
            });
            const $ = (0, cheerio_1.load)(text);
            return $(".hit").map(function (_, el) {
              return { name: $(el).text().trim(), path: $(el).attr("href"), cover: "" };
            }).get();
          }
          async parseNovel(novelPath) {
            const html = await (0, fetch_1.fetchText)(
              (0, isAbs_1.isUrlAbsolute)(novelPath) ? novelPath : this.site + novelPath
            );
            const $ = (0, cheerio_1.load)(html);
            const chapters = [];
            $("ul.chapters li a").each(function (idx, el) {
              const rel = $(el).parent().find("span.date").text().trim();
              chapters.push({
                name: $(el).text().trim(),
                path: el.attribs.href,
                releaseTime: dayjs(rel || "2 days ago").format("YYYY-MM-DD"),
                chapterNumber: idx + 1
              });
            });
            return {
              path: novelPath,
              name: $("h1.title").text().trim(),
              author: $(".author").text().trim(),
              status: novelStatus_1.NovelStatus.Ongoing,
              genres: $(".tags span").map((_, s) => $(s).text().trim()).toArray(),
              summary: $(".synopsis p").text().trim(),
              cover: $(".cover img").attr("src"),
              chapters: chapters
            };
          }
          async parseChapter(chapterPath) {
            const html = await (0, fetch_1.fetchText)(this.site + chapterPath);
            const $ = (0, cheerio_1.load)(html);
            $("#chapter-body .ad").remove();
            return $("#chapter-body").html();
          }
        }
        exports.default = new DemoNovelPlugin();
        """.trimIndent()

    private val sampleMangaPlugin =
        """
        "use strict";
        const cheerio = require("cheerio");
        const { fetchText } = require("@libs/fetch");
        class DemoMangaPlugin {
          constructor() {
            this.id = "demo.manga";
            this.name = "Demo Manga";
            this.version = "2.0.0";
            this.site = "https://manga.example.com";
            this.lang = "English";
            this.kind = "manga";
          }
          async popularNovels(pageNo) {
            return [{ name: "Shadow Horizon", path: "/series/shadow-horizon", cover: "/covers/sh.jpg" }];
          }
          async searchNovels(term) {
            return [];
          }
          async parseNovel(path) {
            return {
              path,
              name: "Shadow Horizon",
              author: "K. Sato",
              status: "Ongoing",
              chapters: [{ name: "Chapter 1: Awaken", path: "/read/shadow-horizon/1", chapterNumber: 1 }]
            };
          }
          async parseChapter(chapterPath) {
            const html = await fetchText(this.site + chapterPath);
            return html;
          }
        }
        module.exports = new DemoMangaPlugin();
        """.trimIndent()

    @Test
    fun runsCompiledLnReaderNovelPluginEndToEnd(): Unit =
        runBlocking {
            val capturedRequests = mutableListOf<Triple<String, String, Map<String, String>>>()
            val runtime =
                PluginRuntime(
                    storageBackend = InMemoryPluginStorage(),
                    cookieProvider = { "cf_clearance=ok" },
                    transport = { url, method, headers, body ->
                        capturedRequests += Triple(url, method, headers)
                        val payload =
                            when {
                                url.contains("/list") ->
                                    """
                                    <div class="book-card" href="/novel/star-forge">
                                      <a href="/novel/star-forge"><h3>Star Forge</h3></a>
                                      <img data-src="/img/star.jpg" />
                                    </div>
                                    """.trimIndent()
                                url.contains("/search") && method == "POST" ->
                                    """<a class="hit" href="/novel/star-forge">Star Forge (${body?.decodeToString()})</a>"""
                                url.contains("/novel/star-forge") ->
                                    """
                                    <h1 class="title">Star Forge</h1>
                                    <div class="author">A. Lin</div>
                                    <div class="tags"><span>Sci-Fi</span><span>Progression</span></div>
                                    <div class="synopsis"><p>A blacksmith charts a dying nebula.</p></div>
                                    <div class="cover"><img src="/img/star-big.jpg" /></div>
                                    <ul class="chapters">
                                      <li><a href="/ch/1">Ch 1: Sparks</a><span class="date">2025-11-04</span></li>
                                    </ul>
                                    """.trimIndent()
                                url.contains("/ch/1") ->
                                    """<div id="chapter-body"><p>The furnace roared.</p><div class="ad">Buy coins!</div><script>evil()</script></div>"""
                                else -> ""
                            }
                        HttpResponse(200, url, emptyMap(), payload)
                    },
                )

            val desc = runtime.inspectDescriptor(sampleLnReaderNovelPlugin)
            assertEquals("demo.novel", desc.id)
            assertEquals(PluginKind.NOVEL, desc.kind)
            assertEquals(2, desc.filters.size)
            assertEquals(PluginFilterType.PICKER, desc.filters.first().type)

            val popular =
                runtime.popularItems(
                    pluginId = desc.id,
                    scriptSource = sampleLnReaderNovelPlugin,
                    siteUrl = desc.site,
                    page = 1,
                    filterValues = mapOf("sort" to PluginFilterSelection.Picker("latest")),
                )
            assertEquals(1, popular.size)
            assertEquals("Star Forge", popular.first().name)
            assertEquals("https://novels.example.com/img/star.jpg", popular.first().cover)
            assertTrue(capturedRequests.any { it.first.contains("sort=latest") && it.third["Cookie"] == "cf_clearance=ok" })

            val searched = runtime.searchItems(desc.id, sampleLnReaderNovelPlugin, desc.site, "star forge", 1)
            assertEquals(1, searched.size)
            assertTrue(searched.first().name.contains("q=star+forge"))

            val details = runtime.parseNovelDetails(desc.id, sampleLnReaderNovelPlugin, desc.site, "/novel/star-forge")
            assertEquals("A. Lin", details.author)
            assertEquals(listOf("Sci-Fi", "Progression"), details.genres)
            assertEquals(1, details.chapters.size)
            assertEquals("Ch 1: Sparks", details.chapters.first().name)

            val chapterHtml = runtime.parseNovelChapter(desc.id, sampleLnReaderNovelPlugin, "/ch/1")
            assertTrue(chapterHtml.contains("The furnace roared."))
            assertFalse(chapterHtml.contains("Buy coins!"))
            assertFalse(chapterHtml.contains("evil()"))
        }

    @Test
    fun extractsMangaPagesAndRefererFromHtmlAndJsonPlugins(): Unit =
        runBlocking {
            val runtime =
                PluginRuntime(
                    storageBackend = InMemoryPluginStorage(),
                    cookieProvider = { null },
                    transport = { url, _, _, _ ->
                        HttpResponse(
                            200,
                            url,
                            emptyMap(),
                            """
                            <div class="reader">
                              <img data-src="/cdn/page-1.webp" />
                              <img src="https://cdn.example.com/page-2.jpg" />
                            </div>
                            """.trimIndent(),
                        )
                    },
                )
            val desc = runtime.inspectDescriptor(sampleMangaPlugin)
            assertEquals(PluginKind.MANGA, desc.kind)

            val pages = runtime.parseMangaPages(desc.id, sampleMangaPlugin, "/read/shadow-horizon/1")
            assertEquals(2, pages.size)
            assertEquals("https://manga.example.com/cdn/page-1.webp", pages[0].url)
            assertEquals("https://manga.example.com", pages[0].headers["Referer"])
            assertEquals("https://cdn.example.com/page-2.jpg", pages[1].url)
        }

    @Test
    fun blocksLocalhostAndFileUrlsInSandbox(): Unit =
        runBlocking {
            val ssrfPlugin =
                """
                const { fetchText } = require("@libs/fetch");
                exports.default = {
                  id: "bad.plugin",
                  name: "Bad",
                  version: "1.0.0",
                  site: "https://example.com",
                  popularNovels: async function () { return await fetchText("http://127.0.0.1:8080/secret"); },
                  searchNovels: async () => [],
                  parseNovel: async () => ({ chapters: [] }),
                  parseChapter: async () => ""
                };
                """.trimIndent()
            val runtime =
                PluginRuntime(
                    storageBackend = InMemoryPluginStorage(),
                    cookieProvider = { null },
                    transport = { url, _, _, _ -> HttpResponse(200, url, emptyMap(), "ok") },
                )
            val error =
                runCatching { runtime.popularItems("bad.plugin", ssrfPlugin, "https://example.com", 1) }
                    .exceptionOrNull()
            assertTrue(error?.message?.contains("Blocked") == true)
        }
}
