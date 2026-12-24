package com.example.mytube.browser

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebSettings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewBuilder
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.mytube.adblock.UblockScriptlets
import com.example.mytube.util.Constants
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

enum class BrowserMode { YOUTUBE, MUSIC, MOVIES, ANIME }

/** True for the tabs that browse the YouTube/Google account (YouTube + YouTube Music). */
val BrowserMode.isYoutubeFamily: Boolean
    get() = this == BrowserMode.YOUTUBE || this == BrowserMode.MUSIC

class WebViewManager {
    var webView: WebView? = null
        private set

    var musicWebView: WebView? = null
        private set

    var moviesWebView: WebView? = null
        private set

    var animeWebView: WebView? = null
        private set

    // In-app link overlay: a separate WebView shown over the page so a clicked
    // link never navigates the video/home tab away.
    private val _overlayWebView = mutableStateOf<WebView?>(null)
    val overlayWebView: WebView? get() = _overlayWebView.value

    val isOverlayVisible: Boolean get() = _overlayWebView.value != null

    private val _overlayTitle = mutableStateOf("")
    var overlayTitle: String
        get() = _overlayTitle.value
        private set(value) { _overlayTitle.value = value }

    private val _overlayUrl = mutableStateOf("")
    var overlayUrl: String
        get() = _overlayUrl.value
        private set(value) { _overlayUrl.value = value }

    private val _overlayLoading = mutableStateOf(false)
    var overlayLoading: Boolean
        get() = _overlayLoading.value
        private set(value) { _overlayLoading.value = value }

    private val _overlayProgress = mutableStateOf(0)
    var overlayProgress: Int
        get() = _overlayProgress.value
        private set(value) { _overlayProgress.value = value }

    private val _overlayCanGoBack = mutableStateOf(false)
    var overlayCanGoBack: Boolean
        get() = _overlayCanGoBack.value
        private set(value) { _overlayCanGoBack.value = value }

    private val _overlayCanGoForward = mutableStateOf(false)
    var overlayCanGoForward: Boolean
        get() = _overlayCanGoForward.value
        private set(value) { _overlayCanGoForward.value = value }

    // First URL to load when each WebView is created (resume support).
    // Consumed once the WebView is created.
    var pendingYoutubeUrl: String? = null
    var pendingMusicUrl: String? = null
    var pendingMoviesUrl: String? = null
    var pendingAnimeUrl: String? = null

    private val profiles = mutableMapOf<BrowserMode, Profile>()

    /** Per-WebView deadline for following server redirects after a clicked link. */
    private val clickRedirectUntil = mutableMapOf<WebView, Long>()

    /** Target carried by a clicked YouTube /redirect page and its deadline, per WebView. */
    private val clickedRedirectTarget = mutableMapOf<WebView, Pair<String, Long>>()

    private val _activeMode = mutableStateOf(BrowserMode.YOUTUBE)
    var activeMode: BrowserMode
        get() = _activeMode.value
        private set(value) { _activeMode.value = value }

    fun activate(mode: BrowserMode) {
        if (_activeMode.value == mode) return
        _activeMode.value = mode
        syncActiveNavState()
    }

    /**
     * Re-point the shared nav/URL state at the WebView for [activeMode] so the
     * back button and edge-swipe reflect the tab that is actually on screen.
     */
    private fun syncActiveNavState() {
        val wv = activeWebView() ?: return
        wv.url?.let { _currentUrl.value = it }
        _canGoBack.value = wv.canGoBack()
        _canGoForward.value = wv.canGoForward()
    }

    private fun activeWebView(): WebView? = when (activeMode) {
        BrowserMode.YOUTUBE -> webView
        BrowserMode.MUSIC -> musicWebView
        BrowserMode.MOVIES -> moviesWebView
        BrowserMode.ANIME -> animeWebView
    }

    /** Address a specific tab. Cleanup must never go through "active" — after a tab
     *  switch the active WebView is the wrong document and the teardown strands. */
    fun webViewFor(mode: BrowserMode): WebView? = when (mode) {
        BrowserMode.YOUTUBE -> webView
        BrowserMode.MUSIC -> musicWebView
        BrowserMode.MOVIES -> moviesWebView
        BrowserMode.ANIME -> animeWebView
    }

    private val _currentUrl = mutableStateOf(Constants.YOUTUBE_HOME)
    var currentUrl: String
        get() = _currentUrl.value
        private set(value) { _currentUrl.value = value }

    private val _pageTitle = mutableStateOf("MyTube")
    var pageTitle: String
        get() = _pageTitle.value
        private set(value) { _pageTitle.value = value }

    private val _isLoading = mutableStateOf(false)
    var isLoading: Boolean
        get() = _isLoading.value
        private set(value) { _isLoading.value = value }

    private val _canGoBack = mutableStateOf(false)
    var canGoBack: Boolean
        get() = _canGoBack.value
        private set(value) { _canGoBack.value = value }

    private val _canGoForward = mutableStateOf(false)
    var canGoForward: Boolean
        get() = _canGoForward.value
        private set(value) { _canGoForward.value = value }

