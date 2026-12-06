package com.timetracker.app.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class RestoreArchiveResult(
    val restoredFilesCount: Int,
    val totalBytes: Long
)

/**
 * Packs and restores Attention Tracker's local NoSQL JSON database (`filesDir/nosql/`)
 * and profile avatars (`filesDir/avatars/`) into a portable ZIP archive.
 */
object BackupArchiveManager {

    private val allowedPrefixes = listOf("nosql/", "avatars/")

    fun createBackupZipBytes(filesDir: File): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            listOf("nosql", "avatars").forEach { folderName ->
                val dir = File(filesDir, folderName)
                if (dir.exists() && dir.isDirectory) {
                    dir.walkTopDown()
                        .filter { it.isFile && !it.name.endsWith(".tmp") }
                        .forEach { file ->
                            val relPath = "$folderName/${file.relativeTo(dir).invariantSeparatorsPath}"
                            zos.putNextEntry(ZipEntry(relPath))
                            file.inputStream().use { input -> input.copyTo(zos) }
                            zos.closeEntry()
                        }
                }
            }
        }
        return baos.toByteArray()
    }

    fun restoreBackupZipBytes(filesDir: File, zipBytes: ByteArray): RestoreArchiveResult {
        if (zipBytes.isEmpty()) {
            throw IllegalArgumentException("Backup archive is empty.")
        }

        // Pass 1: validate entries and collect in-memory so partial failures never corrupt local data
        val entries = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                if (!entry.isDirectory && !name.contains("..") && allowedPrefixes.any { name.startsWith(it) }) {
                    val content = zis.readBytes()
                    entries += name to content
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val hasCoreDb = entries.any { (name, _) ->
            name == "nosql/persons.json" || name == "nosql/attention_activities.json"
        }
        if (!hasCoreDb) {
            throw IllegalArgumentException("Invalid backup archive: missing Attention Tracker database files.")
        }

        // Pass 2: write atomically via .tmp rename
        val canonicalRoot = filesDir.canonicalPath
        var totalBytes = 0L
        entries.forEach { (relPath, content) ->
            val target = File(filesDir, relPath)
            if (!target.canonicalPath.startsWith(canonicalRoot)) {
                throw SecurityException("Blocked unsafe zip entry path: $relPath")
            }
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(content)
            if (!tmp.renameTo(target)) {
                target.writeBytes(content)
                tmp.delete()
            }
            totalBytes += content.size
        }

        return RestoreArchiveResult(
            restoredFilesCount = entries.size,
            totalBytes = totalBytes
        )
    }
}
