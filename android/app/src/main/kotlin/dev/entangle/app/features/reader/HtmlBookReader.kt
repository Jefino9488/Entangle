package dev.entangle.app.features.reader

import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import dev.entangle.app.domain.ReadingSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val scriptBlockRegex = Regex("<script\\b[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE)

@Composable
internal fun HtmlBookReader(
    localPath: String,
    scrollOffset: Int,
    settings: ReadingSettings,
    onScrollChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = MaterialTheme.colorScheme.background.toArgb()
    val fgColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val accentColor = MaterialTheme.colorScheme.primary.toArgb()
    var styledHtml by remember(localPath, settings, bgColor, fgColor) { mutableStateOf<String?>(null) }
    var error by remember(localPath) { mutableStateOf<String?>(null) }

    LaunchedEffect(localPath, settings, bgColor, fgColor) {
        try {
            val raw =
                withContext(Dispatchers.IO) {
                    File(localPath).readText()
                }.replace(scriptBlockRegex, "")
            val bgHex = "#%06X".format(0xFFFFFF and bgColor)
            val fgHex = "#%06X".format(0xFFFFFF and fgColor)
            val accentHex = "#%06X".format(0xFFFFFF and accentColor)
            val fontFamily = if (settings.serif) "Georgia, serif" else "sans-serif"
            val style =
                """
                <style>
                html, body {
                  background-color: $bgHex !important;
                  color: $fgHex !important;
                  font-family: $fontFamily !important;
                  font-size: ${settings.fontSize.toInt()}px !important;
                  line-height: ${settings.lineSpacing} !important;
                  margin: 0 !important;
                  padding: 16px 18px 48px 18px !important;
                  max-width: 100% !important;
                  word-wrap: break-word !important;
                }
                img { max-width: 100% !important; height: auto !important; border-radius: 8px; }
                a { color: $accentHex !important; }
                h1, h2, h3 { line-height: 1.3; margin-top: 1.4em; color: $fgHex !important; }
                p { margin-bottom: 1em; }
                </style>
                """.trimIndent()
            styledHtml =
                if (raw.contains("</head>", ignoreCase = true)) {
                    raw.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "$style</head>")
                } else {
                    "<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>$style</head><body>$raw</body></html>"
                }
        } catch (_: Exception) {
            error = "Could not load HTML document."
        }
    }

    val html = styledHtml
    when {
        error != null ->
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            }
        html == null ->
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        else ->
            AndroidView(
                modifier = modifier.fillMaxSize().testTag("htmlReader"),
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(bgColor)
                        getSettings().apply {
                            @Suppress("SetJavaScriptEnabled")
                            javaScriptEnabled = false
                            allowFileAccess = false
                            allowContentAccess = false
                            builtInZoomControls = true
                            displayZoomControls = false
                        }
                        setOnScrollChangeListener { _, _, scrollY, _, _ ->
                            onScrollChanged(scrollY)
                        }
                        loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                        post { scrollTo(0, scrollOffset) }
                    }
                },
                update = { web ->
                    web.setBackgroundColor(bgColor)
                    if (web.tag != html.hashCode()) {
                        web.tag = html.hashCode()
                        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                    }
                },
            )
    }
}
