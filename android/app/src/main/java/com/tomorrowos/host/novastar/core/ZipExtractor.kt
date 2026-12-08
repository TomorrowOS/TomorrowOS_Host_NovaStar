package com.tomorrowos.host.novastar.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipFile

object ZipExtractor {
    /** Unpacks a .zip or .wgt into target. An entry that would land outside target stops the unpack. */
    fun extract(archive: File, target: File) {
        if (!archive.isFile) throw IOException("Archive was not found")
        if (!target.isDirectory && !target.mkdirs()) throw IOException("Cannot create the target folder")
        val rootPath = target.canonicalPath
        try {
            ZipFile(archive).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name.replace('\\', '/')
                    val output = File(target, name)
                    val outputPath = output.canonicalPath
                    if (outputPath != rootPath && !outputPath.startsWith(rootPath + File.separator)) {
                        throw IOException("Archive entry is outside the target folder: $name")
                    }
                    if (entry.isDirectory) {
                        output.mkdirs()
                        continue
                    }
                    val parent = output.parentFile
                    if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
                        throw IOException("Cannot create folder for $name")
                    }
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(output).use { out -> input.copyTo(out) }
                    }
                }
            }
        } catch (error: java.util.zip.ZipException) {
            throw IOException("Package extract failed: ${error.message}")
        }
    }
}
