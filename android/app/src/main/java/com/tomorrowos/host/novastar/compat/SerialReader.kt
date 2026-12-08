package com.tomorrowos.host.novastar.compat

import android.annotation.SuppressLint
import android.os.Build

/**
 * The hardware serial number.
 *
 * Android 11: needs READ_PRIVILEGED_PHONE_STATE, which the NovaStar platform key
 * grants. Without it the answer is null.
 * Android 8 to 9: needs READ_PHONE_STATE, which a normal app may be granted.
 * Before Android 8: a plain field.
 */
object SerialReader {
    fun read(): String? {
        val value = try {
            readForThisVersion()
        } catch (error: SecurityException) {
            null
        } catch (error: RuntimeException) {
            null
        }
        val clean = value?.trim()
        if (clean.isNullOrEmpty() || clean.equals(Build.UNKNOWN, ignoreCase = true)) return null
        return clean
    }

    @Suppress("DEPRECATION")
    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readForThisVersion(): String? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Build.getSerial()
        } else {
            Build.SERIAL
        }
    }
}
