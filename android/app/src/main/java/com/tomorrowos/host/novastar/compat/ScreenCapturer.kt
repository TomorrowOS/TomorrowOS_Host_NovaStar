package com.tomorrowos.host.novastar.compat

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.view.PixelCopy
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Executor

/**
 * Takes a picture of what the screen shows.
 *
 * Android 8 and later: PixelCopy copies the finished window, so the video (drawn
 * on texture views) and the web page are in the picture.
 * Before Android 8: the views are drawn into a bitmap. The web page is in the
 * picture, the video is not.
 */
object ScreenCapturer {
    private const val MAX_LONG_EDGE = 1920
    private const val JPEG_QUALITY = 80

    /** Call on the main thread. [done] runs on [worker]. */
    fun capture(activity: Activity, mainHandler: Handler, worker: Executor, done: (Result<ByteArray>) -> Unit) {
        val decor = activity.window.decorView
        val width = decor.width
        val height = decor.height
        if (width <= 0 || height <= 0) {
            done(Result.failure(IOException("The screen is not ready")))
            return
        }
        val bitmap = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (error: OutOfMemoryError) {
            done(Result.failure(IOException("Not enough memory for a screenshot")))
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                PixelCopy.request(activity.window, bitmap, { code ->
                    if (code == PixelCopy.SUCCESS) {
                        worker.execute { done(encode(bitmap)) }
                    } else {
                        bitmap.recycle()
                        done(Result.failure(IOException("Screenshot failed (PixelCopy $code)")))
                    }
                }, mainHandler)
            } catch (error: IllegalArgumentException) {
                bitmap.recycle()
                done(Result.failure(IOException("Screenshot failed: ${error.message}")))
            }
        } else {
            try {
                decor.draw(Canvas(bitmap))
            } catch (error: RuntimeException) {
                bitmap.recycle()
                done(Result.failure(IOException("Screenshot failed: ${error.message}")))
                return
            }
            worker.execute { done(encode(bitmap)) }
        }
    }

    private fun encode(source: Bitmap): Result<ByteArray> {
        return try {
            val longEdge = maxOf(source.width, source.height)
            val bitmap = if (longEdge > MAX_LONG_EDGE) {
                val scale = MAX_LONG_EDGE.toFloat() / longEdge
                Bitmap.createScaledBitmap(
                    source,
                    maxOf(1, (source.width * scale).toInt()),
                    maxOf(1, (source.height * scale).toInt()),
                    true
                )
            } else {
                source
            }
            val output = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            if (bitmap !== source) bitmap.recycle()
            source.recycle()
            Result.success(output.toByteArray())
        } catch (error: Exception) {
            source.recycle()
            Result.failure(error)
        } catch (error: OutOfMemoryError) {
            source.recycle()
            Result.failure(IOException("Not enough memory for a screenshot"))
        }
    }
}
