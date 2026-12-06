package com.timetracker.app.data.local

import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.UUID

/**
 * NoSQL JSON document for a Person in `persons.json`.
 */
data class PersonDocument(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val relationshipToUser: String = "",
    val profilePic: String? = null,
    val aliases: List<String> = emptyList(),
    val colorHex: Long = 0xFF3B82F6L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("relationshipToUser", relationshipToUser)
        put("profilePic", profilePic ?: JSONObject.NULL)
        put("aliases", JSONArray(aliases))
        put("colorHex", colorHex)
    }

    companion object {
        fun fromJson(obj: JSONObject): PersonDocument {
            val aliasArr = obj.optJSONArray("aliases")
            val aliases = buildList {
                if (aliasArr != null) {
                    for (i in 0 until aliasArr.length()) {
                        val a = aliasArr.optString(i).trim()
                        if (a.isNotBlank()) add(a)
                    }
                }
            }
            return PersonDocument(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = obj.optString("name", "Self"),
                relationshipToUser = obj.optString("relationshipToUser", ""),
                profilePic = if (obj.isNull("profilePic")) null else obj.optString("profilePic").takeIf { it.isNotBlank() },
                aliases = aliases,
                colorHex = obj.optLong("colorHex", 0xFF3B82F6L)
            )
        }
    }
}

/**
 * NoSQL JSON document for an Attention Activity in `attention_activities.json`.
 * Flat document model: supports multiple people via `personIds`; the 3-level tree
 * (People -> Action -> Details) is projected purely in the UX layer.
 */
data class AttentionActivityDocument(
    val id: String = UUID.randomUUID().toString(),
    val personIds: List<String>,
    val actionType: String,
    val details: String,
    val originalUtterance: String,
    val startTimestampUtc: Long,
    val endTimestampUtc: Long? = null,
    val zoneId: String = ZoneId.systemDefault().id,
    val debugTraceJson: String = "{}"
) {
    val isActive: Boolean
        get() = endTimestampUtc == null

    val durationMinutes: Long
        get() {
            val end = endTimestampUtc ?: System.currentTimeMillis()
            return ((end - startTimestampUtc).coerceAtLeast(0L)) / 60_000L
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("personIds", JSONArray(personIds))
        put("actionType", actionType)
        put("details", details)
        put("originalUtterance", originalUtterance)
        put("startTimestampUtc", startTimestampUtc)
        put("endTimestampUtc", endTimestampUtc ?: JSONObject.NULL)
        put("zoneId", zoneId)
        put("debugTraceJson", debugTraceJson)
    }

    companion object {
        fun fromJson(obj: JSONObject): AttentionActivityDocument {
            val idsArr = obj.optJSONArray("personIds")
            val personIds = buildList {
                if (idsArr != null) {
                    for (i in 0 until idsArr.length()) {
                        val pid = idsArr.optString(i).trim()
                        if (pid.isNotBlank()) add(pid)
                    }
                }
            }
            return AttentionActivityDocument(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                personIds = personIds,
                actionType = obj.optString("actionType", "Activity"),
                details = obj.optString("details", ""),
                originalUtterance = obj.optString("originalUtterance", ""),
                startTimestampUtc = obj.optLong("startTimestampUtc", System.currentTimeMillis()),
                endTimestampUtc = if (obj.isNull("endTimestampUtc")) null else obj.optLong("endTimestampUtc"),
                zoneId = obj.optString("zoneId", ZoneId.systemDefault().id),
                debugTraceJson = obj.optString("debugTraceJson", "{}")
            )
        }
    }
}

/**
 * Structured log document in `app_logs.json`.
 */
data class AppLogEntity(
    val id: Long = System.nanoTime(),
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val level: String, // TRACE, INFO, WARN, ERROR
    val tag: String,
    val message: String,
    val metadataJson: String = "{}"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestampEpochMs", timestampEpochMs)
        put("level", level)
        put("tag", tag)
        put("message", message)
        put("metadataJson", metadataJson)
    }

    companion object {
        fun fromJson(obj: JSONObject): AppLogEntity = AppLogEntity(
            id = obj.optLong("id", System.nanoTime()),
            timestampEpochMs = obj.optLong("timestampEpochMs", System.currentTimeMillis()),
            level = obj.optString("level", "INFO"),
            tag = obj.optString("tag", "App"),
            message = obj.optString("message", ""),
            metadataJson = obj.optString("metadataJson", "{}")
        )
    }
}

