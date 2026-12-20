package dev.entangle.app.core

import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchTrailBuilderTest {
    @Test
    fun stepOrdersAreContiguousWhenAPanelHasNoSourcePassage() {
        val chain =
            listOf(
                panel("First", passage("p1", "Book One", page = 3)),
                panel("Skipped", source = null),
                panel("Third", passage("p3", "Book Two", page = null)),
            )

        val steps = ResearchTrailBuilder.steps(chain)

        assertEquals(listOf(0, 1), steps.map { it.stepOrder })
        assertEquals(listOf("p1", "p3"), steps.map { it.entityId })
        assertEquals(listOf("First", "Third"), steps.map { it.subtitle })
        assertEquals("Book One · p.3", steps.first().title)
        assertEquals("Book Two", steps.last().title)
    }

    @Test
    fun excerptsAreTrimmed() {
        val longText = "  " + "x".repeat(200) + "  "

        val step = ResearchTrailBuilder.steps(listOf(panel("Concept", passage("p1", "Book", text = longText)))).single()

        assertEquals(120, step.note.length)
        assertTrue(step.note.all { it == 'x' })
    }

    @Test
    fun titleDescribesSingleAndMultipleSteps() {
        val single = ResearchTrailBuilder.steps(listOf(panel("C", passage("p1", "Only Book", page = null))))
        assertEquals("Only Book", ResearchTrailBuilder.title(single))

        val multiple =
            ResearchTrailBuilder.steps(
                listOf(
                    panel("C", passage("p1", "First Book", page = null)),
                    panel("C", passage("p2", "Last Book", page = null)),
                ),
            )
        assertEquals("First Book → Last Book (2 steps)", ResearchTrailBuilder.title(multiple))
    }

    private companion object {
        fun panel(
            concept: String,
            source: SourcePassage?,
        ) = ReferencePanelState(
            concept = concept,
            references = emptyList(),
            selectedReferenceId = null,
            sourcePassage = source,
        )

        fun passage(
            id: String,
            documentTitle: String,
            page: Int? = 1,
            text: String = "excerpt",
        ) = SourcePassage(
            id = id,
            documentId = "doc-$id",
            documentTitle = documentTitle,
            editionId = "doc-$id:initial",
            section = null,
            pageNumber = page,
            ordinal = 0,
            text = text,
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )
    }
}
