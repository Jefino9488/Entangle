package dev.entangle.app.features.reader

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.discover.sanitizeNovelChapterBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HtmlBookReader(
    localPath: String,
    scrollOffset: Int,
    settings: ReadingSettings,
    onScrollChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
    epubPath: String? = null,
    preSanitized: Boolean = false,
    navigationCommand: EpubNavigationCommand? = null,
    onToggleControls: () -> Unit = {},
) {
    val bgColor = MaterialTheme.colorScheme.background.toArgb()
    val fgColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val accentColor = MaterialTheme.colorScheme.primary.toArgb()

    val bgHex = remember(bgColor) { "#%06X".format(0xFFFFFF and bgColor) }
    val fgHex = remember(fgColor) { "#%06X".format(0xFFFFFF and fgColor) }
    val accentHex = remember(accentColor) { "#%06X".format(0xFFFFFF and accentColor) }
    val typo = remember(settings) { resolveEpubStyle(settings) }

    val latestOnScrollChanged by rememberUpdatedState(onScrollChanged)
    val latestOnToggleControls by rememberUpdatedState(onToggleControls)

    val session = remember(localPath, epubPath, preSanitized) { ReaderWebSession(epubZipPath = epubPath) }
    var sessionReady by remember(session) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    var webView by remember(session) { mutableStateOf<WebView?>(null) }
    var lastHandledCommandId by remember(session) { mutableStateOf(-1L) }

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
            val styleTag = buildHtmlStyleTag(bgHex, fgHex, accentHex, typo)
            val helperScript = buildHtmlHelperScript()
            withContext(Dispatchers.IO) {
                val file = File(localPath)
                if (preSanitized) {
                    session.setHtmlSource(file, styleTag, helperScript)
                } else {
                    val sanitized = sanitizeNovelChapterBody(file.readText(Charsets.UTF_8))
                    session.setInMemoryHtml(sanitized, styleTag, helperScript)
                }
            }
            sessionReady = true
        } catch (_: Exception) {
            error = "Could not load HTML document."
        }
    }

    LaunchedEffect(sessionReady, webView, bgHex, fgHex, accentHex, typo) {
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady) return@LaunchedEffect
        web.setBackgroundColor(bgColor)
        val js =
            "window.__entangleUpdateHtmlStyle && window.__entangleUpdateHtmlStyle(" +
                "${JSONObject.quote(bgHex)},${JSONObject.quote(fgHex)},${JSONObject.quote(accentHex)}," +
                "${JSONObject.quote(typo.fontFamily)},${typo.fontWeight},${typo.fontSizePx}," +
                "${typo.lineSpacing},${JSONObject.quote(typo.textAlignCss)}," +
                "${JSONObject.quote(typo.hyphensCss)},${typo.horizontalPadPx});"
        web.evaluateJavascript(js, null)
    }

    LaunchedEffect(sessionReady, webView, navigationCommand?.id) {
        val cmd = navigationCommand ?: return@LaunchedEffect
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || cmd.id == lastHandledCommandId) return@LaunchedEffect
        lastHandledCommandId = cmd.id
        if (!cmd.anchor.isNullOrBlank()) {
            web.evaluateJavascript(
                "window.__entangleScrollToAnchor && window.__entangleScrollToAnchor(${JSONObject.quote(cmd.anchor)});",
                null,
            )
        }
    }

    when {
        error != null ->
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            }
        !sessionReady ->
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        else -> {
            val initialScroll = remember(session) { scrollOffset.coerceAtLeast(0) }
            var restoredScroll by remember(session) { mutableStateOf(false) }
            AndroidView(
                modifier = modifier.fillMaxSize().testTag("htmlReader"),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webView = this
                        setBackgroundColor(bgColor)
                        getSettings().apply {
                            @Suppress("SetJavaScriptEnabled")
                            javaScriptEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            builtInZoomControls = true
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
                                    if (!restoredScroll && initialScroll > 0) {
                                        restoredScroll = true
                                        view?.postDelayed({ view.scrollTo(0, initialScroll) }, 60)
                                    }
                                }
                            }
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onToggleControls() {
                                    post { latestOnToggleControls() }
                                }
                            },
                            "EntangleHtmlHost",
                        )
                        setOnScrollChangeListener { _, _, scrollY, _, _ ->
                            latestOnScrollChanged(scrollY)
                        }
                        tag = session.indexUrl
                        loadUrl(session.indexUrl)
                    }
                },
                update = { web ->
                    web.setBackgroundColor(bgColor)
                    if (web.tag != session.indexUrl) {
                        web.tag = session.indexUrl
                        web.loadUrl(session.indexUrl)
                    }
                },
            )
        }
    }
}

