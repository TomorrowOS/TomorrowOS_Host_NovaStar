package com.tomorrowos.host.novastar

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * Turns the virtual paths used by the web side (downloads/tomorrowos/...) into
 * files in the app's private storage, and into the URLs the WebView loads.
 *
 * Nothing outside the TomorrowOS folder can be named through this class.
 */
class HostPaths(context: Context) {
    val baseDir: File = File(context.filesDir, "tomorrowos").also { it.mkdirs() }
    private val baseCanonical: String = baseDir.canonicalPath

    /** Virtual path to file. Throws if the path leaves the TomorrowOS folder. */
    fun resolve(virtualPath: String): File {
        val segments = cleanSegments(virtualPath)
        val rootSegments = HostConstants.VIRTUAL_ROOT.split("/")
        if (segments.size < rootSegments.size || segments.subList(0, rootSegments.size) != rootSegments) {
            throw IOException("File path is not allowed")
        }
        var file = baseDir
        for (segment in segments.drop(rootSegments.size)) file = File(file, segment)
        return checkInside(file)
    }

    /** File to virtual path. Returns null for files outside the TomorrowOS folder. */
    fun toVirtual(file: File): String? {
        val canonical = file.canonicalPath
        if (canonical == baseCanonical) return HostConstants.VIRTUAL_ROOT
        if (!canonical.startsWith(baseCanonical + File.separator)) return null
        val relative = canonical.substring(baseCanonical.length + 1).replace(File.separatorChar, '/')
        return "${HostConstants.VIRTUAL_ROOT}/$relative"
    }

    /** URL the WebView can load for a file. Returns null if no origin may read it. */
    fun toUrl(file: File): String? {
        val relative = relativeSegments(file) ?: return null
        val origin = when (domainFor(relative)) {
            HostConstants.HOST_DOMAIN -> HostConstants.HOST_ORIGIN
            HostConstants.GUEST_DOMAIN -> HostConstants.GUEST_ORIGIN
            else -> return null
        }
        return origin + HostConstants.FILES_URL_PREFIX + relative.joinToString("/") { Uri.encode(it) }
    }

    /** The one origin that may read a folder, or null if no origin may. */
    private fun domainFor(segments: List<String>): String? {
        return when (segments.firstOrNull()) {
            HostConstants.DIR_RUNTIME -> HostConstants.HOST_DOMAIN
            HostConstants.DIR_APPS, HostConstants.DIR_GUEST -> HostConstants.GUEST_DOMAIN
            HostConstants.DIR_CURRENT ->
                if (segments.getOrNull(1) == HostConstants.DIR_WIDGETS) HostConstants.GUEST_DOMAIN else HostConstants.HOST_DOMAIN
            else -> null
        }
    }

    /**
     * Reads a URL produced by [toUrl] (or a file:// URL inside the TomorrowOS
     * folder) back into a file. Used by the video player, which cannot fetch the
     * virtual origins. Returns null for any other URL.
     */
    fun fromUrl(url: String): File? {
        val uri = Uri.parse(url)
        return when (uri.scheme?.lowercase()) {
            "file" -> uri.path?.let { fileInside(File(it)) }
            "https" -> {
                val domain = uri.host?.lowercase() ?: return null
                val path = uri.path ?: return null
                if (!path.startsWith(HostConstants.FILES_URL_PREFIX)) return null
                fileForOrigin(domain, path.substring(HostConstants.FILES_URL_PREFIX.length))
            }
            else -> null
        }
    }

    /** File served for /files/<relative> on the given domain, or null if not allowed. */
    fun fileForOrigin(domain: String, relativePath: String): File? {
        val segments = try {
            cleanSegments(relativePath)
        } catch (error: IOException) {
            return null
        }
        if (domainFor(segments) != domain.lowercase()) return null
        var file = baseDir
        for (segment in segments) file = File(file, segment)
        return try {
            checkInside(file)
        } catch (error: IOException) {
            null
        }
    }

    private fun fileInside(file: File): File? {
        return try {
            checkInside(file)
        } catch (error: IOException) {
            null
        }
    }

    private fun relativeSegments(file: File): List<String>? {
        val virtual = toVirtual(file) ?: return null
        val rootLength = HostConstants.VIRTUAL_ROOT.length
        if (virtual.length <= rootLength + 1) return emptyList()
        return virtual.substring(rootLength + 1).split("/")
    }

    private fun checkInside(file: File): File {
        val canonical = file.canonicalPath
        if (canonical != baseCanonical && !canonical.startsWith(baseCanonical + File.separator)) {
            throw IOException("File path is not allowed")
        }
        return file
    }

    private fun cleanSegments(path: String): List<String> {
        val raw = path.trim().replace('\\', '/')
        if (raw.isEmpty() || raw.indexOf('\u0000') >= 0) throw IOException("File path is not allowed")
        val segments = raw.split("/").filter { it.isNotEmpty() }
        if (segments.any { it == ".." || it == "." }) throw IOException("File path is not allowed")
        return segments
    }
}
