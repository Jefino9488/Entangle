package dev.entangle.app.features.discover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickNovelProvidersTest {
    @Test
    fun nestedDivChapterBodyDoesNotTruncateEarly() {
        val html =
            """
            <div id="chr-content" class="chr-c">
              <div class="system-box"><p>Status: Level 5</p></div>
              <p>Final paragraph stays intact.</p>
            </div>
            <div class="chr-nav"><a href="/next">Next</a></div>
            """.trimIndent()
        val body = extractReadNovelFullChapterBody(html)
        assertTrue(body.contains("Status: Level 5"))
        assertTrue(body.contains("Final paragraph stays intact."))
        assertFalse(body.contains("chr-nav"))
    }

    @Test
    fun extractsAllNovelMetadataAndNormalizesScore() {
        val html =
            """
            <div class="book"><img data-src="/media/cover.jpg" /></div>
            <div class="info">
              <div><h3>Author:</h3><a href="/a/guiltythree">GuiltyThree</a></div>
              <div><h3>Genre:</h3><a href="/g/action">Action</a>, <a href="/g/fantasy">Fantasy</a></div>
              <div><h3>Status:</h3><a href="/s/ongoing">ongoing</a></div>
            </div>
            <div class="small"><em><span itemprop="ratingValue">9.5</span> (<span itemprop="reviewCount">420</span> votes)</em></div>
            <div class="desc-text"><p>Growing up in poverty, Sunny never expected anything good.</p></div>
            """.trimIndent()
        val meta = extractAllNovelMetadata(html, baseHost = "https://novelping.com")
        assertEquals("GuiltyThree", meta.author)
        assertEquals("https://novelping.com/media/cover.jpg", meta.coverUrl)
        assertEquals(listOf("Action", "Fantasy"), meta.tags)
        assertEquals("Ongoing", meta.status)
        assertEquals(4.75f, meta.rating ?: 0f, 0.01f)
        assertEquals(420, meta.ratingCount)
        assertTrue(meta.description.contains("Sunny"))
    }

    @Test
    fun extractsProviderSpecificChapterBodiesAndStripsScripts() {
        val novelBuddy = extractNovelBuddyChapterBody("""<div class="novel-tts-content"><p>Line one.</p><script>bad()</script></div>""")
        assertTrue(novelBuddy.contains("Line one."))
        assertFalse(novelBuddy.contains("bad()"))

        val mvlempyr = extractMvlempyrChapterBody("""<div id="chapter"><span><p>Immortal path.</p></span></div>""")
        assertTrue(mvlempyr.contains("Immortal path."))

        val fwn =
            extractFreeWebNovelChapterBody(
                """<div id="article"><p>Sunny awakened.</p><div class="slot-frame">ad</div></div>""",
            )
        assertTrue(fwn.contains("Sunny awakened."))

        val wuxiaClick = extractWuxiaClickChapterBody("""<div class="chapter-content"><p>Martial soul.</p></div>""")
        assertTrue(wuxiaClick.contains("Martial soul."))

        val pawRead = extractPawReadChapterBody("""<div id="chapter_item"><p>+1 HP.</p></div>""")
        assertTrue(pawRead.contains("+1 HP."))

        val rofb = extractReadNovelFreeBookChapterBody("""<div class="content_novel"><p>Chapter text.</p></div>""")
        assertTrue(rofb.contains("Chapter text."))
    }

    @Test
    fun parsesGutenbergOpdsEntries() {
        val xml =
            """
            <feed>
              <entry>
                <title>Pride and Prejudice</title>
                <author><name>Austen, Jane</name></author>
                <link rel="subsection" href="/ebooks/1342.opds" />
              </entry>
            </feed>
            """.trimIndent()
        val books = parseGutenbergOpdsSearch(xml)
        assertEquals(1, books.size)
        assertEquals("Pride and Prejudice", books.first().title)
        assertEquals("Jane Austen", books.first().author)
        assertEquals("https://www.gutenberg.org/ebooks/1342.epub3.images", books.first().directFile?.url)
    }

    @Test
    fun compactNumberAndCatalogueFlagsWork() {
        assertEquals("3.3K", formatCompactNumber(3275))
        assertEquals("1.2M", formatCompactNumber(1_200_000))
        assertTrue(ArchiveCatalogue.Chikari.isNovelProvider)
        assertTrue(ArchiveCatalogue.NovelBuddy.isNovelProvider)
        assertTrue(ArchiveCatalogue.MVLEMPYR.isNovelProvider)
        assertFalse(ArchiveCatalogue.ZLibrary.isNovelProvider)
        assertFalse(ArchiveCatalogue.Gutenberg.isNovelProvider)
        assertTrue(providerSupportsReviews(ArchiveCatalogue.Chikari))
        assertFalse(providerSupportsReviews(ArchiveCatalogue.RoyalRoad))
    }
}
