package dev.entangle.app.features.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.entangle.app.R
import dev.entangle.app.data.EpubChapter
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ReadingSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class EpubNavigationCommand(
    val id: Long,
    val page: Int? = null,
    val anchor: String? = null,
    val scrollFraction: Float? = null,
)

internal data class EpubSearchRequest(
    val id: Long,
    val query: String,
)

internal data class EpubSearchHit(
    val snippet: String,
    val chapterTitle: String,
    val pageIndex: Int,
)

internal data class EpubSelectionInfo(
    val text: String,
    val topFraction: Float,
    val bottomFraction: Float,
)

internal data class EpubTypographyStyle(
    val fontFamily: String,
    val fontWeight: Int,
    val fontSizePx: Int,
    val lineSpacing: Float,
    val textAlignCss: String,
    val hyphensCss: String,
    val horizontalPadPx: Int,
    val twoPageLandscape: Boolean,
)

internal fun resolveEpubStyle(settings: ReadingSettings): EpubTypographyStyle {
    val fontFamily =
        when (settings.fontFace) {
            "literata" -> "'Literata', 'Bookerly', 'Noto Serif', 'Palatino', serif"
            "serif" -> "'Noto Serif', 'Georgia', serif"
            "sans" -> "'Roboto', system-ui, sans-serif"
            "mono" -> "'JetBrains Mono', 'Roboto Mono', monospace"
            else -> "'Merriweather', 'Noto Serif', 'Georgia', serif"
        }
    val effectiveAlign =
        when (settings.textAlign) {
            "justify" -> "justify"
            "left" -> "left"
            else -> if (settings.justifyText) "justify" else "initial"
        }
    val hyphens = if (settings.textAlign == "left") "none" else "auto"
    val marginPx =
        when (settings.pageMargins) {
            "compact" -> 12
            "wide" -> 30
            else -> 20
        }
    return EpubTypographyStyle(
        fontFamily = fontFamily,
        fontWeight = settings.normalized().fontWeight,
        fontSizePx = settings.fontSize.toInt().coerceIn(12, 34),
        lineSpacing = settings.lineSpacing.coerceIn(1.0f, 2.2f),
        textAlignCss = effectiveAlign,
        hyphensCss = hyphens,
        horizontalPadPx = marginPx,
        twoPageLandscape = settings.twoPageLandscape,
    )
}

/**
 * WebView subclass that keeps selection drag handles intact while suppressing the
 * heavyweight Android floating text menu so Entangle renders its own clean bar.
 */
internal class EntangleReaderWebView(
    context: Context,
    var suppressFloatingMenu: () -> Boolean = { true },
) : WebView(context) {
    override fun startActionMode(
        callback: ActionMode.Callback?,
        type: Int,
    ): ActionMode? {
        if (callback == null || !suppressFloatingMenu()) {
            return super.startActionMode(callback, type)
        }
        val wrapped =
            object : ActionMode.Callback2() {
                override fun onCreateActionMode(
                    mode: ActionMode?,
                    menu: Menu?,
                ): Boolean = true

                override fun onPrepareActionMode(
                    mode: ActionMode?,
                    menu: Menu?,
                ): Boolean {
                    menu?.clear()
                    return true
                }

                override fun onActionItemClicked(
                    mode: ActionMode?,
                    item: MenuItem?,
                ): Boolean = false

                override fun onDestroyActionMode(mode: ActionMode?) {
                    callback.onDestroyActionMode(mode)
                }

                override fun onGetContentRect(
                    mode: ActionMode?,
                    view: View?,
                    outRect: Rect?,
                ) {
                    outRect?.setEmpty()
                }
            }
        return super.startActionMode(wrapped, type)
    }
}

