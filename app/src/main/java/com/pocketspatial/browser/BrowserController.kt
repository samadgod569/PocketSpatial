package com.pocketspatial.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.pocketspatial.models.SurfaceSpec

/**
 * One real Android WebView per virtual screen. The WebView is attached (behind the GL surface) at exactly
 * the texture's content size so it lays out and renders normally; BrowserSurface copies its pixels to GL.
 */
class BrowserController(
    private val context: Context,
    private val host: FrameLayout,
    private val spec: SurfaceSpec,
    private var desktopMode: Boolean,
    private val listener: Listener
) {
    interface Listener {
        fun onBrowserChanged()
        fun onFullscreenShow(view: View, callback: WebChromeClient.CustomViewCallback)
        fun onFullscreenHide()
    }

    lateinit var webView: WebView
        private set

    var progress = 100
        private set
    var currentUrl: String = HOME_URL
        private set

    private var lastRequestedUrl: String = HOME_URL
    private var errorShown = false

    init {
        webView = createWebView()
    }

    val canGoBack: Boolean get() = webView.canGoBack()
    val canGoForward: Boolean get() = webView.canGoForward()

    fun displayText(): String {
        val u = if (errorShown) lastRequestedUrl else currentUrl
        if (u.startsWith(HOME_URL) || u.startsWith("about:blank")) return "Home"
        return u.removePrefix("https://").removePrefix("http://").removePrefix("www.")
    }

    /** What to prefill in the address dialog. */
    fun editableUrl(): String {
        val u = if (errorShown) lastRequestedUrl else currentUrl
        return if (u.startsWith(HOME_URL)) "" else u
    }

    fun load(input: String) {
        val url = normalize(input)
        errorShown = false
        lastRequestedUrl = url
        currentUrl = url
        webView.loadUrl(url)
        listener.onBrowserChanged()
    }

    fun goBack() { errorShown = false; if (webView.canGoBack()) webView.goBack() }
    fun goForward() { errorShown = false; if (webView.canGoForward()) webView.goForward() }

    fun reload() {
        if (errorShown) {
            errorShown = false
            webView.loadUrl(lastRequestedUrl)
        } else {
            webView.reload()
        }
    }

    fun setDesktop(enabled: Boolean) {
        if (desktopMode == enabled) return
        desktopMode = enabled
        applyUserAgent(webView.settings)
        webView.reload()
    }

    fun drawContent(canvas: Canvas) = webView.draw(canvas)

    fun dispatchTouch(ev: MotionEvent) { webView.dispatchTouchEvent(ev) }

    fun onPause() = webView.onPause()
    fun onResume() = webView.onResume()

    fun trimMemory() {
        webView.clearCache(false)
    }

    fun destroy() {
        host.removeView(webView)
        webView.stopLoading()
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = null
        webView.destroy()
    }

    // ---------------------------------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val wv = WebView(context)
        wv.layoutParams = FrameLayout.LayoutParams(spec.width, spec.webHeight)
        wv.setBackgroundColor(Color.WHITE)
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true

        with(wv.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false) // target=_blank navigates in the same screen
            setSupportZoom(false)
            allowFileAccess = true
        }
        applyUserAgent(wv.settings)

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) currentUrl = url
                progress = 5
                listener.onBrowserChanged()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) currentUrl = url
                progress = 100
                listener.onBrowserChanged()
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme ?: return true
                // Let web content load; swallow intent:, market:, mailto: etc. instead of crashing out.
                return scheme !in ALLOWED_SCHEMES
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    showError(request.url.toString(), error?.description?.toString() ?: "Unknown error")
                }
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.cancel()
                showError(error?.url ?: lastRequestedUrl, "The site's security certificate could not be verified.")
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                recreateAfterCrash()
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress = newProgress
                listener.onBrowserChanged()
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view != null && callback != null) listener.onFullscreenShow(view, callback)
            }

            override fun onHideCustomView() {
                listener.onFullscreenHide()
            }
        }

        host.addView(wv)
        return wv
    }

    private fun applyUserAgent(s: WebSettings) {
        val base = WebSettings.getDefaultUserAgent(context)
        if (desktopMode) {
            val chrome = Regex("Chrome/([\\d.]+)").find(base)?.groupValues?.get(1) ?: "120.0.0.0"
            s.userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome Safari/537.36"
            s.useWideViewPort = true
            s.loadWithOverviewMode = true
        } else {
            // Look like Chrome rather than an embedded WebView: some sites (e.g. Google sign-in) refuse "; wv".
            s.userAgentString = base.replace("; wv", "").replace(Regex(" Version/\\d+\\.\\d+"), "")
            s.useWideViewPort = false
            s.loadWithOverviewMode = false
        }
    }

    private fun showError(url: String, reason: String) {
        errorShown = true
        lastRequestedUrl = url
        val html = """
            <html><head><meta name="viewport" content="width=device-width, initial-scale=1"></head>
            <body style="font-family:sans-serif;background:#14161a;color:#fff;padding:8% 6%">
            <h2>This page couldn't be loaded</h2>
            <p style="color:#9aa0a6;word-break:break-all">${TextUtils.htmlEncode(url)}</p>
            <p>${TextUtils.htmlEncode(reason)}</p>
            <p style="color:#9aa0a6">Some sites block embedded browsers or need features WebView lacks.
            Tap refresh to retry, or enter another address.</p></body></html>
        """.trimIndent()
        webView.loadDataWithBaseURL(url, html, "text/html", "utf-8", url)
    }

    private fun recreateAfterCrash() {
        val url = if (errorShown) lastRequestedUrl else currentUrl
        host.removeView(webView)
        webView.destroy()
        webView = createWebView()
        errorShown = false
        webView.loadUrl(url)
        listener.onBrowserChanged()
    }

    companion object {
        const val HOME_URL = "file:///android_asset/home.html"
        private val ALLOWED_SCHEMES = setOf("http", "https", "file", "about", "data", "blob")

        fun normalize(input: String): String {
            val t = input.trim()
            if (t.isEmpty() || t.equals("home", true) || t.startsWith("pocketspatial://home")) return HOME_URL
            if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t)) return t
            if (!t.contains(' ') && (t.contains('.') || t.startsWith("localhost"))) return "https://$t"
            return "https://www.google.com/search?q=" + Uri.encode(t)
        }
    }
}
