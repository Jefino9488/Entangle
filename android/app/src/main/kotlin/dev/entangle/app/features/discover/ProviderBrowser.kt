package dev.entangle.app.features.discover

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderBrowser(
    request: CatalogueRequest,
    onPage: (CataloguePage) -> Unit,
    onOpen: (Uri) -> Unit,
    onFailure: () -> Unit,
) {
    val context = LocalContext.current
    val script =
        remember {
            context.assets
                .open("catalogue-books.js")
                .bufferedReader()
                .use { it.readText() }
        }
    val origin = request.provider
    var active by remember { mutableStateOf(true) }
    var browser by remember { mutableStateOf<WebView?>(null) }

    fun readPage(view: WebView) {
        val source = view.url ?: return
        if (!active || !origin.owns(source.toUri())) return
        view.evaluateJavascript(script) { value ->
            if (!active || view.url != source) return@evaluateJavascript
            val result = runCatching { JSONObject(value) }.getOrNull() ?: return@evaluateJavascript
            val page = runCatching { cataloguePage(origin, result) }.getOrNull() ?: return@evaluateJavascript
            if (page.books.isNotEmpty() || result.optBoolean("empty")) onPage(page)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            active = false
            browser?.stopLoading()
            browser?.destroy()
        }
    }
    Column(Modifier.fillMaxSize()) {
        TextButton(onClick = { browser?.let(::readPage) }, modifier = Modifier.fillMaxWidth()) { Text("Show books from this page") }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = {
                WebView(it).apply {
                    browser = this
                    settings.allowContentAccess = false
                    settings.allowFileAccess = false
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.setSupportMultipleWindows(false)
                    webViewClient =
                        object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                target: WebResourceRequest,
                            ): Boolean {
                                if (!target.isForMainFrame) return false
                                val uri = target.url
                                if (origin.owns(uri) && uri.pathSegments.firstOrNull() !in setOf("md5", "book")) return false
                                if (target.hasGesture() && uri.scheme == "https") onOpen(uri) else onFailure()
                                return true
                            }

                            override fun onPageFinished(
                                view: WebView,
                                url: String,
                            ) {
                                if (origin.owns(url.toUri())) {
                                    readPage(view)
                                    view.postDelayed({ if (active && view.url == url) readPage(view) }, 1200)
                                }
                            }

                            override fun onReceivedError(
                                view: WebView,
                                target: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                if (active && target.isForMainFrame) onFailure()
                            }
                        }
                    setDownloadListener { url, _, _, _, _ -> if (url.toUri().scheme == "https") onOpen(url.toUri()) }
                    loadUrl(request.siteUri().toString())
                }
            },
        )
    }
}
