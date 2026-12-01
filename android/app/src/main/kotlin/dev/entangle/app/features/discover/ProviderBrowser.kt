package dev.entangle.app.features.discover

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import org.json.JSONArray
import org.json.JSONObject

internal data class InterceptedDownload(
    val url: String,
    val filename: String,
    val cookies: String?,
    val userAgent: String?,
    val referer: String?,
)

private val FORMAT_SCAN_JS =
    """
    (() => {
      const seen = new Map();
      const anchors = Array.from(document.querySelectorAll('a[href*="/dl/"], a[href*="/converted"], a[data-extension], .addDownloadedBook'));
      for (const a of anchors) {
        const href = a.href || a.getAttribute('href');
        if (!href || href.startsWith('javascript:')) continue;
        let abs;
        try { abs = new URL(href, document.baseURI).href; } catch { continue; }
        const rawText = (a.innerText || a.getAttribute('data-extension') || a.getAttribute('title') || '').replace(/\s+/g, ' ').trim();
        const label = rawText.slice(0, 28) || 'Download';
        if (!seen.has(abs)) seen.set(abs, { url: abs, label });
        if (seen.size >= 8) break;
      }
      return JSON.stringify(Array.from(seen.values()));
    })();
    """.trimIndent()

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderBrowser(
    request: CatalogueRequest,
    onPage: (CataloguePage) -> Unit,
    onDirectDownload: (InterceptedDownload) -> Unit = {},
    onInspectUrl: (Uri) -> Unit = {},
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
            CookieManager.getInstance().flush()
            browser?.stopLoading()
            browser?.destroy()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { browser?.let(::readPage) }) { Text("Show books from this page") }
            TextButton(onClick = { browser?.loadUrl("https://${origin.host}/login") }) { Text("Account / Sign in") }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx ->
                WebView(ctx).apply {
                    browser = this
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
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
                                if (origin.owns(uri) && uri.pathSegments.firstOrNull() in setOf("md5", "book")) {
                                    onInspectUrl(uri)
                                    return true
                                }
                                if (origin.owns(uri) || uri.scheme == "https") return false
                                return true
                            }

                            override fun onPageFinished(
                                view: WebView,
                                url: String,
                            ) {
                                CookieManager.getInstance().flush()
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
                    setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                        val uri = url.toUri()
                        if (uri.scheme == "https") {
                            CookieManager.getInstance().flush()
                            val cookies =
                                CookieManager.getInstance().getCookie(url)
                                    ?: CookieManager.getInstance().getCookie("https://${origin.host}")
                            val guessed = URLUtil.guessFileName(url, contentDisposition, mimetype)
                            onDirectDownload(
                                InterceptedDownload(
                                    url = url,
                                    filename = guessed,
                                    cookies = cookies,
                                    userAgent = userAgent,
                                    referer = url,
                                ),
                            )
                        }
                    }
                    loadUrl(request.siteUri().toString())
                }
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InAppProviderBookSheet(
    title: String,
    initialUrl: String,
    fallbackHost: String,
    onDownloadIntercepted: (InterceptedDownload) -> Unit,
    onDismiss: () -> Unit,
) {
    var active by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var statusText by remember { mutableStateOf("Connecting in Entangle…") }
    var detectedFormats by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    DisposableEffect(initialUrl) {
        onDispose {
            active = false
            CookieManager.getInstance().flush()
            webView?.stopLoading()
            webView?.destroy()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { webView?.takeIf { it.canGoBack() }?.goBack() },
                    enabled = webView?.canGoBack() == true,
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                Column(Modifier.weight(1f)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    Text(
                        statusText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { webView?.reload() }) {
                    Icon(Icons.Default.Refresh, "Reload")
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, "Close")
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (detectedFormats.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    detectedFormats.forEach { (label, href) ->
                        AssistChip(
                            onClick = {
                                statusText = "Requesting $label…"
                                loading = true
                                webView?.loadUrl(href)
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webView = this
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            settings.allowContentAccess = false
                            settings.allowFileAccess = false
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.setSupportMultipleWindows(false)
                            webViewClient =
                                object : WebViewClient() {
                                    override fun onPageStarted(
                                        view: WebView,
                                        url: String,
                                        favicon: android.graphics.Bitmap?,
                                    ) {
                                        loading = true
                                        statusText =
                                            when {
                                                url.contains("/login", ignoreCase = true) -> "Sign in to download directly into Entangle"
                                                url.contains("/dl/", ignoreCase = true) -> "Starting file download…"
                                                else -> "Pick a format or tap Download below"
                                            }
                                    }

                                    override fun onPageFinished(
                                        view: WebView,
                                        url: String,
                                    ) {
                                        loading = false
                                        CookieManager.getInstance().flush()
                                        view.evaluateJavascript(FORMAT_SCAN_JS) { raw ->
                                            if (!active) return@evaluateJavascript
                                            val parsed =
                                                runCatching {
                                                    val arr = JSONArray(JSONObject("{\"a\":$raw}").getString("a"))
                                                    buildList {
                                                        for (i in 0 until arr.length()) {
                                                            val item = arr.getJSONObject(i)
                                                            val u = item.optString("url")
                                                            val l = item.optString("label")
                                                            if (u.startsWith("https://") && l.isNotBlank()) add(l to u)
                                                        }
                                                    }
                                                }.getOrDefault(emptyList())
                                            if (parsed.isNotEmpty()) detectedFormats = parsed
                                        }
                                    }
                                }
                            setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                                val uri = url.toUri()
                                if (uri.scheme == "https") {
                                    CookieManager.getInstance().flush()
                                    val cookies =
                                        CookieManager.getInstance().getCookie(url)
                                            ?: CookieManager.getInstance().getCookie("https://$fallbackHost")
                                    val guessed = URLUtil.guessFileName(url, contentDisposition, mimetype)
                                    val ext =
                                        when {
                                            guessed.contains('.') -> guessed.substringAfterLast('.')
                                            mimetype.contains("epub", ignoreCase = true) -> "epub"
                                            mimetype.contains("pdf", ignoreCase = true) -> "pdf"
                                            mimetype.contains("fb2", ignoreCase = true) -> "fb2"
                                            mimetype.contains("cbz", ignoreCase = true) -> "cbz"
                                            else -> "epub"
                                        }
                                    val safeTitle = "${sanitizeFileStem(title)}.$ext"
                                    val finalName =
                                        if (guessed.isNotBlank() &&
                                            !guessed.startsWith("download", ignoreCase = true) &&
                                            usableFilename(guessed)
                                        ) {
                                            guessed
                                        } else {
                                            safeTitle
                                        }
                                    statusText = "Downloading $finalName…"
                                    onDownloadIntercepted(
                                        InterceptedDownload(
                                            url = url,
                                            filename = finalName,
                                            cookies = cookies,
                                            userAgent = userAgent,
                                            referer = viewUrlOrNull(webView) ?: initialUrl,
                                        ),
                                    )
                                }
                            }
                            loadUrl(initialUrl)
                        }
                    },
                )
            }
        }
    }
}

private fun viewUrlOrNull(view: WebView?): String? = runCatching { view?.url }.getOrNull()
