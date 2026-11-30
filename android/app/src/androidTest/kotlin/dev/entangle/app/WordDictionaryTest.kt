package dev.entangle.app

import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.WordDictionary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordDictionaryTest {
    @Test
    fun offlineLookupIncludesSpecialistTermsAndSpellingSuggestions() =
        runBlocking {
            val dictionary = WordDictionary(InstrumentationRegistry.getInstrumentation().targetContext.assets)
            val entry = dictionary.lookup("Hematopoietic")
            assertEquals("Hematopoietic", entry.first)
            assertTrue(entry.second.any { "formation of blood" in it.meaning && it.source == "Princeton WordNet 3.1" })
            val suggested = dictionary.lookup("hematopoieic")
            assertEquals("hematopoietic", suggested.first)
            assertEquals(entry.second, suggested.second)
            assertTrue(dictionary.lookup("photosynthesis").second.isNotEmpty())
            assertTrue(dictionary.lookup("qzzzzzz").second.isEmpty())
        }
}
