package com.tomorrowos.host.novastar.compat

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.PixelCopy
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Executor

/**
 * Takes a picture of what the screen shows.
 *
 * When the app is signed with the platform key (READ_FRAME_BUFFER granted), this
 * captures the full composited display via SurfaceControl.screenshot, which includes
 * SurfaceView video layers and the web page.
 * Otherwise it falls back to PixelCopy (Android 8+) or decorView.draw.
 */
object ScreenCapturer {
    private const val TAG = "TomorrowOS.Screen"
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

        worker.execute {
            val systemBitmap = captureSystemDisplay(width, height)
            if (systemBitmap != null) {
                done(encode(systemBitmap))
                return@execute
            }
            mainHandler.post {
                captureWindowFallback(activity, mainHandler, worker, width, height, done)
            }
        }
    }

    /**
     * Captures the composited display through hidden SurfaceControl.screenshot APIs.
     * Requires android.permission.READ_FRAME_BUFFER (signature permission).
     */
    private fun captureSystemDisplay(width: Int, height: Int): Bitmap? {
        return try {
            val clazz = Class.forName("android.view.SurfaceControl")
            // Android 9 / 10 / 11: screenshot(Rect sourceCrop, int width, int height, int rotation)
            val bitmap = try {
                val method = clazz.getDeclaredMethod(
                    "screenshot",
                    Rect::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                method.invoke(null, Rect(), width, height, 0) as? Bitmap
            } catch (_: NoSuchMethodException) {
                null
            } ?: try {
                // Older signature: screenshot(int width, int height)
                val method = clazz.getDeclaredMethod(
                    "screenshot",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                method.invoke(null, width, height) as? Bitmap
            } catch (_: NoSuchMethodException) {
                null
            }

            if (bitmap == null) return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) {
                val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                bitmap.recycle()
                copy
            } else {
                bitmap
            }
        } catch (error: Throwable) {
            Log.d(TAG, "System display capture unavailable, falling back to window capture: ${error.message}")
            null
        }
    }

    private fun captureWindowFallback(
        activity: Activity,
        mainHandler: Handler,
        worker: Executor,
        width: Int,
        height: Int,
        done: (Result<ByteArray>) -> Unit
    ) {
        val decor = activity.window.decorView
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
