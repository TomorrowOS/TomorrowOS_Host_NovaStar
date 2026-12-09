package com.tomorrowos.host.novastar.web

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.tomorrowos.host.novastar.HostConstants
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Answers cross-origin requests that the pages make with fetch or XMLHttpRequest.
 *
 * The pages run on the virtual origins (appassets.androidplatform.net and
 * guest.appassets.androidplatform.net). A request from there to another server is
 * blocked by the WebView unless that server sends CORS headers. The host fetches
 * the address itself and returns it with Access-Control-Allow-Origin, so the page
 * does not depend on the server's CORS settings. This is the same job the Windows
 * host does in its WebView2 request handler.
 *
 * Only GET, HEAD and OPTIONS requests that carry an Origin header from one of the
 * two virtual origins are handled. Range requests (video and audio seeking) and
 * every other request are left to the network.
 */
class CrossOriginProxy {

    /** Returns null when the request is not handled here. Runs on the WebView's thread. */
    fun handle(request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val target = uri.host?.lowercase() ?: return null
        if (target == HostConstants.HOST_DOMAIN || target == HostConstants.GUEST_DOMAIN) return null

        val headers = request.requestHeaders ?: return null
        val origin = header(headers, "Origin") ?: return null
        val originHost = Uri.parse(origin).host?.lowercase() ?: return null
        if (originHost != HostConstants.HOST_DOMAIN && originHost != HostConstants.GUEST_DOMAIN) return null

        val method = request.method?.uppercase() ?: "GET"
        if (method == "OPTIONS") return preflight(origin, header(headers, "Access-Control-Request-Headers"))
        if (method != "GET" && method != "HEAD") return null
        if (header(headers, "Range") != null) return null

        return try {
            fetch(uri.toString(), method, origin, header(headers, "Accept"))
        } catch (error: IOException) {
            text(502, "Bad Gateway", origin, error.message ?: "Request failed")
        }
    }

    private fun preflight(origin: String, requestedHeaders: String?): WebResourceResponse {
        val headers = HashMap<String, String>()
        headers["Access-Control-Allow-Origin"] = origin
        headers["Access-Control-Allow-Methods"] = "GET, HEAD, OPTIONS"
        headers["Access-Control-Allow-Headers"] = requestedHeaders ?: "*"
        headers["Access-Control-Max-Age"] = "600"
        headers["Vary"] = "Origin"
        return WebResourceResponse("text/plain", "UTF-8", 204, "No Content", headers, ByteArrayInputStream(ByteArray(0)))
    }

    private fun fetch(startUrl: String, method: String, origin: String, accept: String?): WebResourceResponse {
        var current = startUrl
        for (hop in 0..MAX_REDIRECTS) {
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = method
            connection.setRequestProperty("User-Agent", HostConstants.USER_AGENT_SUFFIX)
            connection.setRequestProperty("Accept", accept ?: "*/*")

            val code = connection.responseCode
            if (code in 300..399 && code != HttpURLConnection.HTTP_NOT_MODIFIED) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrEmpty()) throw IOException("Redirect without a location")
                current = URL(URL(current), location).toString()
                continue
            }

            val stream: InputStream = (if (code in 200..399) connection.inputStream else connection.errorStream)
                ?: ByteArrayInputStream(ByteArray(0))
            val body = if (method == "HEAD") {
                stream.close()
                ByteArrayInputStream(ByteArray(0))
            } else {
                // The connection is closed when the WebView has read the body.
                object : FilterInputStream(stream) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            connection.disconnect()
                        }
                    }
                }
            }

            val contentType = connection.contentType
            val mime = contentType?.substringBefore(';')?.trim()?.ifEmpty { null } ?: "application/octet-stream"
            val charset = contentType?.substringAfter("charset=", "")?.substringBefore(';')?.trim()?.ifEmpty { null }

            val headers = HashMap<String, String>()
            headers["Access-Control-Allow-Origin"] = origin
            headers["Vary"] = "Origin"
            headers["Cache-Control"] = "no-cache"
            connection.getHeaderField("Content-Length")?.let { headers["Content-Length"] = it }

            return WebResourceResponse(
                mime,
                charset,
                code,
                connection.responseMessage?.ifEmpty { null } ?: "OK",
                headers,
                body
            )
        }
        throw IOException("Too many redirects")
    }

    private fun text(status: Int, reason: String, origin: String, message: String): WebResourceResponse {
        val headers = HashMap<String, String>()
        headers["Access-Control-Allow-Origin"] = origin
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            status,
            reason,
            headers,
            ByteArrayInputStream(message.toByteArray(Charsets.UTF_8))
        )
    }

    private fun header(headers: Map<String, String>, name: String): String? {
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15000
        const val READ_TIMEOUT_MS = 30000
        const val MAX_REDIRECTS = 5
    }
}
