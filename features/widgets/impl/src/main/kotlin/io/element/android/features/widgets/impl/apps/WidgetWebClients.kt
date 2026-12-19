/*
 * Copyright (c) 2026 Haven
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package io.element.android.features.widgets.impl.apps

import android.content.Context
import android.net.Uri
import android.os.Message
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import io.element.android.libraries.androidutils.system.openUrlInExternalApp
import timber.log.Timber

/**
 * Haven: keeps a widget's web view at the page of Haven's that has the widget in a frame. Anything that would take its place,
 * such as a link the widget opens in a new window, opens in the browser (or the app it's for, see [openOutside]), when the user
 * tapped for it, or not at all: a page in its place would have the widget's name over it, and its way to Haven.
 */
internal open class WidgetWebViewClient(
    private val context: Context,
    /** What draws web pages stopped. The app would stop with it if this weren't dealt with. */
    private val onGone: () -> Unit,
    /** A bundled widget's site in the app, served here alone. */
    site: BundledSite? = null,
    /** Haven: opens a matrix.to link in the app instead of the browser; false if it isn't one. */
    private val openInApp: (Uri) -> Boolean = { false },
) : WebViewClient() {
    private val assets = site?.let {
        val files = WebViewAssetLoader.AssetsPathHandler(context)
        WebViewAssetLoader.Builder()
            .setDomain(it.host)
            .addPathHandler("/") { path ->
                // Nothing outside its own folder
                if (".." in path.split('/')) null else files.handle("${it.assetFolder}/$path")
            }
            .build()
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        assets?.shouldInterceptRequest(request.url)

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        if (request.hasGesture()) openOutside(context, request.url, openInApp)
        return true
    }

    override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
        Timber.w("Widget load error: ${error?.errorCode}")
        super.onReceivedError(view, request, error)
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        Timber.w("A widget's web view stopped (crashed: ${detail.didCrash()})")
        onGone()
        return true
    }
}

internal fun openOutside(context: Context, url: Uri, openInApp: (Uri) -> Boolean = { false }) {
    if (openInApp(url)) return
    if (url.scheme?.lowercase() in OUTSIDE_SCHEMES) context.openUrlInExternalApp(url.toString())
}

/** Web pages, and an app that signs for the user's Nostr key (NIP-46), such as Amber: it asks them before it connects. */
private val OUTSIDE_SCHEMES = setOf("https", "http", "nostrconnect")

/** For WebChromeClient.onCreateWindow: opens what the new window is for in the browser. */
internal fun openWindowOutside(
    context: Context,
    isUserGesture: Boolean,
    resultMsg: Message,
    openInApp: (Uri) -> Boolean = { false },
): Boolean {
    if (!isUserGesture) return false
    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
    // Only to learn the address: it loads nothing, and has no scripts
    val window = WebView(context)
    window.webViewClient = object : WebViewClient() {
        private var isDone = false

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!isDone) {
                isDone = true
                openOutside(context, request.url, openInApp)
                view.post { view.destroy() }
            }
            return true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean = true
    }
    // A window nothing is ever opened in doesn't stay
    window.postDelayed({ window.destroy() }, WINDOW_MS)
    transport.webView = window
    resultMsg.sendToTarget()
    return true
}

private const val WINDOW_MS = 10_000L

/** A bundled widget's site in the app: the https host it's opened at, and the folder of the app's assets it's served from. */
internal data class BundledSite(val host: String, val assetFolder: String)
