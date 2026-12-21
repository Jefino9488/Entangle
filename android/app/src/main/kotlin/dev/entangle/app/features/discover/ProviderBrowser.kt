package dev.entangle.app.features.discover

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import dev.entangle.app.R
import kotlinx.coroutines.delay
import org.json.JSONObject

internal data class InterceptedDownload(
    val url: String,
    val filename: String,
    val cookies: String?,
    val userAgent: String?,
    val referer: String?,
)

internal data class ProviderFormatOption(
    val url: String,
    val label: String,
    val format: String = "",
    val size: String = "",
    val requiresLogin: Boolean = false,
)

internal data class ProviderScrapedDetails(
    val title: String = "",
    val subtitle: String = "",
    val author: String = "",
    val cover: String? = null,
    val description: String = "",
    val rating: String = "",
    val properties: List<Pair<String, String>> = emptyList(),
    val formats: List<ProviderFormatOption> = emptyList(),
    val streamUrl: String? = null,
    val streamLabel: String = "",
    val needsLogin: Boolean = false,
    val needsChallenge: Boolean = false,
    val quotaMessage: String = "",
)

internal data class ProviderDownloadCommand(
    val id: Long,
    val format: ProviderFormatOption,
    val stream: Boolean,
)

private val BOOK_DETAILS_JS =
    """
    (() => {
      const clean = s => (s || '').replace(/\s+/g, ' ').trim();
      const safeUrl = value => {
        if (!value) return '';
        try {
          const u = new URL(value, document.baseURI);
          return u.protocol === 'https:' ? u.href : '';
        } catch { return ''; }
      };
      const queryOne = (root, sel) => {
        if (!root) return null;
        return root.querySelector(sel) || root.shadowRoot?.querySelector(sel) || null;
      };
      const title = clean(
        queryOne(document, 'h1[itemprop="name"], .book-title-h1 h1, .details-book-info h1, main h1, h1')?.textContent
      );
      const subtitle = clean(
        queryOne(document, '.book-subtitle, [itemprop="alternativeHeadline"]')?.textContent
      );
      const authorEls = Array.from(document.querySelectorAll('a[itemprop="author"], .authors a, a[href*="/author/"], a.color1[title]'));
      const author = Array.from(new Set(authorEls.map(a => clean(a.textContent)).filter(Boolean))).join(', ');

      const coverImg = queryOne(document, '.z-book-cover img, z-cover img, .details-book-cover img, img.cover, img[itemprop="image"]');
      const coverEl = queryOne(document, 'z-cover');
      const ogCover = document.querySelector('meta[property="og:image"]')?.getAttribute('content');
      const cover = safeUrl(
        coverImg?.getAttribute('data-src') ||
        coverImg?.getAttribute('data-original') ||
        coverImg?.currentSrc ||
        coverImg?.getAttribute('src') ||
        coverEl?.getAttribute('cover') ||
        ogCover
      );

      const descEl = document.querySelector('#bookDescriptionBox, .bookDescriptionBox, [itemprop="description"], .details-description, .js-md5-top-box-description');
      let description = '';
      if (descEl) {
        description = (descEl.innerText || descEl.textContent || '')
          .replace(/\r\n/g, '\n')
          .replace(/\n{3,}/g, '\n\n')
          .replace(/[ \t]+/g, ' ')
          .trim();
      }

      const ratingScore = clean(document.querySelector('.book-rating-interest-score, [itemprop="ratingValue"], .book-rating .score')?.textContent);
      const qualityScore = clean(document.querySelector('.book-rating-quality-score')?.textContent);
      const rating = ratingScore && qualityScore
        ? ('★ ' + ratingScore + ' · Quality ' + qualityScore)
        : (ratingScore ? ('★ ' + ratingScore) : '');

      const props = [];
      const seenProps = new Set();
      const addProp = (label, val) => {
        const l = clean(label).replace(/:$/, '');
        const v = clean(val);
        if (!l || !v || seenProps.has(l.toLowerCase())) return;
        seenProps.add(l.toLowerCase());
        props.push({ label: l, value: v });
      };
      document.querySelectorAll('.bookProperty, .property_row').forEach(row => {
        const l = row.querySelector('.property_label, .property_name, .label')?.textContent;
        const v = row.querySelector('.property_value, .value')?.textContent;
        if (l && v) addProp(l, v);
      });
      const knownProps = [
        ['Categories', '.property_categories .property_value'],
        ['Year', '.property_year .property_value'],
        ['Edition', '.property_edition .property_value'],
        ['Publisher', '.property_publisher .property_value'],
        ['Language', '.property_language .property_value'],
        ['Pages', '.property_pages .property_value'],
        ['ISBN 10', '.property_isbn10 .property_value'],
        ['ISBN 13', '.property_isbn13 .property_value'],
        ['ISBN', '.property_isbn .property_value'],
        ['Series', '.property_series .property_value'],
        ['File', '.property__file .property_value, .property_file .property_value']
      ];
      knownProps.forEach(([label, sel]) => {
        const el = document.querySelector(sel);
        if (el) addProp(label, el.textContent);
      });

      const formatMap = new Map();
      const dlSelectors = [
        'a.addDownloadedBook',
        'a.dlButton',
        'a[href*="/dl/"]',
        'a[href*="/converted"]',
        'a[href*="slow_download"]',
        'a[href*="fast_download"]',
        'a[href*="/download"]',
        'a[data-extension]',
        'a[data-format]',
        '.dlDropdownBtn ~ ul a',
        '.dropdown-menu a[href*="/dl/"]',
        '.dropdown-menu a[href*="/converted"]',
        'a[href$=".epub"]',
        'a[href$=".pdf"]',
        'a[href$=".fb2"]',
        'a[href$=".mobi"]'
      ].join(', ');
      document.querySelectorAll(dlSelectors).forEach(a => {
        const href = a.getAttribute('href') || a.href || '';
        if (!href || href.startsWith('javascript:')) return;
        const abs = safeUrl(href);
        if (!abs) return;
        const rawText = clean(a.innerText || a.textContent || a.getAttribute('data-extension') || a.getAttribute('title') || '');
        const dataFormat = clean(a.getAttribute('data-format') || a.getAttribute('data-extension') || '').toUpperCase();
        const extMatch = (dataFormat + ' ' + rawText + ' ' + abs).match(/\b(EPUB|PDF|FB2|CBZ|CBR|TXT|HTML|AZW3|MOBI|DJVU)\b/i);
        const format = dataFormat || (extMatch ? extMatch[1].toUpperCase() : '');
        if (format === 'HTML' || format === 'HTM' || /\bconverted\b/i.test(abs) && /\bhtml\b/i.test(rawText + ' ' + abs)) return;
        const sizeMatch = rawText.match(/(\d+(?:[.,]\d+)?\s*(?:KB|MB|GB))/i);
        const size = sizeMatch ? sizeMatch[1] : '';
        const label = rawText.slice(0, 48) || (format ? ('Download ' + format) : 'Download');
        const requiresLogin = /\/login|\/registration/i.test(abs) || a.classList.contains('disabled') || !!a.getAttribute('data-login');
        if (!formatMap.has(abs)) {
          formatMap.set(abs, { url: abs, label, format, size, requiresLogin });
        }
      });

      const rootDomain = location.hostname.replace(/^www\./, '').split('.').slice(-2).join('.').toLowerCase();
      const isSameFamilyUrl = candidate => {
        try {
          const u = new URL(candidate);
          const h = u.hostname.replace(/^www\./, '').toLowerCase();
          return h === rootDomain || h.endsWith('.' + rootDomain);
        } catch { return false; }
      };
      const isPromoOrBlocked = (candidate, text) => {
        const hay = (candidate + ' ' + text).toLowerCase();
        return hay.includes('litera') || hay.includes('open and read any files') || /\/login|\/registration|\/users/i.test(candidate);
      };

      let streamUrl = '';
      let streamLabel = '';
      const readCandidates = Array.from(document.querySelectorAll(
        'a[href*="/read"], a.btn-read, a.read-online, [data-action*="read"], a[title*="read online" i], button[data-url*="/read"]'
      ));
      for (const el of readCandidates) {
        const candidate = safeUrl(el.getAttribute('href') || el.getAttribute('data-url') || el.href || '');
        const labelText = clean(el.innerText || el.textContent || el.getAttribute('title') || 'Read online') || 'Read online';
        if (candidate && isSameFamilyUrl(candidate) && !isPromoOrBlocked(candidate, labelText)) {
          streamUrl = candidate;
          streamLabel = labelText;
          break;
        }
      }
      if (!streamUrl) {
        for (const el of document.querySelectorAll('a, button')) {
          const t = clean(el.innerText || el.textContent || '');
          if (/^(read\s+online|online\s+reader)$/i.test(t)) {
            const candidate = safeUrl(el.getAttribute('href') || el.getAttribute('data-url') || el.href || '');
            if (candidate && isSameFamilyUrl(candidate) && !isPromoOrBlocked(candidate, t)) {
              streamUrl = candidate;
              streamLabel = t;
              break;
            }
          }
        }
      }

      const bodyText = document.body?.innerText || '';
      const quotaEl = document.querySelector('.downloads-limit, .alert-warning, .error-message, [class*="limit"]');
      const quotaText = clean(quotaEl?.textContent);
      const quotaMessage = /limit|remaining|daily.*download/i.test(quotaText) ? quotaText : '';
      const needsChallenge = document.querySelector('#verification, .cf-turnstile, #challenge-form') !== null ||
        /diamwall|just a moment|attention required/i.test(document.title || '');
      const needsLogin = location.pathname.toLowerCase().includes('/login') ||
        document.querySelector('form[action*="login"], input[type="password"]') !== null ||
        /\b(please log in|sign in to download|login to download|create a free account)\b/i.test(bodyText);

      return JSON.stringify({
        title, subtitle, author, cover, description, rating,
        properties: props,
        formats: Array.from(formatMap.values()),
        streamUrl, streamLabel,
        needsLogin, needsChallenge, quotaMessage
      });
    })();
    """.trimIndent()

