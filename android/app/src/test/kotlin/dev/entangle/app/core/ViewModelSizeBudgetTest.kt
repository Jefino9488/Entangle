package dev.entangle.app.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ratchet for A-01 (ViewModel decomposition).
 *
 * The ViewModel is allowed to shrink as feature slices move out, but it must not grow back:
 * new behaviour belongs in an extracted holder/coordinator with its own tests.
 */
class ViewModelSizeBudgetTest {
    @Test
    fun entangleViewModelDoesNotGrow() {
        val source = File("src/main/kotlin/dev/entangle/app/core/EntangleViewModel.kt")
        assertTrue("Run this test from the app module; missing ${source.absolutePath}", source.isFile)

        val lines = source.readLines().size
        assertTrue(
            "EntangleViewModel is $lines lines (budget $BUDGET). Extract a feature slice instead of adding to it.",
            lines <= BUDGET,
        )
    }

    private companion object {
        // Lower this as slices move out. Raising it needs a justification in the commit.
        const val BUDGET = 3960
    }
}
