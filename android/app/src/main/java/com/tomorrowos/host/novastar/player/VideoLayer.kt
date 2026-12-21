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
    private val view = TextureView(context)
    private var player: ExoPlayer? = null
    private var currentUrl: String? = null
    private var generation: Int = 0
    private var pending: ((Result<Unit>) -> Unit)? = null
    private var released = false

    @Volatile
    var state: String = "NONE"
        private set

    init {
        view.visibility = View.INVISIBLE
        view.z = Z_IDLE
        // Index 0 keeps the video under the web page, which has a higher z value.
        container.addView(
            view,
            0,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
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

        val existing = player
        if (existing != null && currentUrl == url && pending == null) {
            applyRotation(view, rotationDeg)
            view.visibility = View.VISIBLE
            view.z = Z_ACTIVE
            existing.seekTo(seekMs.coerceAtLeast(0L))
            existing.playWhenReady = true
            if (existing.playbackState == Player.STATE_IDLE) {
                existing.prepare()
            }
            state = "PLAYING"
            done(Result.success(Unit))
            return
        }

        // A clip that was still starting is replaced.
        pending?.invoke(Result.failure(IllegalStateException("Replaced by another clip")))
        pending = null
        executors.main.removeCallbacksAndMessages(this)
        generation += 1
        val currentGen = generation

        applyRotation(view, rotationDeg)
        view.z = Z_ACTIVE
        view.visibility = View.VISIBLE

        val activePlayer = existing ?: createManagedPlayer()
        currentUrl = url

        var finished = false
        val finish = fun(result: Result<Unit>) {
            if (finished) return
            finished = true
            if (generation == currentGen) pending = null
            executors.main.removeCallbacksAndMessages(this)
            done(result)
        }
        pending = finish

        executors.main.postAtTime(
            Runnable {
                if (generation == currentGen && !finished) {
                    releasePlayer()
                    view.visibility = View.INVISIBLE
                    view.z = Z_IDLE
                    state = "NONE"
                    finish(Result.failure(IllegalStateException("Video playback timed out")))
                }
            },
            this,
            SystemClock.uptimeMillis() + START_TIMEOUT_MS
        )

        try {
            activePlayer.setVideoTextureView(view)
            activePlayer.setMediaItem(MediaItem.fromUri(source), seekMs.coerceAtLeast(0L))
            activePlayer.playWhenReady = true
            activePlayer.prepare()
        } catch (error: RuntimeException) {
            releasePlayer()
            view.visibility = View.INVISIBLE
            view.z = Z_IDLE
            state = "NONE"
            finish(Result.failure(error))
        }
    }

    private fun createManagedPlayer(): ExoPlayer {
        val created = buildPlayer()
        created.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player !== created) return
                view.z = Z_ACTIVE
                view.visibility = View.VISIBLE
                state = "PLAYING"
                val cb = pending
                pending = null
                cb?.invoke(Result.success(Unit))
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player !== created) return
                if (playbackState == Player.STATE_ENDED) {
                    val endedUrl = currentUrl ?: ""
                    onEvent(event("ended", endedUrl, null))
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player !== created) return
                val message = error.message ?: error.errorCodeName
                val failedUrl = currentUrl ?: ""
                val cb = pending
                pending = null
                releasePlayer()
                view.visibility = View.INVISIBLE
                view.z = Z_IDLE
                state = "NONE"
                onEvent(event("error", failedUrl, message))
                cb?.invoke(Result.failure(IllegalStateException(message)))
            }
        })
        player = created
        return created
    }

    fun stop() {
        pending?.invoke(Result.failure(IllegalStateException("Playback was stopped")))
        pending = null
        generation += 1
        releasePlayer()
        view.visibility = View.INVISIBLE
        view.z = Z_IDLE
        state = "NONE"
    }

    fun release() {
        stop()
        released = true
        container.removeView(view)
    }

    private fun releasePlayer() {
        executors.main.removeCallbacksAndMessages(this)
        currentUrl = null
        val p = player ?: return
        player = null
        try {
            p.stop()
            p.clearVideoTextureView(view)
            p.release()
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
                .setExceedRendererCapabilitiesIfNecessary(true)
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
