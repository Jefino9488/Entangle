package dev.entangle.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookCoverExtractTest {
    @Test
    fun firstImgSrcFindsEmbeddedCover() {
        val head = """<body><img class="cover" src="data:image/jpeg;base64,/9j/abc"><h1>T</h1>"""
        assertEquals("data:image/jpeg;base64,/9j/abc", firstImgSrc(head))
        assertNull(firstImgSrc("<p>no image</p>"))
    }

    @Test
    fun bylineAuthorPrefersMetaThenByline() {
        val meta = """<meta name="author" content="Jane Writer"/>"""
        assertEquals("Jane Writer", parseHtmlBylineAuthor(meta))
        val byline = """<div class="byline">John Doe · 42 chapters</div>"""
        assertEquals("John Doe", parseHtmlBylineAuthor(byline))
        assertNull(parseHtmlBylineAuthor("<p>nothing</p>"))
    }
}
