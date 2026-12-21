package dev.entangle.app.features.knowledge

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantMarkdownTest {
    @Test
    fun boldMarkersBecomeSpans() {
        val text = markdownToAnnotatedString("The **radial nerve** supplies the arm.")

        assertEquals("The radial nerve supplies the arm.", text.text)
        assertEquals(1, text.spanStyles.size)
        assertEquals(
            FontWeight.SemiBold,
            text.spanStyles
                .single()
                .item.fontWeight,
        )
    }

    @Test
    fun dashLinesBecomeBullets() {
        assertEquals("• one\n• two", markdownToAnnotatedString("- one\n- two").text)
    }

    @Test
    fun inlineCodeIsStyled() {
        val text = markdownToAnnotatedString("Call `search_library` first.")

        assertEquals("Call search_library first.", text.text)
        assertEquals(1, text.spanStyles.size)
    }

    @Test
    fun unmatchedMarkersStayLiteral() {
        assertTrue(markdownToAnnotatedString("a ** b").text.contains("**"))
        assertTrue(markdownToAnnotatedString("a ` b").text.contains("`"))
    }
}
