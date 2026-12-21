package dev.entangle.app

import android.graphics.Bitmap
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.entangle.app.features.reader.PaperPage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PaperPageTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun backwardDragLaysThePreviousPrintedFaceOverTheStationaryCurrentPage() {
        val current = Color.Blue
        val previous = Color.Red
        var requested = 0
        compose.setContent {
            PaperPage(
                bitmap = sheet(current),
                pageIndex = 1,
                bounds = emptyList(),
                showConnections = false,
                fold = true,
                onConnection = {},
                onToggleControls = {},
                modifier = Modifier.size(250.dp, 350.dp),
                pageCount = 2,
                neighbors = mapOf(0 to sheet(previous)),
                linkedPassages = emptySet(),
                ready = true,
                onWord = {},
                onTurnPage = { requested = it },
            )
        }
        val page = compose.onNodeWithTag("pdfPage")
        page.performTouchInput {
            down(Offset(width * .10f, height * .55f))
            moveTo(Offset(width * .65f, height * .55f), delayMillis = 200)
        }
        val partial = compose.onNodeWithTag("paperUnturn").captureToImage().toPixelMap()
        assertEquals(previous.toArgb(), partial[(partial.width * .40f).toInt(), partial.height / 2].toArgb())
        assertEquals(current.toArgb(), partial[(partial.width * .80f).toInt(), partial.height / 2].toArgb())

        page.performTouchInput {
            moveTo(Offset(width * .14f, height * .55f), delayMillis = 180)
        }
        val reversed = compose.onNodeWithTag("paperUnturn").captureToImage().toPixelMap()
        assertEquals(current.toArgb(), reversed[(reversed.width * .40f).toInt(), reversed.height / 2].toArgb())
        page.performTouchInput { up() }
        compose.runOnIdle { assertEquals(0, requested) }

        page.performTouchInput {
            down(Offset(width * .10f, height * .55f))
            moveTo(Offset(width * .66f, height * .57f), delayMillis = 160)
            up()
        }
        compose.runOnIdle { assertEquals(-1, requested) }
    }

    private fun sheet(color: Color): Bitmap = Bitmap.createBitmap(250, 350, Bitmap.Config.ARGB_8888).apply { eraseColor(color.toArgb()) }
}