/**
 * Book-style paged EPUB reading inside a WebView: streams through a synthetic
 * local origin (`https://entangle.local/...`), flows across exact CSS columns
 * (1-column portrait, optional 2-page spread in landscape), computes chapter
 * page numbers, supports persistent highlights, custom selection toolbar, and search.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun EpubPagedReader(
    localPath: String,
    epubPath: String? = null,
    initialPage: Int,
    settings: ReadingSettings,
    chapters: List<EpubChapter> = emptyList(),
    annotations: List<ReaderAnnotation> = emptyList(),
    navigationCommand: EpubNavigationCommand? = null,
    searchRequest: EpubSearchRequest? = null,
    clearSelectionSeq: Long = 0L,
    activeTtsSnippet: String? = null,
    activeTtsPassageAnchor: String? = null,
    onPageChanged: (Int) -> Unit,
    onPageStateChanged: (page: Int, totalPages: Int) -> Unit = { _, _ -> },
    onChapterPagesChanged: (Map<String, Int>) -> Unit = {},
    onAdjacentPagesChanged: (prevSnippet: String, nextSnippet: String) -> Unit = { _, _ -> },
    onVisibleTextChanged: (String) -> Unit = {},
    onSelectionChanged: (EpubSelectionInfo?) -> Unit = {},
    onAnnotationClicked: (String) -> Unit = {},
    onSearchResults: (List<EpubSearchHit>) -> Unit = {},
    onToggleControls: () -> Unit = {},
    onPaginationFailed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val bgColor = MaterialTheme.colorScheme.background.toArgb()
    val fgColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val accentColor = MaterialTheme.colorScheme.primary.toArgb()

    val bgHex = remember(bgColor) { "#%06X".format(0xFFFFFF and bgColor) }
    val fgHex = remember(fgColor) { "#%06X".format(0xFFFFFF and fgColor) }
    val accentHex = remember(accentColor) { "#%06X".format(0xFFFFFF and accentColor) }
    val typo = remember(settings) { resolveEpubStyle(settings) }

    val latestOnPageChanged by rememberUpdatedState(onPageChanged)
    val latestOnPageStateChanged by rememberUpdatedState(onPageStateChanged)
    val latestOnChapterPagesChanged by rememberUpdatedState(onChapterPagesChanged)
    val latestOnAdjacentPagesChanged by rememberUpdatedState(onAdjacentPagesChanged)
    val latestOnVisibleTextChanged by rememberUpdatedState(onVisibleTextChanged)
    val latestOnSelectionChanged by rememberUpdatedState(onSelectionChanged)
    val latestOnAnnotationClicked by rememberUpdatedState(onAnnotationClicked)
    val latestOnSearchResults by rememberUpdatedState(onSearchResults)
    val latestOnToggleControls by rememberUpdatedState(onToggleControls)
    val latestOnPaginationFailed by rememberUpdatedState(onPaginationFailed)

    val session = remember(localPath, epubPath) { ReaderWebSession(epubZipPath = epubPath) }
    var sessionReady by remember(session) { mutableStateOf(false) }
    var pageLoaded by remember(session) { mutableStateOf(false) }
    var firstPainted by remember(session) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    val openFailedMessage = stringResource(R.string.reader_epub_open_failed)
    var webView by remember(session) { mutableStateOf<WebView?>(null) }
    var lastHandledCommandId by remember(session) { mutableLongStateOf(-1L) }
    var lastHandledSearchId by remember(session) { mutableLongStateOf(-1L) }
    var lastClearSelSeq by remember(session) { mutableLongStateOf(clearSelectionSeq) }

    val anchorsJson =
        remember(chapters) {
            JSONArray(chapters.map { it.anchor }).toString()
        }
    val annotationsJson =
        remember(annotations) {
            JSONArray()
                .apply {
                    annotations
                        .filter { it.kind in setOf("highlight", "note") && it.quote.isNotBlank() }
                        .forEach { ann ->
                            put(
                                JSONObject().apply {
                                    put("id", ann.id)
                                    put("quote", ann.quote)
                                    put("color", highlightCssColor(ann.color))
                                },
                            )
                        }
                }.toString()
        }

    DisposableEffect(session) {
        onDispose {
            webView?.stopLoading()
            webView?.destroy()
            webView = null
            session.close()
        }
    }

    LaunchedEffect(session) {
        try {
            val styleTag = buildEpubStyleTag(bgHex, fgHex, accentHex, typo)
            val scriptTag = buildEpubPagerScript(initialPage.coerceAtLeast(0), typo.horizontalPadPx, typo.twoPageLandscape)
            withContext(Dispatchers.IO) {
                session.setHtmlSource(File(localPath), styleTag, scriptTag)
            }
            sessionReady = true
        } catch (_: Exception) {
            error = openFailedMessage
        }
    }

    // Live typography/theme/margin update without reloading.
    LaunchedEffect(sessionReady, pageLoaded, webView, bgHex, fgHex, accentHex, typo) {
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || !pageLoaded) return@LaunchedEffect
        web.setBackgroundColor(bgColor)
        val cssJs =
            "window.__entangleUpdateStyle && window.__entangleUpdateStyle(" +
                "${JSONObject.quote(bgHex)},${JSONObject.quote(fgHex)},${JSONObject.quote(accentHex)}," +
                "${JSONObject.quote(typo.fontFamily)},${typo.fontWeight},${typo.fontSizePx}," +
                "${typo.lineSpacing},${JSONObject.quote(typo.textAlignCss)}," +
                "${JSONObject.quote(typo.hyphensCss)},${typo.horizontalPadPx},${typo.twoPageLandscape});"
        web.evaluateJavascript(cssJs, null)
    }

    // Sync chapters & persistent highlights when loaded or updated.
    LaunchedEffect(sessionReady, pageLoaded, webView, anchorsJson) {
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || !pageLoaded) return@LaunchedEffect
        web.evaluateJavascript("window.__entangleSetChapters && window.__entangleSetChapters($anchorsJson);", null)
    }

    LaunchedEffect(sessionReady, pageLoaded, webView, annotationsJson) {
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || !pageLoaded) return@LaunchedEffect
        web.evaluateJavascript("window.__entangleApplyHighlights && window.__entangleApplyHighlights($annotationsJson);", null)
    }

    LaunchedEffect(sessionReady, pageLoaded, webView, clearSelectionSeq) {
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || !pageLoaded || clearSelectionSeq == lastClearSelSeq) return@LaunchedEffect
        lastClearSelSeq = clearSelectionSeq
        web.evaluateJavascript("window.getSelection && window.getSelection().removeAllRanges();", null)
    }

    LaunchedEffect(sessionReady, pageLoaded, webView, activeTtsPassageAnchor, activeTtsSnippet) {
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || !pageLoaded) return@LaunchedEffect
        web.evaluateJavascript(
            "window.__entangleSetTtsHighlight && window.__entangleSetTtsHighlight(" +
                "${JSONObject.quote(activeTtsPassageAnchor ?: "")}, ${JSONObject.quote(activeTtsSnippet ?: "")});",
            null,
        )
    }

    // External page/TOC navigation commands.
    LaunchedEffect(sessionReady, webView, navigationCommand?.id) {
        val cmd = navigationCommand ?: return@LaunchedEffect
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || cmd.id == lastHandledCommandId) return@LaunchedEffect
        lastHandledCommandId = cmd.id
        when {
            cmd.page != null ->
                web.evaluateJavascript("window.__entangleGoToPage && window.__entangleGoToPage(${cmd.page});", null)
            !cmd.anchor.isNullOrBlank() ->
                web.evaluateJavascript(
                    "window.__entangleGoToAnchor && window.__entangleGoToAnchor(${JSONObject.quote(cmd.anchor)});",
                    null,
                )
        }
    }

    // Fast in-book DOM search (works even for unindexed / fast-read EPUBs).
    LaunchedEffect(sessionReady, pageLoaded, webView, searchRequest?.id) {
        val req = searchRequest ?: return@LaunchedEffect
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || !pageLoaded || req.id == lastHandledSearchId) return@LaunchedEffect
        lastHandledSearchId = req.id
        val query = req.query.trim()
        if (query.isEmpty()) {
            latestOnSearchResults(emptyList())
            return@LaunchedEffect
        }
        web.evaluateJavascript(
            "window.__entangleSearch && window.__entangleSearch(${JSONObject.quote(query)});",
        ) { raw ->
            val hits = parseEpubSearchHits(raw)
            latestOnSearchResults(hits)
        }
    }

    Box(modifier.fillMaxSize().testTag("epubPagedReader")) {
        when {
            error != null ->
                Text(
                    error.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center).padding(20.dp),
                )
            !sessionReady ->
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            else -> {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        EntangleReaderWebView(ctx).apply {
                            webView = this
                            setBackgroundColor(bgColor)
                            isHorizontalScrollBarEnabled = false
                            isVerticalScrollBarEnabled = false
                            getSettings().apply {
                                @Suppress("SetJavaScriptEnabled")
                                javaScriptEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                builtInZoomControls = false
                                displayZoomControls = false
                                loadsImagesAutomatically = true
                            }
                            webViewClient =
                                object : WebViewClient() {
                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): WebResourceResponse? = session.intercept(request)

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val uri = request?.url ?: return true
                                        return !session.isInternalUrl(uri)
                                    }

                                    override fun onPageFinished(
                                        view: WebView?,
                                        url: String?,
                                    ) {
                                        pageLoaded = true
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        err: android.webkit.WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            post { latestOnPaginationFailed() }
                                        }
                                    }
                                }
                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onPageChanged(
                                        newPage: Int,
                                        newTotal: Int,
                                    ) {
                                        val safePage = newPage.coerceAtLeast(0)
                                        val safeTotal = newTotal.coerceAtLeast(1)
                                        post {
                                            latestOnPageStateChanged(safePage, safeTotal)
                                            latestOnPageChanged(safePage)
                                        }
                                    }

                                    @JavascriptInterface
                                    fun onChapterPages(json: String) {
                                        val map =
                                            runCatching {
                                                val obj = JSONObject(json)
                                                buildMap<String, Int> {
                                                    obj.keys().forEach { key ->
                                                        put(key, obj.optInt(key, 0))
                                                    }
                                                }
                                            }.getOrDefault(emptyMap())
                                        post { latestOnChapterPagesChanged(map) }
                                    }

                                    @JavascriptInterface
                                    fun onAdjacentPages(
                                        prevText: String,
                                        nextText: String,
                                    ) {
                                        post { latestOnAdjacentPagesChanged(prevText, nextText) }
                                    }

                                    @JavascriptInterface
                                    fun onVisiblePageText(text: String) {
                                        post { latestOnVisibleTextChanged(text) }
                                    }

                                    @JavascriptInterface
                                    fun onSelectionChanged(
                                        selectedText: String,
                                        topFraction: Float,
                                        bottomFraction: Float,
                                    ) {
                                        val clean = selectedText.trim()
                                        val info =
                                            if (clean.isEmpty()) {
                                                null
                                            } else {
                                                EpubSelectionInfo(
                                                    text = clean,
                                                    topFraction = topFraction.coerceIn(0f, 1f),
                                                    bottomFraction = bottomFraction.coerceIn(0f, 1f),
                                                )
                                            }
                                        post { latestOnSelectionChanged(info) }
                                    }

                                    @JavascriptInterface
                                    fun onHighlightTapped(annotationId: String) {
                                        if (annotationId.isNotBlank()) {
                                            post { latestOnAnnotationClicked(annotationId) }
                                        }
                                    }

                                    @JavascriptInterface
                                    fun onToggleControls() {
                                        post { latestOnToggleControls() }
                                    }

                                    @JavascriptInterface
                                    fun onFirstPaint() {
                                        post { firstPainted = true }
                                    }

                                    @JavascriptInterface
                                    fun onPaginationFailed() {
                                        post {
                                            firstPainted = true
                                            latestOnPaginationFailed()
                                        }
                                    }
                                },
                                "EntanglePager",
                            )
                            tag = session.indexUrl
                            loadUrl(session.indexUrl)
                        }
                    },
                    update = { web ->
                        web.setBackgroundColor(bgColor)
                        if (web.tag != session.indexUrl) {
                            web.tag = session.indexUrl
                            pageLoaded = false
                            firstPainted = false
                            web.loadUrl(session.indexUrl)
                        }
                    },
                )
                if (!firstPainted) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }
        }
    }
}

private fun highlightCssColor(colorName: String): String =
    when (colorName.lowercase()) {
        "green", "sage", "#c7edcf" -> "rgba(129, 199, 132, 0.38)"
        "blue", "sky", "#cbe2fa" -> "rgba(100, 181, 246, 0.38)"
        "pink", "rose", "#f9c6d7" -> "rgba(244, 143, 177, 0.38)"
        else -> "rgba(255, 224, 102, 0.44)"
    }

private fun parseEpubSearchHits(rawEvaluateResult: String?): List<EpubSearchHit> {
    if (rawEvaluateResult.isNullOrBlank() || rawEvaluateResult == "null") return emptyList()
    return runCatching {
        val unescaped =
            if (rawEvaluateResult.startsWith("\"")) {
                JSONObject("{\"v\":$rawEvaluateResult}").getString("v")
            } else {
                rawEvaluateResult
            }
        val array = JSONArray(unescaped)
        buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                add(
                    EpubSearchHit(
                        snippet = obj.optString("snippet"),
                        chapterTitle = obj.optString("chapter"),
                        pageIndex = obj.optInt("page", 0).coerceAtLeast(0),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())
}

private fun buildEpubCssRules(
    bgHex: String,
    fgHex: String,
    accentHex: String,
    typo: EpubTypographyStyle,
    alignRule: String = if (typo.textAlignCss == "initial") "" else "text-align: ${typo.textAlignCss};",
): String =
    """
    html, body {
      margin: 0 !important;
      padding: 0 !important;
      width: 100% !important;
      height: 100% !important;
      overflow: hidden !important;
      background-color: $bgHex !important;
      -webkit-tap-highlight-color: transparent;
    }
    #entangle-viewport {
      position: fixed;
      inset: 0;
      overflow: hidden;
      background-color: $bgHex;
    }
    #entangle-content {
      position: relative;
      box-sizing: border-box;
      color: $fgHex !important;
      font-family: ${typo.fontFamily} !important;
      font-weight: ${typo.fontWeight};
      font-size: ${typo.fontSizePx}px !important;
      line-height: ${typo.lineSpacing} !important;
      $alignRule
      text-justify: inter-word;
      hyphens: ${typo.hyphensCss};
      -webkit-hyphens: ${typo.hyphensCss};
      hyphenate-limit-chars: 8 3 3;
      -webkit-hyphenate-limit-before: 3;
      -webkit-hyphenate-limit-after: 3;
      text-rendering: optimizeLegibility;
      column-fill: auto;
      overflow-wrap: break-word;
      word-wrap: break-word;
    }
    #entangle-content * {
      max-width: 100% !important;
      box-sizing: border-box !important;
    }
    #entangle-content figure, #entangle-content p {
      height: auto !important;
    }
    #entangle-content, #entangle-content p, #entangle-content div, #entangle-content span,
    #entangle-content li, #entangle-content dt, #entangle-content dd, #entangle-content td,
    #entangle-content th, #entangle-content blockquote, #entangle-content section,
    #entangle-content header, #entangle-content figure, #entangle-content figcaption {
      color: inherit !important;
      background-color: transparent !important;
    }
    #entangle-content mark.entangle-hl {
      color: inherit !important;
      border-radius: 3px;
      padding: 1px 0;
    }
    #entangle-content p { margin: 0 0 0.85em 0; }
    #entangle-content h1, #entangle-content h2, #entangle-content h3, #entangle-content h4 {
      color: $fgHex !important;
      text-align: left !important;
      line-height: 1.28;
      margin: 1.1em 0 0.55em 0;
      break-after: avoid;
    }
    #entangle-content h1 { font-size: 1.45em; }
    #entangle-content h2 { font-size: 1.25em; }
    #entangle-content h3 { font-size: 1.1em; }
    #entangle-content .entangle-book-header { text-align: center; margin-bottom: 1.2em; }
    #entangle-content .entangle-book-title { text-align: center !important; }
    #entangle-content .entangle-chapter { margin: 0; break-inside: auto; }
    #entangle-content img {
      max-width: 100% !important;
      max-height: calc(100vh - 128px) !important;
      width: auto !important;
      height: auto !important;
      object-fit: contain;
      border-radius: 6px;
      display: block;
      margin: 0.75em auto;
      break-inside: avoid;
      page-break-inside: avoid;
    }
    #entangle-content svg {
      max-width: 100% !important;
      max-height: calc(100vh - 128px) !important;
      width: 100%;
      height: auto;
      display: block;
      margin: 0.75em auto;
      break-inside: avoid;
      page-break-inside: avoid;
    }
    #entangle-content pre, #entangle-content code {
      background-color: rgba(128,128,128,0.12) !important;
      border-radius: 4px;
      white-space: pre-wrap;
    }
    #entangle-content mark.entangle-tts-hl { background-color: rgba(103, 80, 164, 0.28) !important; border-radius: 3px; }
    #entangle-content .entangle-tts-block { background-color: rgba(103, 80, 164, 0.14) !important; border-radius: 6px; }
    #entangle-content a { color: $accentHex !important; text-decoration: underline; }
    #entangle-content hr { border: none; border-top: 1px solid rgba(128,128,128,0.28); margin: 1.5em 0; }
    """.trimIndent()

private fun buildEpubStyleTag(
    bgHex: String,
    fgHex: String,
    accentHex: String,
    typo: EpubTypographyStyle,
): String = "<style id=\"entangle-style\">\n${buildEpubCssRules(bgHex, fgHex, accentHex, typo)}\n</style>"

private fun buildEpubPagerScript(
    initialPage: Int,
    initialMarginPx: Int,
    initialTwoPageLandscape: Boolean,
): String =
    """
    <script>
    (function(){
      var page = $initialPage, total = 0, colStep = 0;
      var padPx = $initialMarginPx, twoPageLandscape = $initialTwoPageLandscape;
      var startX = null, startY = null, suppressClickUntil = 0, settled = false;
      var pendingPage = null, pendingAnchor = null;
      var chapterAnchors = [], cachedHighlights = [];
      var selTimer = null, adjTimer = null, lastTtsBlockIdx = -1;

      function viewport(){ return document.getElementById('entangle-viewport'); }
      function content(){ return document.getElementById('entangle-content'); }
      function wrap(){
        var body = document.body;
        if(!body || document.getElementById('entangle-content')) return;
        var vp = document.createElement('div');
        vp.id = 'entangle-viewport';
        var wrapEl = document.createElement('div');
        wrapEl.id = 'entangle-content';
        Array.from(body.childNodes).forEach(function(n){
          if(n.nodeType !== 8 && !(n.nodeType === 1 && n.tagName === 'SCRIPT')){
            wrapEl.appendChild(n);
          }
        });
        vp.appendChild(wrapEl);
        body.appendChild(vp);
      }
      var scrollAnim = 0;
      function apply(animate){
        var vp = viewport(), c = content();
        if(!vp || !c || !colStep) return;
        c.style.transition = 'none';
        c.style.transform = 'none';
        var targetLeft = page * colStep;
        if(scrollAnim){ cancelAnimationFrame(scrollAnim); scrollAnim = 0; }
        if(!animate){
          vp.scrollLeft = targetLeft;
          vp.scrollTop = 0;
          sampleAdjacentPages();
          scheduleAdjacentPreview();
          return;
        }
        var startLeft = vp.scrollLeft || 0;
        var diff = targetLeft - startLeft;
        if(Math.abs(diff) < 2){
          vp.scrollLeft = targetLeft;
          scheduleAdjacentPreview();
          return;
        }
        var startTs = performance.now();
        var dur = 210;
        function stepAnim(now){
          var t = Math.min(1, (now - startTs) / dur);
          var eased = 1 - Math.pow(1 - t, 3);
          vp.scrollLeft = Math.round(startLeft + diff * eased);
          if(t < 1){ scrollAnim = requestAnimationFrame(stepAnim); }
          else { vp.scrollLeft = targetLeft; scrollAnim = 0; scheduleAdjacentPreview(); }
        }
        scrollAnim = requestAnimationFrame(stepAnim);
      }
      function report(){
        try { EntanglePager.onPageChanged(page, total); } catch(e) {}
      }
      function computeChapterPages(){
        if(!chapterAnchors.length || !colStep) return;
        var c = content();
        if(!c) return;
        var cLeft = c.getBoundingClientRect().left;
        var out = {};
        for(var i = 0; i < chapterAnchors.length; i++){
          var id = chapterAnchors[i];
          var el = document.getElementById(id);
          if(el){
            var relX = Math.max(0, el.getBoundingClientRect().left - cLeft);
            out[id] = Math.max(0, Math.min(Math.max(0, total - 1), Math.floor((relX + 4) / colStep)));
          }
        }
        try { EntanglePager.onChapterPages(JSON.stringify(out)); } catch(e) {}
      }
      function scheduleAdjacentPreview(){
        clearTimeout(adjTimer);
        adjTimer = setTimeout(sampleAdjacentPages, 140);
      }
      function sampleColumnText(colMinX, colMaxX, maxLen){
        var cap = maxLen || 320;
        var c = content();
        if(!c) return '';
        var blocks = c.querySelectorAll('p, h1, h2, h3, h4, blockquote, li');
        var out = [], totalLen = 0;
        for(var i = 0; i < blocks.length && totalLen < cap; i++){
          var el = blocks[i];
          var br = el.getBoundingClientRect();
          if(br.right <= colMinX || br.left >= colMaxX) continue;
          if(br.left >= colMinX && br.right <= colMaxX){
            var fullTxt = (el.innerText || '').replace(/\s+/g, ' ').trim();
            if(fullTxt){
              out.push(fullTxt);
              totalLen += fullTxt.length;
            }
            continue;
          }
          // Block spans across a column boundary: walk text nodes to grab only words in [colMinX, colMaxX).
          var w = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, null, false);
          var tn, chunkWords = [];
          while((tn = w.nextNode()) && totalLen < cap){
            var str = tn.nodeValue || '';
            if(!str.trim()) continue;
            var re = /\S+/g, m;
            var range = document.createRange();
            while((m = re.exec(str)) !== null){
              try {
                range.setStart(tn, m.index);
                range.setEnd(tn, m.index + m[0].length);
                var wr = range.getBoundingClientRect();
                if(wr.width > 0 && wr.right > colMinX && wr.left < colMaxX + 4){
                  chunkWords.push(m[0]);
                  totalLen += m[0].length + 1;
                  if(totalLen >= cap) break;
                }
              } catch(err) {}
            }
          }
          if(chunkWords.length){
            out.push(chunkWords.join(' '));
          }
        }
        return out.join('\n\n').slice(0, cap);
      }
      function sampleAdjacentPages(){
        var vp = viewport();
        if(!vp || !colStep || total <= 1){
          try { EntanglePager.onAdjacentPages('', ''); } catch(e) {}
          var singleTxt = vp ? sampleColumnText(0, vp.clientWidth || window.innerWidth || 0, 1800) : '';
          try { EntanglePager.onVisiblePageText(singleTxt); } catch(e) {}
          return;
        }
        var vw = vp.clientWidth || window.innerWidth || 0;
        var prevTxt = page > 0 ? sampleColumnText(-colStep - 4, -2, 320) : '';
        var nextTxt = (page + 1 < total) ? sampleColumnText(vw + 2, vw + colStep + 4, 320) : '';
        var curTxt = sampleColumnText(0, vw, 1800);
        try { EntanglePager.onAdjacentPages(prevTxt, nextTxt); } catch(e) {}
        try { EntanglePager.onVisiblePageText(curTxt); } catch(e) {}
      }
      function paginate(keepRatio){
        var vp = viewport(), c = content();
        if(!vp || !c) return;
        var w = Math.floor(vp.clientWidth || window.innerWidth || 0);
        var h = Math.floor(vp.clientHeight || window.innerHeight || 0);
        if(w <= 0 || h <= 0) return;
        var halfPad = Math.max(8, Math.min(40, padPx | 0));
        var spreadCols = (twoPageLandscape && w > h * 1.15 && w >= 640) ? 2 : 1;
        var gap = halfPad * 2;
        var singleColW = spreadCols === 2 ? Math.floor((w - gap * 2) / 2) : (w - gap);
        var imgMaxH = Math.max(160, h - 128);
        c.style.width = w + 'px';
        c.style.height = h + 'px';
        c.style.padding = '36px ' + halfPad + 'px 52px ' + halfPad + 'px';
        c.style.columnWidth = singleColW + 'px';
        c.style.columnGap = gap + 'px';
        var imgs = c.querySelectorAll('img, svg');
        for(var k = 0; k < imgs.length; k++){
          imgs[k].style.maxHeight = imgMaxH + 'px';
        }
        vp.scrollTop = 0;
        var cs = getComputedStyle(c);
        var cw = parseFloat(cs.columnWidth) || singleColW;
        var cg = parseFloat(cs.columnGap) || gap;
        var unit = (cw + cg) > 0 ? (cw + cg) : w;
        colStep = spreadCols === 2 ? (unit * 2) : ((Math.abs(unit - w) < 2) ? unit : w);
        var sw = c.scrollWidth || w;
        var newTotal = Math.max(1, Math.ceil((sw - 2) / colStep));
        if(keepRatio && total > 1 && newTotal > 1){
          page = Math.round(page * (newTotal - 1) / (total - 1));
        }
        total = newTotal;
        page = Math.max(0, Math.min(total - 1, page));
        apply(false);
        report();
        computeChapterPages();
      }
      function goToPage(target, animate){
        if(total <= 0){ pendingPage = target; return; }
        var nextPage = Math.max(0, Math.min(total - 1, target | 0));
        if(nextPage !== page || animate === false){
          page = nextPage;
          apply(!!animate);
          report();
        }
      }
      function goToAnchor(id){
        if(!id) return;
        var el = document.getElementById(id);
        var c = content();
        if(!el || !c || !colStep){ pendingAnchor = id; return; }
        var cRect = c.getBoundingClientRect();
        var elRect = el.getBoundingClientRect();
        var relX = Math.max(0, elRect.left - cRect.left);
        var target = Math.max(0, Math.min(total - 1, Math.floor(relX / colStep)));
        page = target;
        apply(false);
        report();
      }
      function unwrapHighlights(){
        var c = content();
        if(!c) return;
        var marks = c.querySelectorAll('mark.entangle-hl');
        for(var i = marks.length - 1; i >= 0; i--){
          var m = marks[i];
          var parent = m.parentNode;
          if(!parent) continue;
          while(m.firstChild) parent.insertBefore(m.firstChild, m);
          parent.removeChild(m);
          parent.normalize();
        }
      }
      function applyHighlights(list){
        cachedHighlights = Array.isArray(list) ? list : [];
        var c = content();
        if(!c) return;
        unwrapHighlights();
        if(!cachedHighlights.length) return;
        var textNodes = [];
        var walker = document.createTreeWalker(c, NodeFilter.SHOW_TEXT, null, false);
        var n;
        while((n = walker.nextNode())){
          if(n.nodeValue && n.nodeValue.trim().length > 0) textNodes.push(n);
        }
        for(var h = 0; h < cachedHighlights.length; h++){
          var ann = cachedHighlights[h];
          var needle = (ann.quote || '').trim();
          if(needle.length < 2) continue;
          for(var t = 0; t < textNodes.length; t++){
            var node = textNodes[t];
            if(!node.parentNode) continue;
            var val = node.nodeValue || '';
            var idx = val.indexOf(needle);
            if(idx >= 0){
              try {
                var range = document.createRange();
                range.setStart(node, idx);
                range.setEnd(node, idx + needle.length);
                var mark = document.createElement('mark');
                mark.className = 'entangle-hl';
                mark.setAttribute('data-ann-id', ann.id);
                mark.style.backgroundColor = ann.color || 'rgba(255, 224, 102, 0.42)';
                range.surroundContents(mark);
                // Recompute remaining node slice if replaced
                var after = mark.nextSibling;
                if(after && after.nodeType === 3) textNodes[t] = after;
                break;
              } catch(err) {}
            }
          }
        }
      }
      function searchText(query){
        var c = content();
        if(!c || !colStep || !query) return '[]';
        var qLower = query.toLowerCase();
        var cLeft = c.getBoundingClientRect().left;
        var hits = [];
        var blocks = c.querySelectorAll('p, h1, h2, h3, h4, li, blockquote');
        for(var i = 0; i < blocks.length && hits.length < 60; i++){
          var el = blocks[i];
          var raw = el.innerText || '';
          var lower = raw.toLowerCase();
          var pos = lower.indexOf(qLower);
          while(pos >= 0 && hits.length < 60){
            var s = Math.max(0, pos - 42);
            var e = Math.min(raw.length, pos + query.length + 58);
            var snippet = (s > 0 ? '…' : '') + raw.slice(s, e).replace(/\s+/g, ' ').trim() + (e < raw.length ? '…' : '');
            var pageIdx = Math.max(0, Math.min(Math.max(0, total - 1), Math.floor(Math.max(0, el.getBoundingClientRect().left - cLeft) / colStep)));
            var chEl = el.closest('.entangle-chapter');
            var chTitle = '';
            if(chEl){
              var heading = chEl.querySelector('h1, h2, h3');
              if(heading) chTitle = (heading.innerText || '').trim();
            }
            hits.push({ snippet: snippet, chapter: chTitle, page: pageIdx });
            pos = lower.indexOf(qLower, pos + query.length);
          }
        }
        return JSON.stringify(hits);
      }
      function emitSelection(){
        var sel = window.getSelection ? window.getSelection() : null;
        var text = sel ? sel.toString().trim() : '';
        if(!text){
          try { EntanglePager.onSelectionChanged('', 0, 0); } catch(e) {}
          return;
        }
        var topFrac = 0.35, bottomFrac = 0.5;
        try {
          if(sel.rangeCount > 0){
            var rect = sel.getRangeAt(0).getBoundingClientRect();
            var vh = window.innerHeight || 1;
            topFrac = Math.max(0, Math.min(1, rect.top / vh));
            bottomFrac = Math.max(0, Math.min(1, rect.bottom / vh));
          }
        } catch(e) {}
        try { EntanglePager.onSelectionChanged(text, topFrac, bottomFrac); } catch(e) {}
      }
      function settle(){
        var vp = viewport();
        if(!vp || vp.clientWidth <= 0 || vp.clientHeight <= 0) return;
        if(!settled){
          settled = true;
          paginate(false);
          if(pendingAnchor){
            var a = pendingAnchor; pendingAnchor = null;
            goToAnchor(a);
          } else if(pendingPage !== null){
            var p = pendingPage; pendingPage = null;
            goToPage(p, false);
          }
          if(cachedHighlights.length) applyHighlights(cachedHighlights);
          requestAnimationFrame(function(){
            requestAnimationFrame(function(){
              try { EntanglePager.onFirstPaint(); } catch(e) {}
            });
          });
          if(!content() || total < 1){
            try { EntanglePager.onPaginationFailed(); } catch(e) {}
          }
        } else {
          paginate(true);
        }
      }
      function next(){ if(page < total - 1){ page++; apply(true); report(); } }
      function prev(){ if(page > 0){ page--; apply(true); report(); } }

      window.__entangleGoToPage = function(p){ goToPage(p, false); };
      window.__entangleGoToAnchor = function(id){ goToAnchor(id); };
      window.__entangleSetChapters = function(ids){
        chapterAnchors = Array.isArray(ids) ? ids : [];
        if(settled) computeChapterPages();
      };
      window.__entangleApplyHighlights = function(list){
        if(settled) applyHighlights(list);
        else cachedHighlights = Array.isArray(list) ? list : [];
      };
      function normalizeTtsStr(s){
        return (s || '')
          .replace(/[\u2018\u2019]/g, "'")
          .replace(/[\u201C\u201D]/g, '"')
          .replace(/\s+/g, ' ')
          .trim();
      }
      function collapseDropCapStr(s){
        return s.replace(/\b([b-hj-z])\s+([a-z']{2,})\b/g, '${'$'}1${'$'}2');
      }
      function blockMatchesTts(bNorm, probe){
        if(!probe || probe.length < 3) return false;
        if(bNorm.indexOf(probe) >= 0) return true;
        if(probe.length > 28 && bNorm.indexOf(probe.slice(0, 28)) >= 0) return true;
        var dcBlock = collapseDropCapStr(bNorm);
        var dcProbe = collapseDropCapStr(probe);
        if(dcBlock.indexOf(dcProbe) >= 0) return true;
        return dcProbe.length > 28 && dcBlock.indexOf(dcProbe.slice(0, 28)) >= 0;
      }
      window.__entangleSetTtsHighlight = function(anchorRaw, needleRaw){
        var c = content();
        if(!c) return;
        var prevBlocks = c.querySelectorAll('.entangle-tts-block');
        for(var j = 0; j < prevBlocks.length; j++){
          prevBlocks[j].classList.remove('entangle-tts-block');
          prevBlocks[j].style.backgroundColor = '';
        }
        var prev = c.querySelectorAll('mark.entangle-tts-hl');
        for(var i = prev.length - 1; i >= 0; i--){
          var m = prev[i], p = m.parentNode;
          if(!p) continue;
          while(m.firstChild) p.insertBefore(m.firstChild, m);
          p.removeChild(m);
          p.normalize();
        }
        var anchor = normalizeTtsStr(anchorRaw).toLowerCase();
        var needle = normalizeTtsStr(needleRaw).toLowerCase();
        if(anchor.length < 3 && needle.length < 3){
          lastTtsBlockIdx = -1;
          return;
        }
        var blocks = c.querySelectorAll('p, h1, h2, h3, h4, li, blockquote');
        var vp = viewport();
        var vw = vp ? vp.clientWidth : (window.innerWidth || 1);
        var anchorProbe = anchor.slice(0, Math.min(anchor.length, 72));
        var needleBlockProbe = needle.slice(0, Math.min(needle.length, 48));
        function findCandidateBlock(probeStr){
          if(!probeStr || probeStr.length < 4) return -1;
          var bestIdx = -1, bestScore = 1e12;
          for(var b = 0; b < blocks.length; b++){
            var blk = blocks[b];
            if(blk.querySelector('p, h1, h2, h3, h4, li, blockquote')) continue;
            var bNorm = normalizeTtsStr(blk.innerText || blk.textContent || '').toLowerCase();
            if(!blockMatchesTts(bNorm, probeStr)) continue;
            var rect = blk.getBoundingClientRect();
            var inView = rect.right > 2 && rect.left < vw - 2;
            var nearLast = lastTtsBlockIdx >= 0 && b >= lastTtsBlockIdx && b <= lastTtsBlockIdx + 6;
            var score;
            if(nearLast && (inView || Math.abs(rect.left) < vw * 2)){
              score = (b - lastTtsBlockIdx);
            } else if(inView){
              score = 1000 + Math.max(0, Math.round(rect.left));
            } else if(lastTtsBlockIdx >= 0 && b >= lastTtsBlockIdx){
              score = 10000 + (b - lastTtsBlockIdx);
            } else {
              score = 50000 + (lastTtsBlockIdx >= 0 ? Math.abs(b - lastTtsBlockIdx) : b);
            }
            if(score < bestScore){
              bestScore = score;
              bestIdx = b;
            }
          }
          return bestIdx;
        }
        var matchedIdx = findCandidateBlock(anchorProbe);
        if(matchedIdx < 0 && needleBlockProbe.length >= 10){
          matchedIdx = findCandidateBlock(needleBlockProbe);
        }
        if(matchedIdx < 0 && needleBlockProbe.length >= 4 && anchorProbe.length === 0){
          matchedIdx = findCandidateBlock(needleBlockProbe);
        }
        if(matchedIdx < 0) return;
        lastTtsBlockIdx = matchedIdx;
        var highlightedEl = null;
        if(needle.length >= 3){
          var wordProbe = needle.slice(0, Math.min(needle.length, 48));
          var endSearchIdx = Math.min(blocks.length - 1, matchedIdx + 4);
          for(var sb = matchedIdx; sb <= endSearchIdx && !highlightedEl; sb++){
            var walker = document.createTreeWalker(blocks[sb], NodeFilter.SHOW_TEXT, null, false);
            var n;
            while((n = walker.nextNode())){
              var rawVal = n.nodeValue || '';
              var normVal = rawVal.replace(/[\u2018\u2019]/g, "'").replace(/[\u201C\u201D]/g, '"').toLowerCase();
              var idx = normVal.indexOf(wordProbe);
              if(idx < 0 && wordProbe.length >= 20){ idx = normVal.indexOf(wordProbe.slice(0, 20)); }
              if(idx >= 0){
                try {
                  var range = document.createRange();
                  var spanLen = Math.min(rawVal.length - idx, Math.max(4, Math.min(needle.length, 48)));
                  range.setStart(n, idx);
                  range.setEnd(n, idx + spanLen);
                  var mark = document.createElement('mark');
                  mark.className = 'entangle-tts-hl';
                  range.surroundContents(mark);
                  highlightedEl = mark;
                  break;
                } catch(err) {}
              }
            }
          }
        }
        if(!highlightedEl){
          blocks[matchedIdx].classList.add('entangle-tts-block');
          highlightedEl = blocks[matchedIdx];
        }
        if(highlightedEl && colStep && c){
          var hlRect = highlightedEl.getBoundingClientRect();
          if(hlRect.right <= 2 || hlRect.left >= vw - 2){
            var relX = Math.max(0, hlRect.left - c.getBoundingClientRect().left);
            var targetPage = Math.max(0, Math.min(Math.max(0, total - 1), Math.floor((relX + 4) / colStep)));
            if(targetPage !== page){ goToPage(targetPage, false); }
          }
        }
      };
      window.__entangleSearch = function(query){ return searchText(query); };
      window.__entangleUpdateStyle = function(bg, fg, accent, fontFamily, fontWeight, fontSizePx, lineSpacing, alignCss, hyphensCss, marginPx, twoColLandscape){
        padPx = marginPx;
        twoPageLandscape = !!twoColLandscape;
        var el = document.getElementById('entangle-style');
        if(!el){
          el = document.createElement('style');
          el.id = 'entangle-style';
          (document.head || document.documentElement).appendChild(el);
        }
        var alignPart = alignCss === 'initial' ? '' : ('text-align:' + alignCss + ';');
        el.textContent =
          'html, body { margin:0!important; padding:0!important; width:100%!important; height:100%!important; overflow:hidden!important; background-color:' + bg + '!important; -webkit-tap-highlight-color:transparent; }' +
          '#entangle-viewport { position:fixed; inset:0; overflow:hidden; background-color:' + bg + '; }' +
          '#entangle-content { position:relative; box-sizing:border-box; color:' + fg + '!important; font-family:' + fontFamily + '!important; font-weight:' + fontWeight + '; font-size:' + fontSizePx + 'px!important; line-height:' + lineSpacing + '!important; ' + alignPart + ' text-justify:inter-word; hyphens:' + hyphensCss + '; -webkit-hyphens:' + hyphensCss + '; hyphenate-limit-chars:8 3 3; -webkit-hyphenate-limit-before:3; -webkit-hyphenate-limit-after:3; text-rendering:optimizeLegibility; column-fill:auto; overflow-wrap:break-word; word-wrap:break-word; }' +
          '#entangle-content * { max-width:100%!important; box-sizing:border-box!important; }' +
          '#entangle-content figure, #entangle-content p { height:auto!important; }' +
          '#entangle-content, #entangle-content p, #entangle-content div, #entangle-content span, #entangle-content li, #entangle-content dt, #entangle-content dd, #entangle-content td, #entangle-content th, #entangle-content blockquote, #entangle-content section, #entangle-content header, #entangle-content figure, #entangle-content figcaption { color:inherit!important; background-color:transparent!important; }' +
          '#entangle-content mark.entangle-hl { color:inherit!important; border-radius:3px; padding:1px 0; }' +
          '#entangle-content p { margin:0 0 0.85em 0; }' +
          '#entangle-content h1, #entangle-content h2, #entangle-content h3, #entangle-content h4 { color:' + fg + '!important; text-align:left!important; line-height:1.28; margin:1.1em 0 0.55em 0; break-after:avoid; }' +
          '#entangle-content h1 { font-size:1.45em; } #entangle-content h2 { font-size:1.25em; } #entangle-content h3 { font-size:1.1em; }' +
          '#entangle-content .entangle-book-header { text-align:center; margin-bottom:1.2em; } #entangle-content .entangle-book-title { text-align:center!important; }' +
          '#entangle-content .entangle-chapter { margin:0; break-inside:auto; }' +
          '#entangle-content img { max-width:100%!important; max-height:calc(100vh - 128px)!important; width:auto!important; height:auto!important; object-fit:contain; border-radius:6px; display:block; margin:0.75em auto; break-inside:avoid; page-break-inside:avoid; }' +
          '#entangle-content svg { max-width:100%!important; max-height:calc(100vh - 128px)!important; width:100%; height:auto; display:block; margin:0.75em auto; break-inside:avoid; page-break-inside:avoid; }' +
          '#entangle-content pre, #entangle-content code { background-color:rgba(128,128,128,0.12)!important; border-radius:4px; white-space:pre-wrap; }' +
          '#entangle-content mark.entangle-tts-hl { background-color:rgba(103, 80, 164, 0.28)!important; border-radius:3px; }' +
          '#entangle-content .entangle-tts-block { background-color:rgba(103, 80, 164, 0.14)!important; border-radius:6px; }' +
          '#entangle-content a { color:' + accent + '!important; text-decoration:underline; }' +
          '#entangle-content hr { border:none; border-top:1px solid rgba(128,128,128,0.28); margin:1.5em 0; }';
        if(settled) paginate(true);
      };

      wrap();
      if(typeof ResizeObserver !== 'undefined'){
        var ro = new ResizeObserver(function(){ settle(); });
        ro.observe(document.documentElement);
      }
      window.addEventListener('resize', function(){ if(settled) paginate(true); else settle(); });
      document.addEventListener('selectionchange', function(){
        clearTimeout(selTimer);
        selTimer = setTimeout(emitSelection, 160);
      });
      document.addEventListener('touchstart', function(e){
        if(e.touches.length !== 1){ startX = null; startY = null; return; }
        startX = e.changedTouches[0].clientX;
        startY = e.changedTouches[0].clientY;
      }, {passive:true});
      document.addEventListener('touchend', function(e){
        if(startX === null || startY === null) return;
        var dx = e.changedTouches[0].clientX - startX;
        var dy = e.changedTouches[0].clientY - startY;
        startX = null; startY = null;
        var sel = window.getSelection ? window.getSelection().toString() : '';
        if(sel && sel.trim().length > 0) return;
        if(Math.abs(dx) > 36 && Math.abs(dx) > Math.abs(dy) * 1.25){
          suppressClickUntil = Date.now() + 350;
          if(dx < 0) next(); else prev();
        }
      }, {passive:true});
      document.addEventListener('click', function(e){
        if(Date.now() < suppressClickUntil) return;
        var hl = e.target && e.target.closest ? e.target.closest('mark[data-ann-id]') : null;
        var sel = window.getSelection ? window.getSelection().toString() : '';
        if(hl && (!sel || !sel.trim().length)){
          var annId = hl.getAttribute('data-ann-id');
          if(annId){
            try { EntanglePager.onHighlightTapped(annId); } catch(err) {}
            return;
          }
        }
        var link = e.target && e.target.closest ? e.target.closest('a[href]') : null;
        if(link){
          var href = link.getAttribute('href') || '';
          if(href.charAt(0) === '#'){
            e.preventDefault();
            goToAnchor(href.slice(1));
            return;
          }
          e.preventDefault();
          return;
        }
        if(sel && sel.length > 0) return;
        var x = e.clientX, w = window.innerWidth || 1;
        if(x > w * 0.72) next();
        else if(x < w * 0.28) prev();
        else { try { EntanglePager.onToggleControls(); } catch(err) {} }
      });

      var imgTimer = null;
      function scheduleImgRepaginate(){
        clearTimeout(imgTimer);
        imgTimer = setTimeout(function(){ if(settled) paginate(true); }, 120);
      }
      Array.from(document.querySelectorAll('img')).forEach(function(img){
        if(!img.complete) img.addEventListener('load', scheduleImgRepaginate, {once:true});
      });
      if(document.readyState === 'complete'){ settle(); }
      else { window.addEventListener('load', settle); }
      if(document.fonts && document.fonts.ready){
        document.fonts.ready.then(function(){ if(settled) paginate(true); });
      }
    })();
    </script>
    """.trimIndent()
