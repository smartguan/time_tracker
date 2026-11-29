package com.timetracker.app.domain

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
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
    ADD_TO_TREE
}

/**
 * Structured 3-level Attention Tree interpretation:
 * - Level 1 (People): Whom the attention is paid for (e.g., "Son", "Baby", "Self", "Work Team", "Wife")
 * - Level 2 (Action): What action is done (e.g., "Playing", "Feeding", "Coding", "Walking")
 * - Level 3 (Short Detail): Concise specific detail (e.g., "Ball pit", "Bottle milk", "Android app")
 */
data class LlmInterpretation(
    val intent: VoiceIntent,
    val activityPhrase: String,
    val startEpochMs: Long,
    val endEpochMs: Long?,
    val matchedActiveEntryId: Long?,
    val treeAction: TreeAction,
    val mergeLeafId: Long?,
    val level1People: String,
    val level2Action: String,
    val level3Detail: String,
    val reasoning: String,
    val rawLlmJson: String = ""
)

data class CategorizationOutcome(
    val peopleNode: ActivityNodeEntity,
    val actionNode: ActivityNodeEntity,
    val detailNode: ActivityNodeEntity,
    val action: TreeAction
) {
    val fullPath: String
        get() = "${peopleNode.canonicalName} → ${actionNode.canonicalName} → ${detailNode.canonicalName}"
}

enum class AiEngineMode(val label: String) {
    ON_DEVICE_NANO("On-Device Gemini Nano"),
    CLOUD_FLASH_LITE("Cloud Gemini 3.5 Flash-Lite")
}

interface LlmTransport {
    suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String
}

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

class GeminiHttpTransport : LlmTransport {
    private val modelCandidates = listOf("gemini-3.5-flash-lite", "gemini-4-hydrogen")

    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw IllegalStateException("Cloud mode selected, but no Gemini API key is set. Tap Settings → Get Free API Key.")
        }

        var lastError: Exception? = null
        for (modelId in modelCandidates) {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", apiKey.trim())
                connectTimeout = 10_000
                readTimeout = 25_000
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
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299) {
                val root = JSONObject(body)
                val parts = root.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")

                var answerText = ""
                for (i in 0 until parts.length()) {
                    val part = parts.getJSONObject(i)
                    if (!part.optBoolean("thought", false) && part.has("text")) {
                        answerText = part.getString("text")
                    }
                }
                if (answerText.isBlank() && parts.length() > 0) {
                    answerText = parts.getJSONObject(parts.length() - 1).optString("text", "")
                }
                return@withContext extractJsonObject(answerText)
            }

            lastError = IllegalStateException("Gemini ($modelId) HTTP $code: ${body.take(350)}")
            // Retry next free-tier model on transient overload (503) or rate limit (429)
            if (code != 503 && code != 429) break
        }

        throw lastError ?: IllegalStateException("Gemini API request failed.")
    }
}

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

internal fun parsePeopleNames(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    val tokens = raw.split(Regex("""\s*(?:&|,|\+|/|(?i:\band\b)|同|和|與)\s*"""))
        .map { it.trim() }
        .filter { it.isNotBlank() }
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<String>()
    for (token in tokens) {
        val key = token.lowercase(Locale.ROOT)
        if (seen.add(key)) {
            result.add(token)
        }
    }
    return result
}

internal fun canonicalizePeopleLabel(raw: String, fallback: String = "Self"): String {
    val names = parsePeopleNames(raw)
    if (names.isEmpty()) return fallback
    return names.sortedWith(compareBy<String> { it.equals("Self", ignoreCase = true) }.thenBy { it.lowercase(Locale.ROOT) })
        .joinToString(" & ")
}

