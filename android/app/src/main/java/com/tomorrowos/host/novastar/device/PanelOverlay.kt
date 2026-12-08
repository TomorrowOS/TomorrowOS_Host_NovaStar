package com.tomorrowos.host.novastar.device

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * Panel mute. A black layer over the page and the video. The LED controller
 * keeps sending the picture, so the screen shows black. Android has no call
 * that switches off an LED panel; a vendor call can replace this class later.
 */
class PanelOverlay(context: Context, container: FrameLayout) {
    private val cover = View(context)

    @Volatile
    var muted: Boolean = false
        private set

    init {
        cover.setBackgroundColor(Color.BLACK)
        cover.visibility = View.GONE
        // Swallow touches so a muted screen does not click through to the page.
        cover.isClickable = true
        // Above the web page (z 10) and the video views.
        cover.z = 20f
        container.addView(
            cover,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    /** Call on the main thread. */
    fun setMuted(value: Boolean) {
        muted = value
        cover.visibility = if (value) View.VISIBLE else View.GONE
    }
}
