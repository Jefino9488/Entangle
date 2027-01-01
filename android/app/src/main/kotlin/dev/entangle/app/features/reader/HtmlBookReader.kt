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
import androidx.compose.ui.viewinterop.AndroidView
import dev.entangle.app.R
import dev.entangle.app.data.EpubChapter
import dev.entangle.app.domain.ReadingSettings
import dev.entangle.app.features.discover.sanitizeNovelChapterBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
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
    chapters: List<EpubChapter> = emptyList(),
    navigationCommand: EpubNavigationCommand? = null,
    activeTtsSnippet: String? = null,
    activeTtsPassageAnchor: String? = null,
    onScrollProgressChanged: (fraction: Float, currentChapterAnchor: String?) -> Unit = { _, _ -> },
    onVisibleTextChanged: (String) -> Unit = {},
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
    val latestOnScrollProgress by rememberUpdatedState(onScrollProgressChanged)
    val latestOnVisibleTextChanged by rememberUpdatedState(onVisibleTextChanged)
    val latestOnToggleControls by rememberUpdatedState(onToggleControls)

    val session = remember(localPath, epubPath, preSanitized) { ReaderWebSession(epubZipPath = epubPath) }
    var sessionReady by remember(session) { mutableStateOf(false) }
    var pageLoaded by remember(session) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    val loadFailedMessage = stringResource(R.string.reader_html_load_failed)
    var webView by remember(session) { mutableStateOf<WebView?>(null) }
    var lastHandledCommandId by remember(session) { mutableLongStateOf(-1L) }
    val chaptersJson = remember(chapters) { JSONArray(chapters.map { it.anchor }).toString() }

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
            error = loadFailedMessage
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

    LaunchedEffect(sessionReady, pageLoaded, webView, chaptersJson) {
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || !pageLoaded) return@LaunchedEffect
        web.evaluateJavascript("window.__entangleSetHtmlChapters && window.__entangleSetHtmlChapters($chaptersJson);", null)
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

    LaunchedEffect(sessionReady, webView, navigationCommand?.id) {
        val cmd = navigationCommand ?: return@LaunchedEffect
        val web = webView ?: return@LaunchedEffect
        if (!sessionReady || cmd.id == lastHandledCommandId) return@LaunchedEffect
        lastHandledCommandId = cmd.id
        when {
            cmd.scrollFraction != null ->
                web.evaluateJavascript(
                    "window.__entangleScrollToFraction && window.__entangleScrollToFraction(${cmd.scrollFraction});",
                    null,
                )
            !cmd.anchor.isNullOrBlank() ->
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
                                    pageLoaded = true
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

                                @JavascriptInterface
                                fun onScrollProgress(
                                    fraction: Float,
                                    activeAnchor: String,
                                ) {
                                    post { latestOnScrollProgress(fraction.coerceIn(0f, 1f), activeAnchor.ifBlank { null }) }
                                }

                                @JavascriptInterface
                                fun onVisiblePageText(text: String) {
                                    post { latestOnVisibleTextChanged(text) }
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
    mark.entangle-tts-hl { background-color: rgba(103, 80, 164, 0.28) !important; border-radius: 3px; }
    .entangle-tts-block { background-color: rgba(103, 80, 164, 0.14) !important; border-radius: 6px; }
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
          'hr { border:none; border-top:1px solid rgba(128,128,128,0.25); margin:2em 0; }' +
          'mark.entangle-tts-hl { background-color:rgba(103, 80, 164, 0.28)!important; border-radius:3px; }' +
          '.entangle-tts-block { background-color:rgba(103, 80, 164, 0.14)!important; border-radius:6px; }';
      };
      var chapterIds = [], progressTimer = null, lastTtsBlockIdx = -1, lastAutoScrollMs = 0;
      function emitProgress(){
        var docEl = document.documentElement, body = document.body;
        var scrollH = Math.max(docEl ? docEl.scrollHeight : 0, body ? body.scrollHeight : 0);
        var vh = window.innerHeight || 1;
        var maxScroll = Math.max(1, scrollH - vh);
        var y = window.scrollY || window.pageYOffset || (docEl ? docEl.scrollTop : 0) || 0;
        var frac = Math.min(1, Math.max(0, y / maxScroll));
        var active = '';
        for(var i = 0; i < chapterIds.length; i++){
          var el = document.getElementById(chapterIds[i]);
          if(el && el.getBoundingClientRect().top <= 140){
            active = chapterIds[i];
          }
        }
        try { EntangleHtmlHost.onScrollProgress(frac, active); } catch(err) {}
        var visibleParts = [], totalChars = 0;
        var vBlocks = document.querySelectorAll('p, h1, h2, h3, h4, li, blockquote');
        for(var j = 0; j < vBlocks.length; j++){
          var vb = vBlocks[j];
          if(vb.querySelector('p, h1, h2, h3, h4, li, blockquote')) continue;
          var r = vb.getBoundingClientRect();
          if(r.bottom <= 8 || r.top >= vh - 8) continue;
          var txt = (vb.innerText || vb.textContent || '').replace(/\s+/g, ' ').trim();
          if(!txt) continue;
          visibleParts.push(txt);
          totalChars += txt.length;
          if(totalChars >= 1800) break;
        }
        try { EntangleHtmlHost.onVisiblePageText(visibleParts.join('\n\n')); } catch(err) {}
      }
      function scheduleProgress(){
        clearTimeout(progressTimer);
        progressTimer = setTimeout(emitProgress, 90);
      }
      window.__entangleSetHtmlChapters = function(ids){
        chapterIds = Array.isArray(ids) ? ids : [];
        emitProgress();
      };
      window.__entangleScrollToAnchor = function(id){
        var el = document.getElementById(id);
        if(el && el.scrollIntoView) el.scrollIntoView({behavior:'smooth', block:'start'});
        setTimeout(emitProgress, 320);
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
        var root = document.body;
        if(!root) return;
        var prevBlocks = root.querySelectorAll('.entangle-tts-block');
        for(var pb = prevBlocks.length - 1; pb >= 0; pb--){
          prevBlocks[pb].classList.remove('entangle-tts-block');
        }
        var prev = root.querySelectorAll('mark.entangle-tts-hl');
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
        var blocks = root.querySelectorAll('p, h1, h2, h3, h4, li, blockquote');
        var vh = window.innerHeight || 600;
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
            var nearViewport = rect.bottom >= -140 && rect.top <= vh + 260;
            var nearScroll = lastTtsBlockIdx >= 0 && b >= lastTtsBlockIdx && b <= lastTtsBlockIdx + 6 && rect.bottom >= -200 && rect.top <= vh + 600;
            var score;
            if(nearScroll){
              score = (b - lastTtsBlockIdx);
            } else if(nearViewport){
              score = 1000 + Math.abs(rect.top - vh * 0.25);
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
        var scrollTarget = blocks[matchedIdx];
        if(needle.length >= 3){
          var wordProbe = needle.slice(0, Math.min(needle.length, 48));
          var endSearchIdx = Math.min(blocks.length - 1, matchedIdx + 4);
          var foundMark = false;
          for(var sb = matchedIdx; sb <= endSearchIdx && !foundMark; sb++){
            var walker = document.createTreeWalker(blocks[sb], NodeFilter.SHOW_TEXT, null, false);
            var n;
            while((n = walker.nextNode())){
              var rawVal = n.nodeValue || '';
              var normVal = rawVal.replace(/[\u2018\u2019]/g, "'").replace(/[\u201C\u201D]/g, '"').toLowerCase();
              var idx = normVal.indexOf(wordProbe);
              if(idx < 0 && wordProbe.length >= 20){
                idx = normVal.indexOf(wordProbe.slice(0, 20));
              }
              if(idx >= 0){
                try {
                  var range = document.createRange();
                  var endIdx = Math.min(rawVal.length, idx + Math.min(needle.length, rawVal.length - idx));
                  range.setStart(n, idx);
                  range.setEnd(n, endIdx);
                  var mark = document.createElement('mark');
                  mark.className = 'entangle-tts-hl';
                  range.surroundContents(mark);
                  scrollTarget = mark;
                  foundMark = true;
                  break;
                } catch(err) {}
              }
            }
          }
          if(!foundMark){
            blocks[matchedIdx].classList.add('entangle-tts-block');
          }
        } else {
          blocks[matchedIdx].classList.add('entangle-tts-block');
        }
        var targetRect = scrollTarget.getBoundingClientRect();
        if(targetRect.top < 28 || targetRect.bottom > vh - 72){
          var now = Date.now();
          if(now - lastAutoScrollMs >= 450){
            lastAutoScrollMs = now;
            var curY = window.scrollY || window.pageYOffset || 0;
            var targetTop = Math.max(0, Math.round(curY + targetRect.top - vh * 0.24));
            window.scrollTo({ top: targetTop, behavior: 'auto' });
            scheduleProgress();
          }
        }
      };
      window.__entangleScrollToFraction = function(frac){
        var docEl = document.documentElement, body = document.body;
        var scrollH = Math.max(docEl ? docEl.scrollHeight : 0, body ? body.scrollHeight : 0);
        var vh = window.innerHeight || 1;
        var maxScroll = Math.max(0, scrollH - vh);
        var clamped = Math.min(1, Math.max(0, frac || 0));
        window.scrollTo(0, Math.round(clamped * maxScroll));
        setTimeout(emitProgress, 60);
      };
      window.addEventListener('scroll', scheduleProgress, {passive:true});
      window.addEventListener('resize', scheduleProgress, {passive:true});
      window.addEventListener('load', emitProgress, {passive:true});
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