private fun buildHtmlStyleTag(
    bgHex: String,
    fgHex: String,
    accentHex: String,
    typo: EpubTypographyStyle,
    alignRule: String = if (typo.textAlignCss == "initial") "" else "text-align: ${typo.textAlignCss} !important;",
): String =
    """
    <style id="entangle-style">
    html, body {
      background-color: $bgHex !important;
      color: $fgHex !important;
      font-family: ${typo.fontFamily} !important;
      font-weight: ${typo.fontWeight};
      font-size: ${typo.fontSizePx}px !important;
      line-height: ${typo.lineSpacing} !important;
      margin: 0 !important;
      padding: 18px ${typo.horizontalPadPx}px 64px ${typo.horizontalPadPx}px !important;
      max-width: 100% !important;
      word-wrap: break-word !important;
      overflow-wrap: break-word !important;
      $alignRule
      text-justify: inter-word;
      hyphens: ${typo.hyphensCss};
      -webkit-hyphens: ${typo.hyphensCss};
    }
    * { max-width: 100% !important; box-sizing: border-box !important; }
    p, div, span, li, blockquote, section { color: inherit !important; background-color: transparent !important; }
    img, svg { max-width: 100% !important; height: auto !important; border-radius: 8px; display: block; margin: 1em auto; }
    a { color: $accentHex !important; }
    h1, h2, h3, h4 { line-height: 1.3; margin-top: 1.3em; color: $fgHex !important; text-align: left !important; }
    p { margin-bottom: 1em; }
    section { margin-bottom: 2em; }
    pre, code { background-color: rgba(128,128,128,0.12) !important; border-radius: 4px; white-space: pre-wrap; }
    hr { border: none; border-top: 1px solid rgba(128,128,128,0.25); margin: 2em 0; }
    </style>
    """.trimIndent()

private fun buildHtmlHelperScript(): String =
    """
    <script>
    (function(){
      window.__entangleUpdateHtmlStyle = function(bg, fg, accent, fontFamily, fontWeight, fontSizePx, lineSpacing, alignCss, hyphensCss, padPx){
        var el = document.getElementById('entangle-style');
        if(!el){
          el = document.createElement('style');
          el.id = 'entangle-style';
          (document.head || document.documentElement).appendChild(el);
        }
        var alignPart = alignCss === 'initial' ? '' : ('text-align:' + alignCss + '!important;');
        el.textContent =
          'html, body { background-color:' + bg + '!important; color:' + fg + '!important; font-family:' + fontFamily + '!important; font-weight:' + fontWeight + '; font-size:' + fontSizePx + 'px!important; line-height:' + lineSpacing + '!important; margin:0!important; padding:18px ' + padPx + 'px 64px ' + padPx + 'px!important; max-width:100%!important; word-wrap:break-word!important; overflow-wrap:break-word!important; ' + alignPart + ' text-justify:inter-word; hyphens:' + hyphensCss + '; -webkit-hyphens:' + hyphensCss + '; }' +
          '* { max-width:100%!important; box-sizing:border-box!important; }' +
          'p, div, span, li, blockquote, section { color:inherit!important; background-color:transparent!important; }' +
          'img, svg { max-width:100%!important; height:auto!important; border-radius:8px; display:block; margin:1em auto; }' +
          'a { color:' + accent + '!important; }' +
          'h1, h2, h3, h4 { line-height:1.3; margin-top:1.3em; color:' + fg + '!important; text-align:left!important; }' +
          'p { margin-bottom:1em; } section { margin-bottom:2em; }' +
          'pre, code { background-color:rgba(128,128,128,0.12)!important; border-radius:4px; white-space:pre-wrap; }' +
          'hr { border:none; border-top:1px solid rgba(128,128,128,0.25); margin:2em 0; }';
      };
      window.__entangleScrollToAnchor = function(id){
        var el = document.getElementById(id);
        if(el && el.scrollIntoView) el.scrollIntoView({behavior:'smooth', block:'start'});
      };
      var downX = 0, downY = 0;
      document.addEventListener('touchstart', function(e){
        if(e.touches.length === 1){ downX = e.touches[0].clientX; downY = e.touches[0].clientY; }
      }, {passive:true});
      document.addEventListener('click', function(e){
        var link = e.target && e.target.closest ? e.target.closest('a[href]') : null;
        if(link) return;
        var sel = window.getSelection ? window.getSelection().toString() : '';
        if(sel && sel.length > 0) return;
        if(Math.abs(e.clientX - downX) < 18 && Math.abs(e.clientY - downY) < 18){
          try { EntangleHtmlHost.onToggleControls(); } catch(err) {}
        }
      });
    })();
    </script>
    """.trimIndent()
