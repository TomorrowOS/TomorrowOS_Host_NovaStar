package com.tomorrowos.host.novastar.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.tomorrowos.host.novastar.compat.SerialReader
import org.json.JSONObject

class DeviceInfoProvider(private val context: Context) {

    @SuppressLint("HardwareIds")
    fun info(): JSONObject {
        val info = JSONObject()
        info.put("uptimeSec", SystemClock.elapsedRealtime() / 1000L)
        val serial = SerialReader.read()
        // The serial number is the best device id. The Android id is the fallback
        // and stays the same while the app keeps the same signing key.
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        info.put("deviceId", serial ?: androidId ?: JSONObject.NULL)
        info.put("model", Build.MODEL ?: JSONObject.NULL)
        info.put("realModel", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})".trim())
        info.put("firmware", Build.DISPLAY ?: JSONObject.NULL)
        info.put("serialNumber", serial ?: JSONObject.NULL)
        info.put("system", "Android ${Build.VERSION.RELEASE}")
        return info
    }

    fun canReboot(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.REBOOT) == PackageManager.PERMISSION_GRANTED
    }

    fun capabilities(): JSONObject {
        val caps = JSONObject()
        caps.put("reboot", canReboot())
        caps.put("captureScreen", true)
        caps.put("panelMute", true)
        caps.put("playback", true)
        caps.put("download", true)
        caps.put("files", true)
        caps.put("archive", true)
        return caps
    }
}
