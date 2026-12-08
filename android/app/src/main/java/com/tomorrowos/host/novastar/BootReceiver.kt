package com.tomorrowos.host.novastar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Starts the host after the screen boots. If the app is also the home app, Android
 * starts it by itself and this does nothing extra.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val launch = Intent(context, MainActivity::class.java)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(launch)
        } catch (error: RuntimeException) {
            Log.w("TomorrowOS.Boot", "Could not start the host after boot", error)
        }
    }
}
