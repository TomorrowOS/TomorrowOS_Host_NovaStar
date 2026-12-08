package com.tomorrowos.host.novastar.core

import com.tomorrowos.host.novastar.HostConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Downloads one file over http or https. A download fails only when no data
 * arrives for stallMs, so very large files are allowed.
 */
class Downloader {
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()
    private val canceled: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Blocks until the file is saved. Run it on a worker thread. */
    fun download(
        tag: String,
        url: String,
        directory: File,
        fileName: String,
        stallMs: Int,
        onProgress: (received: Long, total: Long) -> Unit
    ): File {
        if (fileName.isEmpty() || fileName.contains('/') || fileName.contains('\\') || fileName == "." || fileName == "..") {
            throw IOException("File name is not allowed")
        }
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create the download folder")
        val target = File(directory, fileName)
        val partial = File(directory, "$fileName.part")
        canceled.remove(tag)
        try {
            val connection = open(tag, url, stallMs)
            try {
                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK) throw IOException("Download failed (HTTP $code)")
                val total = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                var received = 0L
                var lastReport = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (canceled.contains(tag)) throw IOException("Download canceled")
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            received += count
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                                lastReport = now
                                onProgress(received, total)
                            }
                        }
                    }
                }
                if (total >= 0 && received != total) throw IOException("Download ended early")
                onProgress(received, if (total >= 0) total else received)
            } finally {
                connection.disconnect()
            }
            if (target.exists() && !target.delete()) throw IOException("Cannot replace the existing file")
            if (!partial.renameTo(target)) throw IOException("Cannot save the downloaded file")
            return target
        } catch (error: SocketTimeoutException) {
            partial.delete()
            throw IOException("Download stalled")
        } catch (error: IOException) {
            partial.delete()
            if (canceled.contains(tag)) throw IOException("Download canceled")
            throw error
        } finally {
            connections.remove(tag)
            canceled.remove(tag)
        }
    }

    fun cancel(tag: String) {
        canceled.add(tag)
        connections[tag]?.disconnect()
    }

    // HttpURLConnection does not follow a redirect from http to https, so the
    // redirects are followed here.
    private fun open(tag: String, startUrl: String, stallMs: Int): HttpURLConnection {
        var current = startUrl
        for (hop in 0..MAX_REDIRECTS) {
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = stallMs
            connection.setRequestProperty("User-Agent", HostConstants.USER_AGENT_SUFFIX)
            // Ask for the file as it is, so the length matches the bytes received.
            connection.setRequestProperty("Accept-Encoding", "identity")
            connections[tag] = connection
            if (canceled.contains(tag)) {
                connection.disconnect()
                throw IOException("Download canceled")
            }
            val code = connection.responseCode
            if (code in 300..399 && code != HttpURLConnection.HTTP_NOT_MODIFIED) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrEmpty()) throw IOException("Redirect without a location")
                current = URL(URL(current), location).toString()
                continue
            }
            return connection
        }
        throw IOException("Too many redirects")
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15000
        const val MAX_REDIRECTS = 5
        const val PROGRESS_INTERVAL_MS = 250L
    }
}
