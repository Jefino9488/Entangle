package dev.entangle.app.core

import java.io.IOException
import java.net.SocketTimeoutException

/** Maps exceptions to the stable categories used by telemetry. */
internal object ErrorClassification {
    fun category(error: Throwable): String {
        val message = error.message?.lowercase().orEmpty()
        return when {
            error is SocketTimeoutException || message.contains("timeout") -> "timeout"
            error is IOException || message.contains("network") || message.contains("connect") -> "io_or_network"
            error is SecurityException || message.contains("auth") || message.contains("token") -> "auth_or_permission"
            message.contains("sqlite") || message.contains("database") -> "database"
            message.contains("pdf") -> "pdf_render"
            else ->
                error.javaClass.simpleName
                    .lowercase()
                    .ifBlank { "unknown" }
        }
    }
}
