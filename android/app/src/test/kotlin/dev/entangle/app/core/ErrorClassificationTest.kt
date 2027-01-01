package dev.entangle.app.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class ErrorClassificationTest {
    @Test
    fun timeoutWinsOverGenericIo() {
        assertEquals("timeout", ErrorClassification.category(SocketTimeoutException("read timed out")))
        assertEquals("timeout", ErrorClassification.category(IllegalStateException("Request TIMEOUT")))
    }

    @Test
    fun ioAndNetworkErrorsAreGrouped() {
        assertEquals("io_or_network", ErrorClassification.category(IOException("broken pipe")))
        assertEquals("io_or_network", ErrorClassification.category(RuntimeException("network unreachable")))
        assertEquals("io_or_network", ErrorClassification.category(RuntimeException("failed to connect")))
    }

    @Test
    fun permissionDatabaseAndPdfAreDistinguished() {
        assertEquals("auth_or_permission", ErrorClassification.category(SecurityException("denied")))
        assertEquals("auth_or_permission", ErrorClassification.category(RuntimeException("bad token")))
        assertEquals("database", ErrorClassification.category(RuntimeException("SQLite busy")))
        assertEquals("database", ErrorClassification.category(RuntimeException("database locked")))
        assertEquals("pdf_render", ErrorClassification.category(RuntimeException("PDF page failed")))
    }

    @Test
    fun unknownFallsBackToTheClassSimpleName() {
        assertEquals("illegalargumentexception", ErrorClassification.category(IllegalArgumentException("nope")))
    }
}
