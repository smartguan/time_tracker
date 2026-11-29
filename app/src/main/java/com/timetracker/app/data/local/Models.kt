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
