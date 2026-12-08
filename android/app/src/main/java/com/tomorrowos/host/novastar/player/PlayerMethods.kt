package com.tomorrowos.host.novastar.player

import android.net.Uri
import com.tomorrowos.host.novastar.HostConstants
import com.tomorrowos.host.novastar.HostPaths
import com.tomorrowos.host.novastar.bridge.MethodRegistry
import com.tomorrowos.host.novastar.bridge.ThreadKind
import org.json.JSONObject
import java.io.IOException

/** player.play, player.stop and player.state. */
class PlayerMethods(private val paths: HostPaths, private val video: VideoLayer) {

    fun register(registry: MethodRegistry) {
        registry.async("player.play", ThreadKind.MAIN) { args, _, done ->
            val url = args.optString("url").trim()
            val source = sourceFor(url)
            val seekMs = args.optLong("seekMs", 0L)
            val rotationDeg = args.optInt("rotationDeg", 0)
            video.play(source, url, seekMs, rotationDeg) { result ->
                done(result.map { JSONObject().put("state", "PLAYING") })
            }
        }

        registry.async("player.stop", ThreadKind.MAIN) { _, _, done ->
            video.stop()
            done(Result.success(JSONObject().put("ok", true).put("state", "NONE")))
        }

        registry.sync("player.state") {
            JSONObject().put("available", true).put("state", video.state)
        }
    }

    // The virtual origins do not exist on the network, so a file the page names by
    // its URL is played from disk. Any other http(s) address is played as it is.
    private fun sourceFor(url: String): Uri {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        val isVirtualOrigin = host == HostConstants.HOST_DOMAIN || host == HostConstants.GUEST_DOMAIN
        return when {
            scheme == "file" || (scheme == "https" && isVirtualOrigin) -> {
                val file = paths.fromUrl(url) ?: throw IOException("Video file is not allowed")
                if (!file.isFile) throw IOException("Video file was not found")
                Uri.fromFile(file)
            }
            scheme == "http" || scheme == "https" -> uri
            else -> throw IOException("Video URL must be an http(s) or file URL")
        }
    }
}
