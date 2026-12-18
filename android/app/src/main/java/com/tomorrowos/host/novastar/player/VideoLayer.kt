package com.tomorrowos.host.novastar.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.tomorrowos.host.novastar.HostExecutors
import org.json.JSONObject

/**
 * Plays video on two texture views that sit under the transparent web page.
 *
 * A new clip is prepared on the idle view, below the view that is on screen. When
 * the new clip has drawn its first frame it is raised above the old one and the
 * old player is released, so there is no black gap between clips. Only the player
 * for the clip on screen and the one being prepared exist at the same time, and
 * ExoPlayer's buffer is capped with DefaultLoadControl for 1 GB devices.
 *
 * The views are never removed or made transparent while in use: a texture view
 * only receives frames while it is drawn. Their order is set with the z value.
 *
 * Every method must be called on the main thread.
 */
class VideoLayer(
    private val context: Context,
    private val container: FrameLayout,
    private val executors: HostExecutors,
    private val onEvent: (JSONObject) -> Unit
) {
    private class Slot(val view: TextureView) {
        var player: ExoPlayer? = null
        var generation: Int = 0

        /** Completes the play call that is waiting for a first frame. */
        var pending: ((Result<Unit>) -> Unit)? = null
    }

    private val slots = arrayOf(Slot(TextureView(context)), Slot(TextureView(context)))
    private var active = -1
    private var released = false

    @Volatile
    var state: String = "NONE"
        private set

    init {
        for (slot in slots) {
            slot.view.visibility = View.INVISIBLE
            slot.view.z = Z_IDLE
            // Index 0 keeps the video under the web page, which has a higher z value.
            container.addView(
                slot.view,
                0,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            )
        }
    }

    /**
     * Starts a clip. [source] is a file or an http(s) address, [url] is the address the page
     * used. [done] is called once, when the first frame is on screen or when the clip failed.
     */
    fun play(source: Uri, url: String, seekMs: Long, rotationDeg: Int, done: (Result<Unit>) -> Unit) {
        if (released) {
            done(Result.failure(IllegalStateException("The player has been released")))
            return
        }
        val nextIndex = if (active == 0) 1 else 0
        val next = slots[nextIndex]

        // A clip that was still starting on this view is replaced.
        next.pending?.invoke(Result.failure(IllegalStateException("Replaced by another clip")))
        releasePlayer(next)
        next.generation += 1
        val generation = next.generation

        applyRotation(next.view, rotationDeg)
        next.view.z = Z_IDLE
        next.view.visibility = View.VISIBLE

        val player = buildPlayer()
        next.player = player

        var finished = false
        val finish = fun(result: Result<Unit>) {
            if (finished) return
            finished = true
            if (next.generation == generation) next.pending = null
            executors.main.removeCallbacksAndMessages(next)
            done(result)
        }
        next.pending = finish

        executors.main.postAtTime(
            Runnable {
                if (next.generation == generation && !finished) {
                    releasePlayer(next)
                    finish(Result.failure(IllegalStateException("Video playback timed out")))
                }
            },
            next,
            SystemClock.uptimeMillis() + START_TIMEOUT_MS
        )

        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (next.generation != generation || finished) return
                showSlot(nextIndex)
                state = "PLAYING"
                finish(Result.success(Unit))
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (next.generation != generation) return
                if (playbackState == Player.STATE_ENDED) {
                    onEvent(event("ended", url, null))
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (next.generation != generation) return
                val message = error.message ?: error.errorCodeName
                val wasOnScreen = active == nextIndex
                releasePlayer(next)
                if (wasOnScreen) {
                    hideAll()
                    active = -1
                    state = "NONE"
                }
                onEvent(event("error", url, message))
                finish(Result.failure(IllegalStateException(message)))
            }
        })

        try {
            player.setVideoTextureView(next.view)
            player.setMediaItem(MediaItem.fromUri(source), seekMs.coerceAtLeast(0L))
            player.playWhenReady = true
            player.prepare()
        } catch (error: RuntimeException) {
            releasePlayer(next)
            finish(Result.failure(error))
        }
    }

    fun stop() {
        for (slot in slots) {
            slot.pending?.invoke(Result.failure(IllegalStateException("Playback was stopped")))
            slot.generation += 1
            releasePlayer(slot)
        }
        hideAll()
        active = -1
        state = "NONE"
    }

    fun release() {
        stop()
        released = true
        for (slot in slots) container.removeView(slot.view)
    }

    // The new clip is raised above the old one, and the old player is released.
    private fun showSlot(index: Int) {
        val previousIndex = active
        slots[index].view.z = Z_ACTIVE
        active = index
        if (previousIndex >= 0 && previousIndex != index) {
            val previous = slots[previousIndex]
            previous.generation += 1
            previous.pending = null
            releasePlayer(previous)
            // The view stays visible below the new one, so it still has a surface for the next clip.
            previous.view.z = Z_IDLE
        }
    }

    private fun hideAll() {
        for (slot in slots) {
            slot.view.visibility = View.INVISIBLE
            slot.view.z = Z_IDLE
        }
    }

    private fun releasePlayer(slot: Slot) {
        executors.main.removeCallbacksAndMessages(slot)
        val player = slot.player ?: return
        slot.player = null
        try {
            player.stop()
            player.clearVideoTextureView(slot.view)
            player.release()
        } catch (error: RuntimeException) {
            // The player was already released.
        }
    }

    private fun buildPlayer(): ExoPlayer {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)
        val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http))
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1000, 3000, 100, 250)
            .setTargetBufferBytes(8 * 1024 * 1024)
            .build()
        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setExceedRendererCapabilitiesIfNecessary(false)
                .build()
        }
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(sources)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .build()
    }

    // The view is turned, not the video, so the same call works on every version.
    // For 90 and 270 the view takes the swapped size and is rotated into place.
    private fun applyRotation(view: TextureView, rotationDeg: Int) {
        val width = container.width
        val height = container.height
        val params = view.layoutParams as FrameLayout.LayoutParams
        if ((rotationDeg == 90 || rotationDeg == 270) && width > 0 && height > 0) {
            params.width = height
            params.height = width
            params.gravity = Gravity.CENTER
        } else {
            params.width = FrameLayout.LayoutParams.MATCH_PARENT
            params.height = FrameLayout.LayoutParams.MATCH_PARENT
            params.gravity = Gravity.NO_GRAVITY
        }
        view.layoutParams = params
        view.rotation = rotationDeg.toFloat()
    }

    private fun event(type: String, url: String, message: String?): JSONObject {
        val data = JSONObject()
        data.put("type", type)
        data.put("url", url)
        if (message != null) data.put("message", message)
        return data
    }

    companion object {
        /** The web page and the panel mute layer use higher values. */
        const val Z_IDLE = 1f
        const val Z_ACTIVE = 2f
        private const val START_TIMEOUT_MS = 15000L
    }
}
