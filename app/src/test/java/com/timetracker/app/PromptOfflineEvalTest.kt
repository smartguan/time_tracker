package com.timetracker.app

import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.InMemoryAttentionStore
import com.timetracker.app.data.local.PersonDocument
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.GeminiHttpTransport
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.VoiceIntent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Offline & Live Prompt Evaluation Suite backed by `evals/golden_dataset.json`.
 */
class PromptOfflineEvalTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val fixedNow = ZonedDateTime.of(2026, 11, 28, 20, 10, 0, 0, zone)

    private fun loadGoldenJson(): JSONObject {
        val candidates = listOf(
            File("../evals/golden_dataset.json"),
            File("evals/golden_dataset.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not find evals/golden_dataset.json from ${File(".").absolutePath}")
        return JSONObject(file.readText())
    }

    @Test
    fun offlinePromptGuardrails_andGoldenDatasetSchema() {
        val golden = loadGoldenJson()
        val cases = golden.getJSONArray("cases")
        assertTrue("Golden dataset must contain at least 20 unique cases (currently ${cases.length()})", cases.length() >= 20)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertTrue("Case $i must have non-blank id", c.getString("id").isNotBlank())
            assertTrue("Case $i must have non-blank input", c.getString("input").isNotBlank())
            VoiceIntent.valueOf(c.getString("expectedIntent"))
        }

        val engine = LlmSemanticEngine(InMemoryAttentionStore())
        val samplePrompt = engine.buildClassificationPrompt(
            cleaned = "做公司d野",
            activeActivities = emptyList(),
            existingPersons = emptyList(),
            localizedNow = fixedNow,
            zoneId = zone,
            locale = Locale.US
        )

        assertTrue("Prompt must forbid General labels", samplePrompt.contains("NEVER use vague labels"))
        assertTrue("Prompt must forbid filler verbs like Doing", samplePrompt.contains("NEVER use empty filler verbs"))
        assertTrue("Prompt must route solo activities to Self", samplePrompt.contains("SOLO / IMPLICIT SELF"))
        assertTrue("Prompt must exclude Self by default when others are mentioned", samplePrompt.contains("ALWAYS EXCLUDE \"Self\""))
        assertTrue("Prompt must include explicit Self + others rule", samplePrompt.contains("EXPLICIT SELF + OTHERS"))
        assertTrue("Prompt must include Cantonese solo work example", samplePrompt.contains("做公司d野"))
        assertTrue("Prompt must include Cantonese buying vs cooking example", samplePrompt.contains("買緊晚餐畀我太太"))
        assertTrue("Prompt must include Cantonese sleep example", samplePrompt.contains("瞓覺"))
        assertTrue("Prompt must forbid END when ACTIVE ACTIVITIES is empty", samplePrompt.contains("ACTIVE ACTIVITIES is empty"))
        assertTrue("Prompt must include Cantonese particle 啦 START example", samplePrompt.contains("帶bobby返學啦"))
        assertTrue("Prompt must enforce English translation for parsed fields", samplePrompt.contains("ALWAYS translate") && samplePrompt.contains("NEVER leave non-English"))
        assertTrue("Prompt must include dentist translation example", samplePrompt.contains("去看牙醫") && samplePrompt.contains("Dentist"))
    }

    @Test
    fun offlineFalseEndGuard_preventsEmptyActivesRejectionsAcrossAllStartGoldenCases() = runTest {
        val golden = loadGoldenJson()
        val cases = golden.getJSONArray("cases")
        val adversarialEndTransport = object : com.timetracker.app.domain.LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String =
                """{"intent":"END","activityPhrase":"test","startTimeIso":"$fixedNow","endTimeIso":"$fixedNow","matchedActiveActivityId":null,"people":["Bobby"],"actionType":"Driving","details":"School","reasoning":"false end"}"""
        }
        val engine = LlmSemanticEngine(InMemoryAttentionStore(), adversarialEndTransport)

        var checkedStartCases = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            if (c.getString("expectedIntent") == "START") {
                checkedStartCases++
                val input = c.getString("input")
                val interp = engine.interpretUtterance(
                    mode = AiEngineMode.CLOUD_FLASH_LITE,
                    apiKey = "offline",
                    transcript = input,
                    activeActivities = emptyList(),
                    existingPersons = emptyList(),
                    now = fixedNow,
                    zoneId = zone,
                    locale = Locale.US
                ).getOrThrow()
                assertTrue(
                    "START case '${c.getString("id")}' ('$input') with empty actives must coerce false END -> START",
                    interp.intent == VoiceIntent.START && interp.endEpochMs == null
                )
            }
        }
        assertTrue("Should verify at least 15 START cases against false-END regression", checkedStartCases >= 15)
    }

    @Test
    fun liveLlmGoldenEval_whenApiKeyProvided() = runTest(timeout = kotlin.time.Duration.parse("10m")) {
        val apiKey = System.getenv("GEMINI_API_KEY").orEmpty().trim()
        if (apiKey.isBlank()) {
            println("[PromptEval] GEMINI_API_KEY not set — skipping live LLM scoring (offline guardrails PASSED).")
            return@runTest
        }

        val golden = loadGoldenJson()
        val minPassRate = golden.optDouble("minPassRate", 0.90)
        val cases = golden.getJSONArray("cases")
        val engine = LlmSemanticEngine(InMemoryAttentionStore(), GeminiHttpTransport())

        var passed = 0
        val failures = mutableListOf<String>()

        for (i in 0 until cases.length()) {
            if (i > 0) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Thread.sleep(1500) }
            val c = cases.getJSONObject(i)
            val id = c.getString("id")
            val input = c.getString("input")
            val existingPersons = presetPersons(
                c.optString("existingTreePreset", "").ifBlank { c.optString("activeSessionPreset", "") }
            )
            val activeActivities = presetActives(c.optString("activeSessionPreset", ""))

            val result = engine.interpretUtterance(
                mode = AiEngineMode.CLOUD_FLASH_LITE,
                apiKey = apiKey,
                transcript = input,
                activeActivities = activeActivities,
                existingPersons = existingPersons,
                now = fixedNow,
                zoneId = zone,
                locale = Locale.US
            )

            if (result.isFailure) {
                failures += "$id: LLM error = ${result.exceptionOrNull()?.message}"
                continue
            }

            val interp = result.getOrThrow()
            val caseErrors = mutableListOf<String>()

            val expectedIntent = VoiceIntent.valueOf(c.getString("expectedIntent"))
            if (interp.intent != expectedIntent) {
                caseErrors += "intent=${interp.intent} (expected $expectedIntent)"
            }

            if (c.has("acceptedPeople")) {
                val allowed = jsonStringList(c, "acceptedPeople")
                if (allowed.none { it.equals(interp.displayPeopleLabel, ignoreCase = true) }) {
                    caseErrors += "people='${interp.displayPeopleLabel}' not in $allowed"
                }
            }
            if (c.has("forbiddenPeople")) {
                val forbidden = jsonStringList(c, "forbiddenPeople")
                if (forbidden.any { it.equals(interp.displayPeopleLabel, ignoreCase = true) }) {
                    caseErrors += "people='${interp.displayPeopleLabel}' is forbidden"
                }
            }
            if (c.has("acceptedActions")) {
                val allowed = jsonStringList(c, "acceptedActions")
                if (allowed.none { it.equals(interp.actionType, ignoreCase = true) }) {
                    caseErrors += "action='${interp.actionType}' not in $allowed"
                }
            }
            if (c.has("forbiddenActions")) {
                val forbidden = jsonStringList(c, "forbiddenActions")
                if (forbidden.any { it.equals(interp.actionType, ignoreCase = true) }) {
                    caseErrors += "action='${interp.actionType}' is forbidden"
                }
            }
            if (c.has("detailKeywords")) {
                val keywords = jsonStringList(c, "detailKeywords")
                val detailLower = interp.details.lowercase(Locale.ROOT)
                if (keywords.none { detailLower.contains(it.lowercase(Locale.ROOT)) }) {
                    caseErrors += "detail='${interp.details}' missing any of $keywords"
                }
            }
            if (containsCjk(interp.actionType) || containsCjk(interp.details)) {
                caseErrors += "parsed fields must be English (action='${interp.actionType}', details='${interp.details}')"
            }
            if (c.has("expectedMatchedActiveEntryId")) {
                val expActive = c.getLong("expectedMatchedActiveEntryId").toString()
                if (interp.matchedActiveActivityId != expActive) {
                    caseErrors += "matchedActiveActivityId=${interp.matchedActiveActivityId} (expected $expActive)"
                }
            }

            if (caseErrors.isEmpty()) {
                passed++
                println("[PASS] $id -> ${interp.intent} | ${interp.displayPath}")
            } else {
                val msg = "[FAIL] $id (${interp.displayPath}): ${caseErrors.joinToString("; ")}"
                println(msg)
                failures += msg
            }
        }

        val passRate = passed.toDouble() / cases.length().toDouble()
        println("[PromptEval] Score: $passed / ${cases.length()} (${String.format(Locale.ROOT, "%.1f%%", passRate * 100)})")
        assertTrue(
            "Prompt eval pass rate ${(passRate * 100).toInt()}% < required ${(minPassRate * 100).toInt()}%:\n${failures.joinToString("\n")}",
            passRate >= minPassRate
        )
    }

    private fun containsCjk(text: String): Boolean =
        text.any { ch -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN }

    private fun jsonStringList(obj: JSONObject, key: String): List<String> {
        val arr = obj.getJSONArray(key)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    private fun presetPersons(preset: String): List<PersonDocument> = when (preset) {
        "WITH_BABY_FEEDING" -> listOf(PersonDocument(id = "p-baby", name = "Baby", relationshipToUser = "Child"))
        "WITH_BOBBY_ALIAS_BARBIE" -> listOf(
            PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son", aliases = listOf("barbie")),
            PersonDocument(id = "p-self", name = "Seth", relationshipToUser = "Self", aliases = listOf("self", "me", "myself", "i"))
        )
        "ACTIVE_BOBBY_BALLPIT", "ACTIVE_BOBBY_DRIVING_LEGOLAND", "ACTIVE_BOBBY_DRIVING_SCHOOL" -> listOf(
            PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son")
        )
        "ACTIVE_SELF_SHOWER" -> listOf(
            PersonDocument(id = "p-self", name = "Seth", relationshipToUser = "Self", aliases = listOf("self", "me", "myself", "i"))
        )
        "MULTI_ACTIVE_3" -> listOf(
            PersonDocument(id = "p-wife", name = "Wife", relationshipToUser = "Spouse"),
            PersonDocument(id = "p-self", name = "Self", relationshipToUser = "Self"),
            PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son")
        )
        else -> emptyList()
    }

    private fun presetActives(preset: String): List<AttentionActivityDocument> = when (preset) {
        "ACTIVE_BOBBY_BALLPIT" -> listOf(
            AttentionActivityDocument(
                id = "501",
                personIds = listOf("p-bobby"),
                actionType = "Playing",
                details = "Ball pit",
                originalUtterance = "我同Bobby去波波池玩",
                startTimestampUtc = fixedNow.minusMinutes(30).toInstant().toEpochMilli(),
                endTimestampUtc = null,
                zoneId = zone.id
            )
        )
        "MULTI_ACTIVE_3" -> listOf(
            AttentionActivityDocument("601", listOf("p-wife"), "Buying", "Dinner", "買緊晚餐畀我太太", fixedNow.minusMinutes(5).toInstant().toEpochMilli(), null, zone.id),
            AttentionActivityDocument("602", listOf("p-self"), "Restroom", "Pooping", "去廁所", fixedNow.minusMinutes(10).toInstant().toEpochMilli(), null, zone.id),
            AttentionActivityDocument("603", listOf("p-bobby"), "Playing", "Minecraft", "Playing Minecraft with Bobby", fixedNow.minusMinutes(20).toInstant().toEpochMilli(), null, zone.id)
        )
        "ACTIVE_BOBBY_DRIVING_LEGOLAND" -> listOf(
            AttentionActivityDocument("701", listOf("p-bobby"), "Driving", "Legoland", "開車帶bobby去legoland玩", fixedNow.minusMinutes(65).toInstant().toEpochMilli(), null, zone.id)
        )
        "ACTIVE_BOBBY_DRIVING_SCHOOL" -> listOf(
            AttentionActivityDocument("702", listOf("p-bobby"), "Driving", "School", "Driving Bobby to school", fixedNow.minusMinutes(18).toInstant().toEpochMilli(), null, zone.id)
        )
        "ACTIVE_SELF_SHOWER" -> listOf(
            AttentionActivityDocument("703", listOf("p-self"), "Showering", "Shower", "沖涼", fixedNow.minusMinutes(12).toInstant().toEpochMilli(), null, zone.id)
        )
        else -> emptyList()
    }
}
