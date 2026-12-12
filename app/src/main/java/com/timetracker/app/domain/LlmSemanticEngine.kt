package com.timetracker.app.domain

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.AttentionStore
import com.timetracker.app.data.local.PersonDocument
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

/**
 * Structured semantic interpretation for an Attention Activity:
 * - people: List of people served (e.g. ["Self"], ["Bobby"], ["Bobby", "Self"])
 * - actionType: Core meaningful action (e.g. "Cooking", "Playing", "Work", "Sleeping")
 * - details: Short specific detail (e.g. "Breakfast", "Minecraft", "Company tasks")
 */
data class LlmInterpretation(
    val intent: VoiceIntent,
    val activityPhrase: String,
    val startEpochMs: Long,
    val endEpochMs: Long?,
    val matchedActiveActivityId: String?,
    val people: List<String>,
    val actionType: String,
    val details: String,
    val reasoning: String,
    val rawLlmJson: String = "",
    val transcript: String = "",
    val callMetrics: LlmCallResult? = null
) {
    val displayPeopleLabel: String
        get() = formatPeopleLabel(people)

    val displayPath: String
        get() = "$displayPeopleLabel → $actionType → $details"
}

enum class AiEngineMode(val label: String) {
    ON_DEVICE_NANO("On-Device Gemini Nano"),
    CLOUD_FLASH_LITE("Cloud Gemini 3.5 Flash-Lite")
}

interface LlmTransport {
    suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String

    suspend fun generateJsonWithMetrics(mode: AiEngineMode, apiKey: String, prompt: String): LlmCallResult {
        val startTs = System.currentTimeMillis()
        val json = generateJson(mode, apiKey, prompt)
        val endTs = System.currentTimeMillis()
        val estIn = (prompt.length / 4).coerceAtLeast(1)
        val estOut = (json.length / 4).coerceAtLeast(1)
        return LlmCallResult(
            jsonText = json,
            inputTokens = estIn,
            outputTokens = estOut,
            totalTokens = estIn + estOut,
            estimatedCostUsd = LlmPricing.estimateCostUsd(mode, estIn, estOut),
            modelName = mode.name,
            processingStartTs = startTs,
            processingEndTs = endTs
        )
    }
}

class OnDeviceGeminiNanoTransport(
    private val logger: TelemetryLogger = NoOpLogger
) : LlmTransport {
    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String =
        generateJsonWithMetrics(mode, apiKey, prompt).jsonText

    override suspend fun generateJsonWithMetrics(mode: AiEngineMode, apiKey: String, prompt: String): LlmCallResult = withContext(Dispatchers.IO) {
        val startTs = System.currentTimeMillis()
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
            val endTs = System.currentTimeMillis()
            val estIn = (prompt.length / 4).coerceAtLeast(1)
            val estOut = (text.length / 4).coerceAtLeast(1)
            logger.trace("GeminiNano", "On-device inference succeeded", mapOf("chars" to text.length, "ms" to (endTs - startTs)))
            LlmCallResult(
                jsonText = extractJsonObject(text),
                inputTokens = estIn,
                outputTokens = estOut,
                totalTokens = estIn + estOut,
                estimatedCostUsd = 0.0,
                modelName = "gemini-nano",
                processingStartTs = startTs,
                processingEndTs = endTs
            )
        } finally {
            runCatching { model.close() }
        }
    }
}

class GeminiHttpTransport : LlmTransport {
    // Prefer gemini-3.1-flash-lite ($0.25/$1.50 per 1M) first for lowest cost; rotate on HTTP 429/503/404
    private val modelCandidates = listOf(
        "gemini-3.1-flash-lite",
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-3.6-flash",
        "gemini-4-hydrogen"
    )

    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String =
        generateJsonWithMetrics(mode, apiKey, prompt).jsonText

