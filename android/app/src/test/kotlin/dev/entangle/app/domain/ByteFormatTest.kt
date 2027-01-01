package dev.entangle.app.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class ByteFormatTest {
    @Test
    fun smallCountsStayInBytes() {
        assertEquals("0 B", formatBinarySize(0))
        assertEquals("1023 B", formatBinarySize(1023))
    }

    @Test
    fun usesBinaryUnits() {
        assertEquals("1.0 KiB", formatBinarySize(1024))
        assertEquals("1.5 KiB", formatBinarySize(1536))
        assertEquals("512.0 MiB", formatBinarySize(512L * 1024 * 1024))
        assertEquals("2.0 GiB", formatBinarySize(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun capsAtTheLargestUnit() {
        assertEquals("1024.0 TiB", formatBinarySize(1024L * 1024 * 1024 * 1024 * 1024))
    }
}
