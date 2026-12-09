package com.tomorrowos.host.novastar

import android.content.Intent
import org.json.JSONObject

/**
 * Settings that reach the page when it starts. The app writes them into the
 * host-config.js file it serves.
 *
 * A screen with no display input cannot show the address screen, so this host
 * starts with the default Runtime address (autoStart) and takes a different one
 * from an intent extra.
 */
class HostConfig {
    @Volatile
    private var pendingRuntimeUrl: String? = null

    @Volatile
    var openSetup: Boolean = false
        private set

    /** Reads the extras of a launch intent. Returns true if the page must be reloaded. */
    fun applyIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        var changed = false
        if (intent.hasExtra(HostConstants.EXTRA_RUNTIME_URL)) {
            pendingRuntimeUrl = intent.getStringExtra(HostConstants.EXTRA_RUNTIME_URL) ?: ""
            changed = true
        }
        if (intent.getBooleanExtra(HostConstants.EXTRA_OPEN_SETUP, false)) {
            openSetup = true
            changed = true
        }
        return changed
    }

    /** The page URL to load, including the flag that opens the address screen. */
    fun consumePageUrl(): String {
        val open = openSetup
        openSetup = false
        return if (open) "${HostConstants.HOST_URL}?runtimeSetup=1" else HostConstants.HOST_URL
    }

    /** The JavaScript served as host-config.js. A provisioned address is handed over once. */
    fun toScript(): String {
        val config = JSONObject()
        config.put("id", HostConstants.HOST_ID)
        config.put("runtimeBase", "./")
        config.put("defaultRuntimeUrl", HostConstants.DEFAULT_RUNTIME_URL)
        config.put("autoStart", false)
        val provisioned = synchronized(this) {
            val value = pendingRuntimeUrl
            pendingRuntimeUrl = null
            value
        }
        if (provisioned != null) config.put("provisionedRuntimeUrl", provisioned)
        return "window.TOMORROWOS_HOST_CONFIG = $config;\n"
    }
}