    override suspend fun generateJsonWithMetrics(mode: AiEngineMode, apiKey: String, prompt: String): LlmCallResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw IllegalStateException("Cloud mode selected, but no Gemini API key is set. Tap Settings → App → Get Free API Key.")
        }

        val startTs = System.currentTimeMillis()
        val contentParts = JSONArray().put(JSONObject().put("text", prompt))
        var lastError: Exception? = null
        var sawQuotaError = false

        for (modelId in modelCandidates) {
            try {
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
                    put("contents", JSONArray().put(JSONObject().put("parts", contentParts)))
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
                    val endTs = System.currentTimeMillis()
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
                    val usage = root.optJSONObject("usageMetadata")
                    val promptTokens = usage?.optInt("promptTokenCount", 0)?.takeIf { it > 0 }
                        ?: (prompt.length / 4).coerceAtLeast(1)
                    val candidateTokens = usage?.optInt("candidatesTokenCount", 0) ?: 0
                    val thoughtTokens = usage?.optInt("thoughtsTokenCount", 0) ?: 0
                    val outputTokens = (candidateTokens + thoughtTokens).takeIf { it > 0 }
                        ?: (answerText.length / 4).coerceAtLeast(1)
                    val totalTokens = usage?.optInt("totalTokenCount", 0)?.takeIf { it > 0 }
                        ?: (promptTokens + outputTokens)
                    return@withContext LlmCallResult(
                        jsonText = extractJsonObject(answerText),
                        inputTokens = promptTokens,
                        outputTokens = outputTokens,
                        totalTokens = totalTokens,
                        estimatedCostUsd = LlmPricing.estimateCostUsdForModel(modelId, promptTokens, outputTokens),
                        modelName = modelId,
                        processingStartTs = startTs,
                        processingEndTs = endTs
                    )
                }

                if (code == 429) {
                    sawQuotaError = true
                }
                lastError = IllegalStateException("Gemini ($modelId) HTTP $code: ${body.take(240)}")
                // Roll over to next candidate on quota (429), overloaded (503), or unavailable model (404)
                if (code != 429 && code != 503 && code != 404) {
                    throw lastError
                }
            } catch (ex: java.net.SocketTimeoutException) {
                lastError = ex
            }
        }

        if (sawQuotaError) {
            throw IllegalStateException("Gemini free-tier quota exceeded across cloud models. Resets at midnight PT, or add a billing account in Google AI Studio.")
        }
        throw lastError ?: IllegalStateException("Gemini API request failed.")
    }
}

class HybridLlmTransport(
    private val logger: TelemetryLogger = NoOpLogger,
    private val nanoTransport: LlmTransport = OnDeviceGeminiNanoTransport(logger),
    private val cloudTransport: LlmTransport = GeminiHttpTransport()
) : LlmTransport {
    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String =
        generateJsonWithMetrics(mode, apiKey, prompt).jsonText

    override suspend fun generateJsonWithMetrics(mode: AiEngineMode, apiKey: String, prompt: String): LlmCallResult {
        return when (mode) {
            AiEngineMode.ON_DEVICE_NANO -> nanoTransport.generateJsonWithMetrics(mode, apiKey, prompt)
            AiEngineMode.CLOUD_FLASH_LITE -> {
                try {
                    cloudTransport.generateJsonWithMetrics(mode, apiKey, prompt)
                } catch (cloudEx: Exception) {
                    logger.warn(
                        "LlmTransport",
                        "Cloud Gemini failed; falling back automatically to On-Device Gemini Nano",
                        mapOf("error" to (cloudEx.message ?: "unknown"))
                    )
                    try {
                        nanoTransport.generateJsonWithMetrics(AiEngineMode.ON_DEVICE_NANO, apiKey, prompt)
                    } catch (_: Exception) {
                        throw cloudEx
                    }
                }
            }
        }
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
        val normalized = when (token.lowercase(Locale.ROOT)) {
            "me", "myself", "i" -> "Self"
            else -> token
        }
        val key = normalized.lowercase(Locale.ROOT)
        if (seen.add(key)) {
            result.add(normalized)
        }
    }
    return result
}

