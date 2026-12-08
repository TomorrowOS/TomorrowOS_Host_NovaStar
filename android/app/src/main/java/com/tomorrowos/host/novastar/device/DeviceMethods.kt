package com.tomorrowos.host.novastar.device

import android.app.Activity
import android.content.Context
import android.os.PowerManager
import android.util.Base64
import android.util.Log
import com.tomorrowos.host.novastar.HostExecutors
import com.tomorrowos.host.novastar.bridge.MethodRegistry
import com.tomorrowos.host.novastar.bridge.ThreadKind
import com.tomorrowos.host.novastar.compat.ScreenCapturer
import org.json.JSONObject

/** device.* and panel.* methods. */
class DeviceMethods(
    private val activity: Activity,
    private val executors: HostExecutors,
    private val panel: PanelOverlay,
    private val info: DeviceInfoProvider
) {

    fun register(registry: MethodRegistry) {
        registry.sync("device.info") { info.info() }
        registry.sync("device.caps") { info.capabilities() }

        registry.async("device.reboot", ThreadKind.MAIN) { _, _, done ->
            if (!info.canReboot()) {
                throw SecurityException("Reboot is not allowed. Sign the app with the NovaStar platform key.")
            }
            // Answer first. A successful reboot never returns.
            done(Result.success(JSONObject().put("ok", true)))
            executors.main.postDelayed({
                try {
                    val power = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
                    power.reboot(null)
                } catch (error: Exception) {
                    Log.w(TAG, "Reboot failed", error)
                }
            }, REBOOT_DELAY_MS)
        }

        registry.async("device.screenshot", ThreadKind.MAIN) { _, _, done ->
            ScreenCapturer.capture(activity, executors.main, executors.io) { picture ->
                done(
                    picture.mapCatching { bytes ->
                        val result = JSONObject()
                        result.put("mimeType", "image/jpeg")
                        result.put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        result
                    }
                )
            }
        }

        // Runs on the main thread, and the page may wait for it with callSync.
        registry.sync("panel.setMute", ThreadKind.MAIN) { args ->
            if (!args.has("muted")) throw IllegalArgumentException("muted must be true or false")
            val muted = args.getBoolean("muted")
            panel.setMuted(muted)
            JSONObject().put("muted", muted)
        }
    }

    private companion object {
        const val TAG = "TomorrowOS.Device"
        const val REBOOT_DELAY_MS = 1000L
    }
}
