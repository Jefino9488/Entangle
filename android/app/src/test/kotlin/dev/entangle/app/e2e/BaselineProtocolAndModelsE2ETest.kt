package dev.entangle.app.e2e

import dev.entangle.app.core.AppState
import dev.entangle.app.data.LocalLibraryRepository
import dev.entangle.app.data.OpenRouterProtocol
import dev.entangle.app.domain.CitationEvidence
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.OpenRouterModel
import dev.entangle.app.domain.OpenRouterSettings
import dev.entangle.app.domain.ReferencePanelState
import dev.entangle.app.domain.SourceLocation
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineProtocolAndModelsE2ETest {
    @Test
    fun quotationNormalizesWhitespaceAndComputesUtf8Offsets() {
        val text = "Café   solar\tmicrogrids\nstabilize regional grid voltage efficiently."
        val passage =
            passage(
                id = "p-utf8",
                text = text,
                startOffset = 100,
            )

        val citation =
            OpenRouterProtocol.quotation(
                passage = passage,
                quote = "  solar microgrids stabilize regional grid  ",
                origin = true,
            )

        assertNotNull(citation)
        val result = citation!!
        assertEquals("solar\tmicrogrids\nstabilize regional grid", result.quote)
        assertTrue(result.fromReadingPassage)

        // "Café   " is 5 bytes ("Caf" + 2-byte 'é') + 3 spaces = 8 bytes from passage startOffset 100.
        val expectedStartByte = 100 + "Café   ".toByteArray(Charsets.UTF_8).size
        val expectedEndByte =
            expectedStartByte + result.quote.toByteArray(Charsets.UTF_8).size
        assertEquals(expectedStartByte, result.startOffset)
        assertEquals(expectedEndByte, result.endOffset)
    }

    @Test
    fun quotationEnforcesLengthAndDistinctWordBounds() {
        val multiWordUnit = "alpha beta gamma delta epsilon "
        val maxBoundaryQuote = multiWordUnit.repeat(16) + "zeta"
        val tooLongQuote = "$maxBoundaryQuote eta"
        val text =
            "Alpha alpha alpha alpha. " +
                "Orbital transfer maneuvers reduce propellant mass significantly. " +
                "$tooLongQuote boundary end."
        val passage = passage(id = "p-bounds", text = text)

        // Shorter than 20 characters -> rejected.
        assertNull(OpenRouterProtocol.quotation(passage, "Orbital transfer", false))

        // >= 20 chars but fewer than 4 distinct words -> rejected.
        assertNull(OpenRouterProtocol.quotation(passage, "Alpha alpha alpha alpha", false))

        // > 500 chars with >= 4 distinct words present verbatim -> rejected strictly due to 500-char upper bound.
        assertEquals(504, tooLongQuote.length)
        assertNull(OpenRouterProtocol.quotation(passage, tooLongQuote, false))

        // Exact 500-char multi-word boundary -> accepted.
        assertEquals(500, maxBoundaryQuote.length)
        val boundaryResult = OpenRouterProtocol.quotation(passage, maxBoundaryQuote, true)
        assertNotNull(boundaryResult)
        assertEquals(500, boundaryResult!!.quote.length)
        assertTrue(boundaryResult.fromReadingPassage)

        // Valid 4+ distinct words within 20..500 chars -> accepted with origin=false.
        val valid =
            OpenRouterProtocol.quotation(
                passage,
                "Orbital transfer maneuvers reduce propellant mass",
                false,
            )
        assertNotNull(valid)
        assertFalse(valid!!.fromReadingPassage)
    }

    @Test
    fun quotationAppliesNegationPrefixGuardWithinSentenceBoundary() {
        val text =
            "The controller did not guarantee synchronous consensus recovery across partitions. " +
                "However, raft consensus replicas preserve log durability across restarts."
        val passage = passage(id = "p-neg", text = text)

        // Preceded by "not" in the same sentence within 120 chars -> rejected if quote omits negation.
        assertNull(
            OpenRouterProtocol.quotation(
                passage,
                "guarantee synchronous consensus recovery across partitions",
                true,
            ),
        )

        // Quote includes the negation itself -> accepted.
        assertNotNull(
            OpenRouterProtocol.quotation(
                passage,
                "did not guarantee synchronous consensus recovery",
                true,
            ),
        )

        // Next sentence after ". " resets boundary -> accepted without negation.
        assertNotNull(
            OpenRouterProtocol.quotation(
                passage,
                "raft consensus replicas preserve log durability",
                true,
            ),
        )
    }

    @Test
    fun reviewInputEnforcesCandidateAndPassageBudgetCaps() {
        val focus = passage(id = "s-0", text = "S".repeat(900))
        val ctx1 = passage(id = "s-1", text = "C".repeat(700))
        val ctxDup = passage(id = "s-0", text = "Duplicate ID must be deduplicated")
        val ctxOverTotal = passage(id = "s-2", text = "O".repeat(500))
        val ctxOverSingle = passage(id = "s-3", text = "X".repeat(1801))

        val candidates =
            (0 until 8).map { idx ->
                val targetContext =
                    listOf(
                        passage(id = "tc-$idx-a", text = "A".repeat(800)),
                        passage(id = "tc-$idx-b", text = "B".repeat(700)),
                        passage(id = "tc-$idx-c", text = "D".repeat(600)),
                    )
                ContextualReference(
                    id = "ref-$idx",
                    documentTitle = "Doc $idx",
                    location =
                        SourceLocation(
                            documentId = "doc-$idx",
                            editionId = "doc-$idx:initial",
                            section = "Section $idx",
                            pageNumber = idx + 1,
                            startOffset = 0,
                            endOffset = 100,
                            extractionMethod = "plain",
                            processingVersion = "v2",
                            passageOrdinal = idx,
                        ),
                    excerpt = "E".repeat(600),
                    explanation = "Shared structural terms",
                    relationshipType = "CONTEXTUAL_TEXT_MATCH",
                    verificationStatus = "contextual-match-unreviewed",
                    context = targetContext,
                    score = 1.0 - idx * 0.05,
                )
            }

        val input =
            OpenRouterProtocol.ReviewInput(
                source = focus,
                context = listOf(ctx1, ctxDup, ctxOverTotal, ctxOverSingle),
                candidates = candidates,
            )

        assertEquals(3, OpenRouterProtocol.MAX_CANDIDATES)
        assertEquals(3, input.references.size)
        assertEquals(listOf("s-0", "s-1"), input.sources.map { it.id })
        assertEquals(1400, input.sources.sumOf { it.text.length })

        val evidence = input.evidenceFor(0)
        assertEquals(listOf("ref-0", "tc-0-a"), evidence.map { it.id })
        assertEquals(1400, evidence.sumOf { it.text.length })

        // Keep the principal passage within the budget, with context after it.
        val oversizedSource =
            OpenRouterProtocol.ReviewInput(
                source = passage(id = "oversized", text = "Z".repeat(1801)),
                context = listOf(passage(id = "ok", text = "Valid short context passage")),
                candidates = emptyList(),
            )
        assertEquals(listOf("oversized", "ok"), oversizedSource.sources.map { it.id })
        assertEquals(
            1050,
            oversizedSource.sources
                .first()
                .text.length,
        )
    }

    @Test
    fun priceLabelFormatsFreePaidAndVariableModels() {
        val freeModel =
            OpenRouterModel(
                id = "m/free",
                name = "Free Model",
                promptPrice = "0",
                completionPrice = "0",
                free = true,
                supportedParameters = listOf("structured_outputs"),
                requestPrice = "0",
            )
        val paidModel =
            OpenRouterModel(
                id = "m/paid",
                name = "Paid Model",
                promptPrice = "0.0000015",
                completionPrice = "0.000006",
                free = false,
                supportedParameters = emptyList(),
                requestPrice = "0",
            )
        val variableModelMissing =
            OpenRouterModel(
                id = "m/var-null",
                name = "Var Null",
                promptPrice = null,
                completionPrice = "0.000002",
                free = false,
                supportedParameters = emptyList(),
            )
        val variableModelNegative =
            OpenRouterModel(
                id = "m/var-neg",
                name = "Var Neg",
                promptPrice = "-0.000001",
                completionPrice = "0.000002",
                free = false,
                supportedParameters = emptyList(),
            )

        assertEquals("Free", OpenRouterProtocol.priceLabel(freeModel))
        assertEquals(
            "$1.5 input / $6 output per million tokens",
            OpenRouterProtocol.priceLabel(paidModel),
        )
        assertEquals("Variable pricing", OpenRouterProtocol.priceLabel(variableModelMissing))
        assertEquals("Variable pricing", OpenRouterProtocol.priceLabel(variableModelNegative))
    }

    // Behavioral E2E for DocumentRepository, ReferenceRepository, LocalLibraryRepository, and EntangleViewModel
    // runs in E2E-3 post-M4 dependency injection; baseline E2E-1 verifies pure-Kotlin static metadata,
    // AppState() defaults, and Models.kt value semantics.
    @Test
    fun supportedTypesAppStateDefaultsAndModelSemanticsWorkOnJvm() {
        val expectedMimeTypes =
            setOf(
                "application/pdf",
                "application/epub+zip",
                "application/vnd.comicbook+zip",
                "application/x-fictionbook+xml",
                "text/plain",
                "text/markdown",
                "text/html",
                "application/xhtml+xml",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            )
        assertEquals(expectedMimeTypes, LocalLibraryRepository.supportedTypes)

        val settings = OpenRouterSettings()
        assertFalse(settings.enabled)
        assertTrue(settings.freeOnly)
        assertEquals("", settings.modelId)
        assertFalse(settings.hasKey)
        val enabledSettings = settings.copy(enabled = true, modelId = "m/free", hasKey = true)
        assertTrue(enabledSettings.enabled)
        assertTrue(enabledSettings.freeOnly)
        assertEquals("m/free", enabledSettings.modelId)
        assertNotEquals(settings, enabledSettings)

        val defaults = AppState()
        assertTrue(defaults.loading)
        assertTrue(defaults.documents.isEmpty())
        assertTrue(defaults.concepts.isEmpty())
        assertEquals(null, defaults.graphConcept)
        assertEquals(OpenRouterSettings(), defaults.openRouter)
        assertNull(defaults.error)

        val doc =
            LibraryDocument(
                id = "doc-1",
                title = "Coastal Hydrology",
                localPath = "/tmp/hydro.txt",
                mediaType = "text/plain",
            )
        assertEquals(0, doc.pageIndex)
        assertEquals(0, doc.scrollOffset)
        assertEquals("pending", doc.ingestionState)
        assertEquals(0, doc.indexedPassages)
        assertNull(doc.error)
        assertNull(doc.categoryId)
        assertNull(doc.lastReadAt)
        val updatedDoc = doc.copy(pageIndex = 4, scrollOffset = 320, ingestionState = "ready", indexedPassages = 12)
        assertEquals(4, updatedDoc.pageIndex)
        assertEquals(320, updatedDoc.scrollOffset)
        assertEquals("ready", updatedDoc.ingestionState)
        assertEquals(0, doc.pageIndex)

        val sourcePassage = passage(id = "p-1", text = "Watershed runoff models calibrate soil saturation.", startOffset = 10)
        val unpaginatedPassage = sourcePassage.copy(section = null, pageNumber = null, startOffset = null, endOffset = null)
        assertEquals(sourcePassage, sourcePassage.copy())
        assertNotEquals(sourcePassage, unpaginatedPassage)
        assertNull(unpaginatedPassage.pageNumber)
        assertNull(unpaginatedPassage.startOffset)
        val evidenceA =
            CitationEvidence(
                passage = sourcePassage,
                quote = "Watershed runoff models calibrate",
                startOffset = 10,
                endOffset = 43,
                fromReadingPassage = true,
            )
        val evidenceB = evidenceA.copy(fromReadingPassage = false)
        assertEquals(evidenceA, evidenceA.copy())
        assertNotEquals(evidenceA, evidenceB)

        val panel =
            ReferencePanelState(
                concept = "Watershed Runoff",
                references = emptyList(),
                selectedReferenceId = null,
            )
        assertFalse(panel.isLoading)
        assertNull(panel.error)
        assertNull(panel.sourcePassage)
        assertFalse(panel.reviewLoading)
        assertNull(panel.reviewNotice)
        assertNull(panel.retrievalMillis)
        assertFalse(panel.cacheHit)
    }

    private fun passage(
        id: String,
        text: String,
        startOffset: Int? = 0,
    ) = SourcePassage(
        id = id,
        documentId = "doc-source",
        documentTitle = "Source Document",
        editionId = "doc-source:initial",
        section = "Section 1",
        pageNumber = 1,
        ordinal = 0,
        text = text,
        startOffset = startOffset,
        endOffset = startOffset?.plus(text.toByteArray(Charsets.UTF_8).size),
        extractionMethod = "plain",
        processingVersion = "entangle-keyphrases-v2",
    )
}