internal fun formatPeopleLabel(names: List<String>, fallback: String = "Self"): String {
    val clean = names.flatMap { parsePeopleNames(it) }.distinctBy { it.lowercase(Locale.ROOT) }
    if (clean.isEmpty()) return fallback
    return clean.sortedWith(
        compareBy<String> { it.equals("Self", ignoreCase = true) }
            .thenBy { it.lowercase(Locale.ROOT) }
    ).joinToString(" & ")
}

internal fun canonicalizePeopleLabel(raw: String, fallback: String = "Self"): String =
    formatPeopleLabel(parsePeopleNames(raw), fallback)

/**
 * LLM-powered semantic understanding engine backed by the flat NoSQL JSON store:
 * - `PersonDocument` (`persons.json`)
 * - `AttentionActivityDocument` (`attention_activities.json`)
 */
class LlmSemanticEngine(
    private val store: AttentionStore,
    private val transport: LlmTransport = HybridLlmTransport(),
    private val logger: TelemetryLogger = NoOpLogger
) {
    private val dynamicPalette = listOf(
        0xFFEC4899L, 0xFF3B82F6L, 0xFF10B981L, 0xFFF59E0BL,
        0xFF8B5CF6L, 0xFF06B6D4L, 0xFF6366F1L, 0xFFF97316L
    )

    internal fun buildClassificationPrompt(
        cleaned: String,
        activeActivities: List<AttentionActivityDocument>,
        existingPersons: List<PersonDocument>,
        localizedNow: ZonedDateTime,
        zoneId: ZoneId,
        locale: Locale
    ): String {
        val personById = existingPersons.associateBy { it.id }
        val personsJson = JSONArray().apply {
            existingPersons.forEach { p ->
                put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    if (p.relationshipToUser.isNotBlank()) put("relationshipToUser", p.relationshipToUser)
                    if (p.aliases.isNotEmpty()) put("aliases", JSONArray(p.aliases))
                })
            }
        }
        val activeJson = JSONArray().apply {
            activeActivities.forEach { act ->
                val peopleNames = act.personIds.mapNotNull { personById[it]?.name }
                put(JSONObject().apply {
                    put("id", act.id)
                    put("people", JSONArray(peopleNames))
                    put("actionType", act.actionType)
                    put("details", act.details)
                    put("originalUtterance", act.originalUtterance)
                    put("startedAtIso", Instant.ofEpochMilli(act.startTimestampUtc).atZone(zoneId).toString())
                })
            }
        }

        return """
            Classify Attention Tracker voice input (Cantonese/English/Mandarin/mixed) into ONE JSON object:
            {"intent":"START|END|COMPLETE_RANGE","activityPhrase":"","startTimeIso":"ISO-8601","endTimeIso":null,"matchedActiveActivityId":null,"people":["..."],"actionType":"","details":"","reasoning":"<=6 words"}

            RULES:
            - LANGUAGE: ALWAYS translate and output `actionType`, `details`, `activityPhrase`, and any new `people` names in concise English (NEVER leave non-English/Chinese characters in `actionType` or `details`; raw utterance is stored separately).
            - people: ALL recipients of attention. Reuse KNOWN PERSONS name when name or alias matches.
              * SOLO / IMPLICIT SELF: No other person mentioned ("brushing teeth","去廁所","瞓覺","做公司d野") -> ["Self"].
              * With another person ("Playing Minecraft with Bobby","買緊晚餐畀我太太"): ALWAYS EXCLUDE "Self" -> ["Bobby"],["Wife"].
              * EXPLICIT SELF + OTHERS: Only include "Self" with others when explicitly stated ("for myself and Bobby","畀我同Bobby") -> ["Bobby","Self"].
            - actionType (1-2 words, exact English action, Title Case): NEVER use empty filler verbs ("Doing","Making","Going","Having") or substitute actions (buying!="Cooking", solo sleep="Sleeping"). NEVER use vague labels ("General","Other","Misc").
            - details: Short specific English detail (1-4 words, capitalized, e.g. "Dentist", "School", "Ball pit").
            - intent:
              * END: ONLY when ACTIVE ACTIVITIES is non-empty! Explicit stop ("done","stop","finished","玩完","搞掂","買完") OR Natural completion/outcome signals: arrival ("到咗","arrived","parked","返到屋企") ends Driving/Commuting; "瞓咗喇"/"fell asleep" ends Sleeping/Soothing; "煮好喇"/"食完" ends Cooking/Eating. Match against ACTIVE ACTIVITIES (even with ASR typos like "呢個靚" for Legoland) and set matchedActiveActivityId to the exact "id" and endTimeIso="$localizedNow".
              * COMPLETE_RANGE: both start+end times or explicit completed duration stated.
              * START: default (startTimeIso="$localizedNow", endTimeIso=null). If ACTIVE ACTIVITIES is empty ([]), NEVER output END—Cantonese "啦"/"喇" starting an action ("帶bobby返學啦") is START.

            EXAMPLES:
            "我同Bobby去波波池玩" -> START | ["Bobby"] | Playing | Ball pit
            "帶bobby返學啦" -> START | ["Bobby"] | Driving | School
            "去看牙醫" -> START | ["Self"] | Medical | Dentist
            "Cooking breakfast for myself and Bobby" -> START | ["Bobby","Self"] | Cooking | Breakfast
            "買緊晚餐畀我太太" -> START | ["Wife"] | Buying | Dinner
            "瞓覺" -> START | ["Self"] | Sleeping | Sleep
            "做公司d野" -> START | ["Self"] | Work | Company tasks
            (active id="act-3" Bobby Playing Minecraft) "Done playing Minecraft" -> END | matchedActiveActivityId="act-3" | ["Bobby"] | Playing | Minecraft
            (active id="act-4" Bobby Driving Legoland) "我哋到咗Legoland啦" -> END | matchedActiveActivityId="act-4" | ["Bobby"] | Driving | Legoland

            NOW: $localizedNow (${zoneId.id}, ${locale.toLanguageTag()})
            ACTIVE ACTIVITIES: $activeJson
            KNOWN PERSONS: $personsJson
            INPUT: "$cleaned"
            Output ONLY valid JSON.
        """.trimIndent()
    }

    suspend fun interpretUtterance(
        mode: AiEngineMode = AiEngineMode.ON_DEVICE_NANO,
        apiKey: String,
        transcript: String,
        activeActivities: List<AttentionActivityDocument>,
        existingPersons: List<PersonDocument>,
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
        val prompt = buildClassificationPrompt(cleaned, activeActivities, existingPersons, localizedNow, zoneId, locale)

        return runCatching {
            val callResult = transport.generateJsonWithMetrics(mode, apiKey, prompt)
            val parsed = parseInterpretationJson(callResult.jsonText, fallbackTranscript = cleaned, localizedNow = localizedNow)
                .copy(callMetrics = callResult)

            // Guard: when NO active activities are running, an LLM false-END (e.g. Cantonese "帶bobby返學啦")
            // should start the activity instead of failing with "No active activity in progress to end",
            // unless the user only spoke a bare stop word like "done" or "stop".
            if (activeActivities.isEmpty() && parsed.intent == VoiceIntent.END && !isBareStopUtterance(cleaned)) {
                logger.info("LlmEngine", "Coerced false END to START because no active activities are running", mapOf("raw" to cleaned))
                parsed.copy(
                    intent = VoiceIntent.START,
                    startEpochMs = localizedNow.toInstant().toEpochMilli(),
                    endEpochMs = null,
                    matchedActiveActivityId = null
                )
            } else {
                parsed
            }
        }.onFailure { ex ->
            logger.error("LlmEngine", "LLM semantic interpretation failed", ex, mapOf("raw" to cleaned))
        }
    }

    private fun isBareStopUtterance(raw: String): Boolean {
        val norm = raw.trim().lowercase(Locale.ROOT).trimEnd('.', '!', '?', '。', '！', '啦', '喇')
        return norm in setOf("done", "stop", "finished", "end", "complete", "completed", "完", "完咗", "搞掂", "結束", "完成")
    }

    private fun parseInterpretationJson(
        rawJson: String,
        fallbackTranscript: String,
        localizedNow: ZonedDateTime
    ): LlmInterpretation {
        val extracted = extractJsonObject(rawJson)
        val obj = JSONObject(extracted)

        val intent = runCatching { VoiceIntent.valueOf(obj.getString("intent").uppercase(Locale.ROOT)) }
            .getOrDefault(VoiceIntent.START)

        val nowMs = localizedNow.toInstant().toEpochMilli()
        var startMs = parseIsoOrDefault(obj.optString("startTimeIso", ""), nowMs)
        val endIso = if (obj.isNull("endTimeIso")) "" else obj.optString("endTimeIso", "")
        var endMs = if (endIso.isNotBlank()) parseIsoOrDefault(endIso, nowMs) else null

        // Guard against midnight-wrap future dates (e.g., at 2:05 AM logging "11:30 PM - 2:00 AM"
        // where the LLM accidentally picks today 11:30 PM instead of yesterday 11:30 PM).
        val tenMinMs = 10 * 60_000L
        val oneDayMs = 24 * 60 * 60_000L
        if (startMs > nowMs + tenMinMs && (startMs - oneDayMs) <= nowMs + tenMinMs) {
            startMs -= oneDayMs
            if (endMs != null && endMs > nowMs + tenMinMs) {
                endMs -= oneDayMs
            }
        }
        if (endMs != null && endMs < startMs && (endMs + oneDayMs) <= nowMs + tenMinMs) {
            endMs += oneDayMs
        }

        val matchedActiveId = when {
            !obj.isNull("matchedActiveActivityId") -> obj.optString("matchedActiveActivityId").takeIf { it.isNotBlank() && it != "null" }
            !obj.isNull("matchedActiveEntryId") -> obj.optString("matchedActiveEntryId").takeIf { it.isNotBlank() && it != "null" }
            else -> null
        }

        val parsedPeople = extractPeopleList(obj)
        val transcript = obj.optString("transcript", "").trim().ifBlank {
            fallbackTranscript.ifBlank { obj.optString("activityPhrase", "").trim() }
        }
        val actionType = cleanLabel(
            obj.optString("actionType").ifBlank { obj.optString("level2Action", "") },
            fallback = "Activity"
        )
        val details = cleanLabel(
            obj.optString("details").ifBlank { obj.optString("level3Detail", "") },
            fallback = transcript.take(32).ifBlank { "Activity" }
        )

        val interpretation = LlmInterpretation(
            intent = intent,
            activityPhrase = obj.optString("activityPhrase", transcript).ifBlank { transcript },
            startEpochMs = startMs,
            endEpochMs = endMs,
            matchedActiveActivityId = matchedActiveId,
            people = parsedPeople,
            actionType = actionType,
            details = details,
            reasoning = obj.optString("reasoning", ""),
            rawLlmJson = extracted,
            transcript = transcript
        )

        logger.info(
            "LlmEngine",
            "Classified attention activity",
            mapOf(
                "intent" to interpretation.intent.name,
                "people" to interpretation.people.joinToString(", "),
                "actionType" to actionType,
                "details" to details
            )
        )
        return interpretation
    }

    /**
     * Local offline fallback when Cloud/Nano AI fails (e.g. user locks screen immediately
     * after speaking "瞓覺" / "sleep", or network drops). Guarantees the user's entry is
     * never silently lost.
     */
    fun buildOfflineFallbackStart(
        rawTranscript: String,
        existingPersons: List<PersonDocument>,
        capturedAtMs: Long
    ): LlmInterpretation {
        val cleaned = rawTranscript.trim()
        val lower = cleaned.lowercase(Locale.ROOT)
        val matchedPeople = existingPersons
            .filter { p ->
                !p.relationshipToUser.equals("Self", ignoreCase = true) && (
                    lower.contains(p.name.lowercase(Locale.ROOT)) ||
                        p.aliases.any { alias -> alias.length >= 2 && lower.contains(alias.lowercase(Locale.ROOT)) }
                    )
            }
            .map { it.name }
            .ifEmpty { listOf("Self") }

        val (actionType, details) = when {
            listOf("牙醫", "dentist", "dental").any { lower.contains(it) } -> "Medical" to "Dentist"
            listOf("醫生", "診所", "醫院", "doctor", "clinic", "hospital").any { lower.contains(it) } -> "Medical" to "Doctor visit"
            listOf("返學", "放學", "school").any { lower.contains(it) } -> "Driving" to "School"
            listOf("刷牙", "擦牙", "brush", "teeth").any { lower.contains(it) } -> "Brushing" to "Teeth"
            listOf("沖涼", "洗澡", "shower", "bath").any { lower.contains(it) } -> "Showering" to "Shower"
            listOf("瞓", "睡", "sleep", "nap", "bed").any { lower.contains(it) } -> "Sleeping" to "Sleep"
            listOf("奶", "feed", "milk", "餵").any { lower.contains(it) } -> "Feeding" to "Milk"
            listOf("煮", "cook", "整飯").any { lower.contains(it) } -> "Cooking" to "Meal"
            listOf("早餐", "breakfast").any { lower.contains(it) } -> "Eating" to "Breakfast"
            listOf("午餐", "lunch").any { lower.contains(it) } -> "Eating" to "Lunch"
            listOf("晚餐", "dinner").any { lower.contains(it) } -> "Eating" to "Dinner"
            listOf("食", "eat").any { lower.contains(it) } -> "Eating" to "Meal"
            listOf("玩", "play", "lego", "minecraft").any { lower.contains(it) } -> "Playing" to "Playtime"
            listOf("廁所", "屙", "restroom", "toilet").any { lower.contains(it) } -> "Restroom" to "Restroom"
            listOf("揸車", "開車", "drive", "driving").any { lower.contains(it) } -> "Driving" to "Drive"
            listOf("工", "work", "meeting", "code", "coding").any { lower.contains(it) } -> "Work" to "Work tasks"
            else -> "Activity" to cleaned.take(28).ifBlank { "Activity" }
        }

        return LlmInterpretation(
            intent = VoiceIntent.START,
            activityPhrase = cleaned,
            startEpochMs = capturedAtMs,
            endEpochMs = null,
            matchedActiveActivityId = null,
            people = matchedPeople,
            actionType = actionType,
            details = details,
            reasoning = "Saved locally via offline fallback because AI was unreachable.",
            rawLlmJson = "{}",
            transcript = cleaned
        )
    }

    /**
     * Resolves a list of person names (or learned aliases) to PersonDocuments in `persons.json`,
     * creating new PersonDocuments for any previously unseen person.
     */
    suspend fun resolveOrCreatePersons(personNames: List<String>): List<PersonDocument> {
        val normalizedNames = personNames
            .flatMap { parsePeopleNames(it) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .ifEmpty { listOf("Self") }

        val existing = store.getPersons().toMutableList()
        val resolved = mutableListOf<PersonDocument>()

        for (rawName in normalizedNames) {
            val isSelfRef = rawName.equals("Self", ignoreCase = true)
            // Pass 1: exact Self relationship or exact person name ALWAYS wins over aliases
            val exactMatch = existing.firstOrNull { person ->
                (isSelfRef && person.relationshipToUser.equals("Self", ignoreCase = true)) ||
                    person.name.equals(rawName, ignoreCase = true)
            }
            // Pass 2: fallback to learned phonetic alias only when no person has that exact name
            val match = exactMatch ?: existing.firstOrNull { person ->
                person.aliases.any { it.equals(rawName, ignoreCase = true) }
            }
            if (match != null) {
                if (resolved.none { it.id == match.id }) resolved.add(match)
            } else {
                val usedColors = existing.map { it.colorHex }.toSet()
                val nextColor = dynamicPalette.firstOrNull { it !in usedColors }
                    ?: dynamicPalette[existing.size % dynamicPalette.size]
                val created = PersonDocument(
                    name = rawName,
                    relationshipToUser = inferRelationship(rawName),
                    profilePic = null,
                    aliases = emptyList(),
                    colorHex = nextColor
                )
                store.upsertPerson(created)
                existing.add(created)
                resolved.add(created)
                logger.info("PersonStore", "Created person document", mapOf("id" to created.id, "name" to created.name))
            }
        }
        return resolved
    }

    /**
     * Auto-heals any polluted aliases where another real person's name (e.g. "chloe") was
     * accidentally added to someone else's aliases (e.g. Bobby) during an earlier reassignment.
     */
    suspend fun sanitizeConflictingPersonAliases(): Int {
        val allPersons = store.getPersons()
        if (allPersons.size < 2) return 0
        val allLowerNames = allPersons.map { it.name.trim().lowercase(Locale.ROOT) }.filter { it.isNotBlank() }.toSet()
        var cleanedCount = 0
        for (person in allPersons) {
            val selfLower = person.name.trim().lowercase(Locale.ROOT)
            val filtered = person.aliases.filterNot { alias ->
                val a = alias.trim().lowercase(Locale.ROOT)
                a in allLowerNames && a != selfLower
            }
            if (filtered.size != person.aliases.size) {
                store.upsertPerson(person.copy(aliases = filtered))
                cleanedCount += (person.aliases.size - filtered.size)
            }
        }
        if (cleanedCount > 0) {
            logger.info("PersonStore", "Removed conflicting person-name aliases", mapOf("removedAliases" to cleanedCount))
        }
        return cleanedCount
    }

    /**
     * Removes any PersonDocument in `persons.json` that is no longer referenced by any
     * AttentionActivityDocument (active or completed), while always preserving the user's own Self profile.
     */
    suspend fun pruneUnreferencedPersons(): Int {
        val allPersons = store.getPersons()
        if (allPersons.isEmpty()) return 0
        val referencedIds = store.getActivities().flatMap { it.personIds }.toSet()
        val orphanIds = allPersons
            .filter { !it.relationshipToUser.equals("Self", ignoreCase = true) && it.id !in referencedIds }
            .map { it.id }
            .toSet()
        if (orphanIds.isNotEmpty()) {
            store.deletePersonsByIds(orphanIds)
            logger.info("PersonStore", "Pruned unreferenced persons", mapOf("removedCount" to orphanIds.size))
        }
        return orphanIds.size
    }

    private fun extractPeopleList(obj: JSONObject): List<String> {
        val rawField = obj.opt("people") ?: obj.opt("level1People")
        val names = when (rawField) {
            is JSONArray -> (0 until rawField.length())
                .mapNotNull { rawField.optString(it).takeIf { s -> s.isNotBlank() } }
                .flatMap { parsePeopleNames(it) }
            is String -> parsePeopleNames(rawField)
            else -> emptyList()
        }
        val cleaned = names
            .map { cleanLabel(it, fallback = "") }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
        return if (cleaned.isEmpty()) listOf("Self") else cleaned
    }

    private fun inferRelationship(name: String): String = when (name.lowercase(Locale.ROOT)) {
        "self" -> "Self"
        "wife", "husband", "spouse" -> "Spouse"
        "son", "daughter", "baby", "child" -> "Child"
        "mom", "mother", "dad", "father", "parent" -> "Parent"
        "family" -> "Family"
        "friends", "friend" -> "Friend"
        else -> ""
    }

    private fun cleanLabel(raw: String, fallback: String): String {
        val trimmed = raw.trim()
        val forbidden = setOf("general", "general activity", "other", "misc", "unknown", "")
        val resolved = if (trimmed.lowercase(Locale.ROOT) in forbidden) fallback else trimmed
        return if (resolved.isNotEmpty() && resolved[0] in 'a'..'z') {
            resolved[0].uppercaseChar() + resolved.substring(1)
        } else {
            resolved
        }
    }

    private fun parseIsoOrDefault(iso: String, fallbackMs: Long): Long {
        if (iso.isBlank()) return fallbackMs
        return runCatching { ZonedDateTime.parse(iso).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(iso).toEpochMilli() }
            .getOrDefault(fallbackMs)
    }
}
