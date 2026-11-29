package com.timetracker.app

import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.data.local.TimeTrackerDao
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.GeminiHttpTransport
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.LlmTransport
import com.timetracker.app.domain.VoiceIntent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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
 *
 * - Always runs offline: validates dataset schema, prompt multi-active END instructions,
 *   and end-to-end Start -> End consolidation state machine (including 3 concurrent sessions
 *   closed out-of-order with exact duration calculation).
 * - When `GEMINI_API_KEY` is set, runs every multi-turn scenario live against Gemini
 *   and enforces `minPassRate`.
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
        assertTrue("Consolidation dataset must have at least 20 scenarios", scenarios.length() >= 20)

        // Verify prompt explicitly instructs multi-active END matching
        val dao = StatefulInMemoryDao()
        val samplePrompt = LlmSemanticEngine(dao).buildClassificationPrompt(
            cleaned = "Done playing minecraft",
            activeEntries = emptyList(),
            existingNodes = emptyList(),
            localizedNow = baseTime,
            zoneId = zone,
            locale = Locale.US
        )
        assertTrue(
            "Prompt must instruct matching exact entryId across concurrent ACTIVE SESSIONS",
            samplePrompt.contains("matchedActiveEntryId") && samplePrompt.contains("ACTIVE SESSIONS")
        )

        // Replay all 5 scenarios deterministically through the stateful Start -> End consolidation loop
        for (sIdx in 0 until scenarios.length()) {
            val scenario = scenarios.getJSONObject(sIdx)
            val steps = scenario.getJSONArray("steps")
            val scenarioDao = StatefulInMemoryDao()
            val keyToEntryId = mutableMapOf<String, Long>()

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
                            """{"intent":"START","activityPhrase":"$input","startTimeIso":"$stepTime","endTimeIso":null,"matchedActiveEntryId":null,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Self","level2Action":"Activity","level3Detail":"$key","reasoning":"start"}"""
                        } else {
                            val targetKey = step.getString("expectedClosedSessionKey")
                            val targetId = keyToEntryId.getValue(targetKey)
                            """{"intent":"END","activityPhrase":"$input","startTimeIso":"$stepTime","endTimeIso":"$stepTime","matchedActiveEntryId":$targetId,"treeAction":"ADD_TO_TREE","mergeLeafId":null,"level1People":"Self","level2Action":"Activity","level3Detail":"$targetKey","reasoning":"end"}"""
                        }
                    }
                }

                val engine = LlmSemanticEngine(scenarioDao, deterministicTransport)
                val interp = engine.interpretUtterance(
                    mode = AiEngineMode.CLOUD_FLASH_LITE,
                    apiKey = "offline",
                    transcript = input,
                    activeEntries = scenarioDao.getActiveEntries(),
                    existingNodes = scenarioDao.getAllNodes(),
                    now = stepTime,
                    zoneId = zone,
                    locale = Locale.US
                ).getOrThrow()

                if (interp.intent == VoiceIntent.START) {
                    val outcome = engine.persistTreeDecision(interp, interp.activityPhrase)
                    val entryId = scenarioDao.insertEntry(
                        TimeEntryEntity(
                            nodeId = outcome.detailNode.id,
                            rawTranscript = input,
                            startEpochMs = interp.startEpochMs,
                            endEpochMs = null,
                            zoneId = zone.id,
                            localeTag = "en-US"
                        )
                    )
                    keyToEntryId[step.getString("sessionKey")] = entryId
                } else {
                    val targetId = interp.matchedActiveEntryId!!
                    val target = scenarioDao.getActiveEntries().first { it.id == targetId }
                    val endMs = interp.endEpochMs!!
                    scenarioDao.completeEntry(target.id, endMs, "${target.rawTranscript} | End: $input")
                    val completed = scenarioDao.getEntryById(target.id)!!
                    assertEquals(step.getLong("expectedDurationMinutes"), completed.durationMinutes)
                    assertTrue(completed.rawTranscript.contains(" | End: $input"))
                }
            }

            // At the end of every scenario, all started sessions must be cleanly consolidated (0 active remaining)
            assertEquals("Scenario ${scenario.getString("id")} should have 0 remaining active entries", 0, scenarioDao.getActiveEntries().size)
        }
    }

    @Test
    fun liveLlmMultiTurnConsolidationEval_whenApiKeyProvided() = runTest {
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
            val dao = StatefulInMemoryDao()
            val engine = LlmSemanticEngine(dao, GeminiHttpTransport())
            val keyToEntryId = mutableMapOf<String, Long>()
            var scenarioError: String? = null

            for (stepIdx in 0 until steps.length()) {
                val step = steps.getJSONObject(stepIdx)
                val stepTime = baseTime.plusMinutes(step.getLong("offsetMinutes"))
                val input = step.getString("input")
                val expectedIntent = VoiceIntent.valueOf(step.getString("expectedIntent"))

                val result = engine.interpretUtterance(
                    mode = AiEngineMode.CLOUD_FLASH_LITE,
                    apiKey = apiKey,
                    transcript = input,
                    activeEntries = dao.getActiveEntries(),
                    existingNodes = dao.getAllNodes(),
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
                    val outcome = engine.persistTreeDecision(interp, interp.activityPhrase)
                    val entryId = dao.insertEntry(
                        TimeEntryEntity(
                            nodeId = outcome.detailNode.id,
                            rawTranscript = input,
                            startEpochMs = stepTime.toInstant().toEpochMilli(),
                            endEpochMs = null,
                            zoneId = zone.id,
                            localeTag = "en-US"
                        )
                    )
                    keyToEntryId[step.getString("sessionKey")] = entryId
                } else {
                    val expectedKey = step.getString("expectedClosedSessionKey")
                    val expectedEntryId = keyToEntryId[expectedKey]
                    if (interp.matchedActiveEntryId != expectedEntryId) {
                        scenarioError = "step $stepIdx ('$input'): matchedActiveEntryId=${interp.matchedActiveEntryId}, expected=$expectedEntryId ($expectedKey)"
                        break
                    }
                    val target = dao.getActiveEntries().first { it.id == expectedEntryId }
                    dao.completeEntry(target.id, stepTime.toInstant().toEpochMilli(), "${target.rawTranscript} | End: $input")
                }
            }

            if (scenarioError == null && dao.getActiveEntries().isEmpty()) {
                passedScenarios++
                println("[PASS] Consolidation scenario: $scenarioId")
            } else {
                val msg = "[FAIL] Consolidation scenario $scenarioId: ${scenarioError ?: "remaining active entries=${dao.getActiveEntries().size}"}"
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

    private class StatefulInMemoryDao : TimeTrackerDao {
        private var nextNodeId = 1L
        private var nextEntryId = 100L
        private val nodes = mutableListOf<ActivityNodeEntity>()
        private val entries = mutableListOf<TimeEntryEntity>()

        fun getEntryById(id: Long): TimeEntryEntity? = entries.firstOrNull { it.id == id }

        override fun observeAllNodes(): Flow<List<ActivityNodeEntity>> = flowOf(nodes.toList())
        override suspend fun getAllNodes(): List<ActivityNodeEntity> = nodes.toList()
        override suspend fun insertNode(node: ActivityNodeEntity): Long {
            val id = if (node.id == 0L) nextNodeId++ else node.id
            nodes.add(node.copy(id = id))
            return id
        }

        override suspend fun updateNode(node: ActivityNodeEntity) {
            val idx = nodes.indexOfFirst { it.id == node.id }
            if (idx >= 0) nodes[idx] = node
        }

        override fun observeActiveEntries(): Flow<List<TimeEntryEntity>> = flowOf(entries.filter { it.endEpochMs == null })
        override suspend fun getActiveEntries(): List<TimeEntryEntity> = entries.filter { it.endEpochMs == null }.sortedByDescending { it.startEpochMs }
        override suspend fun getReferencedNodeIds(): List<Long> = entries.map { it.nodeId }.distinct()

        override suspend fun deleteNodesByIds(nodeIds: List<Long>) {
            val toDelete = nodeIds.toSet()
            nodes.removeAll { it.id in toDelete }
        }

        override suspend fun completeEntry(entryId: Long, endEpochMs: Long, updatedTranscript: String, updatedDebugTraceJson: String) {
            val idx = entries.indexOfFirst { it.id == entryId }
            if (idx >= 0) {
                entries[idx] = entries[idx].copy(
                    endEpochMs = endEpochMs,
                    rawTranscript = updatedTranscript,
                    debugTraceJson = updatedDebugTraceJson
                )
            }
        }

        override suspend fun updateEntryNode(entryId: Long, newNodeId: Long) {
            val idx = entries.indexOfFirst { it.id == entryId }
            if (idx >= 0) entries[idx] = entries[idx].copy(nodeId = newNodeId)
        }

        override fun observeEntriesInRange(fromEpochMs: Long, toEpochMs: Long): Flow<List<TimeEntryEntity>> = flowOf(emptyList())
        override suspend fun getEntriesInRange(fromEpochMs: Long, toEpochMs: Long): List<TimeEntryEntity> = emptyList()
        override fun observeRecentEntries(limit: Int): Flow<List<TimeEntryEntity>> = flowOf(entries.filter { it.endEpochMs != null })
        override suspend fun insertEntry(entry: TimeEntryEntity): Long {
            val id = if (entry.id == 0L) nextEntryId++ else entry.id
            entries.add(entry.copy(id = id))
            return id
        }

        override suspend fun deleteEntry(entryId: Long) {
            entries.removeAll { it.id == entryId }
        }

        override suspend fun insertLog(log: AppLogEntity): Long = 1L
        override fun observeLogs(level: String, query: String, limit: Int): Flow<List<AppLogEntity>> = flowOf(emptyList())
        override suspend fun clearLogs() = Unit
    }
}
