package com.tomorrowos.host.novastar.web

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.tomorrowos.host.novastar.HostConfig
import com.tomorrowos.host.novastar.HostConstants
import com.tomorrowos.host.novastar.HostPaths
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * Answers the WebView's requests to the two virtual origins:
 *
 *  - host origin, /files/host-runtime/...  the downloaded Runtime
 *  - host origin, /files/current/...       media of the built-in player (not current/widgets)
 *  - guest origin, /files/current/widgets/...  widgets of the built-in player
 *  - host origin, anything else            the web files inside the APK (assets/www)
 *  - guest origin, /files/apps/... and /files/guest/...  installed applications and their files
 *
 * Any other address is left to the network. Files are read with Range support so
 * the video element of an application can seek.
 */
class LocalContentServer(
    private val context: Context,
    private val paths: HostPaths,
    private val config: HostConfig,
    private val token: String
) {

    /** Returns null when the request is not for one of the virtual origins. */
    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        val domain = uri.host?.lowercase() ?: return null
        if (domain != HostConstants.HOST_DOMAIN && domain != HostConstants.GUEST_DOMAIN) return null

        val method = request.method?.uppercase() ?: "GET"
        if (method != "GET" && method != "HEAD") return failure(405, "Method Not Allowed")
        val headOnly = method == "HEAD"
        val path = uri.path ?: "/"

        return try {
            if (path.startsWith(HostConstants.FILES_URL_PREFIX)) {
                serveFile(domain, path.substring(HostConstants.FILES_URL_PREFIX.length), request, headOnly)
            } else if (domain == HostConstants.HOST_DOMAIN) {
                serveAsset(uri, headOnly)
            } else {
                failure(404, "Not Found")
            }
        } catch (error: FileNotFoundException) {
            failure(404, "Not Found")
        } catch (error: IOException) {
            failure(500, "Read Error")
        }
    }

    private fun serveAsset(uri: Uri, headOnly: Boolean): WebResourceResponse {
        var path = (uri.path ?: "/").trimStart('/')
        if (path.isEmpty()) path = "index.html"
        if (path.split("/").any { it == ".." || it == "." }) return failure(404, "Not Found")

        // Pages that carry a secret or a setting are made when they are asked for.
        if (path == "host-config.js") {
            // The script hands over a provisioned address once, so only a real read may build it.
            return textResponse("text/javascript", if (headOnly) "" else config.toScript(), headOnly)
        }
        if (path in HostConstants.TOKEN_PAGES) {
            val html = context.assets.open("${HostConstants.ASSET_ROOT}/$path").use { it.readBytes() }
                .toString(Charsets.UTF_8)
                .replace("{{TOKEN}}", token)
            return textResponse("text/html", html, headOnly)
        }

        val stream = context.assets.open("${HostConstants.ASSET_ROOT}/$path")
        return response(mimeType(path), 200, "OK", if (headOnly) emptyStream(stream) else stream, null)
    }

    private fun serveFile(domain: String, relative: String, request: WebResourceRequest, headOnly: Boolean): WebResourceResponse {
        val file = paths.fileForOrigin(domain, relative) ?: return failure(404, "Not Found")
        if (!file.isFile) return failure(404, "Not Found")
        val length = file.length()
        val mime = mimeType(file.name)
        val range = parseRange(request.requestHeaders?.get("Range") ?: request.requestHeaders?.get("range"), length)

        val headers = HashMap<String, String>()
        headers["Accept-Ranges"] = "bytes"
        headers["Cache-Control"] = "no-cache"
        headers["Access-Control-Allow-Origin"] = "*"

        if (range == null) {
            headers["Content-Length"] = length.toString()
            val body: InputStream = if (headOnly) ByteArrayInputStream(ByteArray(0)) else FileInputStream(file)
            return response(mime, 200, "OK", body, headers)
        }
        if (range.first < 0) {
            headers["Content-Range"] = "bytes */$length"
            return response(mime, 416, "Range Not Satisfiable", ByteArrayInputStream(ByteArray(0)), headers)
        }
        val count = range.last - range.first + 1
        headers["Content-Range"] = "bytes ${range.first}-${range.last}/$length"
        headers["Content-Length"] = count.toString()
        val body: InputStream = if (headOnly) ByteArrayInputStream(ByteArray(0)) else openRange(file, range.first, count)
        return response(mime, 206, "Partial Content", body, headers)
    }

    /** first = -1 means the range cannot be satisfied. Null means no (usable) Range header. */
    private fun parseRange(header: String?, length: Long): LongRange? {
        if (header == null) return null
        val match = Regex("^bytes=(\\d*)-(\\d*)$").matchEntire(header.trim()) ?: return null
        val startText = match.groupValues[1]
        val endText = match.groupValues[2]
        if (startText.isEmpty() && endText.isEmpty()) return null
        if (length <= 0L) return LongRange(-1, -1)
        val start: Long
        val end: Long
        if (startText.isEmpty()) {
            val suffix = endText.toLongOrNull() ?: return null
            if (suffix <= 0L) return LongRange(-1, -1)
            start = maxOf(0L, length - suffix)
            end = length - 1
        } else {
            start = startText.toLongOrNull() ?: return null
            end = if (endText.isEmpty()) length - 1 else minOf(endText.toLongOrNull() ?: return null, length - 1)
        }
        if (start >= length || start > end) return LongRange(-1, -1)
        return LongRange(start, end)
    }

    private fun openRange(file: File, start: Long, count: Long): InputStream {
        val input = FileInputStream(file)
        try {
            input.channel.position(start)
        } catch (error: IOException) {
            input.close()
            throw error
        }
        return BoundedInputStream(input, count)
    }

    private fun emptyStream(opened: InputStream): InputStream {
        opened.close()
        return ByteArrayInputStream(ByteArray(0))
    }

    private fun textResponse(mime: String, body: String, headOnly: Boolean): WebResourceResponse {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = HashMap<String, String>()
        headers["Cache-Control"] = "no-store"
        headers["Content-Length"] = bytes.size.toString()
        val stream = if (headOnly) ByteArrayInputStream(ByteArray(0)) else ByteArrayInputStream(bytes)
        return response(mime, 200, "OK", stream, headers)
    }

    private fun response(mime: String, status: Int, reason: String, body: InputStream, headers: Map<String, String>?): WebResourceResponse {
        val encoding = if (mime.startsWith("text/") || mime == "application/json") "UTF-8" else null
        return WebResourceResponse(mime, encoding, status, reason, headers ?: HashMap(), body)
    }

    private fun failure(status: Int, reason: String): WebResourceResponse {
        return response("text/plain", status, reason, ByteArrayInputStream(reason.toByteArray(Charsets.UTF_8)), null)
    }

    private fun mimeType(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        MIME_TYPES[extension]?.let { return it }
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    /** Reads at most [remaining] bytes of the wrapped stream. */
    private class BoundedInputStream(private val inner: InputStream, private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val value = inner.read()
            if (value >= 0) remaining -= 1
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0L) return -1
            val count = inner.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (count > 0) remaining -= count.toLong()
            return count
        }

        override fun available(): Int = minOf(inner.available().toLong(), remaining).toInt()

        override fun close() {
            inner.close()
        }
    }

    private companion object {
        // Types that the WebView must get right: scripts and modules, wasm, and media.
        val MIME_TYPES = mapOf(
            "html" to "text/html",
            "htm" to "text/html",
            "js" to "text/javascript",
            "mjs" to "text/javascript",
            "css" to "text/css",
            "json" to "application/json",
            "map" to "application/json",
            "wasm" to "application/wasm",
            "svg" to "image/svg+xml",
            "txt" to "text/plain",
            "xml" to "text/xml",
            "mp4" to "video/mp4",
            "m4v" to "video/mp4",
            "webm" to "video/webm",
            "mp3" to "audio/mpeg",
            "ogg" to "audio/ogg",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "ttf" to "font/ttf",
            "otf" to "font/otf"
        )
    }
}
