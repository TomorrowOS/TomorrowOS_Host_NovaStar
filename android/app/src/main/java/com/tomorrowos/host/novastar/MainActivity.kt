package com.tomorrowos.host.novastar

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import com.tomorrowos.host.novastar.bridge.MethodRegistry
import com.tomorrowos.host.novastar.bridge.NativeBridge
import com.tomorrowos.host.novastar.compat.SystemUi
import com.tomorrowos.host.novastar.core.Downloader
import com.tomorrowos.host.novastar.core.NetMethods
import com.tomorrowos.host.novastar.device.DeviceInfoProvider
import com.tomorrowos.host.novastar.device.DeviceMethods
import com.tomorrowos.host.novastar.device.PanelOverlay
import com.tomorrowos.host.novastar.fs.FsMethods
import com.tomorrowos.host.novastar.player.PlayerMethods
import com.tomorrowos.host.novastar.player.VideoLayer
import com.tomorrowos.host.novastar.web.HostWebViewClient
import com.tomorrowos.host.novastar.web.LocalContentServer
import java.security.SecureRandom

/**
 * The one screen of the host. From the back to the front:
 * two texture views for video, the transparent web page, and the panel mute layer.
 */
class MainActivity : Activity() {
    private val config = HostConfig()
    private lateinit var executors: HostExecutors
    private lateinit var bridge: NativeBridge
    private var root: FrameLayout? = null
    private var webView: WebView? = null
    private var video: VideoLayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        executors = HostExecutors()

        val container = FrameLayout(this)
        container.setBackgroundColor(Color.BLACK)
        setContentView(container)
        root = container
        SystemUi.keepAwake(window)
        SystemUi.enterImmersive(window)

        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        WebView.setWebContentsDebuggingEnabled(debuggable)

        val paths = HostPaths(this)
        val token = newToken()
        val server = LocalContentServer(this, paths, config, token)
        val registry = MethodRegistry()

        val videoLayer = VideoLayer(this, container, executors) { event -> bridge.emit("playback", event) }
        video = videoLayer

        val web = createWebView(server)
        web.z = WEB_Z
        container.addView(
            web,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        webView = web

        val panel = PanelOverlay(this, container)

        bridge = NativeBridge(registry, token, executors) { script ->
            executors.main.post { webView?.evaluateJavascript(script, null) }
        }
        DeviceMethods(this, executors, panel, DeviceInfoProvider(this)).register(registry)
        FsMethods(paths).register(registry)
        NetMethods(paths, Downloader()).register(registry)
        PlayerMethods(paths, videoLayer).register(registry)
        web.addJavascriptInterface(bridge, HostConstants.BRIDGE_NAME)

        config.applyIntent(intent)
        web.loadUrl(config.consumePageUrl())
        web.requestFocus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // An address or the setup flag sent from outside restarts the page with the new setting.
        if (config.applyIntent(intent)) webView?.loadUrl(config.consumePageUrl())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            SystemUi.enterImmersive(window)
            webView?.requestFocus()
        }
    }

    // This screen has no way back. The Back key does nothing.
    @Deprecated("Back is ignored on purpose")
    override fun onBackPressed() {
    }

    override fun onDestroy() {
        video?.release()
        video = null
        val web = webView
        webView = null
        if (web != null) {
            root?.removeView(web)
            web.removeJavascriptInterface(HostConstants.BRIDGE_NAME)
            web.destroy()
        }
        executors.shutdown()
        super.onDestroy()
    }

    private fun createWebView(server: LocalContentServer): WebView {
        val view = WebView(this)
        // Transparent, so the video under the page can be seen.
        view.setBackgroundColor(Color.TRANSPARENT)

        val settings = view.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        // The page is https, but screens often talk to a CMS on http or ws in the local network.
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.userAgentString = settings.userAgentString + " " + HostConstants.USER_AGENT_SUFFIX

        view.webViewClient = HostWebViewClient(server) {
            // Start again with a new page and a new token.
            executors.main.post { recreate() }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.d(TAG, "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                return true
            }
        }
        return view
    }

    private fun newToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
    }

    private companion object {
        const val TAG = "TomorrowOS.Host"

        /** Above the video views (1 and 2) and below the panel mute layer (20). */
        const val WEB_Z = 10f
    }
}
