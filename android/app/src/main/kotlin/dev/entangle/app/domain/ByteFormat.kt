package dev.entangle.app.domain

import java.util.Locale

private val BINARY_UNITS = listOf("KiB", "MiB", "GiB", "TiB")

/**
 * Formats a byte count with explicit binary (1024-based) units.
 *
 * Storage limits in the app are binary (for example the 512 MiB model cap), so every screen uses
 * this one formatter instead of dividing by 1,000,000 in some places and 1024 in others. The locale
 * is fixed so the decimal separator does not change with the device language.
 */
fun formatBinarySize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < BINARY_UNITS.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.US, "%.1f %s", value, BINARY_UNITS[unit])
}