internal fun isUnsupportedScrapedFormat(
    format: String,
    label: String = "",
    url: String = "",
): Boolean {
    val f = format.trim().lowercase()
    if (f == "html" || f == "htm") return true
    if ("/converted" in url.lowercase() && "html" in "$label $url".lowercase()) return true
    return false
}

internal fun isBlockedScrapedStream(
    url: String?,
    label: String = "",
): Boolean {
    if (url.isNullOrBlank()) return true
    val u = url.lowercase()
    val l = label.lowercase()
    return "litera" in u ||
        "litera" in l ||
        "open and read any files" in l ||
        "/login" in u ||
        "/registration" in u
}

internal fun parseProviderBookDetails(rawJsonResult: String): ProviderScrapedDetails? {
    val obj =
        runCatching {
            val trimmed = rawJsonResult.trim()
            val inner =
                if (trimmed.startsWith("\"")) {
                    JSONObject("{\"v\":$trimmed}").getString("v")
                } else {
                    trimmed
                }
            JSONObject(inner)
        }.getOrNull() ?: return null

    val propsArr = obj.optJSONArray("properties")
    val props =
        buildList {
            if (propsArr != null) {
                for (i in 0 until propsArr.length()) {
                    val p = propsArr.optJSONObject(i) ?: continue
                    val label = p.optString("label").trim()
                    val value = p.optString("value").trim()
                    if (label.isNotEmpty() && value.isNotEmpty()) add(label to value)
                }
            }
        }

    val formatsArr = obj.optJSONArray("formats")
    val formats =
        buildList {
            if (formatsArr != null) {
                for (i in 0 until formatsArr.length()) {
                    val f = formatsArr.optJSONObject(i) ?: continue
                    val url = f.optString("url").trim()
                    if (!url.startsWith("https://")) continue
                    val label = f.optString("label").trim()
                    val format = f.optString("format").trim()
                    if (isUnsupportedScrapedFormat(format, label, url)) continue
                    val size = f.optString("size").trim()
                    val requiresLogin = f.optBoolean("requiresLogin", false)
                    add(ProviderFormatOption(url, label, format, size, requiresLogin))
                }
            }
        }.sortedWith(
            compareBy<ProviderFormatOption> { downloadFormatRank(it.format.ifBlank { it.label }, it.url) }
                .thenBy { it.requiresLogin }
                .thenBy { it.label },
        )

    val rawStreamUrl = obj.optString("streamUrl").trim().takeIf { it.startsWith("https://") }
    val rawStreamLabel = obj.optString("streamLabel").trim()
    val blockedStream = isBlockedScrapedStream(rawStreamUrl, rawStreamLabel)

    return ProviderScrapedDetails(
        title = obj.optString("title").trim(),
        subtitle = obj.optString("subtitle").trim(),
        author = obj.optString("author").trim(),
        cover = obj.optString("cover").trim().takeIf { it.startsWith("https://") },
        description = obj.optString("description").trim(),
        rating = obj.optString("rating").trim(),
        properties = props,
        formats = formats,
        streamUrl = rawStreamUrl.takeUnless { blockedStream },
        streamLabel = if (blockedStream) "" else rawStreamLabel,
        needsLogin = obj.optBoolean("needsLogin", false),
        needsChallenge = obj.optBoolean("needsChallenge", false),
        quotaMessage = obj.optString("quotaMessage").trim(),
    )
}

