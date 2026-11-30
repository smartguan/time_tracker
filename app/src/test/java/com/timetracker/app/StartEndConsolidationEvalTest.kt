package com.timetracker.app

import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.InMemoryAttentionStore
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.GeminiHttpTransport
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.LlmTransport
import com.timetracker.app.domain.VoiceIntent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Offline & Live Multi-Turn Start/End Voice Consolidation Eval Suite
 * backed by `evals/start_end_consolidation_dataset.json`.
 */
class StartEndConsolidationEvalTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val baseTime = ZonedDateTime.of(2026, 11, 28, 20, 0, 0, 0, zone)

    private fun loadDataset(): JSONObject {
        val candidates = listOf(
            File("../evals/start_end_consolidation_dataset.json"),
            File("evals/start_end_consolidation_dataset.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not find evals/start_end_consolidation_dataset.json")
        return JSONObject(file.readText())
    }

    @Test
    fun offlineConsolidationStateMachine_andMultiActivePromptGuardrails() = runTest {
        val dataset = loadDataset()
        val scenarios = dataset.getJSONArray("scenarios")
        assertTrue("Consolidation dataset must have at least 12 distinct scenarios (currently ${scenarios.length()})", scenarios.length() >= 12)

        val store = InMemoryAttentionStore()
        val samplePrompt = LlmSemanticEngine(store).buildClassificationPrompt(
            cleaned = "Done playing minecraft",
            activeActivities = emptyList(),
            existingPersons = emptyList(),
            localizedNow = baseTime,
            zoneId = zone,
            locale = Locale.US
        )
        assertTrue(
            "Prompt must instruct matching exact id across concurrent ACTIVE ACTIVITIES",
            samplePrompt.contains("matchedActiveActivityId") && samplePrompt.contains("ACTIVE ACTIVITIES")
        )
        assertTrue(
            "Prompt must treat arrival ('到咗'/'arrived') as END of active driving session",
            samplePrompt.contains("Natural completion/outcome signals") && samplePrompt.contains("到咗")
        )

        for (sIdx in 0 until scenarios.length()) {
            val scenario = scenarios.getJSONObject(sIdx)
            val steps = scenario.getJSONArray("steps")
            val scenarioStore = InMemoryAttentionStore()
            val keyToActivityId = mutableMapOf<String, String>()

            for (stepIdx in 0 until steps.length()) {
                val step = steps.getJSONObject(stepIdx)
                val offsetMin = step.getLong("offsetMinutes")
                val stepTime = baseTime.plusMinutes(offsetMin)
                val input = step.getString("input")
                val expectedIntent = VoiceIntent.valueOf(step.getString("expectedIntent"))

                val deterministicTransport = object : LlmTransport {
                    override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String {
                        return if (expectedIntent == VoiceIntent.START) {
                            val key = step.getString("sessionKey")
                            """{"intent":"START","activityPhrase":"$input","startTimeIso":"$stepTime","endTimeIso":null,"matchedActiveActivityId":null,"people":["Self"],"actionType":"Activity","details":"$key","reasoning":"start"}"""
                        } else {
                            val targetKey = step.getString("expectedClosedSessionKey")
                            val targetId = keyToActivityId.getValue(targetKey)
                            """{"intent":"END","activityPhrase":"$input","startTimeIso":"$stepTime","endTimeIso":"$stepTime","matchedActiveActivityId":"$targetId","people":["Self"],"actionType":"Activity","details":"$targetKey","reasoning":"end"}"""
                        }
                    }
                }

                val engine = LlmSemanticEngine(scenarioStore, deterministicTransport)
                val interp = engine.interpretUtterance(
                    mode = AiEngineMode.CLOUD_FLASH_LITE,
                    apiKey = "offline",
                    transcript = input,
                    activeActivities = scenarioStore.getActiveActivities(),
                    existingPersons = scenarioStore.getPersons(),
                    now = stepTime,
                    zoneId = zone,
                    locale = Locale.US
                ).getOrThrow()

                if (interp.intent == VoiceIntent.START) {
                    val persons = engine.resolveOrCreatePersons(interp.people)
                    val act = AttentionActivityDocument(
                        personIds = persons.map { it.id },
                        actionType = interp.actionType,
                        details = interp.details,
                        originalUtterance = input,
                        startTimestampUtc = interp.startEpochMs,
                        endTimestampUtc = null,
                        zoneId = zone.id
                    )
                    scenarioStore.upsertActivity(act)
                    keyToActivityId[step.getString("sessionKey")] = act.id
                } else {
                    val targetId = interp.matchedActiveActivityId!!
                    val target = scenarioStore.getActiveActivities().first { it.id == targetId }
                    val endMs = interp.endEpochMs!!
                    val completed = target.copy(
                        endTimestampUtc = endMs,
                        originalUtterance = "${target.originalUtterance} | End: $input"
                    )
                    scenarioStore.upsertActivity(completed)
                    assertEquals(step.getLong("expectedDurationMinutes"), completed.durationMinutes)
                    assertTrue(completed.originalUtterance.contains(" | End: $input"))
                }
            }

            assertEquals(
                "Scenario ${scenario.getString("id")} should have 0 remaining active activities",
                0,
                scenarioStore.getActiveActivities().size
            )
        }
    }

    @Test
    fun liveLlmMultiTurnConsolidationEval_whenApiKeyProvided() = runTest(timeout = kotlin.time.Duration.parse("15m")) {
        val apiKey = System.getenv("GEMINI_API_KEY").orEmpty().trim()
        if (apiKey.isBlank()) {
            println("[ConsolidationEval] GEMINI_API_KEY not set — skipping live multi-turn scoring (offline state-machine PASSED).")
            return@runTest
        }

        val dataset = loadDataset()
        val minPassRate = dataset.optDouble("minPassRate", 0.90)
        val scenarios = dataset.getJSONArray("scenarios")

        var passedScenarios = 0
        val failures = mutableListOf<String>()

        for (sIdx in 0 until scenarios.length()) {
            val scenario = scenarios.getJSONObject(sIdx)
            val scenarioId = scenario.getString("id")
            val steps = scenario.getJSONArray("steps")
            val store = InMemoryAttentionStore()
            val engine = LlmSemanticEngine(store, GeminiHttpTransport())
            val keyToActivityId = mutableMapOf<String, String>()
            var scenarioError: String? = null

            for (stepIdx in 0 until steps.length()) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Thread.sleep(1500) }
                val step = steps.getJSONObject(stepIdx)
                val stepTime = baseTime.plusMinutes(step.getLong("offsetMinutes"))
                val input = step.getString("input")
                val expectedIntent = VoiceIntent.valueOf(step.getString("expectedIntent"))

                val result = engine.interpretUtterance(
                    mode = AiEngineMode.CLOUD_FLASH_LITE,
                    apiKey = apiKey,
                    transcript = input,
                    activeActivities = store.getActiveActivities(),
                    existingPersons = store.getPersons(),
                    now = stepTime,
                    zoneId = zone,
                    locale = Locale.US
                )
                if (result.isFailure) {
                    scenarioError = "step $stepIdx ('$input') error: ${result.exceptionOrNull()?.message}"
                    break
                }
                val interp = result.getOrThrow()
                if (interp.intent != expectedIntent) {
                    scenarioError = "step $stepIdx ('$input'): intent=${interp.intent}, expected=$expectedIntent"
                    break
                }

                if (expectedIntent == VoiceIntent.START) {
                    val persons = engine.resolveOrCreatePersons(interp.people)
                    val act = AttentionActivityDocument(
                        personIds = persons.map { it.id },
                        actionType = interp.actionType,
                        details = interp.details,
                        originalUtterance = input,
                        startTimestampUtc = stepTime.toInstant().toEpochMilli(),
                        endTimestampUtc = null,
                        zoneId = zone.id
                    )
                    store.upsertActivity(act)
                    keyToActivityId[step.getString("sessionKey")] = act.id
                } else {
                    val expectedKey = step.getString("expectedClosedSessionKey")
                    val expectedActivityId = keyToActivityId[expectedKey]
                    val matchedId = interp.matchedActiveActivityId
                    if (matchedId != expectedActivityId) {
                        scenarioError = "step $stepIdx ('$input'): matchedActiveActivityId=$matchedId, expected=$expectedActivityId ($expectedKey)"
                        break
                    }
                    val target = store.getActiveActivities().first { it.id == matchedId }
                    val completed = target.copy(
                        endTimestampUtc = stepTime.toInstant().toEpochMilli(),
                        originalUtterance = "${target.originalUtterance} | End: $input"
                    )
                    store.upsertActivity(completed)
                    val expectedDur = step.getLong("expectedDurationMinutes")
                    if (completed.durationMinutes != expectedDur) {
                        scenarioError = "step $stepIdx ('$input'): duration=${completed.durationMinutes}m, expected=${expectedDur}m"
                        break
                    }
                }
            }

            if (scenarioError == null && store.getActiveActivities().isEmpty()) {
                passedScenarios++
                println("[PASS] $scenarioId")
            } else {
                val msg = "[FAIL] $scenarioId: ${scenarioError ?: "remaining active=${store.getActiveActivities().size}"}"
                println(msg)
                failures += msg
            }
        }

        val passRate = passedScenarios.toDouble() / scenarios.length().toDouble()
        println("[ConsolidationEval] Score: $passedScenarios / ${scenarios.length()} (${String.format(Locale.ROOT, "%.1f%%", passRate * 100)})")
        assertTrue(
            "Consolidation eval pass rate ${(passRate * 100).toInt()}% < required ${(minPassRate * 100).toInt()}%:\n${failures.joinToString("\n")}",
            passRate >= minPassRate
        )
    }
}
