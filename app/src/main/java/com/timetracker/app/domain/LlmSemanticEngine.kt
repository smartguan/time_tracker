package com.timetracker.app.domain

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.data.local.TimeTrackerDao
import com.timetracker.app.logging.NoOpLogger
import com.timetracker.app.logging.TelemetryLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

enum class VoiceIntent {
    START,
    END,
    COMPLETE_RANGE
}

enum class TreeAction {
    MERGE_EXISTING_LEAF,
    ADD_LEAF_TO_PARENT,
    CREATE_NEW_BRANCH
}

data class LlmInterpretation(
    val intent: VoiceIntent,
    val activityPhrase: String,
    val startEpochMs: Long,
    val endEpochMs: Long?,
    val matchedActiveEntryId: Long?,
    val treeAction: TreeAction,
    val targetLeafId: Long?,
    val targetParentId: Long?,
    val parentName: String,
    val leafName: String,
    val reasoning: String
)

data class CategorizationOutcome(
    val parentNode: ActivityNodeEntity,
    val leafNode: ActivityNodeEntity,
    val action: TreeAction
)

enum class AiEngineMode(val label: String) {
    ON_DEVICE_NANO("On-Device Gemini Nano"),
    CLOUD_FLASH_LITE("Cloud Gemini 3.5 Flash-Lite")
}

interface LlmTransport {
    suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String
}

/**
 * Primary zero-API-key on-device transport using Gemini Nano via Android AICore (ML Kit GenAI Prompt API).
 * Runs natively on Samsung Galaxy S26 with zero cost, zero sign-in, and full offline privacy.
 */
class OnDeviceGeminiNanoTransport(
    private val logger: TelemetryLogger = NoOpLogger
) : LlmTransport {
    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = withContext(Dispatchers.IO) {
        val model = Generation.getClient()
        try {
            when (val status = model.checkStatus()) {
                FeatureStatus.AVAILABLE -> {
                    logger.trace("GeminiNano", "On-device Gemini Nano is AVAILABLE")
                }
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    logger.info("GeminiNano", "Downloading Gemini Nano via AICore...", mapOf("status" to status))
                    model.download().collect { dlStatus ->
                        logger.trace("GeminiNano", "Download status update", mapOf("state" to dlStatus::class.java.simpleName))
                    }
                }
                else -> {
                    throw IllegalStateException("On-device Gemini Nano is unavailable on this device (status=$status).")
                }
            }

            val response = model.generateContent(prompt)
            val text = response.candidates.firstOrNull()?.text.orEmpty()
            if (text.isBlank()) {
                throw IllegalStateException("Gemini Nano returned an empty response.")
            }
            logger.trace("GeminiNano", "On-device inference succeeded", mapOf("chars" to text.length))
            extractJsonObject(text)
        } finally {
            runCatching { model.close() }
        }
    }
}

/**
 * Cloud transport using the cheapest active Gemini API model (gemini-3.5-flash-lite).
 */
class GeminiHttpTransport : LlmTransport {
    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw IllegalStateException("Cloud mode selected, but no Gemini API key is set. Tap Settings → Get Free API Key.")
        }
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 10_000
            readTimeout = 20_000
            doOutput = true
        }

        val requestBody = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            ))
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
                put("temperature", 0.1)
            })
        }.toString()

        conn.outputStream.use { it.write(requestBody.toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) {
            throw IllegalStateException("Gemini API HTTP $code: ${body.take(200)}")
        }

        val root = JSONObject(body)
        val text = root.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        extractJsonObject(text)
    }
}

/**
 * Dual-mode transport respecting user preference:
 * - ON_DEVICE_NANO (default): runs On-Device Gemini Nano (zero API key); falls back to Cloud only if Nano fails and an API key is saved.
 * - CLOUD_FLASH_LITE: runs Cloud gemini-3.5-flash-lite directly.
 */