internal fun downloadFormatRank(
    label: String,
    url: String,
): Int {
    val haystack = "$label $url".lowercase()
    return when {
        "epub" in haystack -> 0
        "pdf" in haystack -> 1
        "fb2" in haystack -> 2
        "cbz" in haystack -> 3
        "txt" in haystack -> 4
        "html" in haystack -> 5
        "mobi" in haystack -> 6
        else -> 7
    }
}

internal fun stripWebViewAgentToken(userAgent: String): String =
    userAgent
        .replace("; wv)", ")")
        .replace("; wv;", ";")
        .replace(" wv)", ")")

private fun cleanBrowserUserAgent(context: Context): String = stripWebViewAgentToken(WebSettings.getDefaultUserAgent(context))

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderBrowser(
    request: CatalogueRequest,
    onPage: (CataloguePage) -> Unit,
    onDirectDownload: (InterceptedDownload) -> Unit = {},
    onInspectUrl: (Uri) -> Unit = {},
    onFailure: () -> Unit,
    onAutoFailover: (() -> Boolean)? = null,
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
    val initialHost = request.effectiveHost()
    var active by remember { mutableStateOf(true) }
    var browser by remember { mutableStateOf<WebView?>(null) }
    var websiteVisible by remember(request) { mutableStateOf(false) }
    var loading by remember(request) { mutableStateOf(true) }
    var loadProgress by remember(request) { mutableIntStateOf(0) }
    var currentHost by remember(request) { mutableStateOf(initialHost) }
    var httpErrorCode by remember(request) { mutableStateOf<Int?>(null) }
    var gatePrompt by remember(request) { mutableStateOf<String?>(null) }
    var settledPage by remember(request) { mutableStateOf(false) }
    var attemptNonce by remember(request) { mutableIntStateOf(0) }
    var postLoadZeroPolls by remember(request) { mutableIntStateOf(0) }
    var failoverTriggered by remember(request) { mutableStateOf(false) }

    val latestOnPage by rememberUpdatedState(onPage)
    val latestOnDirectDownload by rememberUpdatedState(onDirectDownload)
    val latestOnInspectUrl by rememberUpdatedState(onInspectUrl)
    val latestOnFailure by rememberUpdatedState(onFailure)
    val latestOnAutoFailover by rememberUpdatedState(onAutoFailover)

    fun attemptFailover(): Boolean {
        if (failoverTriggered) return true
        val switched = latestOnAutoFailover?.invoke() == true
        if (switched) failoverTriggered = true
        return switched
    }

    fun readPage(
        view: WebView,
        markSettled: Boolean = false,
    ) {
        if (!active || settledPage || failoverTriggered) return
        val source = view.url ?: return
        val sourceUri = source.toUri()
        if (!origin.owns(sourceUri)) {
            Log.d("EntangleDiscover", "ProviderBrowser non-owned url=$source loading=$loading")
            if (source.startsWith("chrome-error:", ignoreCase = true)) {
                if (!attemptFailover()) latestOnFailure()
            } else if (!loading && markSettled) {
                if (!attemptFailover()) {
                    val hostName = sourceUri.host ?: "an external page"
                    gatePrompt = "${origin.label} opened $hostName. Open ${origin.label} or Retry."
                }
            }
            return
        }
        view.evaluateJavascript(script) { value ->
            if (!active || settledPage || failoverTriggered) return@evaluateJavascript
            val result = runCatching { JSONObject(value) }.getOrNull()
            val page = result?.let { runCatching { cataloguePage(origin, it) }.getOrNull() }
            Log.d(
                "EntangleDiscover",
                "ProviderBrowser eval url=$source books=${page?.books?.size ?: -1} empty=${result?.optBoolean("empty")} " +
                    "challenge=${page?.needsChallenge} login=${page?.needsLogin} http=$httpErrorCode settled=$markSettled",
            )
            if (page != null && (page.books.isNotEmpty() || result.optBoolean("empty"))) {
                settledPage = true
                gatePrompt = null
                latestOnPage(page)
            } else if (page?.needsChallenge == true) {
                if (!attemptFailover()) {
                    gatePrompt = "${origin.label} requires quick browser verification to load results."
                }
            } else if (page?.needsLogin == true) {
                gatePrompt = "Sign in to ${origin.label} to browse results."
            } else {
                if (!loading && loadProgress >= 100) postLoadZeroPolls++
                if (httpErrorCode != null && (!attemptFailover() && markSettled)) {
                    gatePrompt = "${origin.label} returned HTTP $httpErrorCode. Open ${origin.label} or Retry."
                } else if (postLoadZeroPolls >= 2 && !attemptFailover() && markSettled) {
                    gatePrompt = "${origin.label} didn’t return books automatically. Open ${origin.label} or Retry."
                }
            }
        }
    }

    LaunchedEffect(request, attemptNonce) {
        var elapsedMs = 0L
        while (active && !settledPage && !failoverTriggered && elapsedMs < 18_000L) {
            delay(700L)
            elapsedMs += 700L
            val view = browser ?: continue
            if (!websiteVisible && elapsedMs >= 1_400L) {
                readPage(view, markSettled = !loading && elapsedMs >= 5_600L)
            }
            if (!websiteVisible && elapsedMs >= 6_300L && !failoverTriggered && gatePrompt == null) {
                if (attemptFailover()) return@LaunchedEffect
            }
            if (!websiteVisible && elapsedMs >= 11_200L && gatePrompt == null) {
                readPage(view, markSettled = true)
                if (gatePrompt == null) {
                    val err = httpErrorCode
                    gatePrompt =
                        if (err != null) {
                            "${origin.label} returned HTTP $err. Open ${origin.label} or Retry."
                        } else {
                            "${origin.label} is taking unexpectedly long. Open ${origin.label} or Retry."
                        }
                }
            }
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
        if (websiteVisible) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${origin.label} · In-app browser",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f).padding(start = 6.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = { browser?.let { readPage(it, markSettled = false) } },
                ) { Text(stringResource(R.string.browser_load_books)) }
                TextButton(onClick = { websiteVisible = false }) { Text(stringResource(R.string.browser_hide)) }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        browser = this
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        settings.allowContentAccess = false
                        settings.allowFileAccess = false
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = cleanBrowserUserAgent(ctx)
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.setSupportMultipleWindows(false)
                        webChromeClient =
                            object : WebChromeClient() {
                                override fun onProgressChanged(
                                    view: WebView?,
                                    newProgress: Int,
                                ) {
                                    loadProgress = newProgress.coerceIn(0, 100)
                                }
                            }
                        webViewClient =
                            object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    target: WebResourceRequest,
                                ): Boolean {
                                    if (!target.isForMainFrame) return false
                                    val uri = target.url
                                    if (origin.owns(uri) && uri.pathSegments.firstOrNull() in setOf("md5", "book")) {
                                        latestOnInspectUrl(uri)
                                        return true
                                    }
                                    if (origin.owns(uri) || uri.scheme == "https") return false
                                    return true
                                }

                                override fun onPageStarted(
                                    view: WebView,
                                    url: String,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    loading = true
                                    httpErrorCode = null
                                    settledPage = false
                                    postLoadZeroPolls = 0
                                    url
                                        .toUri()
                                        .host
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let { currentHost = it }
                                }

                                override fun onPageFinished(
                                    view: WebView,
                                    url: String,
                                ) {
                                    loading = false
                                    url
                                        .toUri()
                                        .host
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let { currentHost = it }
                                    CookieManager.getInstance().flush()
                                    readPage(view, markSettled = false)
                                    view.postDelayed({ if (active && !settledPage) readPage(view, markSettled = false) }, 800)
                                }

                                override fun onReceivedHttpError(
                                    view: WebView,
                                    target: WebResourceRequest,
                                    errorResponse: WebResourceResponse,
                                ) {
                                    if (active && target.isForMainFrame && errorResponse.statusCode >= 400) {
                                        Log.w("EntangleDiscover", "HTTP ${errorResponse.statusCode} on ${target.url}")
                                        httpErrorCode = errorResponse.statusCode
                                        loading = false
                                        view.postDelayed({ if (active && !settledPage) readPage(view, markSettled = true) }, 350)
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    target: WebResourceRequest,
                                    error: WebResourceError,
                                ) {
                                    if (active && target.isForMainFrame) {
                                        Log.w("EntangleDiscover", "WebView error ${error.errorCode}: ${error.description}")
                                        if (!attemptFailover()) latestOnFailure()
                                    }
                                }
                            }
                        setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                            val uri = url.toUri()
                            if (uri.scheme == "https") {
                                CookieManager.getInstance().flush()
                                val cookies =
                                    CookieManager.getInstance().getCookie(url)
                                        ?: CookieManager.getInstance().getCookie("https://$initialHost")
                                val guessed = URLUtil.guessFileName(url, contentDisposition, mimetype)
                                latestOnDirectDownload(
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
            if (!websiteVisible) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(
                        Modifier.fillMaxSize().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            tonalElevation = 1.dp,
                        ) {
                            Column(
                                Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (gatePrompt == null) {
                                    CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 2.5.dp)
                                    Text(
                                        "Loading ${origin.label}…",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    LinearProgressIndicator(
                                        progress = { (loadProgress / 100f).coerceIn(0.08f, 1f) },
                                        modifier = Modifier.width(180.dp),
                                    )
                                    Text(
                                        when {
                                            loadProgress in 1..99 -> "Connecting ($loadProgress%)…"
                                            loadProgress >= 100 -> "Reading catalogue…"
                                            else -> "Connecting…"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Text(
                                        gatePrompt.orEmpty(),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { websiteVisible = true }) {
                                            Text(stringResource(R.string.browser_open_origin, origin.label))
                                        }
                                        TextButton(onClick = {
                                            loading = true
                                            loadProgress = 0
                                            httpErrorCode = null
                                            gatePrompt = null
                                            settledPage = false
                                            postLoadZeroPolls = 0
                                            failoverTriggered = false
                                            attemptNonce++
                                            browser?.loadUrl(request.siteUri().toString())
                                        }) { Text(stringResource(R.string.novel_reader_retry)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Embedded background WebView loader used directly inside the BookDetails bottom
 * sheet for Z-Library / Anna's Archive. Extracts full metadata, description,
 * available formats, and online reader URL without ever auto-downloading.
 * Expands only when the user requests Sign-in / Web view or when login/challenge is needed.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ProviderBackgroundBookLoader(
    bookTitle: String,
    bookUrl: String,
    fallbackHost: String,
    websiteVisible: Boolean,
    downloadCommand: ProviderDownloadCommand?,
    onToggleWebsite: (Boolean) -> Unit,
    onLoadingChanged: (Boolean) -> Unit,
    onDetailsExtracted: (ProviderScrapedDetails) -> Unit,
    onDownloadIntercepted: (InterceptedDownload, stream: Boolean) -> Unit,
    onFailed: (String) -> Unit,
) {
    var active by remember(bookUrl) { mutableStateOf(true) }
    var webView by remember(bookUrl) { mutableStateOf<WebView?>(null) }
    var lastCommandId by remember(bookUrl) { mutableLongStateOf(-1L) }
    var pendingStreamIntent by remember(bookUrl) { mutableStateOf(false) }
    var awaitingDownloadId by remember(bookUrl) { mutableLongStateOf(-1L) }
    val timeoutMessage = stringResource(R.string.browser_download_timeout)
    val verifiedStreams = remember(bookUrl) { mutableMapOf<String, Boolean>() }
    val probingStreams = remember(bookUrl) { mutableSetOf<String>() }

    val latestDetails by rememberUpdatedState(onDetailsExtracted)
    val latestLoading by rememberUpdatedState(onLoadingChanged)
    val latestIntercept by rememberUpdatedState(onDownloadIntercepted)
    val latestFail by rememberUpdatedState(onFailed)
    val latestToggleWebsite by rememberUpdatedState(onToggleWebsite)

    DisposableEffect(bookUrl) {
        onDispose {
            active = false
            CookieManager.getInstance().flush()
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    LaunchedEffect(downloadCommand?.id, webView) {
        val cmd = downloadCommand ?: return@LaunchedEffect
        val web = webView ?: return@LaunchedEffect
        if (cmd.id == lastCommandId) return@LaunchedEffect
        lastCommandId = cmd.id
        awaitingDownloadId = cmd.id
        pendingStreamIntent = cmd.stream
        val quotedUrl = JSONObject.quote(cmd.format.url)
        val triggerJs =
            """
            (() => {
              const target = $quotedUrl;
              const links = Array.from(document.querySelectorAll('a[href]'));
              const match = links.find(a => {
                try { return new URL(a.getAttribute('href'), document.baseURI).href === target; } catch { return false; }
              });
              if (match) { match.click(); return true; }
              return false;
            })();
            """.trimIndent()
        web.evaluateJavascript(triggerJs) { clicked ->
            if (!active) return@evaluateJavascript
            if (clicked?.trim() != "true") {
                web.loadUrl(cmd.format.url)
            }
        }
    }

    LaunchedEffect(awaitingDownloadId) {
        val id = awaitingDownloadId
        if (id < 0L) return@LaunchedEffect
        delay(DOWNLOAD_START_TIMEOUT_MS)
        if (awaitingDownloadId == id) {
            awaitingDownloadId = -1L
            latestFail(timeoutMessage)
            latestToggleWebsite(true)
        }
    }

    fun probeStreamAvailability(
        view: WebView,
        details: ProviderScrapedDetails,
        candidateUrl: String,
    ) {
        if (!probingStreams.add(candidateUrl)) return
        val quoted = JSONObject.quote(candidateUrl)
        val startProbeJs =
            """
            ((url) => {
              window.__entangleStreamProbe = { url, state: 'pending', ok: false };
              fetch(url, { method: 'GET', credentials: 'include', redirect: 'follow' })
                .then(async (res) => {
                  const finalUrl = (res.url || url).toLowerCase();
                  if (!res.ok || /\/login|\/registration|diamwall|litera/i.test(finalUrl)) {
                    window.__entangleStreamProbe = { url, state: 'done', ok: false };
                    return;
                  }
                  const text = (await res.text()).slice(0, 4096).toLowerCase();
                  const blocked = /please log in|sign in to read|create a free account|access denied|id=["']verification["']/i.test(text);
                  window.__entangleStreamProbe = { url, state: 'done', ok: !blocked && text.length > 200 };
                })
                .catch(() => {
                  window.__entangleStreamProbe = { url, state: 'done', ok: false };
                });
            })($quoted);
            """.trimIndent()
        val pollProbeJs =
            """
            (() => {
              const p = window.__entangleStreamProbe;
              return p && p.url === $quoted ? (p.state + ':' + p.ok) : 'missing';
            })();
            """.trimIndent()

        fun checkResult(attemptNum: Int) {
            if (!active) return
            view.evaluateJavascript(pollProbeJs) { raw ->
                if (!active) return@evaluateJavascript
                val status = raw?.trim()?.trim('"').orEmpty()
                when {
                    status.startsWith("done:") -> {
                        val ok = status.endsWith(":true")
                        verifiedStreams[candidateUrl] = ok
                        Log.d("EntangleDiscover", "Stream probe url=$candidateUrl reachable=$ok")
                        if (ok) latestDetails(details.copy(streamUrl = candidateUrl))
                    }
                    attemptNum < 4 -> view.postDelayed({ checkResult(attemptNum + 1) }, 750)
                    else -> verifiedStreams[candidateUrl] = false
                }
            }
        }
        view.evaluateJavascript(startProbeJs) {
            view.postDelayed({ checkResult(1) }, 750)
        }
    }

    fun scrapeNow(view: WebView) {
        if (!active) return
        view.evaluateJavascript(BOOK_DETAILS_JS) { raw ->
            if (!active || raw == null) return@evaluateJavascript
            val details = parseProviderBookDetails(raw) ?: return@evaluateJavascript
            val candidateStream = details.streamUrl
            if (candidateStream == null) {
                latestDetails(details)
                return@evaluateJavascript
            }
            when (verifiedStreams[candidateStream]) {
                true -> latestDetails(details)
                false -> latestDetails(details.copy(streamUrl = null, streamLabel = ""))
                null -> {
                    latestDetails(details.copy(streamUrl = null, streamLabel = ""))
                    probeStreamAvailability(view, details, candidateStream)
                }
            }
        }
    }

    Column(
        if (websiteVisible) {
            Modifier.fillMaxWidth().height(390.dp)
        } else {
            Modifier.size(1.dp).alpha(0f)
        },
    ) {
        if (websiteVisible) {
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { webView?.takeIf { it.canGoBack() }?.goBack() },
                    enabled = webView?.canGoBack() == true,
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                Text(
                    "In-app page · $fallbackHost",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { webView?.reload() }) {
                    Icon(Icons.Default.Refresh, "Reload")
                }
                TextButton(onClick = {
                    webView?.let(::scrapeNow)
                    latestToggleWebsite(false)
                }) {
                    Text(stringResource(R.string.action_done))
                }
            }
        }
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
                    settings.userAgentString = cleanBrowserUserAgent(ctx)
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.setSupportMultipleWindows(false)
                    webViewClient =
                        object : WebViewClient() {
                            override fun onPageStarted(
                                view: WebView,
                                url: String,
                                favicon: android.graphics.Bitmap?,
                            ) {
                                latestLoading(true)
                            }

                            override fun onPageFinished(
                                view: WebView,
                                url: String,
                            ) {
                                latestLoading(false)
                                CookieManager.getInstance().flush()
                                scrapeNow(view)
                                view.postDelayed({ if (active) scrapeNow(view) }, 750)
                            }

                            override fun onReceivedHttpError(
                                view: WebView,
                                request: WebResourceRequest,
                                errorResponse: WebResourceResponse,
                            ) {
                                if (active && request.isForMainFrame && errorResponse.statusCode >= 400) {
                                    latestLoading(false)
                                    view.postDelayed({ if (active) scrapeNow(view) }, 400)
                                }
                            }

                            override fun onReceivedError(
                                view: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                if (active && request.isForMainFrame) {
                                    latestLoading(false)
                                    latestFail(error.description?.toString() ?: "Failed to load book page.")
                                }
                            }
                        }
                    setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                        val uri = url.toUri()
                        if (uri.scheme == "https") {
                            CookieManager.getInstance().flush()
                            val cookies =
                                CookieManager
                                    .getInstance()
                                    .getCookie(url)
                                    ?.takeIf { it.isNotBlank() }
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
                            val safeTitle = "${sanitizeFileStem(bookTitle)}.$ext"
                            val finalName =
                                if (guessed.isNotBlank() &&
                                    !guessed.startsWith("download", ignoreCase = true) &&
                                    usableFilename(guessed)
                                ) {
                                    guessed
                                } else {
                                    safeTitle
                                }
                            awaitingDownloadId = -1L
                            latestIntercept(
                                InterceptedDownload(
                                    url = url,
                                    filename = finalName,
                                    cookies = cookies,
                                    userAgent = userAgent,
                                    referer = viewUrlOrNull(webView) ?: bookUrl,
                                ),
                                pendingStreamIntent,
                            )
                        }
                    }
                    loadUrl(bookUrl)
                }
            },
        )
    }
}

/** Non-destructive modal browser sheet for signing in or browsing the provider site directly. */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderSignInSheet(
    providerLabel: String,
    initialUrl: String,
    fallbackHost: String,
    onInspectBookUrl: (Uri) -> Unit,
    onDownloadIntercepted: (InterceptedDownload) -> Unit,
    onDone: (refreshCatalogue: Boolean) -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var interacted by remember { mutableStateOf(false) }

    DisposableEffect(initialUrl) {
        onDispose {
            CookieManager.getInstance().flush()
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = { onDone(interacted) },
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
                    Text(
                        "$providerLabel · Sign in / Browser",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "Sign in once — Entangle keeps your session for native book details & downloads.",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onDone(true) }) { Text(stringResource(R.string.browser_refresh_grid)) }
                IconButton(onClick = { onDone(interacted) }) {
                    Icon(Icons.Default.Close, "Close")
                }
            }
            AnimatedVisibility(visible = loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webView = this
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        settings.allowContentAccess = false
                        settings.allowFileAccess = false
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = cleanBrowserUserAgent(ctx)
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.setSupportMultipleWindows(false)
                        webViewClient =
                            object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val uri = request.url
                                    val cleanHost = uri.host?.removePrefix("www.")?.lowercase()
                                    val sameOrZlibMirror =
                                        cleanHost != null &&
                                            (
                                                cleanHost.equals(fallbackHost, ignoreCase = true) ||
                                                    (
                                                        fallbackHost in zLibraryMirrors &&
                                                            zLibraryMirrors.any { m -> cleanHost == m || cleanHost.endsWith(".$m") }
                                                    )
                                            )
                                    if (request.isForMainFrame &&
                                        sameOrZlibMirror &&
                                        uri.pathSegments.firstOrNull() in setOf("md5", "book")
                                    ) {
                                        onInspectBookUrl(uri)
                                        return true
                                    }
                                    return uri.scheme != "https"
                                }

                                override fun onPageStarted(
                                    view: WebView,
                                    url: String,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    loading = true
                                }

                                override fun onPageFinished(
                                    view: WebView,
                                    url: String,
                                ) {
                                    loading = false
                                    interacted = true
                                    CookieManager.getInstance().flush()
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
                                onDownloadIntercepted(
                                    InterceptedDownload(
                                        url = url,
                                        filename = guessed,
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

private fun viewUrlOrNull(view: WebView?): String? = runCatching { view?.url }.getOrNull()

private const val DOWNLOAD_START_TIMEOUT_MS = 20_000L