/**
 * Per-activity LLM & processing metrics document in `activity_metrics.json`.
 * Captures token count, estimated USD cost, and processing timestamps for both
 * start and end utterances.
 */
data class ActivityMetricDocument(
    val id: String = UUID.randomUUID().toString(),
    val activityId: String,
    val startLlmTokenCount: Int = 0,
    val startLlmInputTokens: Int = 0,
    val startLlmOutputTokens: Int = 0,
    val endLlmTokenCount: Int = 0,
    val endLlmInputTokens: Int = 0,
    val endLlmOutputTokens: Int = 0,
    val startEstimatedCostUsd: Double = 0.0,
    val endEstimatedCostUsd: Double = 0.0,
    val startProcessingStartTs: Long = 0L,
    val startProcessingEndTs: Long = 0L,
    val endProcessingStartTs: Long? = null,
    val endProcessingEndTs: Long? = null,
    val engineMode: String = "",
    val modelName: String = "",
    val createdAtUtc: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("activityId", activityId)
        put("startLlmTokenCount", startLlmTokenCount)
        put("startLlmInputTokens", startLlmInputTokens)
        put("startLlmOutputTokens", startLlmOutputTokens)
        put("endLlmTokenCount", endLlmTokenCount)
        put("endLlmInputTokens", endLlmInputTokens)
        put("endLlmOutputTokens", endLlmOutputTokens)
        put("startEstimatedCostUsd", startEstimatedCostUsd)
        put("endEstimatedCostUsd", endEstimatedCostUsd)
        put("startProcessingStartTs", startProcessingStartTs)
        put("startProcessingEndTs", startProcessingEndTs)
        put("endProcessingStartTs", endProcessingStartTs ?: JSONObject.NULL)
        put("endProcessingEndTs", endProcessingEndTs ?: JSONObject.NULL)
        put("engineMode", engineMode)
        put("modelName", modelName)
        put("createdAtUtc", createdAtUtc)
    }

    companion object {
        fun fromJson(obj: JSONObject): ActivityMetricDocument = ActivityMetricDocument(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            activityId = obj.optString("activityId", ""),
            startLlmTokenCount = obj.optInt("startLlmTokenCount", 0),
            startLlmInputTokens = obj.optInt("startLlmInputTokens", 0),
            startLlmOutputTokens = obj.optInt("startLlmOutputTokens", 0),
            endLlmTokenCount = obj.optInt("endLlmTokenCount", 0),
            endLlmInputTokens = obj.optInt("endLlmInputTokens", 0),
            endLlmOutputTokens = obj.optInt("endLlmOutputTokens", 0),
            startEstimatedCostUsd = obj.optDouble("startEstimatedCostUsd", 0.0),
            endEstimatedCostUsd = obj.optDouble("endEstimatedCostUsd", 0.0),
            startProcessingStartTs = obj.optLong("startProcessingStartTs", 0L),
            startProcessingEndTs = obj.optLong("startProcessingEndTs", 0L),
            endProcessingStartTs = if (obj.isNull("endProcessingStartTs")) null else obj.optLong("endProcessingStartTs"),
            endProcessingEndTs = if (obj.isNull("endProcessingEndTs")) null else obj.optLong("endProcessingEndTs"),
            engineMode = obj.optString("engineMode", ""),
            modelName = obj.optString("modelName", ""),
            createdAtUtc = obj.optLong("createdAtUtc", System.currentTimeMillis())
        )
    }
}

/**
 * Recommendation synthesis time & cost metrics document in `recommendation_metrics.json`.
 */