class HybridLlmTransport(
    private val logger: TelemetryLogger = NoOpLogger,
    private val onDevice: LlmTransport = OnDeviceGeminiNanoTransport(logger),
    private val cloud: LlmTransport = GeminiHttpTransport()
) : LlmTransport {
    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String {
        if (mode == AiEngineMode.CLOUD_FLASH_LITE) {
            return cloud.generateJson(mode, apiKey, prompt)
        }

        val onDeviceResult = runCatching { onDevice.generateJson(mode, apiKey, prompt) }
        if (onDeviceResult.isSuccess) {
            return onDeviceResult.getOrThrow()
        }

        val nanoErr = onDeviceResult.exceptionOrNull()
        logger.warn("LlmTransport", "On-device Gemini Nano unavailable/failed", mapOf("error" to (nanoErr?.message ?: "unknown")))

        if (apiKey.isNotBlank()) {
            logger.info("LlmTransport", "Falling back to cloud gemini-3.5-flash-lite")
            return cloud.generateJson(AiEngineMode.CLOUD_FLASH_LITE, apiKey, prompt)
        }

        throw IllegalStateException(
            "On-device Gemini Nano is not ready (${nanoErr?.message ?: "AICore unavailable"}). " +
                "Open Settings (top-right) to switch to Cloud Flash-Lite with a free key."
        )
    }
}

internal fun extractJsonObject(raw: String): String {
    val cleaned = raw.trim()
        .removePrefix("```json")
        .removePrefix("```")
        .removeSuffix("```")
        .trim()
    val start = cleaned.indexOf('{')
    val end = cleaned.lastIndexOf('}')
    return if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
}

/**
 * LLM-powered semantic understanding & dynamic activity tree classification engine.
 * Runs on-device via Gemini Nano (no API key needed) on Samsung S26, with optional cloud fallback.
 */
