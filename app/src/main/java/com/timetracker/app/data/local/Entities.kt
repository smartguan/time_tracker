package com.timetracker.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Hierarchical activity tree node.
 * Root categories have parentId == null (e.g. "Baby Sitting", "Work", "Health").
 * Child activities point to their parentId (e.g. "Feeding Baby" -> "Baby Sitting").
 * `aliases` stores comma-separated normalized phrases that map to the same canonical node
 * (e.g. "feeding baby,baby eating,fed the baby").
 */
@Entity(
    tableName = "activity_nodes",
    foreignKeys = [
        ForeignKey(
            entity = ActivityNodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["parentId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("parentId"), Index(value = ["canonicalName"], unique = false)]
)
data class ActivityNodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val parentId: Long? = null,
    val canonicalName: String,
    val aliases: String = "",
    val colorHex: Long = 0xFF3B82F6,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

/**
 * A recorded time interval linked to a leaf (or category) node in the activity tree.
 * When `endEpochMs == null`, the activity is currently in progress.
 */
@Entity(
    tableName = "time_entries",
    foreignKeys = [
        ForeignKey(
            entity = ActivityNodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["nodeId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("nodeId"), Index("startEpochMs"), Index("endEpochMs")]
)
data class TimeEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val nodeId: Long,
    val rawTranscript: String,
    val startEpochMs: Long,
    val endEpochMs: Long? = null,
    val zoneId: String,
    val localeTag: String,
    val debugTraceJson: String = "{}",
    val createdAtEpochMs: Long = System.currentTimeMillis()
) {
    val isActive: Boolean
        get() = endEpochMs == null

    val durationMinutes: Long
        get() {
            val end = endEpochMs ?: System.currentTimeMillis()
            return ((end - startEpochMs).coerceAtLeast(0L)) / 60_000L
        }
}

/**
 * Queryable structured log table capturing critical traces, parser decisions, and errors.
 */
@Entity(
    tableName = "app_logs",
    indices = [Index("timestampEpochMs"), Index("level"), Index("tag")]
)
data class AppLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val level: String, // TRACE, INFO, WARN, ERROR
    val tag: String,
    val message: String,
    val metadataJson: String = "{}"
)