data class RecommendationMetricDocument(
    val id: String = UUID.randomUUID().toString(),
    val createdAtUtc: Long = System.currentTimeMillis(),
    val engineMode: String = "",
    val modelName: String = "",
    val llmInputTokens: Int = 0,
    val llmOutputTokens: Int = 0,
    val llmTokenCount: Int = 0,
    val estimatedCostUsd: Double = 0.0,
    val processingStartTs: Long = 0L,
    val processingEndTs: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("createdAtUtc", createdAtUtc)
        put("engineMode", engineMode)
        put("modelName", modelName)
        put("llmInputTokens", llmInputTokens)
        put("llmOutputTokens", llmOutputTokens)
        put("llmTokenCount", llmTokenCount)
        put("estimatedCostUsd", estimatedCostUsd)
        put("processingStartTs", processingStartTs)
        put("processingEndTs", processingEndTs)
    }

    companion object {
        fun fromJson(obj: JSONObject): RecommendationMetricDocument = RecommendationMetricDocument(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            createdAtUtc = obj.optLong("createdAtUtc", System.currentTimeMillis()),
            engineMode = obj.optString("engineMode", ""),
            modelName = obj.optString("modelName", ""),
            llmInputTokens = obj.optInt("llmInputTokens", 0),
            llmOutputTokens = obj.optInt("llmOutputTokens", 0),
            llmTokenCount = obj.optInt("llmTokenCount", 0),
            estimatedCostUsd = obj.optDouble("estimatedCostUsd", 0.0),
            processingStartTs = obj.optLong("processingStartTs", 0L),
            processingEndTs = obj.optLong("processingEndTs", 0L)
        )
    }
}

/**
 * Foreground battery consumption sample in `battery_metrics.json`.
 */
data class BatteryUsageSampleDocument(
    val id: String = UUID.randomUUID().toString(),
    val dateIso: String,
    val startTimestampUtc: Long,
    val endTimestampUtc: Long,
    val deltaPercent: Double,
    val deltaMah: Double
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("dateIso", dateIso)
        put("startTimestampUtc", startTimestampUtc)
        put("endTimestampUtc", endTimestampUtc)
        put("deltaPercent", deltaPercent)
        put("deltaMah", deltaMah)
    }

    companion object {
        fun fromJson(obj: JSONObject): BatteryUsageSampleDocument = BatteryUsageSampleDocument(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            dateIso = obj.optString("dateIso", ""),
            startTimestampUtc = obj.optLong("startTimestampUtc", 0L),
            endTimestampUtc = obj.optLong("endTimestampUtc", 0L),
            deltaPercent = obj.optDouble("deltaPercent", 0.0),
            deltaMah = obj.optDouble("deltaMah", 0.0)
        )
    }
}

enum class GoalCadence(val label: String, val unitSuffix: String) {
    DAILY("Daily", "/day"),
    WEEKLY("Weekly", "/week")
}

enum class GoalDirection(val label: String, val shortLabel: String) {
    AT_LEAST("At least", "≥"),
    AT_MOST("At most", "≤")
}

/**
 * NoSQL JSON document for an Attention Goal in `attention_goals.json`.
 * Supports minimum targets ("At least X") and maximum limits ("At most X"),
 * scoped to a specific Person (or all people) and optional Action/keyword filter,
 * evaluated Daily or Weekly with streak tracking.
 */
data class AttentionGoalDocument(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val personId: String? = null,
    val actionFilter: String = "",
    val direction: String = GoalDirection.AT_LEAST.name,
    val targetMinutes: Long = 60L,
    val cadence: String = GoalCadence.DAILY.name,
    val isEnabled: Boolean = true,
    val createdAtUtc: Long = System.currentTimeMillis()
) {
    val goalDirection: GoalDirection
        get() = runCatching { GoalDirection.valueOf(direction) }.getOrDefault(GoalDirection.AT_LEAST)

    val goalCadence: GoalCadence
        get() = runCatching { GoalCadence.valueOf(cadence) }.getOrDefault(GoalCadence.DAILY)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("personId", personId ?: JSONObject.NULL)
        put("actionFilter", actionFilter)
        put("direction", direction)
        put("targetMinutes", targetMinutes)
        put("cadence", cadence)
        put("isEnabled", isEnabled)
        put("createdAtUtc", createdAtUtc)
    }

    companion object {
        fun fromJson(obj: JSONObject): AttentionGoalDocument = AttentionGoalDocument(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            title = obj.optString("title", ""),
            personId = if (obj.isNull("personId")) null else obj.optString("personId").takeIf { it.isNotBlank() },
            actionFilter = obj.optString("actionFilter", ""),
            direction = obj.optString("direction", GoalDirection.AT_LEAST.name),
            targetMinutes = obj.optLong("targetMinutes", 60L).coerceAtLeast(1L),
            cadence = obj.optString("cadence", GoalCadence.DAILY.name),
            isEnabled = obj.optBoolean("isEnabled", true),
            createdAtUtc = obj.optLong("createdAtUtc", System.currentTimeMillis())
        )
    }
}
