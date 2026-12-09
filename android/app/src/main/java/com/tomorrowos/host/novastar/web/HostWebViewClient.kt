package com.tomorrowos.host.novastar.web

import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tomorrowos.host.novastar.HostConstants

class HostWebViewClient(
    private val server: LocalContentServer,
    private val onRenderProcessGone: () -> Unit
) : WebViewClient() {

    private val crossOrigin = CrossOriginProxy()

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        return server.intercept(request) ?: crossOrigin.handle(request)
    }

    // The top page may only be the host page. An application inside its frame can
    // not send the whole screen to another address.
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val uri = request.url
        val allowed = "https".equals(uri.scheme, ignoreCase = true) &&
            HostConstants.HOST_DOMAIN.equals(uri.host, ignoreCase = true)
        if (!allowed) Log.w(TAG, "Blocked navigation of the top page to $uri")
        return !allowed
    }

    // The web engine's process can be killed when memory is short. The app starts the page again.
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        Log.w(TAG, "Render process gone (crashed=${detail.didCrash()})")
        onRenderProcessGone()
        return true
    }

    private companion object {
        const val TAG = "TomorrowOS.Web"
    }
}
