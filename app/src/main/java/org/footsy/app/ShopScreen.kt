package org.footsy.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * MakerWorld's own website. A download opens on the plate instead of landing in a folder. Footsy adds nothing to the
 * pages, reads nothing from them and never sees what is typed there.
 */
@SuppressLint("ViewConstructor")
internal class ShopScreen(private val host: MainActivity, state: Bundle?) : LinearLayout(host) {
    private val ui = host.ui
    private val look = ui.look
    private val stage = FrameLayout(host)
    private val address = ui.text("", 14, look.soft, 500).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val progress = ui.bar()
    private val card = ui.column()
    private val failed = ui.column()
    private var web: WebView? = null
    val page: String get() = web?.url?.takeIf { it.startsWith("https://") } ?: Shop.HOME

    init {
        orientation = VERTICAL
        setBackgroundColor(look.surface)
        add(ui.row().apply {
            setPadding(ui.dp(16), 0, ui.dp(4), 0)
            fill(address)
            addView(ui.round(R.drawable.ic_refresh, "Reload") { reload() }, ui.dp(48), ui.dp(44))
            addView(ui.round(R.drawable.ic_more, "More") { menu() }, ui.dp(48), ui.dp(44))
        })
        add(progress, 0, ui.dp(3))
        addView(stage, LayoutParams(-1, 0, 1f))
        failed.apply {
            gravity = Gravity.CENTER
            setBackgroundColor(look.surface)
            setPadding(ui.dp(32), 0, ui.dp(32), 0)
            visibility = View.GONE
        }
        card.apply {
            background = ui.rising(look.surface, 24)
            elevation = ui.dp(12).toFloat()
            setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(18))
            isClickable = true
            visibility = View.GONE
        }
        stage.addView(failed, -1, -1)
        stage.at(card, Gravity.BOTTOM, -1)
        setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        browse(state)
        host.download?.let(::follow)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun browse(state: Bundle?, start: String = Shop.HOME) {
        val view = WebView(host)
        web = view
        // Otherwise a computer on the USB cable could read the signed-in page of a development build.
        WebView.setWebContentsDebuggingEnabled(false)
        stage.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            // Pinch to zoom, without the old buttons on the page.
            builtInZoomControls = true
            displayZoomControls = false
        }
        view.webViewClient = Client()
        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView?, percent: Int) {
                progress.progress = percent
                progress.visibility = if (percent < 100) View.VISIBLE else View.INVISIBLE
            }
        }
        view.setDownloadListener { url, _, disposition, _, _ -> fetch(url, Shop.named(disposition)) }
        if (state == null || view.restoreState(state) == null) view.loadUrl(start)
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            val go = Shop.go(url)
            // Frames inside a page may show what they like, as in any browser. They only can't open other apps.
            if (!request.isForMainFrame) return go == Shop.App || go is Shop.File
            when (go) {
                Shop.Stay -> if (url.startsWith("http://")) v.loadUrl("https://" + url.substring(7)) else return false
                Shop.Outside -> outside(url)
                Shop.SignIn -> ui.list("Sign in another way", "Google and Facebook don’t allow signing in inside other apps. Use your email address and Bambu Lab password. Without a password, try “Forgot Password?” to set one.", listOf(
                    Ui.Item("Back to the page", icon = R.drawable.ic_back) {},
                    Ui.Item("Use my browser instead", "Your downloads can be opened with Footsy there too.", icon = R.drawable.ic_web) { outside(Shop.HOME) }))
                Shop.App -> handy()
                Shop.Nowhere -> Unit
                is Shop.File -> fetch(go.url, go.name)
            }
            return true
        }
        override fun onPageStarted(v: WebView?, url: String?, icon: Bitmap?) { failed.visibility = View.GONE; show(url) }
        override fun doUpdateVisitedHistory(v: WebView, url: String?, again: Boolean) {
            // The site can switch to its page about Bambu Handy without loading anything.
            if (url != null && Shop.go(url) == Shop.App) {
                if (v.canGoBack()) v.goBack() else v.loadUrl(Shop.HOME)
                handy()
            } else show(url)
        }
        override fun onReceivedError(v: WebView?, request: WebResourceRequest, error: WebResourceError?) {
            if (request.isForMainFrame) offline()
        }
        /** Android can take the memory of the page back, for example while slicing. */
        override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail?): Boolean {
            val at = page
            if (v === web) { drop(); browse(null, at) }
            return true
        }
    }

    private var hint: android.app.Dialog? = null
    /** The site tries the app and then its own page about it, so the second one is quiet. */
    private fun handy() {
        if (hint?.isShowing != true) hint = ui.tell("That opens Bambu Handy", "To print a model with Footsy, tap the small arrow next to the green button and choose Download 3MF. The green button then downloads, for the next models too.")
    }

    /** The real site, so that nobody has to guess where a password goes. */
    private fun show(url: String?) { address.text = url?.let(Shop::host)?.removePrefix("www.").orEmpty() }

    private fun offline() {
        failed.removeAllViews()
        failed.add(ui.title("MakerWorld isn’t answering").apply { gravity = Gravity.CENTER })
        failed.add(ui.text("Check your internet connection.", 15, look.soft).apply { gravity = Gravity.CENTER }, 6)
        failed.add(ui.button("Try again", Ui.Kind.MAIN) { reload() }, 18)
        failed.visibility = View.VISIBLE
    }

    /** Opens one page of MakerWorld. */
    fun visit(page: String) {
        failed.visibility = View.GONE
        web?.loadUrl(page) ?: browse(null, page)
    }

    private fun reload() {
        failed.visibility = View.GONE
        web?.let { if (it.url == null) it.loadUrl(Shop.HOME) else it.reload() }
    }

    private fun outside(url: String) {
        runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
    }

    private fun menu() = ui.list("MakerWorld", null, listOf(
        Ui.Item("Start page", icon = R.drawable.ic_cube) { failed.visibility = View.GONE; web?.loadUrl(Shop.HOME) },
        Ui.Item("Open this page in my browser", icon = R.drawable.ic_web) { outside(page) },
        Ui.Item("Sign out and clear MakerWorld", "Removes the sign-in and everything the site stored in Footsy.", icon = R.drawable.ic_close) {
            WebStorage.getInstance().deleteAllData()
            web?.clearCache(true)
            CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush(); web?.clearHistory(); web?.loadUrl(Shop.HOME) }
        }))

    // ---- Downloads ----

    private fun fetch(url: String, name: String?) {
        if (Shop.shapeOnly(name, url)) return refuse("Choose the 3MF instead",
            "This download only has the shape. The 3MF also has the colors, plates and settings that Footsy needs.")
        if (!url.startsWith("https://")) return refuse("Footsy can’t take this download",
            "The page hands it over in a way that only a browser understands. Open the page in your browser, download the 3MF there and open it with Footsy.")
        host.download?.cancel()
        val cookies = CookieManager.getInstance()
        follow(ShopDownload(host.recents, url, Shop.title(name, url, web?.title), web!!.settings.userAgentString, cookies::getCookie)
            .also { host.download = it }.start())
    }

    private fun refuse(title: String, why: String) { ui.tell(title, why) }

    private fun follow(load: ShopDownload) {
        card.removeAllViews()
        val bar = ui.bar()
        card.add(ui.text("Getting ${load.name}", 16, look.ink, 700).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        card.add(bar, 12, ui.dp(8))
        card.add(ui.button("Cancel") { load.cancel(); finish() }, 12)
        card.visibility = View.VISIBLE
        fun update() {
            val percent = load.percent
            bar.isIndeterminate = percent == null
            if (percent != null) bar.progress = percent
            // Never opens over the printer's controls. It waits until this screen is back.
            if (isAttachedToWindow) load.result?.let { result ->
                finish()
                result.onSuccess(host::openFromShop).onFailure { ui.tell("The download didn’t work", (it as? ShopDownload.Problem)?.message
                    ?: if (it.message.orEmpty().contains("128 MiB")) "This file is larger than 128 MiB, the most Footsy can open." else "Check your connection and storage, then tap the download again.") }
            }
        }
        load.changed = ::update
        update()
    }

    private fun finish() {
        host.download?.changed = null
        host.download = null
        card.visibility = View.GONE
    }

    // ---- Life ----

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { host.download?.changed?.invoke() }
    }

    /** Goes back inside the site first. */
    fun back(): Boolean {
        val view = web ?: return false
        if (!view.canGoBack()) return false
        failed.visibility = View.GONE
        view.goBack()
        return true
    }
    fun save() = Bundle().also { web?.saveState(it) }
    fun resume() { web?.onResume() }
    fun pause() { web?.onPause(); CookieManager.getInstance().flush() }
    /** Gives the memory back. [save] first to come back to the same page. */
    fun drop() {
        web?.let { stage.removeView(it); it.destroy() }
        web = null
    }
}
