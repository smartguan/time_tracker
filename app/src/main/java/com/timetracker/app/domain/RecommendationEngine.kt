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
    val healthMinutes: Long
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

        val trackedSlices = analytics.categorySlices.filter { it.rootNodeId != TimeWindowAnalytics.UNTRACKED_NODE_ID }
        val topSlice = trackedSlices.firstOrNull()
        val topTrackedPct = if (analytics.totalMinutes > 0 && topSlice != null) {
            ((topSlice.totalMinutes.toFloat() / analytics.totalMinutes.toFloat()) * 100f).toInt()
        } else 0
        val healthMinutes = trackedSlices
            .filter { it.name.contains("Health", ignoreCase = true) || it.name.contains("Fitness", ignoreCase = true) }
            .sumOf { it.totalMinutes }

        return FactualSnapshot(
            totalMinutes = analytics.totalMinutes,
            sessionCount = analytics.sessionCount,
            fragmentedSessionsCount = fragmented,
            longUnbrokenSessionsCount = longUnbroken,
            lateNightSessionsCount = lateNight,
            topCategoryName = topSlice?.name ?: "None",
            topCategoryPercent = topTrackedPct,
            activeDaysCount = activeDays,
            healthMinutes = healthMinutes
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

        // 4. Category concentration / burnout balance
        if (snapshot.topCategoryPercent >= 70 && snapshot.totalMinutes >= 120) {
            items += RecommendationItem(
                title = "Heavy Concentration in \"${snapshot.topCategoryName}\"",
                severity = "MEDIUM",
                factualEvidence = "\"${snapshot.topCategoryName}\" accounts for ${snapshot.topCategoryPercent}% (${TimeWindowAnalytics.formatDuration(snapshot.totalMinutes * snapshot.topCategoryPercent / 100)}) of your tracked time.",
                actionableIdea = "Schedule at least one protected 20-minute recharge or movement window outside \"${snapshot.topCategoryName}\" each day.",
                researchCitation = "Sonnentag & Fritz (2015, Journal of Organizational Behavior) show psychological detachment outside dominant demands significantly reduces emotional exhaustion."
            )
        }

        // 5. Physical movement baseline (WHO)
        if (snapshot.activeDaysCount >= 3 && snapshot.healthMinutes < 60) {
            items += RecommendationItem(
                title = "Low Logged Physical Movement",
                severity = "INFO",
                factualEvidence = "Across ${snapshot.activeDaysCount} tracked day(s), only ${TimeWindowAnalytics.formatDuration(snapshot.healthMinutes)} was logged under Health & Fitness.",
                actionableIdea = "Add a 20-minute brisk walk or light mobility session to boost energy across your other categories.",
                researchCitation = "World Health Organization (WHO 2020 Guidelines) recommends 150+ minutes of moderate physical activity per week for cardiovascular and cognitive health."
            )
        }

        if (items.isEmpty()) {
            items += RecommendationItem(
                title = "Balanced Time Distribution",
                severity = "INFO",
                factualEvidence = "Logged ${TimeWindowAnalytics.formatDuration(snapshot.totalMinutes)} across ${snapshot.sessionCount} sessions with low fragmentation (${snapshot.fragmentedSessionsCount} short blocks) and no late-night overload.",
                actionableIdea = "Keep maintaining structured session lengths and review your weekly tree breakdown every Sunday.",
                researchCitation = "Gollwitzer (1999, American Psychologist) demonstrates that periodic review of implementation intentions improves long-term time adherence."
            )
        }

        logger.trace("Recommender", "Generated on-device recommendations", mapOf("count" to items.size))
        return items
    }

    /**
     * Optional Gemini API research synthesis strictly constrained to the user's factual snapshot.
     */
    suspend fun fetchGeminiResearchRecommendations(
        apiKey: String,
        snapshot: FactualSnapshot,
        analytics: WindowAnalytics
    ): Result<List<RecommendationItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val factsJson = JSONObject().apply {
                put("totalMinutes", snapshot.totalMinutes)
                put("sessionCount", snapshot.sessionCount)
                put("fragmentedSessionsUnder15m", snapshot.fragmentedSessionsCount)
                put("longSessionsOver90m", snapshot.longUnbrokenSessionsCount)
                put("lateNightSessions", snapshot.lateNightSessionsCount)
                put("activeDays", snapshot.activeDaysCount)
                put("categories", JSONArray().apply {
                    analytics.categorySlices.forEach { slice ->
                        put(JSONObject().apply {
                            put("name", slice.name)
                            put("minutes", slice.totalMinutes)
                            put("percent", (slice.percentage * 100).toInt())
                        })
                    }
                })
            }

            val prompt = """
                You are a strictly evidence-based time optimization coach.
                RULES:
                1. Base EVERY insight strictly on the factual JSON below. Do NOT invent activities or numbers.
                2. Pair each recommendation with a real, legitimate peer-reviewed study or recognized medical/scientific guideline.
                3. Return ONLY a JSON array of 2-3 objects with exact keys:
                   "title", "severity" ("HIGH"|"MEDIUM"|"INFO"), "factualEvidence", "actionableIdea", "researchCitation".

                USER FACTUAL DATA:
                $factsJson
            """.trimIndent()

            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent")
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
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Gemini API HTTP $code: ${body.take(400)}")
            }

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
            logger.info("Recommender", "Fetched Gemini AI recommendations", mapOf("count" to results.size))
            results
        }.onFailure { ex ->
            logger.error("Recommender", "Gemini AI recommendation call failed", ex)
        }
    }
}
