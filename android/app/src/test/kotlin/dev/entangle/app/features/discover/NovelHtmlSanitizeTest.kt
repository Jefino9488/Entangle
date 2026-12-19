package dev.entangle.app.features.discover

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelHtmlSanitizeTest {
    @Test
    fun stripsScriptsStylesFramesAndInlineHandlers() {
        val dirty =
            """
            <p onclick="steal()">Chapter one.</p>
            <script>alert(1)</script>
            <style>.ad{display:block}</style>
            <iframe src="https://ads.example/x"></iframe>
            <a href="javascript:alert(1)">click</a>
            <ins>ad copy</ins>
            """.trimIndent()
        val clean = sanitizeNovelChapterBody(dirty)
        assertTrue(clean.contains("Chapter one."))
        assertFalse(clean.contains("script"))
        assertFalse(clean.contains("alert"))
        assertFalse(clean.contains("onclick"))
        assertFalse(clean.contains("iframe"))
        assertFalse(clean.contains("javascript:"))
        // <ins> ad blocks are stripped by the ReadNovelFull body extractor, not the
        // shared sanitizer; here we only require the shared guarantees above.
    }

    @Test
    fun keepsOrdinaryMarkupAndLinks() {
        val clean =
            sanitizeNovelChapterBody(
                """<h2>Chapter 2</h2><p>Text with <a href="#ch-1">toc</a> and <em>emphasis</em>.</p>""",
            )
        assertTrue(clean.contains("<h2>Chapter 2</h2>"))
        assertTrue(clean.contains("href=\"#ch-1\""))
        assertTrue(clean.contains("<em>emphasis</em>"))
    }

    @Test
    fun stripsSelfClosingScriptWithoutSwallowingLaterChapters() {
        val xhtml =
            """
            <script src="reader.js"/>
            <p>Chapter 1 text stays intact.</p>
            <style type="text/css"/>
            <p>Chapter 2 text stays intact.</p>
            <script>bad()</script>
            """.trimIndent()
        val clean = sanitizeNovelChapterBody(xhtml)
        assertTrue(clean.contains("Chapter 1 text stays intact."))
        assertTrue(clean.contains("Chapter 2 text stays intact."))
        assertFalse(clean.contains("reader.js"))
        assertFalse(clean.contains("bad()"))
    }
}