class LlmSemanticEngine(
    private val dao: TimeTrackerDao,
    private val transport: LlmTransport = HybridLlmTransport(),
    private val logger: TelemetryLogger = NoOpLogger
) {
    private val dynamicPalette = listOf(
        0xFFEC4899, 0xFF3B82F6, 0xFF10B981, 0xFFF59E0B,
        0xFF8B5CF6, 0xFF06B6D4, 0xFF6366F1, 0xFFF97316
    )

    suspend fun interpretUtterance(
        mode: AiEngineMode = AiEngineMode.ON_DEVICE_NANO,
        apiKey: String,
        transcript: String,
        activeEntries: List<TimeEntryEntity>,
        existingNodes: List<ActivityNodeEntity>,
        now: ZonedDateTime = ZonedDateTime.now(),
        zoneId: ZoneId = now.zone,
        locale: Locale = Locale.getDefault()
    ): Result<LlmInterpretation> {
        val cleaned = transcript.trim()
        if (cleaned.isBlank()) {
            logger.warn("LlmEngine", "Empty transcript submitted")
            return Result.failure(IllegalArgumentException("Please speak or enter an activity."))
        }

        val localizedNow = now.withZoneSameInstant(zoneId)
        val nodesById = existingNodes.associateBy { it.id }

        val treeJson = buildTreeJson(existingNodes)
        val activeJson = JSONArray().apply {
            activeEntries.forEach { entry ->
                val leaf = nodesById[entry.nodeId]
                val parent = leaf?.parentId?.let { nodesById[it] }
                put(JSONObject().apply {
                    put("entryId", entry.id)
                    put("parentName", parent?.canonicalName ?: "")
                    put("leafName", leaf?.canonicalName ?: "")
                    put("rawStartTranscript", entry.rawTranscript)
                    put("startedAtIso", Instant.ofEpochMilli(entry.startEpochMs).atZone(zoneId).toString())
                })
            }
        }

        val prompt = """
            You are a semantic parser and activity-tree classifier for a personal Time Tracker app.
            The user may speak in any language or mixed languages (e.g., "play in 波波池 with my son").

            NOW: $localizedNow (Zone: ${zoneId.id}, Locale: ${locale.toLanguageTag()})
            ACTIVE SESSIONS: $activeJson
            ACTIVITY TREE: $treeJson
            USER INPUT: "$cleaned"

            Rules:
            1. intent:
               - "END" if ending an active session (e.g. "done", "stop", "finished", "玩完波波池了"). Pick matchedActiveEntryId from ACTIVE SESSIONS.
               - "COMPLETE_RANGE" if both start & end time or a completed duration are given.
               - "START" otherwise (default for on-the-spot recording).
            2. treeAction (for START or COMPLETE_RANGE):
               - "MERGE_EXISTING_LEAF" if an existing leaf means the SAME activity in other words/language (set targetLeafId).
               - "ADD_LEAF_TO_PARENT" if a new sub-activity fits an existing parent (set targetParentId + leafName).
               - "CREATE_NEW_BRANCH" if no existing parent fits (provide concise parentName + leafName).

            Reply with ONLY a single JSON object matching this exact schema:
            {"intent":"START|END|COMPLETE_RANGE","activityPhrase":"...","startTimeIso":"$localizedNow","endTimeIso":null,"matchedActiveEntryId":null,"treeAction":"MERGE_EXISTING_LEAF|ADD_LEAF_TO_PARENT|CREATE_NEW_BRANCH","targetLeafId":null,"targetParentId":null,"parentName":"Parent","leafName":"Leaf","reasoning":"short reason"}
        """.trimIndent()

        return runCatching {
            val rawJson = transport.generateJson(mode, apiKey, prompt)
            val obj = JSONObject(extractJsonObject(rawJson))

            val intent = runCatching { VoiceIntent.valueOf(obj.getString("intent").uppercase(Locale.ROOT)) }
                .getOrDefault(VoiceIntent.START)

            val startMs = parseIsoOrDefault(obj.optString("startTimeIso", ""), localizedNow.toInstant().toEpochMilli())
            val endIso = if (obj.isNull("endTimeIso")) "" else obj.optString("endTimeIso", "")
            val endMs = if (endIso.isNotBlank()) parseIsoOrDefault(endIso, localizedNow.toInstant().toEpochMilli()) else null

            val matchedActiveId = if (obj.isNull("matchedActiveEntryId")) null else obj.optLong("matchedActiveEntryId").takeIf { it > 0 }
            val treeAction = runCatching { TreeAction.valueOf(obj.getString("treeAction").uppercase(Locale.ROOT)) }
                .getOrDefault(TreeAction.CREATE_NEW_BRANCH)
            val targetLeafId = if (obj.isNull("targetLeafId")) null else obj.optLong("targetLeafId").takeIf { it > 0 }
            val targetParentId = if (obj.isNull("targetParentId")) null else obj.optLong("targetParentId").takeIf { it > 0 }

            val interpretation = LlmInterpretation(
                intent = intent,
                activityPhrase = obj.optString("activityPhrase", cleaned).ifBlank { cleaned },
                startEpochMs = startMs,
                endEpochMs = endMs,
                matchedActiveEntryId = matchedActiveId,
                treeAction = treeAction,
                targetLeafId = targetLeafId,
                targetParentId = targetParentId,
                parentName = obj.optString("parentName", "General").ifBlank { "General" },
                leafName = obj.optString("leafName", cleaned).ifBlank { cleaned },
                reasoning = obj.optString("reasoning", "")
            )

            logger.info(
                "LlmEngine",
                "Interpreted utterance",
                mapOf(
                    "intent" to interpretation.intent.name,
                    "treeAction" to interpretation.treeAction.name,
                    "parent" to interpretation.parentName,
                    "leaf" to interpretation.leafName
                )
            )
            interpretation
        }.onFailure { ex ->
            logger.error("LlmEngine", "LLM semantic interpretation failed", ex, mapOf("raw" to cleaned))
        }
    }

    suspend fun persistTreeDecision(
        interpretation: LlmInterpretation,
        rawPhrase: String
    ): CategorizationOutcome {
        val existingNodes = dao.getAllNodes()
        val roots = existingNodes.filter { it.parentId == null }
        val leaves = existingNodes.filter { it.parentId != null }
        val normalizedAlias = rawPhrase.trim().lowercase(Locale.ROOT)

        if (interpretation.treeAction == TreeAction.MERGE_EXISTING_LEAF && interpretation.targetLeafId != null) {
            val existingLeaf = leaves.firstOrNull { it.id == interpretation.targetLeafId }
            if (existingLeaf != null) {
                val updatedAliases = (existingLeaf.aliases.split(",").map { it.trim() }.filter { it.isNotBlank() } + normalizedAlias)
                    .distinct()
                    .joinToString(",")
                val updatedLeaf = existingLeaf.copy(aliases = updatedAliases)
                dao.updateNode(updatedLeaf)
                val parent = roots.firstOrNull { it.id == updatedLeaf.parentId } ?: updatedLeaf
                logger.info("TreeStore", "Merged into existing leaf", mapOf("leaf" to updatedLeaf.canonicalName, "alias" to normalizedAlias))
                return CategorizationOutcome(parent, updatedLeaf, TreeAction.MERGE_EXISTING_LEAF)
            }
        }

        val matchedParent = interpretation.targetParentId?.let { pid -> roots.firstOrNull { it.id == pid } }
            ?: roots.firstOrNull { it.canonicalName.equals(interpretation.parentName, ignoreCase = true) }

        if (matchedParent != null) {
            val newLeafId = dao.insertNode(
                ActivityNodeEntity(
                    parentId = matchedParent.id,
                    canonicalName = interpretation.leafName,
                    aliases = normalizedAlias,
                    colorHex = matchedParent.colorHex
                )
            )
            val newLeaf = ActivityNodeEntity(
                id = newLeafId,
                parentId = matchedParent.id,
                canonicalName = interpretation.leafName,
                aliases = normalizedAlias,
                colorHex = matchedParent.colorHex
            )
            logger.info("TreeStore", "Added leaf under existing parent", mapOf("parent" to matchedParent.canonicalName, "leaf" to newLeaf.canonicalName))
            return CategorizationOutcome(matchedParent, newLeaf, TreeAction.ADD_LEAF_TO_PARENT)
        }

        val branchColor = dynamicPalette[roots.size % dynamicPalette.size]
        val newParentId = dao.insertNode(
            ActivityNodeEntity(
                parentId = null,
                canonicalName = interpretation.parentName,
                aliases = interpretation.parentName.lowercase(Locale.ROOT),
                colorHex = branchColor
            )
        )
        val newParent = ActivityNodeEntity(
            id = newParentId,
            parentId = null,
            canonicalName = interpretation.parentName,
            aliases = interpretation.parentName.lowercase(Locale.ROOT),
            colorHex = branchColor
        )
        val newLeafId = dao.insertNode(
            ActivityNodeEntity(
                parentId = newParentId,
                canonicalName = interpretation.leafName,
                aliases = normalizedAlias,
                colorHex = branchColor
            )
        )
        val newLeaf = ActivityNodeEntity(
            id = newLeafId,
            parentId = newParentId,
            canonicalName = interpretation.leafName,
            aliases = normalizedAlias,
            colorHex = branchColor
        )
        logger.info("TreeStore", "Created new branch and leaf", mapOf("branch" to newParent.canonicalName, "leaf" to newLeaf.canonicalName))
        return CategorizationOutcome(newParent, newLeaf, TreeAction.CREATE_NEW_BRANCH)
    }

    private fun buildTreeJson(nodes: List<ActivityNodeEntity>): JSONArray {
        val roots = nodes.filter { it.parentId == null }
        val leavesByParent = nodes.filter { it.parentId != null }.groupBy { it.parentId }
        return JSONArray().apply {
            roots.forEach { root ->
                put(JSONObject().apply {
                    put("parentId", root.id)
                    put("parentName", root.canonicalName)
                    put("leaves", JSONArray().apply {
                        leavesByParent[root.id].orEmpty().forEach { leaf ->
                            put(JSONObject().apply {
                                put("leafId", leaf.id)
                                put("leafName", leaf.canonicalName)
                                put("aliases", leaf.aliases)
                            })
                        }
                    })
                })
            }
        }
    }

    private fun parseIsoOrDefault(iso: String, fallbackMs: Long): Long {
        if (iso.isBlank()) return fallbackMs
        return runCatching { ZonedDateTime.parse(iso).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(iso).toEpochMilli() }
            .onFailure { ex -> logger.warn("LlmEngine", "Invalid ISO timestamp from LLM, using fallback", mapOf("iso" to iso, "error" to ex.message)) }
            .getOrDefault(fallbackMs)
    }
}
