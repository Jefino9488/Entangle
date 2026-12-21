package dev.entangle.app.data

import dev.entangle.app.domain.OpenRouterModel
import org.junit.Assert.assertEquals
import org.junit.Test

class OpenRouterCatalogFetchTest {
    private val model =
        OpenRouterModel(
            id = "m1",
            name = "Model",
            promptPrice = null,
            completionPrice = null,
            free = true,
            supportedParameters = emptyList(),
        )

    @Test
    fun notModifiedWithACacheReusesIt() {
        assertEquals(
            CatalogFetch.Reuse(listOf(model)),
            catalogFetch(listOf(model), OpenRouterResponse(body = "", etag = "e1", notModified = true)),
        )
    }

    @Test
    fun notModifiedWithoutACacheRefetches() {
        assertEquals(
            CatalogFetch.RetryUnconditional,
            catalogFetch(emptyList(), OpenRouterResponse(body = "", notModified = true)),
        )
    }

    @Test
    fun freshBodyIsParsedWithItsEtag() {
        assertEquals(
            CatalogFetch.Parse("{}", "etag-1"),
            catalogFetch(listOf(model), OpenRouterResponse(body = "{}", etag = "etag-1")),
        )
    }
}