    private val _progress = mutableStateOf(0)
    var progress: Int
        get() = _progress.value
        private set(value) { _progress.value = value }

    var onPageLoaded: ((String, String) -> Unit)? = null
    var onPersistablePage: ((BrowserMode, String) -> Unit)? = null
    var homeResolver: ((BrowserMode) -> String?)? = null
    var onNavigationBlocked: ((String) -> Unit)? = null
    var shouldIntercept: ((String) -> WebResourceResponse?)? = null
    var onPlaybackUpdate: ((Boolean, String, Double, Double, String?, Boolean, Boolean) -> Unit)? = null
    var networkBlocker: ((String) -> Boolean)? = null

    /**
     * Cancels an ad/tracker top-level navigation on non-YouTube tabs. Receives
     * (targetUrl, currentPageHost); returns true to block.
     */
    var shouldBlockNavigation: ((String, String?) -> Boolean)? = null

    /**
     * Supplies the document-start ad-block script for a given mode. Set by the
     * ViewModel so the script can include the current cosmetic filter set.
     */
    var documentStartScriptProvider: ((BrowserMode) -> String)? = null

    @Volatile
    private var documentStartSupported = false

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private val _fullscreenView = mutableStateOf<View?>(null)
    var fullscreenView: View?
        get() = _fullscreenView.value
        private set(value) { _fullscreenView.value = value }

    /**
     * Reads the Compose-observable state, not the raw [customView] field. Reading the
     * plain field meant nothing that observed this ever recomposed.
     */
    val isFullscreen: Boolean
        get() = _fullscreenView.value != null

    private val _videoState = mutableStateOf(VideoState())
    val videoState: VideoState
        get() = _videoState.value

    /** Fired when the page enters real (custom view) fullscreen. */
    var onCustomViewShown: (() -> Unit)? = null

    /** Fired when the page leaves real (custom view) fullscreen. */
    var onCustomViewHidden: (() -> Unit)? = null

    private inner class PlaybackBridge {
        @JavascriptInterface
        fun onPlaybackStateChanged(
            playing: Boolean,
            title: String,
            duration: Double,
            currentTime: Double,
            artUrl: String?,
            canNext: Boolean,
            canPrev: Boolean
        ) {
            onPlaybackUpdate?.invoke(playing, title, duration, currentTime, artUrl, canNext, canPrev)
        }

        @JavascriptInterface
        fun onVideoStateChanged(hasVideo: Boolean, isWatchPage: Boolean) {
            val next = VideoState(hasVideo, isWatchPage)
            if (next != _videoState.value) _videoState.value = next
        }

        @JavascriptInterface
        fun onFullscreenCssApplied(applied: Boolean) {
            Log.d(TAG, "fullscreen CSS applied=$applied")
        }

        @JavascriptInterface
        fun onFullscreenCssAudit(audit: String) {
            Log.d(TAG, "chrome: $audit")
        }

        @JavascriptInterface
        fun onPlaybackDiag(payload: String) {
            com.example.mytube.util.PlaybackDiagnostics.record("page $payload")
        }
    }

    fun getOrCreateWebView(mode: BrowserMode, context: Context): WebView {
        return when (mode) {
            BrowserMode.YOUTUBE -> webView ?: createYoutubeWebView(context)
            BrowserMode.MUSIC -> musicWebView ?: createMusicWebView(context)
            BrowserMode.MOVIES -> moviesWebView ?: createMoviesWebView(context)
            BrowserMode.ANIME -> animeWebView ?: createAnimeWebView(context)
        }
    }

    private fun createYoutubeWebView(context: Context): WebView {
        val wv = MediaWebView(context)
        configureWebView(wv, BrowserMode.YOUTUBE)
        webView = wv
        val initial = pendingYoutubeUrl ?: Constants.YOUTUBE_HOME
        pendingYoutubeUrl = null
        wv.loadUrl(normalizeUrl(initial))
        return wv
    }

    private fun createMusicWebView(context: Context): WebView {
        val wv = MediaWebView(context)
        configureWebView(wv, BrowserMode.MUSIC)
        musicWebView = wv
        val initial = pendingMusicUrl ?: Constants.YOUTUBE_MUSIC_HOME
        pendingMusicUrl = null
        wv.loadUrl(normalizeUrl(initial))
        return wv
    }

    private fun createMoviesWebView(context: Context): WebView {
        val wv = createProfiledWebView(BrowserMode.MOVIES, Constants.MOVIE_PROFILE_NAME, context)
        moviesWebView = wv
        val initial = pendingMoviesUrl
            ?: homeResolver?.invoke(BrowserMode.MOVIES)
            ?: Constants.MOVIES_HOME
        pendingMoviesUrl = null
        wv.loadUrl(normalizeUrl(initial))
        return wv
    }

    private fun createAnimeWebView(context: Context): WebView {
        val wv = createProfiledWebView(BrowserMode.ANIME, Constants.ANIME_PROFILE_NAME, context)
        animeWebView = wv
        val initial = pendingAnimeUrl
            ?: homeResolver?.invoke(BrowserMode.ANIME)
            ?: Constants.ANIME_HOME
        pendingAnimeUrl = null
        wv.loadUrl(normalizeUrl(initial))
        return wv
    }

