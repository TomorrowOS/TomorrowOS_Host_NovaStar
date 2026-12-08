package com.tomorrowos.host.novastar.fs

import android.util.Base64
import com.tomorrowos.host.novastar.HostConstants
import com.tomorrowos.host.novastar.HostPaths
import com.tomorrowos.host.novastar.bridge.MethodRegistry
import com.tomorrowos.host.novastar.bridge.ThreadKind
import com.tomorrowos.host.novastar.core.ZipExtractor
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** fs.* methods. Every path is a virtual path and is checked by [HostPaths]. */
class FsMethods(private val paths: HostPaths) {

    fun register(registry: MethodRegistry) {
        registry.task("fs.ensureDir", ThreadKind.IO) { args ->
            val dir = paths.resolve(args.optString("path"))
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create folder")
            JSONObject().put("ok", true)
        }

        registry.task("fs.stat", ThreadKind.IO) { args ->
            val file = paths.resolve(args.optString("path"))
            val result = JSONObject()
            result.put("exists", file.exists())
            if (file.exists()) {
                result.put("isDirectory", file.isDirectory)
                result.put("size", if (file.isFile) file.length() else 0L)
                result.put("url", paths.toUrl(file) ?: JSONObject.NULL)
            }
            result
        }

        registry.task("fs.toUrl", ThreadKind.IO) { args ->
            val file = paths.resolve(args.optString("path"))
            paths.toUrl(file) ?: throw IOException("This file cannot be opened by the page")
        }

        registry.task("fs.findFile", ThreadKind.IO) { args ->
            val root = paths.resolve(args.optString("root"))
            val found = findFile(root, args.optString("name"), args.optInt("depth", 4))
            if (found == null) JSONObject.NULL else paths.toVirtual(found)
        }

        registry.task("fs.extract", ThreadKind.IO) { args ->
            val archive = paths.resolve(args.optString("archive"))
            val target = paths.resolve(args.optString("target"))
            ZipExtractor.extract(archive, target)
            JSONObject().put("ok", true)
        }

        registry.task("fs.remove", ThreadKind.IO) { args ->
            val file = paths.resolve(args.optString("path"))
            if (file.canonicalPath == paths.baseDir.canonicalPath) throw IOException("File path is not allowed")
            val removed = file.exists()
            if (removed && !file.deleteRecursively()) throw IOException("Failed to remove file")
            JSONObject().put("removed", removed)
        }

        registry.task("fs.readBase64", ThreadKind.IO) { args ->
            val file = paths.resolve(args.optString("path"))
            if (!file.isFile) throw IOException("File was not found")
            if (file.length() > HostConstants.READ_LIMIT_BYTES) throw IOException("File is too large to read through the SDK")
            val data = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            JSONObject().put("dataBase64", data)
        }

        registry.task("fs.writeText", ThreadKind.IO) { args ->
            val file = paths.resolve(args.optString("path"))
            if (file.isDirectory) throw IOException("Failed to open file for write")
            val text = args.optString("text", "")
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > HostConstants.READ_LIMIT_BYTES) throw IOException("File is too large to write through the SDK")
            val parent = file.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create folder")
            file.writeBytes(bytes)
            JSONObject().put("url", paths.toUrl(file) ?: JSONObject.NULL)
        }
    }

    // Files in a folder are checked before its sub folders, as on Tizen.
    private fun findFile(directory: File, name: String, depthLeft: Int): File? {
        if (depthLeft < 0 || name.isEmpty()) return null
        val children = directory.listFiles() ?: return null
        for (child in children) {
            if (child.isFile && child.name == name) return child
        }
        for (child in children) {
            if (!child.isDirectory) continue
            val found = findFile(child, name, depthLeft - 1)
            if (found != null) return found
        }
        return null
    }
}
