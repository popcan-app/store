package app.popcan.store.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import app.popcan.store.StoreGraph
import java.io.ByteArrayInputStream

class SignInActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { finish() }
    private var ticket: String? = null
    private var web: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        val flow = StoreGraph.get(this).signIn
        ticket = intent.getStringExtra(EXTRA_TICKET)
        if (!flow.attach(ticket) { main.post(::finish) }) {
            finish()
            return
        }
        main.postDelayed(expire, flow.remaining())
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::back)
        val frame = FrameLayout(this)
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(frame)
        forget {
            if (!isDestroyed && flow.isOpen(ticket)) frame.addView(open(), MATCH, MATCH)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(): View {
        WebView.setWebContentsDebuggingEnabled(false)
        val view = WebView(this)
        web = view
        shown = ticket
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(view, false)
        }
        view.webViewClient = Client()
        view.webChromeClient = Chrome()
        view.setDownloadListener { _, _, _, _, _ -> }
        view.loadUrl(SignInPolicy.START)
        return view
    }

    private fun back() {
        val view = web
        if (view != null && view.canGoBack()) view.goBack() else finish()
    }

    override fun finish() {
        val flow = StoreGraph.get(this).signIn
        val mine = ticket
        if (flow.isOpen(mine)) flow.cancel(mine)
        super.finish()
    }

    override fun onDestroy() {
        main.removeCallbacks(expire)
        val mine = ticket
        if (mine != null) {
            val flow = StoreGraph.get(this).signIn
            if (flow.isOpen(mine)) flow.cancel(mine)
            (web?.parent as? ViewGroup)?.removeView(web)
            web?.apply {
                stopLoading()
                clearHistory()
                clearCache(true)
                clearFormData()
                destroy()
            }
            web = null
            if (shown == mine) {
                shown = null
                CookieManager.getInstance().setAcceptCookie(false)
                forget {}
            }
        }
        super.onDestroy()
    }

    private fun forget(done: () -> Unit) {
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().apply {
            removeAllCookies {
                flush()
                done()
            }
        }
    }

    private fun check(url: String?) {
        val here = url?.takeIf(SignInPolicy::isPage) ?: return
        val cookies = CookieManager.getInstance()
        val token = SignInPolicy.token(cookies.getCookie(here))
            ?: SignInPolicy.token(cookies.getCookie("https://${SignInPolicy.HOST}/"))
            ?: return
        val graph = StoreGraph.get(this)
        val mine = ticket ?: return
        if (graph.signIn.take(mine)) graph.exchange(mine, token)
        finish()
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.isForMainFrame && !SignInPolicy.isPage(request.url.toString())

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            val allowed = if (request.isForMainFrame) SignInPolicy.isPage(url) else SignInPolicy.isResource(url)
            return if (allowed) null else refused()
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (url == null || !SignInPolicy.isPage(url)) view.stopLoading()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) = check(url)

        override fun onPageFinished(view: WebView, url: String?) = check(url)

        private fun refused() =
            WebResourceResponse("text/plain", "utf-8", 403, "Refused", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    private class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message) = false

        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<android.net.Uri>>,
            params: FileChooserParams,
        ) = false
    }

    companion object {
        const val EXTRA_TICKET = "ticket"
        private var shown: String? = null
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}