    // androidx.annotation.OptIn, not kotlin.OptIn: WebViewBuilder.Experimental is an
    // androidx.annotation.RequiresOptIn marker, not a kotlin.RequiresOptIn one, so
    // kotlinc treats the Kotlin @OptIn as a no-op - it warns about exactly that - and
    // lint still reported the call site as an unsafe opt-in usage. This is the form
    // lint asks for, and unlike marking this function @Experimental it does not
    // propagate the opt-in out to every caller.
    @androidx.annotation.OptIn(WebViewBuilder.Experimental::class)
    private fun createProfiledWebView(mode: BrowserMode, profileName: String, context: Context): WebView {
        val profile = ensureProfile(profileName, mode)
        val wv: WebView = if (profile != null &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEBVIEW_BUILDER_EXPERIMENTAL_V1)
        ) {
            try {
                WebViewBuilder(WebViewBuilder.PRESET_LEGACY)
                    .setProfile(profileName)
                    .build(context)
            } catch (_: Exception) {
                profiles.remove(mode)
                MediaWebView(context)
            }
        } else {
            MediaWebView(context)
        }
        configureWebView(wv, mode)
        return wv
    }

    private fun ensureProfile(profileName: String, mode: BrowserMode): Profile? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return null
        return try {
            ProfileStore.getInstance().getOrCreateProfile(profileName).also { profiles[mode] = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun configureWebView(wv: WebView, mode: BrowserMode) {
        val docStartScript = runCatching {
            documentStartScriptProvider?.invoke(mode) ?: UblockScriptlets.getDocumentStartJs()
        }.getOrElse { UblockScriptlets.getDocumentStartJs() }
        wv.apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true
                useWideViewPort = true
                // Constant for the life of the tab. It used to be switched off
                // when the PiP window opened, and changing a WebSetting at
                // runtime re-lays-out the whole page - with the video playing -
                // which is what made the picture stutter and buffer on the way
                // into PiP.
                //
                // The overview mode does not need to be off for the PiP picture:
                // it maps the layout viewport onto the visible window, so 100vw
                // and 100vh are the window, and the page around the player is
                // hidden by the sweep anyway.
                loadWithOverviewMode = true
                builtInZoomControls = false
                setSupportZoom(false)
                mediaPlaybackRequiresUserGesture = false
                userAgentString = browserUserAgent(wv.context)
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                // No popup windows: target="_blank" and window.open become
                // same-WebView navigations, gated centrally in
                // shouldOverrideUrlLoading. onCreateWindow below stays a
                // defensive rejection.
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    isAlgorithmicDarkeningAllowed = false
                }
            }
            if (mode.isYoutubeFamily) {
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            } else {
                profiles[mode]?.cookieManager?.setAcceptThirdPartyCookies(this, true)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
            addJavascriptInterface(PlaybackBridge(), "Android")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    return interceptNavigation(
                        view = view,
                        request = request,
                        youtubeFamily = mode.isYoutubeFamily,
                        openOverlay = true
                    )
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    if (networkBlocker?.invoke(url) == true) {
                        return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                    blockAdDomain(url)?.let { return it }
                    if (isYoutubeApi(url)) {
                        interceptYoutubeApi(request)?.let { resp ->
                            if (com.example.mytube.util.PlaybackDiagnostics.enabled) {
                                com.example.mytube.util.PlaybackDiagnostics.record(
                                    "ytapi replay ${request.method} ${url.substringBefore('?')} -> ${resp.statusCode} ${resp.mimeType}"
                                )
                            }
                            return resp
                        }
                        if (com.example.mytube.util.PlaybackDiagnostics.enabled) {
                            com.example.mytube.util.PlaybackDiagnostics.record(
                                "ytapi fallback ${request.method} ${url.substringBefore('?')}"
                            )
                        }
                    }
                    return shouldIntercept?.invoke(url)
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (url != null) {
                        _currentUrl.value = url
                    }
                    _isLoading.value = true
                    // Fallback when the WebView can't run true document-start
                    // scripts: inject as early as the page lifecycle allows.
                    if (!documentStartSupported) {
                        runCatching { view.evaluateJavascript(docStartScript, null) }
                    }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    clickRedirectUntil.remove(view)
                    if (url != null &&
                        NavigationPolicy.youtubeRedirectTarget(url) == null
                    ) {
                        clickedRedirectTarget.remove(view)
                    }
                    if (url != null) _currentUrl.value = url
                    if (url != null && redirectIfDeadMirror(view, mode, url)) return
                    _isLoading.value = false
                    _canGoBack.value = view.canGoBack()
                    _canGoForward.value = view.canGoForward()
                    onPageLoaded?.invoke(_currentUrl.value, _pageTitle.value)
                    if (url != null && url.startsWith("http")) {
                        onPersistablePage?.invoke(mode, url)
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (url != null) _currentUrl.value = url
                    _canGoBack.value = view.canGoBack()
                    _canGoForward.value = view.canGoForward()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    _progress.value = newProgress
                }

                override fun onReceivedTitle(view: WebView, title: String?) {
                    _pageTitle.value = title ?: "MyTube"
                }

                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    customViewCallback?.onCustomViewHidden()
                    customView = view
                    customViewCallback = callback
                    _fullscreenView.value = view
                    onCustomViewShown?.invoke()
                }

                override fun onHideCustomView() {
                    customViewCallback?.onCustomViewHidden()
                    customView = null
                    customViewCallback = null
                    _fullscreenView.value = null
                    onCustomViewHidden?.invoke()
                }

                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message
                ): Boolean {
                    // Defensive: multiple windows are disabled, so this should
                    // not be reached. Never create a popup WebView.
                    return false
                }
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(wv, docStartScript, setOf("*"))
                documentStartSupported = true
            } catch (e: Exception) {
                documentStartSupported = false
                Log.w(TAG, "addDocumentStartJavaScript failed: ${e.message}")
            }
        } else {
            documentStartSupported = false
            Log.w(TAG, "DOCUMENT_START_SCRIPT unsupported; using onPageStarted fallback")
        }
    }

    fun hideCustomView() {
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
        if (_fullscreenView.value != null) {
            _fullscreenView.value = null
            onCustomViewHidden?.invoke()
        }
    }

    /**
     * Central navigation gate for a main tab and for the link overlay.
     *
     * @return true when the WebView must not load the request (blocked, or
     * handled by the overlay / an unwrapped redirector).
     */
    private fun interceptNavigation(
        view: WebView,
        request: WebResourceRequest,
        youtubeFamily: Boolean,
        openOverlay: Boolean
    ): Boolean {
        if (!request.isForMainFrame) return false
        val url = request.url.toString()
        val now = SystemClock.uptimeMillis()
        val redirectActive = (clickRedirectUntil[view] ?: 0L) > now
        val pageHost = NavigationPolicy.hostOf(view.url)
        val requestRedirectTarget = NavigationPolicy.youtubeRedirectTarget(url)
        val effectiveUrl = requestRedirectTarget ?: url
        val internal = NavigationPolicy.isInternalTarget(effectiveUrl, view.url, youtubeFamily)
        val blockedByFilter = !internal &&
            shouldBlockNavigation?.invoke(effectiveUrl, pageHost) == true
        val storedTarget = clickedRedirectTarget[view]
            ?.takeIf { it.second > now }
            ?.first
        val targetMatches = storedTarget != null &&
            NavigationPolicy.matchesRedirectTarget(url, storedTarget)
        val decision = NavigationPolicy.decide(
            requestUrl = url,
            currentPageUrl = view.url,
            youtubeFamily = youtubeFamily,
            hasGesture = request.hasGesture(),
            isRedirect = request.isRedirect(),
            clickRedirectActive = redirectActive,
            clickedRedirectTargetMatches = targetMatches,
            blockedByFilter = blockedByFilter
        )
        if (decision == NavigationDecision.BLOCK) {
            onNavigationBlocked?.invoke(url)
            return true
        }
        val youtubeRedirectorClick = requestRedirectTarget != null &&
            NavigationPolicy.isYoutubeHost(pageHost)
        val clickInitiated = request.hasGesture() || redirectActive ||
            targetMatches || youtubeRedirectorClick
        if (!internal) {
            if (!clickInitiated) {
                onNavigationBlocked?.invoke(url)
                return true
            }
            if (openOverlay) {
                clickRedirectUntil.remove(view)
                clickedRedirectTarget.remove(view)
                openLinkOverlay(effectiveUrl, view.context)
                return true
            }
        }
        if (request.hasGesture()) {
            clickRedirectUntil[view] = now + NavigationPolicy.CLICK_REDIRECT_WINDOW_MS
        }
        if (requestRedirectTarget != null && clickInitiated) {
            clickedRedirectTarget[view] =
                requestRedirectTarget to (now + NavigationPolicy.CLICK_REDIRECT_WINDOW_MS)
            clickRedirectUntil[view] = now + NavigationPolicy.CLICK_REDIRECT_WINDOW_MS
        }
        if (targetMatches) {
            clickedRedirectTarget.remove(view)
            clickRedirectUntil[view] = now + NavigationPolicy.CLICK_REDIRECT_WINDOW_MS
        }
        // Skip YouTube's warning/redirect page; the clicked target is already
        // unwrapped and checked above.
        if (requestRedirectTarget != null && effectiveUrl != url) {
            view.loadUrl(effectiveUrl)
            return true
        }
        return false
    }

    private fun openLinkOverlay(url: String, context: Context) {
        val previous = _overlayWebView.value
        if (previous != null) {
            previous.stopLoading()
            clickRedirectUntil.remove(previous)
            clickedRedirectTarget.remove(previous)
        }
        val wv = MediaWebView(context)
        configureOverlayWebView(wv)
        _overlayTitle.value = ""
        _overlayUrl.value = url
        _overlayLoading.value = true
        _overlayProgress.value = 0
        _overlayCanGoBack.value = false
        _overlayCanGoForward.value = false
        _overlayWebView.value = wv
        // The overlay is only opened from a clicked link, so an immediate
        // server-side redirect of that destination (shorteners, http->https
        // across hosts) belongs to the same click.
        clickRedirectUntil[wv] =
            SystemClock.uptimeMillis() + NavigationPolicy.CLICK_REDIRECT_WINDOW_MS
        wv.loadUrl(url)
    }

    fun closeLinkOverlay() {
        val wv = _overlayWebView.value ?: return
        wv.stopLoading()
        clickRedirectUntil.remove(wv)
        clickedRedirectTarget.remove(wv)
        _overlayWebView.value = null
        _overlayTitle.value = ""
        _overlayUrl.value = ""
        _overlayLoading.value = false
        _overlayProgress.value = 0
        _overlayCanGoBack.value = false
        _overlayCanGoForward.value = false
    }

    fun overlayGoBack(): Boolean {
        val wv = overlayWebView ?: return false
        if (!wv.canGoBack()) return false
        wv.goBack()
        return true
    }

    fun overlayGoForward(): Boolean {
        val wv = overlayWebView ?: return false
        if (!wv.canGoForward()) return false
        wv.goForward()
        return true
    }

    private fun configureOverlayWebView(wv: WebView) {
        val docStartScript = runCatching {
            documentStartScriptProvider?.invoke(BrowserMode.YOUTUBE)
                ?: UblockScriptlets.getDocumentStartJs()
        }.getOrElse { UblockScriptlets.getDocumentStartJs() }
        var docStartSupported = false
        wv.apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                mediaPlaybackRequiresUserGesture = false
                userAgentString = browserUserAgent(wv.context)
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    isAlgorithmicDarkeningAllowed = false
                }
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    return interceptNavigation(
                        view = view,
                        request = request,
                        youtubeFamily = false,
                        openOverlay = false
                    )
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    if (networkBlocker?.invoke(url) == true) {
                        return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                    blockAdDomain(url)?.let { return it }
                    return shouldIntercept?.invoke(url)
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (url != null) _overlayUrl.value = url
                    _overlayLoading.value = true
                    _overlayProgress.value = 0
                    updateOverlayHistory(view)
                    if (!docStartSupported) {
                        runCatching { view.evaluateJavascript(docStartScript, null) }
                    }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    clickRedirectUntil.remove(view)
                    if (url != null && NavigationPolicy.youtubeRedirectTarget(url) == null) {
                        clickedRedirectTarget.remove(view)
                    }
                    if (url != null) _overlayUrl.value = url
                    _overlayLoading.value = false
                    updateOverlayHistory(view)
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (url != null) _overlayUrl.value = url
                    updateOverlayHistory(view)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    _overlayProgress.value = newProgress
                }

                override fun onReceivedTitle(view: WebView, title: String?) {
                    _overlayTitle.value = title.orEmpty()
                }

                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message
                ): Boolean = false
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(wv, docStartScript, setOf("*"))
                docStartSupported = true
            } catch (e: Exception) {
                Log.w(TAG, "overlay addDocumentStartJavaScript failed: ${e.message}")
            }
        }
    }

    private fun updateOverlayHistory(view: WebView) {
        _overlayCanGoBack.value = view.canGoBack()
        _overlayCanGoForward.value = view.canGoForward()
    }

    /**
     * Looks like plain Chrome mobile to sites: the WebView markers (`; wv` and
     * the old `Version/4.0` token) make sites treat this as an embedded/bot
     * browser and serve stripped-down, held-back pages.
     */
    private fun browserUserAgent(context: Context): String =
        WebSettings.getDefaultUserAgent(context)
            .replace("; wv", "")
            .replace("Version/4.0 ", "")

    companion object {
        private const val TAG = "WebViewManager"

        /**
         * How long the synthesised touch stays down. Long enough that Chromium treats
         * it as a tap, short enough that YouTube does not see a long press.
         */
        private const val TAP_HOLD_MS = 60L

        private val YOUTUBE_API_PATHS = listOf(
            "/youtubei/v1/player",
            "/youtubei/v1/browse",
            "/youtubei/v1/search",
            "/youtubei/v1/next",
        )
    }

    private fun isYoutubeApi(url: String): Boolean =
        YOUTUBE_API_PATHS.any { url.contains(it) }

    /**
     * Reads a request body via the (hidden) `getRequestBody()` accessor. Returns
     * null when unavailable, so callers can fall back to normal loading.
     */
    private fun readRequestBody(request: WebResourceRequest): InputStream? {
        val candidates = listOf(request.javaClass, WebResourceRequest::class.java)
        for (cls in candidates) {
            try {
                val m = cls.getMethod("getRequestBody")
                return m.invoke(request) as? InputStream
            } catch (_: Exception) {
            }
        }
        return null
    }

    /**
     * The movie/anime mirrors rotate and get seized constantly. When a page loads
     * on a known-dead host, bounce to the currently resolved home instead of
     * showing the mirror's own "Page not found" route.
     */
    private fun redirectIfDeadMirror(view: WebView, mode: BrowserMode, url: String): Boolean {
        if (mode.isYoutubeFamily) return false
        val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase() ?: return false
        if (host !in Constants.DEAD_MOVIE_HOSTS) return false
        val home = homeResolver?.invoke(mode)?.takeIf { it.isNotBlank() } ?: return false
        if (url.startsWith(home)) return false
        _isLoading.value = false
        view.loadUrl(home)
        return true
    }

    /**
     * Fetch the `/youtubei/` response on the native side and strip ad keys from
     * the JSON before the page sees it. Never returns an empty body (that breaks
     * playback) — on any anomaly we return null and let the WebView load it.
     */
    private fun interceptYoutubeApi(request: WebResourceRequest): WebResourceResponse? {
        val isPost = request.method.equals("POST", ignoreCase = true)
        // The request body isn't part of the public WebResourceRequest API. If we
        // can't read it, skip interception rather than replaying an empty POST
        // (which would fail and force a duplicate request).
        val requestBody = if (isPost) readRequestBody(request) else null
        if (isPost && requestBody == null) return null
        return try {
            val url = request.url.toString()
            val conn = (URL(url).openConnection() as? HttpURLConnection) ?: return null
            conn.requestMethod = request.method
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            for ((k, v) in request.requestHeaders) {
                // Let HttpURLConnection manage encoding/length so the body we
                // read is already decoded and safe to re-serve.
                if (k.equals("Host", ignoreCase = true)) continue
                if (k.equals("Accept-Encoding", ignoreCase = true)) continue
                if (k.equals("Content-Length", ignoreCase = true)) continue
                if (k.equals("Connection", ignoreCase = true)) continue
                conn.setRequestProperty(k, v)
            }
            conn.setRequestProperty("User-Agent", webView?.settings?.userAgentString ?: "Mozilla/5.0")
            CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
            if (requestBody != null) {
                conn.doOutput = true
                requestBody.copyTo(conn.outputStream)
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            val contentType = conn.contentType ?: return null
            if (!contentType.contains("json", ignoreCase = true)) return null
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            val stripped = stripAdKeys(raw)
            if (stripped == null) return null
            val mime = contentType.substringBefore(';').trim()
            val headers = conn.headerFields
                ?.filterKeys { it != null }
                ?.mapKeys { it.key!! }
                ?.filterKeys {
                    !it.equals("Content-Encoding", ignoreCase = true) &&
                        !it.equals("Content-Length", ignoreCase = true) &&
                        !it.equals("Transfer-Encoding", ignoreCase = true)
                }
                ?.mapValues { it.value.joinToString(", ") }
                ?: emptyMap()
            WebResourceResponse(mime, "utf-8", code, "OK", headers, stripped.byteInputStream(Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "Youtube API intercept failed: ${e.message}")
            if (com.example.mytube.util.PlaybackDiagnostics.enabled) {
                com.example.mytube.util.PlaybackDiagnostics.record("ytapi error ${e.javaClass.simpleName}: ${e.message}")
            }
            null
        }
    }

    /** Returns null when nothing changed so callers can pass the response through. */
    private fun stripAdKeys(json: String): String? {
        return try {
            val obj = JSONObject(json)
            if (pruneJson(obj)) obj.toString() else null
        } catch (e: Exception) {
            Log.w(TAG, "stripAdKeys failed: ${e.message}")
            null
        }
    }

    private fun pruneJson(node: Any?): Boolean {
        var changed = false
        when (node) {
            is JSONObject -> {
                val keys = node.keys().asSequence().toList()
                for (k in keys) {
                    if (k in UblockScriptlets.AD_KEYS) {
                        node.remove(k)
                        changed = true
                    } else if (pruneJson(node.opt(k))) {
                        changed = true
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (pruneJson(node.opt(i))) changed = true
                }
            }
        }
        return changed
    }

    private fun blockAdDomain(url: String): WebResourceResponse? {
        val host = kotlin.runCatching { java.net.URI(url).host }.getOrNull() ?: return null
        val adDomains = listOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.com",
            "pagead2.googlesyndication.com"
        )
        if (adDomains.any { host.contains(it, ignoreCase = true) }) {
            android.util.Log.d(TAG, "Blocked ad domain: $url")
            return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        return null
    }

    fun loadUrl(url: String) {
        activeWebView()?.loadUrl(url)
    }

    fun goBack(): Boolean {
        return activeWebView()?.let {
            if (it.canGoBack()) {
                it.goBack()
                true
            } else false
        } ?: false
    }

    fun goForward(): Boolean {
        return activeWebView()?.let {
            if (it.canGoForward()) {
                it.goForward()
                true
            } else false
        } ?: false
    }

    fun reload() {
        activeWebView()?.reload()
    }

    fun scrollVideoIntoView() {
        evaluateJs(
            "(function(){var v=document.querySelector('video');" +
                "if(v){v.scrollIntoView({block:'center',inline:'center'});}})()"
        )
    }

    private var videoOnlyMode = false

    /**
     * While in PiP, strip the page down to just the video player so the
     * PiP window doesn't show the page's responsive sidebar/header layout.
     *
     * The CSS itself now lives in video_state.js and shares one <style> element with
     * the rotate-fullscreen mode; two separate blocks both pinned .html5-video-player
     * with !important and fought over it.
     *
     * Turning it off always reaches the page, even when the flag says it is
     * already off. The flag and the page can disagree - the page was reloaded
     * while the window was a PiP window, the mode was left behind by a rotation
     * - and a page that still carries the PiP stylesheet keeps the video pinned
     * over the whole window and YouTube's controls out of reach.
     */
    fun setVideoOnlyMode(enabled: Boolean) {
        if (enabled && videoOnlyMode) return
        videoOnlyMode = enabled
        evaluateJs(
            "(function(){var s=document.getElementById('mytube-pip-video-only');" +
                "if(s&&s.parentNode){s.parentNode.removeChild(s);}" +
                "window.MyTubeSetPipMode&&window.MyTubeSetPipMode($enabled);})()"
        )
    }

    /**
     * Points a movies or anime tab at a new home URL.
     *
     * A tab keeps its own WebView for the whole session, so a source changed in
     * Settings did nothing at all: the tab carried on showing the page it was
     * already on. The cache is dropped as well, so the new home is not served a
     * stale copy of the old one.
     */
    fun applySourceUrl(mode: BrowserMode, url: String) {
        val target = normalizeUrl(url)
        when (mode) {
            BrowserMode.ANIME -> pendingAnimeUrl = target
            BrowserMode.MOVIES -> pendingMoviesUrl = target
            else -> return
        }
        val wv = webViewFor(mode) ?: return
        wv.clearCache(true)
        wv.loadUrl(target)
        Log.d(TAG, "source: $mode now points at $target")
    }

    /**
     * Makes sure a tab is showing the site it is configured for. Same host: left
     * alone, so the user does not lose the page they are on. Different host:
     * navigated to the configured home.
     */
    fun ensureHost(mode: BrowserMode, url: String) {
        val wv = webViewFor(mode) ?: return
        val current = wv.url ?: return
        val target = normalizeUrl(url)
        if (SourceUrlPolicy.sameOrigin(current, target)) return
        wv.loadUrl(target)
    }

    /**
     * A source typed without a scheme is a hostname, and a WebView will not
     * load one: it reads "hianimes.se" as a cleartext address and refuses it.
     */
    private fun normalizeUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            return trimmed
        }
        return "https://$trimmed"
    }

    /**
     * Makes the page lay out again for the size the window has now.
     *
     * Chromium does not always re-layout when the WebView is resized, and a page
     * that still believes it is in landscape keeps the landscape picture after a
     * rotation back to portrait - the video then hangs off the screen.
     */
    fun refreshViewport(mode: BrowserMode) {
        val wv = webViewFor(mode) ?: return
        wv.requestLayout()
        // Re-applying the wide-viewport flag makes Chromium recompute the layout
        // viewport. Setting it to the value it already has does nothing, so it
        // goes off and on again.
        val wide = wv.settings.useWideViewPort
        wv.settings.useWideViewPort = false
        wv.settings.useWideViewPort = wide
        evaluateJsIn(mode, "window.MyTubeFsRefresh && window.MyTubeFsRefresh()")
    }

    /** Rotate-to-fullscreen CSS. Always addressed to a specific tab, never "active". */
    fun setFullscreenCss(mode: BrowserMode, enabled: Boolean) {
        evaluateJsIn(
            mode,
            "window.MyTubeSetFsCss&&window.MyTubeSetFsCss($enabled)"
        )
    }

    /**
     * Taps YouTube's own fullscreen button with a real touch, without anyone touching
     * the screen.
     *
     * `requestFullscreen()` refuses to run without transient user activation.
     * `evaluateJavascript` cannot manufacture that and neither can a synthetic DOM
     * event, because Blink only grants activation for input that arrives over the real
     * browser-to-renderer pipeline. A `MotionEvent` handed to [android.view.View
     * .dispatchTouchEvent] enters exactly that pipeline, so this is the one route to
     * making YouTube run its own fullscreen path from a rotation - and YouTube's own
     * path is what brings its control bar, seek bar, lock button and double-tap
     * seeking along. No CSS imitation of any of that comes close.
     *
     * Coordinates come from `MyTubeFsButtonRect` in CSS px and are scaled into the
     * WebView's own coordinate space, which is what `dispatchTouchEvent` wants.
     *
     * [onAttempted] is told whether a tap was dispatched. The button lookup is a
     * round trip into the page, so a caller that needs to retry cannot know the
     * answer until it arrives.
     */
    fun tapFullscreenButton(mode: BrowserMode, onAttempted: (Boolean) -> Unit) {
        val wv = webViewFor(mode) ?: run {
            Log.w(TAG, "tap fs: no webview for $mode")
            onAttempted(false)
            return
        }
        wv.evaluateJavascript("window.MyTubeFsButtonRect && window.MyTubeFsButtonRect()") { raw ->
            val body = raw?.trim().orEmpty()
            if (body.isEmpty() || body == "null") {
                Log.w(TAG, "tap fs: rect script returned nothing")
                onAttempted(false)
                return@evaluateJavascript
            }
            val rect = runCatching { JSONObject(body) }.getOrNull()
            if (rect == null) {
                Log.w(TAG, "tap fs: unparseable rect $body")
                onAttempted(false)
                return@evaluateJavascript
            }
            if (!rect.optBoolean("found", false)) {
                // Normal during the first moments after a rotation: YouTube rebuilds
                // the player and the control overlay holding the button is not back yet.
                Log.w(TAG, "tap fs: button not ready; will retry")
                restoreFullscreenChrome(mode)
                onAttempted(false)
                return@evaluateJavascript
            }
            // devicePixelRatio, not getScale(): with useWideViewPort the layout
            // viewport is sized so that CSS px reach view px via the ratio, and
            // getScale() only reports page zoom, which is 1.0 here. Using it put
            // the tap at a quarter of the intended position.
            val dpr = rect.optDouble("dpr", 1.0).takeIf { it > 0.0 } ?: 1.0
            val x = (rect.optDouble("x") * dpr).toFloat()
            val y = (rect.optDouble("y") * dpr).toFloat()
            Log.d(
                TAG,
                "tap fs: target cls=${rect.optString("cls")} label=${rect.optString("label")} " +
                    "view=(${x.toInt()},${y.toInt()}) dpr=$dpr viewSize=${wv.width}x${wv.height} " +
                    "vw=${rect.optInt("vw")} vh=${rect.optInt("vh")}"
            )
            Log.d(TAG, "tap fs: stack ${rect.optString("stack")}")
            val down = SystemClock.uptimeMillis()
            wv.evaluateJavascript(
                "window.MyTubeFsTapProbe && window.MyTubeFsTapProbe();" +
                    "window.MyTubeFsArmPromote && window.MyTubeFsArmPromote()", null
            )
            val downEvent = newTouch(down, down, MotionEvent.ACTION_DOWN, x, y)
            val downHandled = wv.dispatchTouchEvent(downEvent)
            downEvent.recycle()
            // Held long enough that the renderer classifies it as a tap rather than
            // the start of a scroll or a long press.
            mainHandler.postDelayed({
                val upEvent = newTouch(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)
                val upHandled = wv.dispatchTouchEvent(upEvent)
                upEvent.recycle()
                Log.d(TAG, "tap fs: dispatched tap at ${x.toInt()},${y.toInt()} handled=$downHandled/$upHandled")
                // YouTube's chrome owns its own visibility from here; leaving ours
                // forced on would pin a hidden-chrome state over the real fullscreen UI.
                restoreFullscreenChrome(mode)
                onAttempted(true)
            }, TAP_HOLD_MS)
        }
    }

    private fun restoreFullscreenChrome(mode: BrowserMode) {
        evaluateJsIn(mode, "window.MyTubeFsRestoreChrome && window.MyTubeFsRestoreChrome()")
    }

    private fun newTouch(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float
    ): MotionEvent = MotionEvent.obtain(downTime, eventTime, action, x, y, 0).apply {
        // Chromium's gesture recogniser keys off the tool type, and a finger is what
        // grants activation; the default source is unknown.
        source = InputDevice.SOURCE_TOUCHSCREEN
    }

    fun exitNativeFullscreen(mode: BrowserMode) {
        evaluateJsIn(mode, "window.MyTubeExitNativeFullscreen&&window.MyTubeExitNativeFullscreen()")
    }

    fun evaluateJs(script: String) {
        activeWebView()?.evaluateJavascript(script, null)
    }

    fun evaluateJsIn(mode: BrowserMode, script: String) {
        webViewFor(mode)?.evaluateJavascript(script, null)
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    fun evaluateJsFromMainThread(script: String) {
        mainHandler.post { activeWebView()?.evaluateJavascript(script, null) }
    }

    fun evaluateJsInFromMainThread(mode: BrowserMode, script: String) {
        mainHandler.post { webViewFor(mode)?.evaluateJavascript(script, null) }
    }

    /** As [evaluateJsInFromMainThread], with the result handed back. */
    fun evaluateJsInFromMainThread(mode: BrowserMode, script: String, onResult: (String?) -> Unit) {
        mainHandler.post {
            webViewFor(mode)?.evaluateJavascript(script) { onResult(it) }
        }
    }

    /**
     * Keeps the page visible to Chromium, so it is not paused behind the app's
     * back.
     *
     * Chromium pauses the media of a page that goes hidden, and the window goes
     * away when the app enters a PiP window. See [MediaWebView.keepPageVisible].
     */
    fun setKeepPageVisible(keep: Boolean) {
        listOf(webView, musicWebView, moviesWebView, animeWebView).forEach { wv ->
            (wv as? MediaWebView)?.keepPageVisible = keep
        }
    }

    fun destroy() {
        clickRedirectUntil.clear()
        clickedRedirectTarget.clear()
        _overlayWebView.value?.let { wv ->
            runCatching {
                wv.stopLoading()
                wv.destroy()
            }
        }
        _overlayWebView.value = null
        listOf(webView, musicWebView, moviesWebView, animeWebView).forEach { wv ->
            wv?.apply {
                stopLoading()
                destroy()
            }
        }
        webView = null
        musicWebView = null
        moviesWebView = null
        animeWebView = null
    }
}
