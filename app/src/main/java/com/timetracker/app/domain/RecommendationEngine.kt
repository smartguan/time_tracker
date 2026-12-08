package com.timetracker.app.domain

import com.timetracker.app.data.local.AttentionActivityDocument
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

data class FactualSnapshot(
    val totalMinutes: Long,
    val sessionCount: Int,
    val fragmentedSessionsCount: Int,   // < 15 min
    val longUnbrokenSessionsCount: Int, // > 90 min
    val lateNightSessionsCount: Int,    // >= 22:00 or < 05:00
    val topCategoryName: String,
    val topCategoryPercent: Int,
    val activeDaysCount: Int,
    val healthMinutes: Long,
    val topCategoryMinutes: Long = 0L,
    val topCategoryIsSelf: Boolean = false,
    val userSelfName: String = "Self"
)

data class RecommendationItem(
    val title: String,
    val severity: String, // "HIGH", "MEDIUM", "INFO"
    val factualEvidence: String,
    val actionableIdea: String,
    val researchCitation: String,
    val source: String = "Evidence Engine"
)

/**
 * Generates time-optimization recommendations strictly grounded in the user's factual logged data,
 * paired with peer-reviewed research findings (and optional Gemini LLM synthesis when configured).
 */
class RecommendationEngine(
    private val logger: TelemetryLogger = NoOpLogger
) {
    fun buildFactualSnapshot(
        activities: List<AttentionActivityDocument>,
        persons: List<PersonDocument>,
        zoneId: ZoneId
    ): FactualSnapshot {
        val analytics = TimeWindowAnalytics.analyze(activities, persons, TimeWindowPreset.CUSTOM, zoneId)
        val fragmented = activities.count { it.durationMinutes in 1..14 }
        val longUnbroken = activities.count { it.durationMinutes > 90 }
        val lateNight = activities.count {
            val h = Instant.ofEpochMilli(it.startTimestampUtc).atZone(zoneId).hour
            h >= 22 || h < 5
        }
        val activeDays = activities.map {
            Instant.ofEpochMilli(it.startTimestampUtc).atZone(zoneId).toLocalDate()
        }.distinct().size

        val selfPerson = persons.firstOrNull { it.relationshipToUser.equals("Self", ignoreCase = true) }
        val userSelfName = selfPerson?.name?.ifBlank { "Self" } ?: "Self"

        val topBranch = analytics.treeBranches.firstOrNull()
        val topTrackedPct = if (analytics.totalAttentionMinutes > 0 && topBranch != null) {
            ((topBranch.totalMinutes.toFloat() / analytics.totalAttentionMinutes.toFloat()) * 100f)
                .toInt()
                .coerceIn(0, 100)
        } else 0
        val topIsSelf = topBranch != null && (
            topBranch.name.equals(userSelfName, ignoreCase = true) ||
                topBranch.name.equals("Self", ignoreCase = true)
            )
        val healthMinutes = activities
            .filter {
                it.actionType.contains("Exercise", ignoreCase = true) ||
                    it.actionType.contains("Workout", ignoreCase = true) ||
                    it.actionType.contains("Walk", ignoreCase = true) ||
                    it.actionType.contains("Run", ignoreCase = true)
            }
            .sumOf { it.durationMinutes }

        return FactualSnapshot(
            totalMinutes = analytics.totalMinutes,
            sessionCount = analytics.sessionCount,
            fragmentedSessionsCount = fragmented,
            longUnbrokenSessionsCount = longUnbroken,
            lateNightSessionsCount = lateNight,
            topCategoryName = topBranch?.name ?: "None",
            topCategoryPercent = topTrackedPct,
            activeDaysCount = activeDays,
            healthMinutes = healthMinutes,
            topCategoryMinutes = topBranch?.totalMinutes ?: 0L,
            topCategoryIsSelf = topIsSelf,
            userSelfName = userSelfName
        )
    }

    fun generateOnDeviceRecommendations(snapshot: FactualSnapshot): List<RecommendationItem> {
        if (snapshot.sessionCount == 0) {
            return listOf(
                RecommendationItem(
                    title = "Not Enough Factual Data Yet",
                    severity = "INFO",
                    factualEvidence = "0 activities logged in the selected time window.",
                    actionableIdea = "Record at least 3–5 activities by voice so the engine can analyze your actual patterns.",
                    researchCitation = "Self-monitoring research (Harkin et al., 2016, Psychological Bulletin) shows consistent logging is the strongest precursor to behavioral optimization."
                )
            )
        }

        val items = mutableListOf<RecommendationItem>()

        // 1. Context switching / fragmentation check
        val fragRatio = snapshot.fragmentedSessionsCount.toFloat() / snapshot.sessionCount.toFloat()
        if (snapshot.fragmentedSessionsCount >= 3 && fragRatio >= 0.35f) {
            items += RecommendationItem(
                title = "High Task Fragmentation Detected",
                severity = "HIGH",
                factualEvidence = "${snapshot.fragmentedSessionsCount} of your ${snapshot.sessionCount} sessions (${(fragRatio * 100).toInt()}%) lasted under 15 minutes.",
                actionableIdea = "Batch short recurring tasks (e.g., emails, quick chores) into a single 30-minute block to cut switching overhead.",
                researchCitation = "Gloria Mark et al. (UC Irvine, CHI 2008) found it takes an average of 23 minutes 15 seconds to fully regain deep focus after an interruption or context switch."
            )
        }

        // 2. Ultradian rhythm / unbroken block fatigue
        if (snapshot.longUnbrokenSessionsCount >= 1) {
            items += RecommendationItem(
                title = "Long Unbroken Blocks Without Recovery",
                severity = "MEDIUM",
                factualEvidence = "You logged ${snapshot.longUnbrokenSessionsCount} session(s) longer than 90 continuous minutes.",
                actionableIdea = "Insert a 10–15 minute low-stimulation break every 90 minutes to sustain cognitive output.",
                researchCitation = "Nathaniel Kleitman's Basic Rest-Activity Cycle (BRAC) & Ericsson et al. (1993, Psychological Review) show peak sustained performance aligns with ~90-minute ultradian cycles."
            )
        }

        // 3. Circadian / late-night load
        if (snapshot.lateNightSessionsCount >= 1) {
            items += RecommendationItem(
                title = "Late-Night Activity May Impact Sleep Debt",
                severity = "HIGH",
                factualEvidence = "You recorded ${snapshot.lateNightSessionsCount} activity session(s) between 10:00 PM and 5:00 AM.",
                actionableIdea = "Shift non-urgent evening tasks earlier by 45–60 minutes, or pre-stage nighttime caregiving supplies to shorten wake windows.",
                researchCitation = "American Academy of Sleep Medicine (AASM) & Walker (2017) link fragmented late-night wake periods to impaired next-day executive function and elevated cortisol."
            )
        }

        // 4. Attention concentration / balance (Self-aware!)
        if (snapshot.topCategoryPercent >= 70 && snapshot.totalMinutes >= 120) {
            if (snapshot.topCategoryIsSelf) {
                items += RecommendationItem(
                    title = "Most Attention Spent on Solo Activities",
                    severity = "INFO",
                    factualEvidence = "Personal/solo activities (${snapshot.userSelfName}) account for ${snapshot.topCategoryPercent}% (${TimeWindowAnalytics.formatDuration(snapshot.topCategoryMinutes)}) of your Attention Given.",
                    actionableIdea = "If you're aiming for more relational presence, consider blocking a dedicated 20–30 minute distraction-free window with family or loved ones.",
                    researchCitation = "Harvard Study of Adult Development (Waldinger & Schulz, 2023) finds consistent, intentional time with close relationships is the strongest predictor of long-term well-being."
                )
            } else {
                items += RecommendationItem(
                    title = "Heavy Attention Concentration on \"${snapshot.topCategoryName}\"",
                    severity = "MEDIUM",
                    factualEvidence = "\"${snapshot.topCategoryName}\" accounts for ${snapshot.topCategoryPercent}% (${TimeWindowAnalytics.formatDuration(snapshot.topCategoryMinutes)}) of your Attention Given.",
                    actionableIdea = "Schedule at least one protected 20-minute personal recharge window for yourself (${snapshot.userSelfName}) each day.",
                    researchCitation = "Sonnentag & Fritz (2015, Journal of Organizational Behavior) show psychological detachment outside dominant demands significantly reduces emotional exhaustion."
                )
            }
        }

        // 5. Physical movement baseline (WHO)
        if (snapshot.activeDaysCount >= 3 && snapshot.healthMinutes < 60) {
            items += RecommendationItem(
                title = "Low Logged Physical Movement",
                severity = "INFO",
                factualEvidence = "Across ${snapshot.activeDaysCount} tracked day(s), only ${TimeWindowAnalytics.formatDuration(snapshot.healthMinutes)} was logged under exercise or walking.",
                actionableIdea = "Add a 20-minute brisk walk or light mobility session to boost energy across your day.",
                researchCitation = "World Health Organization (WHO 2020 Guidelines) recommends 150+ minutes of moderate physical activity per week for cardiovascular and cognitive health."
            )
        }

        if (items.isEmpty()) {
            items += RecommendationItem(
                title = "Balanced Attention Distribution",
                severity = "INFO",
                factualEvidence = "Logged ${TimeWindowAnalytics.formatDuration(snapshot.totalMinutes)} of clock time across ${snapshot.sessionCount} sessions with low fragmentation (${snapshot.fragmentedSessionsCount} short blocks) and no late-night overload.",
                actionableIdea = "Keep maintaining structured session lengths and review your weekly attention breakdown every Sunday.",
                researchCitation = "Gollwitzer (1999, American Psychologist) demonstrates that periodic review of implementation intentions improves long-term time adherence."
            )
        }

        logger.trace("Recommender", "Generated on-device recommendations", mapOf("count" to items.size))
        return items
    }

    /**
     * Optional Gemini API research synthesis strictly constrained to the user's factual snapshot
     * and People profiles (including who is Self and each person's relationship to the user).
     */
    suspend fun fetchGeminiResearchRecommendations(
        apiKey: String,
        snapshot: FactualSnapshot,
        analytics: WindowAnalytics,
        persons: List<PersonDocument> = emptyList(),
        activities: List<AttentionActivityDocument> = emptyList(),
        goalEvaluations: List<GoalEvaluation> = emptyList(),
        windowLabel: String = "",
        zoneId: ZoneId = ZoneId.systemDefault(),
        onMetricRecorded: (suspend (com.timetracker.app.data.local.RecommendationMetricDocument) -> Unit)? = null
    ): Result<List<RecommendationItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val processingStartTs = System.currentTimeMillis()
            val personById = persons.associateBy { it.id }
            val personByName = persons.associateBy { it.name.lowercase() }
            val includedLowerNames = mutableSetOf<String>()
            val timeFmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
            val sortedActivities = activities.sortedBy { it.startTimestampUtc }.takeLast(200)

            val factsJson = JSONObject().apply {
                if (windowLabel.isNotBlank()) put("timeWindow", windowLabel)
                put("userSelfName", snapshot.userSelfName)
                put("clockTimeMinutes", analytics.totalMinutes)
                put("attentionGivenMinutes", analytics.totalAttentionMinutes)
                put("attentionMultiplier", String.format(java.util.Locale.US, "%.2f", analytics.attentionMultiplier).toDouble())
                put("sessionCount", snapshot.sessionCount)
                put("fragmentedSessionsUnder15m", snapshot.fragmentedSessionsCount)
                put("longSessionsOver90m", snapshot.longUnbrokenSessionsCount)
                put("lateNightSessions", snapshot.lateNightSessionsCount)
                put("activeDays", snapshot.activeDaysCount)
                put("peopleContext", JSONArray().apply {
                    analytics.treeBranches.forEach { branch ->
                        val lower = branch.name.lowercase()
                        includedLowerNames += lower
                        val profile = personByName[lower]
                        val isSelf = profile?.relationshipToUser.equals("Self", ignoreCase = true) ||
                            branch.name.equals(snapshot.userSelfName, ignoreCase = true)
                        put(JSONObject().apply {
                            put("name", branch.name)
                            put("relationshipToUser", profile?.relationshipToUser?.ifBlank { if (isSelf) "Self" else "Unknown" } ?: if (isSelf) "Self" else "Unknown")
                            put("isUserSelf", isSelf)
                            put("attentionGivenMinutes", branch.totalMinutes)
                            put("actions", JSONArray().apply {
                                branch.actions.forEach { act ->
                                    put(JSONObject().apply {
                                        put("action", act.actionName)
                                        put("minutes", act.totalMinutes)
                                    })
                                }
                            })
                        })
                    }
                    // Also include any other configured People profiles with 0m in this window
                    persons.forEach { profile ->
                        val lower = profile.name.lowercase()
                        if (lower !in includedLowerNames) {
                            val isSelf = profile.relationshipToUser.equals("Self", ignoreCase = true)
                            put(JSONObject().apply {
                                put("name", profile.name)
                                put("relationshipToUser", profile.relationshipToUser.ifBlank { if (isSelf) "Self" else "Unknown" })
                                put("isUserSelf", isSelf)
                                put("attentionGivenMinutes", 0L)
                                put("actions", JSONArray())
                            })
                        }
                    }
                })
                if (goalEvaluations.isNotEmpty()) {
                    put("attentionGoals", JSONArray().apply {
                        goalEvaluations.forEach { eval ->
                            put(JSONObject().apply {
                                put("title", eval.displayTitle)
                                put("cadence", eval.goal.goalCadence.name)
                                put("direction", eval.goal.goalDirection.name)
                                put("targetMinutes", eval.targetMinutes)
                                put("currentMinutes", eval.currentMinutes)
                                put("status", eval.status.name)
                                put("streak", "${eval.streakCount}${eval.streakUnit}")
                                put("person", eval.person?.name ?: "Anyone")
                                if (eval.goal.actionFilter.isNotBlank()) {
                                    put("actionFilter", eval.goal.actionFilter)
                                }
                            })
                        }
                    })
                }
                put("activities", JSONArray().apply {
                    sortedActivities.forEach { act ->
                        val startZdt = Instant.ofEpochMilli(act.startTimestampUtc).atZone(zoneId)
                        val endZdt = act.endTimestampUtc?.let { Instant.ofEpochMilli(it).atZone(zoneId) }
                        val actPeople = act.personIds.mapNotNull { personById[it]?.name }.ifEmpty { listOf(snapshot.userSelfName) }
                        put(JSONObject().apply {
                            put("date", startZdt.toLocalDate().toString())
                            put("startTime", startZdt.format(timeFmt))
                            put("endTime", endZdt?.format(timeFmt) ?: "")
                            put("durationMinutes", act.durationMinutes)
                            put("people", JSONArray(actPeople))
                            put("actionType", act.actionType)
                            put("details", act.details)
                        })
                    }
                })
            }

            val prompt = """
                You are a strictly evidence-based attention & time optimization coach.
                RULES:
                1. Base EVERY insight strictly on the factual JSON below (including the chronological `activities` list in `timeWindow`). Do NOT invent activities or numbers.
                2. IMPORTANT IDENTITY CONTEXT: The person in `peopleContext` with `"isUserSelf": true` (name: "${snapshot.userSelfName}") IS the user themselves (representing their solo/personal activities like work, sleep, rest, self-care). NEVER treat "${snapshot.userSelfName}" as a separate third person, and use each other person's `relationshipToUser` accurately (e.g., Son, Spouse).
                3. Analyze patterns across the individual `activities` (timing, transitions, routines, caregiving vs solo balance, late-night habits) as well as the two metrics: `clockTimeMinutes` (absolute wall-clock time) and `attentionGivenMinutes` (scaled attention across all participating people).
                4. If `attentionGoals` is present, explicitly evaluate the user's goal progress & streaks—celebrating active streaks and giving concrete schedule adjustments for any goals falling behind (`IN_PROGRESS`) or exceeding limits (`OVER_LIMIT`).
                5. Pair each recommendation with a real, legitimate peer-reviewed study or recognized medical/scientific guideline.
                6. Return ONLY a JSON array of 2-3 objects with exact keys:
                   "title", "severity" ("HIGH"|"MEDIUM"|"INFO"), "factualEvidence", "actionableIdea", "researchCitation".

                USER FACTUAL DATA:
                $factsJson
            """.trimIndent()

            val modelCandidates = listOf(
                "gemini-3.1-flash-lite",
                "gemini-3.5-flash-lite",
                "gemini-3.8-flash",
                "gemini-3.6-flash",
                "gemini-4-hydrogen"
            )
            var usedModelId = modelCandidates.first()
            var body = ""
            var lastError: Exception? = null
            var sawQuota = false

            for (candidate in modelCandidates) {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$candidate:generateContent")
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
                        put("temperature", 0.2)
                    })
                }.toString()

                conn.outputStream.use { it.write(requestBody.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val respBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code in 200..299) {
                    usedModelId = candidate
                    body = respBody
                    break
                }
                if (code == 429) sawQuota = true
                lastError = IllegalStateException("Gemini ($candidate) HTTP $code: ${respBody.take(240)}")
                if (code != 429 && code != 503 && code != 404) {
                    throw lastError
                }
            }

            if (body.isBlank()) {
                if (sawQuota) {
                    throw IllegalStateException("Gemini free-tier daily quota reached across models. Resets at midnight PT, or add a billing account in Google AI Studio.")
                }
                throw lastError ?: IllegalStateException("Gemini Research AI request failed.")
            }

            val modelId = usedModelId

            val processingEndTs = System.currentTimeMillis()
            val root = JSONObject(body)
            val parts = root.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
            var rawText = ""
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (!part.optBoolean("thought", false) && part.has("text")) {
                    rawText = part.getString("text")
                }
            }
            val text = rawText
                .trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()

            val usage = root.optJSONObject("usageMetadata")
            val promptTokens = usage?.optInt("promptTokenCount", 0)?.takeIf { it > 0 }
                ?: (prompt.length / 4).coerceAtLeast(1)
            val candidateTokens = usage?.optInt("candidatesTokenCount", 0) ?: 0
            val thoughtTokens = usage?.optInt("thoughtsTokenCount", 0) ?: 0
            val outputTokens = (candidateTokens + thoughtTokens).takeIf { it > 0 }
                ?: (text.length / 4).coerceAtLeast(1)
            val totalTokens = usage?.optInt("totalTokenCount", 0)?.takeIf { it > 0 }
                ?: (promptTokens + outputTokens)
            val estCost = LlmPricing.estimateCostUsdForModel(modelId, promptTokens, outputTokens)

            onMetricRecorded?.invoke(
                com.timetracker.app.data.local.RecommendationMetricDocument(
                    createdAtUtc = processingEndTs,
                    engineMode = AiEngineMode.CLOUD_FLASH_LITE.name,
                    modelName = modelId,
                    llmInputTokens = promptTokens,
                    llmOutputTokens = outputTokens,
                    llmTokenCount = totalTokens,
                    estimatedCostUsd = estCost,
                    processingStartTs = processingStartTs,
                    processingEndTs = processingEndTs
                )
            )

            val array = JSONArray(text)
            val results = mutableListOf<RecommendationItem>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                results += RecommendationItem(
                    title = obj.getString("title"),
                    severity = obj.optString("severity", "INFO"),
                    factualEvidence = obj.getString("factualEvidence"),
                    actionableIdea = obj.getString("actionableIdea"),
                    researchCitation = obj.getString("researchCitation"),
                    source = "Gemini Research AI"
                )
            }
            logger.info("Recommender", "Fetched Gemini AI recommendations", mapOf("count" to results.size, "tokens" to totalTokens))
            results
        }.onFailure { ex ->
            logger.error("Recommender", "Gemini AI recommendation call failed", ex)
        }
    }
}
