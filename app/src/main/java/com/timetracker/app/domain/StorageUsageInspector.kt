package com.timetracker.app.domain

import org.json.JSONArray
import java.io.File
import java.util.Locale

data class StorageBucket(
    val label: String,
    val fileName: String,
    val category: String, // "DB Table", "System Log", "Media", "Cache"
    val bytes: Long,
    val itemCount: Int? = null
)

data class StorageUsageBreakdown(
    val totalBytes: Long = 0L,
    val buckets: List<StorageBucket> = emptyList()
) {
    val dbTablesBytes: Long
        get() = buckets.filter { it.category == "DB Table" }.sumOf { it.bytes }

    val systemLogBytes: Long
        get() = buckets.filter { it.category == "System Log" }.sumOf { it.bytes }
}

object StorageUsageInspector {

    fun inspect(filesDir: File, cacheDir: File? = null): StorageUsageBreakdown {
        val nosqlDir = File(filesDir, "nosql")
        val buckets = mutableListOf<StorageBucket>()

        fun addJsonTable(label: String, fileName: String, category: String) {
            val file = File(nosqlDir, fileName)
            val bytes = if (file.exists() && file.isFile) file.length() else 0L
            val count = if (file.exists() && file.isFile && bytes > 0L) {
                runCatching { JSONArray(file.readText(Charsets.UTF_8)).length() }.getOrNull()
            } else {
                0
            }
            buckets += StorageBucket(
                label = label,
                fileName = fileName,
                category = category,
                bytes = bytes,
                itemCount = count
            )
        }

        // DB Tables
        addJsonTable("People", "persons.json", "DB Table")
        addJsonTable("Attention Activities", "attention_activities.json", "DB Table")
        addJsonTable("Attention Goals", "attention_goals.json", "DB Table")
        addJsonTable("Activity Metrics", "activity_metrics.json", "DB Table")
        addJsonTable("Recommendation Metrics", "recommendation_metrics.json", "DB Table")
        addJsonTable("Battery Metrics", "battery_metrics.json", "DB Table")

        // System Logs
        addJsonTable("System Logs", "app_logs.json", "System Log")

        // Profile Avatars directory
        val avatarsDir = File(filesDir, "avatars")
        if (avatarsDir.exists() && avatarsDir.isDirectory) {
            val avatarFiles = avatarsDir.walkTopDown().filter { it.isFile }.toList()
            val avatarBytes = avatarFiles.sumOf { it.length() }
            if (avatarBytes > 0L) {
                buckets += StorageBucket(
                    label = "Profile Avatars",
                    fileName = "avatars/",
                    category = "Media",
                    bytes = avatarBytes,
                    itemCount = avatarFiles.size
                )
            }
        }

        // App Cache directory
        if (cacheDir != null && cacheDir.exists() && cacheDir.isDirectory) {
            val cacheFiles = cacheDir.walkTopDown().filter { it.isFile }.toList()
            val cacheBytes = cacheFiles.sumOf { it.length() }
            if (cacheBytes > 0L) {
                buckets += StorageBucket(
                    label = "App Cache",
                    fileName = "cache/",
                    category = "Cache",
                    bytes = cacheBytes,
                    itemCount = cacheFiles.size
                )
            }
        }

        return StorageUsageBreakdown(
            totalBytes = buckets.sumOf { it.bytes },
            buckets = buckets
        )
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }
}
