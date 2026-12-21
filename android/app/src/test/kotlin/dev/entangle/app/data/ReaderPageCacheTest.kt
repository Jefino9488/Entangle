package dev.entangle.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderPageCacheTest {
    private val cache = ReaderPageCache<String, String>(maxBytes = 10) { it.length.toLong() }

    @Test
    fun staysUnderTheByteBudget() {
        cache["a"] = "12345"
        cache["b"] = "12345"
        cache["c"] = "12345"

        assertEquals(10L, cache.sizeBytes)
        assertNull(cache["a"])
        assertEquals("12345", cache["b"])
        assertEquals("12345", cache["c"])
    }

    @Test
    fun leastRecentlyUsedEntryIsEvictedFirst() {
        cache["a"] = "1234"
        cache["b"] = "1234"
        cache["a"] // touch a so b becomes the oldest

        cache["c"] = "1234"

        assertEquals("1234", cache["a"])
        assertNull(cache["b"])
    }

    @Test
    fun replacingAKeyUpdatesTheByteCount() {
        cache["a"] = "12345"
        cache["a"] = "12"

        assertEquals(2L, cache.sizeBytes)
    }

    @Test
    fun removeWhereAdjustsTheByteCount() {
        cache["a"] = "123"
        cache["b"] = "456"

        cache.removeWhere { it == "a" }

        assertNull(cache["a"])
        assertEquals(3L, cache.sizeBytes)
    }

    @Test
    fun anOversizedEntryEvictsItself() {
        cache["big"] = "12345678901"

        assertNull(cache["big"])
        assertEquals(0L, cache.sizeBytes)
    }
}