/**
 * LLM-powered semantic understanding & 3-level Attention Tree classifier:
 * Level 1: People (whom attention is paid for; supports 1 or multiple people joined by " & ")
 * Level 2: Action (what action is done)
 * Level 3: Short Details (concise specific context, deduplicated across wording/languages)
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

    internal fun buildClassificationPrompt(
        cleaned: String,
        activeEntries: List<TimeEntryEntity>,
        existingNodes: List<ActivityNodeEntity>,
        localizedNow: ZonedDateTime,
        zoneId: ZoneId,
        locale: Locale
    ): String {
        val nodesById = existingNodes.associateBy { it.id }
        val treeJson = build3LevelTreeJson(existingNodes)
        val activeJson = JSONArray().apply {
            activeEntries.forEach { entry ->
                val detail = nodesById[entry.nodeId]
                val action = detail?.parentId?.let { nodesById[it] }
                val people = action?.parentId?.let { nodesById[it] }
                put(JSONObject().apply {
                    put("entryId", entry.id)
                    put("path", listOfNotNull(people?.canonicalName, action?.canonicalName, detail?.canonicalName).joinToString(" -> "))
                    put("rawStartTranscript", entry.rawTranscript)
                    put("startedAtIso", Instant.ofEpochMilli(entry.startEpochMs).atZone(zoneId).toString())
                })
            }
        }

        return """
            You are the semantic classifier for "Attention Tracker".
            The user speaks Cantonese, English, Mandarin, or mixed languages.

            Classify EVERY activity into a strict 3-level Attention Tree:
            - level1People: WHOM the attention is paid for (e.g. "Self", "Bobby", "Son", "Wife", "Family", "Friends").
              * ALWAYS use "Self" for solo personal activities, solo work/company tasks, coding, studying, exercise, or sleeping. Only use another person's name/role when the attention is directly for that specific person.
              * MULTI-PEOPLE SUPPORT: If an activity serves MULTIPLE people (e.g. cooking breakfast for both myself and Bobby, or driving Wife and Bobby), include ALL of them joined with " & " (e.g. "Bobby & Self", "Bobby & Wife"). NEVER drop a beneficiary.
            - level2Action: The EXACT meaningful core action (1-2 words, e.g. "Work", "Playing", "Buying", "Cooking", "Sleeping", "Feeding", "Coding", "Walking").
              * Stay faithful to what the user actually did—NEVER substitute a different action (buying food is "Buying", NOT "Cooking"; sleeping yourself is "Sleeping", NOT "Sleep Soothing").
              * NEVER use empty filler verbs like "Doing", "Making", or "Having" (e.g. "做公司d野" is "Work", NOT "Doing").
            - level3Detail: SHORT specific detail (1-4 words, e.g. "Company tasks", "Ball pit", "Breakfast", "Dinner", "Sleep").

            STRICT RULES:
            - NEVER use vague labels like "General", "General Activity", "Other", or "Misc".
            - Reuse existing level1People and level2Action names from EXISTING TREE ONLY when they accurately match the same person/action.
            - Set treeAction="MERGE_EXISTING_LEAF" and mergeLeafId=<id> ONLY if an existing Level 3 leaf has the EXACT SAME level1People AND means the SAME activity in different words/language. If level1People differs (e.g. "Bobby & Self" vs existing "Self"), you MUST use treeAction="ADD_TO_TREE" and mergeLeafId=null.
            - Determine intent:
              - "END" if stopping/finishing an active session (e.g. "done playing minecraft", "done", "stop", "finished", "玩完", "搞掂", "買完晚餐"). You MUST inspect ALL items in ACTIVE SESSIONS and set matchedActiveEntryId to the EXACT entryId that semantically matches the activity being ended (even across languages or when 3+ sessions are active concurrently).
              - "COMPLETE_RANGE" if BOTH start and end times or a completed duration are explicitly stated.
              - "START" otherwise (default for on-the-spot recording).

            EXAMPLES:
            Input: "我同Bobby去波波池玩" -> {"intent":"START","activityPhrase":"play in ball pit with Bobby","startTimeIso":"$localizedNow","endTimeIso":null,"matchedActiveEntryId":null,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Bobby","level2Action":"Playing","level3Detail":"Ball pit","reasoning":"Playing with Bobby at ball pit."}
            Input: "Cooking breakfast for myself and Bobby" -> {"intent":"START","activityPhrase":"cooking breakfast for myself and Bobby","startTimeIso":"$localizedNow","endTimeIso":null,"matchedActiveEntryId":null,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Bobby & Self","level2Action":"Cooking","level3Detail":"Breakfast","reasoning":"Cooking breakfast serves both Bobby and Self."}
            Input: "買緊晚餐畀我太太" -> {"intent":"START","activityPhrase":"buying dinner for wife","startTimeIso":"$localizedNow","endTimeIso":null,"matchedActiveEntryId":null,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Wife","level2Action":"Buying","level3Detail":"Dinner","reasoning":"Buying dinner for wife, not cooking."}
            Input: "瞓覺" -> {"intent":"START","activityPhrase":"sleeping","startTimeIso":"$localizedNow","endTimeIso":null,"matchedActiveEntryId":null,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Self","level2Action":"Sleeping","level3Detail":"Sleep","reasoning":"Personal sleep."}
            Input: "做公司d野" -> {"intent":"START","activityPhrase":"company work","startTimeIso":"$localizedNow","endTimeIso":null,"matchedActiveEntryId":null,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Self","level2Action":"Work","level3Detail":"Company tasks","reasoning":"Solo company work belongs under Self -> Work."}
            Input (when ACTIVE SESSIONS has entryId=3 "Bobby -> Playing -> Minecraft"): "Done playing Minecraft" -> {"intent":"END","activityPhrase":"Minecraft","startTimeIso":"$localizedNow","endTimeIso":"$localizedNow","matchedActiveEntryId":3,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Bobby","level2Action":"Playing","level3Detail":"Minecraft","reasoning":"Matches active session entryId=3 for Minecraft."}

            NOW: $localizedNow (Zone: ${zoneId.id}, Locale: ${locale.toLanguageTag()})
            ACTIVE SESSIONS: $activeJson
            EXISTING TREE: $treeJson
            USER INPUT: "$cleaned"

            Reply with ONLY one valid JSON object matching the example schema.
        """.trimIndent()
    }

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
        val prompt = buildClassificationPrompt(cleaned, activeEntries, existingNodes, localizedNow, zoneId, locale)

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
                .getOrDefault(TreeAction.ADD_TO_TREE)
            val mergeLeafId = if (obj.isNull("mergeLeafId")) null else obj.optLong("mergeLeafId").takeIf { it > 0 }

            val rawPeople = when (val pVal = obj.opt("level1People")) {
                is JSONArray -> (0 until pVal.length()).mapNotNull { pVal.optString(it).takeIf { s -> s.isNotBlank() } }.joinToString(" & ")
                is String -> pVal
                else -> ""
            }
            val people = canonicalizePeopleLabel(cleanLabel(rawPeople, fallback = "Self"), fallback = "Self")
            val action = cleanLabel(obj.optString("level2Action", ""), fallback = "Activity")
            val detail = cleanLabel(obj.optString("level3Detail", ""), fallback = cleaned.take(32))

            val interpretation = LlmInterpretation(
                intent = intent,
                activityPhrase = obj.optString("activityPhrase", cleaned).ifBlank { cleaned },
                startEpochMs = startMs,
                endEpochMs = endMs,
                matchedActiveEntryId = matchedActiveId,
                treeAction = treeAction,
                mergeLeafId = mergeLeafId,
                level1People = people,
                level2Action = action,
                level3Detail = detail,
                reasoning = obj.optString("reasoning", ""),
                rawLlmJson = extractJsonObject(rawJson)
            )

            logger.info(
                "LlmEngine",
                "Classified into 3-level Attention Tree",
                mapOf(
                    "intent" to interpretation.intent.name,
                    "path" to "$people -> $action -> $detail",
                    "action" to interpretation.treeAction.name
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
        val allNodes = dao.getAllNodes()
        val nodesById = allNodes.associateBy { it.id }
        val level1Nodes = allNodes.filter { it.parentId == null }
        val normalizedAlias = rawPhrase.trim().lowercase(Locale.ROOT)

        val targetPeople = canonicalizePeopleLabel(interpretation.level1People)

        // 1. Merge into existing Level 3 leaf ONLY if its Level 1 People matches the target People
        if (interpretation.treeAction == TreeAction.MERGE_EXISTING_LEAF && interpretation.mergeLeafId != null) {
            val existingLeaf = nodesById[interpretation.mergeLeafId]
            val existingAction = existingLeaf?.parentId?.let { nodesById[it] }
            val existingPeople = existingAction?.parentId?.let { nodesById[it] }
            val peopleMatches = existingPeople != null &&
                canonicalizePeopleLabel(existingPeople.canonicalName).equals(targetPeople, ignoreCase = true)
            if (existingLeaf != null && existingAction != null && existingPeople != null && peopleMatches) {
                val updatedAliases = (existingLeaf.aliases.split(",").map { it.trim() }.filter { it.isNotBlank() } + normalizedAlias)
                    .distinct()
                    .joinToString(",")
                val updatedLeaf = existingLeaf.copy(aliases = updatedAliases)
                dao.updateNode(updatedLeaf)
                logger.info("TreeStore", "Merged into existing Level 3 node", mapOf("leaf" to updatedLeaf.canonicalName, "alias" to normalizedAlias))
                return CategorizationOutcome(existingPeople, existingAction, updatedLeaf, TreeAction.MERGE_EXISTING_LEAF)
            }
        }

        // 2. Find or create Level 1 (People)
        val peopleNode = level1Nodes.firstOrNull {
            canonicalizePeopleLabel(it.canonicalName).equals(targetPeople, ignoreCase = true)
        } ?: run {
            val color = dynamicPalette[level1Nodes.size % dynamicPalette.size]
            val id = dao.insertNode(
                ActivityNodeEntity(
                    parentId = null,
                    canonicalName = targetPeople,
                    aliases = targetPeople.lowercase(Locale.ROOT),
                    colorHex = color
                )
            )
            ActivityNodeEntity(
                id = id,
                parentId = null,
                canonicalName = targetPeople,
                aliases = targetPeople.lowercase(Locale.ROOT),
                colorHex = color
            )
        }

        // 3. Find or create Level 2 (Action) under Level 1 (People)
        val level2Candidates = allNodes.filter { it.parentId == peopleNode.id }
        val actionNode = level2Candidates.firstOrNull {
            it.canonicalName.equals(interpretation.level2Action, ignoreCase = true)
        } ?: run {
            val id = dao.insertNode(
                ActivityNodeEntity(
                    parentId = peopleNode.id,
                    canonicalName = interpretation.level2Action,
                    aliases = interpretation.level2Action.lowercase(Locale.ROOT),
                    colorHex = peopleNode.colorHex
                )
            )
            ActivityNodeEntity(
                id = id,
                parentId = peopleNode.id,
                canonicalName = interpretation.level2Action,
                aliases = interpretation.level2Action.lowercase(Locale.ROOT),
                colorHex = peopleNode.colorHex
            )
        }

        // 4. Find or create Level 3 (Short Detail) under Level 2 (Action)
        val level3Candidates = allNodes.filter { it.parentId == actionNode.id }
        val existingDetail = level3Candidates.firstOrNull {
            it.canonicalName.equals(interpretation.level3Detail, ignoreCase = true)
        }
        val detailNode = if (existingDetail != null) {
            val updatedAliases = (existingDetail.aliases.split(",").map { it.trim() }.filter { it.isNotBlank() } + normalizedAlias)
                .distinct()
                .joinToString(",")
            val updated = existingDetail.copy(aliases = updatedAliases)
            dao.updateNode(updated)
            updated
        } else {
            val id = dao.insertNode(
                ActivityNodeEntity(
                    parentId = actionNode.id,
                    canonicalName = interpretation.level3Detail,
                    aliases = normalizedAlias,
                    colorHex = peopleNode.colorHex
                )
            )
            ActivityNodeEntity(
                id = id,
                parentId = actionNode.id,
                canonicalName = interpretation.level3Detail,
                aliases = normalizedAlias,
                colorHex = peopleNode.colorHex
            )
        }

        val outcome = CategorizationOutcome(
            peopleNode = peopleNode,
            actionNode = actionNode,
            detailNode = detailNode,
            action = if (existingDetail != null) TreeAction.MERGE_EXISTING_LEAF else TreeAction.ADD_TO_TREE
        )
        logger.info("TreeStore", "Persisted 3-level Attention Tree node", mapOf("path" to outcome.fullPath))
        return outcome
    }

    /**
     * Removes any tree nodes (Level 3 Detail, Level 2 Action, Level 1 People) that are no longer
     * referenced by any TimeEntry (active or completed), keeping all ancestors of referenced nodes.
     */
    suspend fun pruneUnreferencedNodes(): Int {
        val allNodes = dao.getAllNodes()
        if (allNodes.isEmpty()) return 0
        val nodeById = allNodes.associateBy { it.id }
        val referencedLeafIds = dao.getReferencedNodeIds()

        val keepIds = mutableSetOf<Long>()
        referencedLeafIds.forEach { leafId ->
            var currentId: Long? = leafId
            while (currentId != null && keepIds.add(currentId)) {
                currentId = nodeById[currentId]?.parentId
            }
        }

        val orphanIds = allNodes.map { it.id }.filter { it !in keepIds }
        if (orphanIds.isNotEmpty()) {
            dao.deleteNodesByIds(orphanIds)
            logger.info("TreeStore", "Pruned unreferenced tree nodes", mapOf("removedCount" to orphanIds.size))
        }
        return orphanIds.size
    }

    private fun build3LevelTreeJson(nodes: List<ActivityNodeEntity>): JSONArray {
        val level1 = nodes.filter { it.parentId == null }
        val byParent = nodes.filter { it.parentId != null }.groupBy { it.parentId }
        return JSONArray().apply {
            level1.forEach { person ->
                put(JSONObject().apply {
                    put("people", person.canonicalName)
                    if (person.aliases.isNotBlank()) put("aliases", person.aliases)
                    put("actions", JSONArray().apply {
                        byParent[person.id].orEmpty().forEach { action ->
                            put(JSONObject().apply {
                                put("action", action.canonicalName)
                                put("details", JSONArray().apply {
                                    byParent[action.id].orEmpty().forEach { detail ->
                                        put(JSONObject().apply {
                                            put("leafId", detail.id)
                                            put("detail", detail.canonicalName)
                                            put("aliases", detail.aliases)
                                        })
                                    }
                                })
                            })
                        }
                    })
                })
            }
        }
    }

    private fun cleanLabel(raw: String, fallback: String): String {
        val trimmed = raw.trim()
            .removePrefix("General Activity")
            .removePrefix("General")
            .trim(' ', '-', ':', '>')
        return if (trimmed.isBlank() || trimmed.equals("General", true) || trimmed.equals("Other", true)) {
            fallback
        } else {
            trimmed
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
