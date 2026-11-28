package com.timetracker.app.domain

import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.data.local.TimeTrackerDao
import com.timetracker.app.logging.NoOpLogger
import com.timetracker.app.logging.TelemetryLogger
import kotlinx.coroutines.Dispatchers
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

interface LlmTransport {
    suspend fun generateJson(apiKey: String, prompt: String): String
}

class GeminiHttpTransport : LlmTransport {
    override suspend fun generateJson(apiKey: String, prompt: String): String = withContext(Dispatchers.IO) {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-lite:generateContent?key=$apiKey")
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
        root.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }
}

/**
 * Pure LLM-powered semantic understanding & dynamic activity tree classification engine.
 * Handles multilingual/mixed-language inputs (e.g., "play in 波波池 with my son" <-> "ball pit with my boy"),
 * on-the-spot START/END matching against active sessions, and dynamic tree growth.
 */
class LlmSemanticEngine(
    private val dao: TimeTrackerDao,
    private val transport: LlmTransport = GeminiHttpTransport(),
    private val logger: TelemetryLogger = NoOpLogger
) {
    private val dynamicPalette = listOf(
        0xFFEC4899, 0xFF3B82F6, 0xFF10B981, 0xFFF59E0B,
        0xFF8B5CF6, 0xFF06B6D4, 0xFF6366F1, 0xFFF97316
    )

    suspend fun interpretUtterance(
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
        if (apiKey.isBlank()) {
            logger.warn("LlmEngine", "Missing Gemini API key")
            return Result.failure(IllegalStateException("Gemini API key required. Tap the Settings icon (top-right) to add your key."))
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
            You are the semantic parser and activity-tree classifier for a personal Time Tracker mobile app.
            The user may speak in ANY language or mixed languages (e.g., English + Chinese/Cantonese like "play in 波波池 with my son").

            CURRENT TIME (user timezone): ${localizedNow} (ZoneId: ${zoneId.id}, Locale: ${locale.toLanguageTag()})
            CURRENT ACTIVE (IN-PROGRESS) SESSIONS: $activeJson
            EXISTING ACTIVITY TREE: $treeJson

            USER INPUT: "$cleaned"

            RULES:
            1. Determine "intent":
               - "END": User is ending/stopping/finishing an active session (e.g., "done", "stop", "finished baby eating", "玩完波波池了"). Pick "matchedActiveEntryId" from CURRENT ACTIVE SESSIONS using semantic meaning (even if worded in another language). Set "endTimeIso" to the spoken time or current time.
               - "COMPLETE_RANGE": User explicitly gave BOTH a start and end time, or an explicit completed duration (e.g., "feeding baby 9am to 9:30am" or "walked for 30 minutes"). Set both "startTimeIso" and "endTimeIso".
               - "START": Default for on-the-spot activity recording when user starts an activity without an end time (e.g., "play in 波波池 with my son", "feeding baby", "started coding at 2:15pm"). Set "startTimeIso" to spoken time or current time, and "endTimeIso" to null.
            2. Classify into EXISTING ACTIVITY TREE (for START or COMPLETE_RANGE):
               - "MERGE_EXISTING_LEAF": If an existing leaf means the SAME activity in different words or another language (e.g., "baby eating" == "Feeding Baby", "play in 波波池 with my son" == "Ball Pit Play"), set "targetLeafId" to that leaf's id.
               - "ADD_LEAF_TO_PARENT": If it's a new sub-activity that belongs under an existing parent branch (e.g., "cuddling baby to sleep" under "Baby Sitting" or "Parenting"), set "targetParentId" to that parent's id and provide a clean English/bilingual canonical "leafName".
               - "CREATE_NEW_BRANCH": If no existing parent branch fits, provide a clean concise "parentName" and "leafName".

            Return ONLY valid JSON with this exact schema:
            {
              "intent": "START" | "END" | "COMPLETE_RANGE",
              "activityPhrase": "concise normalized description of the activity",
              "startTimeIso": "ISO-8601 ZonedDateTime string with offset, e.g. 2026-11-28T14:15:00-08:00",
              "endTimeIso": "ISO-8601 ZonedDateTime string or null",
              "matchedActiveEntryId": number or null,
              "treeAction": "MERGE_EXISTING_LEAF" | "ADD_LEAF_TO_PARENT" | "CREATE_NEW_BRANCH",
              "targetLeafId": number or null,
              "targetParentId": number or null,
              "parentName": "Parent Category Name",
              "leafName": "Canonical Activity Name",
              "reasoning": "1-sentence explanation"
            }
        """.trimIndent()

        return runCatching {
            val rawJson = transport.generateJson(apiKey, prompt)
            val obj = JSONObject(rawJson)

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
                    "leaf" to interpretation.leafName,
                    "reasoning" to interpretation.reasoning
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

        // 1. Merge into existing leaf if LLM selected a valid leaf ID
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

        // 2. Add new leaf under existing parent (by ID or case-insensitive name match)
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

        // 3. Dynamically grow brand-new parent branch + leaf node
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
