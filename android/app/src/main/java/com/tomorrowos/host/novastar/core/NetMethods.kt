package com.tomorrowos.host.novastar.core

import com.tomorrowos.host.novastar.HostPaths
import com.tomorrowos.host.novastar.bridge.MethodRegistry
import com.tomorrowos.host.novastar.bridge.ThreadKind
import org.json.JSONObject
import java.io.IOException

/** net.download and net.cancel. */
class NetMethods(private val paths: HostPaths, private val downloader: Downloader) {

    fun register(registry: MethodRegistry) {
        registry.async("net.download", ThreadKind.IO) { args, context, done ->
            try {
                val url = args.optString("url").trim()
                if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
                    throw IOException("Download URL must be http(s)")
                }
                val tag = args.optString("tag").ifEmpty { url }
                val directory = paths.resolve(args.optString("dir"))
                val fileName = args.optString("fileName")
                val stallMs = args.optInt("stallMs", DEFAULT_STALL_MS).coerceIn(5000, 600000)
                val file = downloader.download(tag, url, directory, fileName, stallMs) { received, total ->
                    val progress = JSONObject()
                    progress.put("receivedSize", received)
                    progress.put("totalSize", total)
                    context.progress(progress)
                }
                val result = JSONObject()
                result.put("path", paths.toVirtual(file))
                result.put("url", paths.toUrl(file) ?: JSONObject.NULL)
                result.put("size", file.length())
                done(Result.success(result))
            } catch (error: Exception) {
                done(Result.failure(error))
            }
        }

        registry.sync("net.cancel", ThreadKind.BRIDGE) { args ->
            val tag = args.optString("tag")
            if (tag.isNotEmpty()) downloader.cancel(tag)
            JSONObject().put("ok", true)
        }
    }

    private companion object {
        const val DEFAULT_STALL_MS = 120000
    }
}
