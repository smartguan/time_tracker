package com.timetracker.app

import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.data.local.TimeTrackerDao
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.GeminiHttpTransport
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.TreeAction
import com.timetracker.app.domain.VoiceIntent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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
 *
 * - Always runs in `./gradlew testDebugUnitTest`: validates golden dataset integrity and
 *   verifies that the production prompt in `LlmSemanticEngine.buildClassificationPrompt`
 *   includes all required guardrails (no "General", no "Doing", solo work -> "Self").
 * - When `GEMINI_API_KEY` environment variable is provided (e.g. locally or in CI),
 *   executes every golden case against the real Gemini model and enforces `minPassRate`.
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
        assertTrue("Golden dataset must contain at least 20 cases", cases.length() >= 20)

        val engine = LlmSemanticEngine(StubDao())
        val samplePrompt = engine.buildClassificationPrompt(
            cleaned = "做公司d野",
            activeEntries = emptyList(),
            existingNodes = emptyList(),
            localizedNow = fixedNow,
            zoneId = zone,
            locale = Locale.US
        )

        // Verify critical prompt guardrails are never accidentally removed during prompt edits
        assertTrue("Prompt must forbid General labels", samplePrompt.contains("NEVER use vague labels"))
        assertTrue("Prompt must forbid filler verbs like Doing", samplePrompt.contains("NEVER use empty filler verbs"))
        assertTrue("Prompt must route solo work to Self", samplePrompt.contains("ALWAYS use \"Self\" for solo"))
        assertTrue("Prompt must include Cantonese solo work example", samplePrompt.contains("做公司d野"))
        assertTrue("Prompt must include Cantonese buying vs cooking example", samplePrompt.contains("買緊晚餐畀我太太"))
        assertTrue("Prompt must include Cantonese sleep example", samplePrompt.contains("瞓覺"))
    }

    @Test
    fun liveLlmGoldenEval_whenApiKeyProvided() = runTest {
        val apiKey = System.getenv("GEMINI_API_KEY").orEmpty().trim()
        if (apiKey.isBlank()) {
            println("[PromptEval] GEMINI_API_KEY not set — skipping live LLM scoring (offline guardrails PASSED).")
            return@runTest
        }

        val golden = loadGoldenJson()
        val minPassRate = golden.optDouble("minPassRate", 0.90)
        val cases = golden.getJSONArray("cases")
        val engine = LlmSemanticEngine(StubDao(), GeminiHttpTransport())

        var passed = 0
        val failures = mutableListOf<String>()

        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val id = c.getString("id")
            val input = c.getString("input")
            val existingNodes = presetNodes(c.optString("existingTreePreset", ""))
            val activeEntries = presetActives(c.optString("activeSessionPreset", ""))

            val result = engine.interpretUtterance(
                mode = AiEngineMode.CLOUD_FLASH_LITE,
                apiKey = apiKey,
                transcript = input,
                activeEntries = activeEntries,
                existingNodes = existingNodes,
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
                if (allowed.none { it.equals(interp.level1People, ignoreCase = true) }) {
                    caseErrors += "people='${interp.level1People}' not in $allowed"
                }
            }
            if (c.has("forbiddenPeople")) {
                val forbidden = jsonStringList(c, "forbiddenPeople")
                if (forbidden.any { it.equals(interp.level1People, ignoreCase = true) }) {
                    caseErrors += "people='${interp.level1People}' is forbidden"
                }
            }
            if (c.has("acceptedActions")) {
                val allowed = jsonStringList(c, "acceptedActions")
                if (allowed.none { it.equals(interp.level2Action, ignoreCase = true) }) {
                    caseErrors += "action='${interp.level2Action}' not in $allowed"
                }
            }
            if (c.has("forbiddenActions")) {
                val forbidden = jsonStringList(c, "forbiddenActions")
                if (forbidden.any { it.equals(interp.level2Action, ignoreCase = true) }) {
                    caseErrors += "action='${interp.level2Action}' is forbidden"
                }
            }
            if (c.has("detailKeywords")) {
                val keywords = jsonStringList(c, "detailKeywords")
                val detailLower = interp.level3Detail.lowercase(Locale.ROOT)
                if (keywords.none { detailLower.contains(it.lowercase(Locale.ROOT)) }) {
                    caseErrors += "detail='${interp.level3Detail}' missing any of $keywords"
                }
            }
            if (c.has("expectedTreeAction")) {
                val expAction = TreeAction.valueOf(c.getString("expectedTreeAction"))
                if (interp.treeAction != expAction) {
                    caseErrors += "treeAction=${interp.treeAction} (expected $expAction)"
                }
            }
            if (c.has("expectedMergeLeafId")) {
                val expId = c.getLong("expectedMergeLeafId")
                if (interp.mergeLeafId != expId) {
                    caseErrors += "mergeLeafId=${interp.mergeLeafId} (expected $expId)"
                }
            }
            if (c.has("expectedMatchedActiveEntryId")) {
                val expActive = c.getLong("expectedMatchedActiveEntryId")
                if (interp.matchedActiveEntryId != expActive) {
                    caseErrors += "matchedActiveEntryId=${interp.matchedActiveEntryId} (expected $expActive)"
                }
            }

            if (caseErrors.isEmpty()) {
                passed++
                println("[PASS] $id -> ${interp.intent} | ${interp.level1People} -> ${interp.level2Action} -> ${interp.level3Detail}")
            } else {
                val msg = "[FAIL] $id (${interp.level1People} -> ${interp.level2Action} -> ${interp.level3Detail}): ${caseErrors.joinToString("; ")}"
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

    private fun jsonStringList(obj: JSONObject, key: String): List<String> {
        val arr = obj.getJSONArray(key)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    private fun presetNodes(preset: String): List<ActivityNodeEntity> = when (preset) {
        "WITH_BABY_FEEDING" -> listOf(
            ActivityNodeEntity(id = 101, parentId = null, canonicalName = "Baby"),
            ActivityNodeEntity(id = 102, parentId = 101, canonicalName = "Feeding"),
            ActivityNodeEntity(id = 103, parentId = 102, canonicalName = "Bottle milk", aliases = "feeding baby")
        )
        "ACTIVE_BOBBY_BALLPIT" -> listOf(
            ActivityNodeEntity(id = 201, parentId = null, canonicalName = "Bobby"),
            ActivityNodeEntity(id = 202, parentId = 201, canonicalName = "Playing"),
            ActivityNodeEntity(id = 203, parentId = 202, canonicalName = "Ball pit", aliases = "波波池")
        )
        "MULTI_ACTIVE_3" -> listOf(
            ActivityNodeEntity(id = 301, parentId = null, canonicalName = "Wife"),
            ActivityNodeEntity(id = 302, parentId = 301, canonicalName = "Buying"),
            ActivityNodeEntity(id = 303, parentId = 302, canonicalName = "Dinner"),
            ActivityNodeEntity(id = 304, parentId = null, canonicalName = "Self"),
            ActivityNodeEntity(id = 305, parentId = 304, canonicalName = "Restroom"),
            ActivityNodeEntity(id = 306, parentId = 305, canonicalName = "Pooping"),
            ActivityNodeEntity(id = 307, parentId = null, canonicalName = "Bobby"),
            ActivityNodeEntity(id = 308, parentId = 307, canonicalName = "Playing"),
            ActivityNodeEntity(id = 309, parentId = 308, canonicalName = "Minecraft")
        )
        else -> emptyList()
    }

    private fun presetActives(preset: String): List<TimeEntryEntity> = when (preset) {
        "ACTIVE_BOBBY_BALLPIT" -> listOf(
            TimeEntryEntity(
                id = 501L,
                nodeId = 203L,
                rawTranscript = "我同Bobby去波波池玩",
                startEpochMs = fixedNow.minusMinutes(30).toInstant().toEpochMilli(),
                endEpochMs = null,
                zoneId = zone.id,
                localeTag = "en-US"
            )
        )
        "MULTI_ACTIVE_3" -> listOf(
            TimeEntryEntity(601L, 303L, "買緊晚餐畀我太太", fixedNow.minusMinutes(5).toInstant().toEpochMilli(), null, zone.id, "en-US"),
            TimeEntryEntity(602L, 306L, "去廁所", fixedNow.minusMinutes(10).toInstant().toEpochMilli(), null, zone.id, "en-US"),
            TimeEntryEntity(603L, 309L, "Playing Minecraft with Bobby", fixedNow.minusMinutes(20).toInstant().toEpochMilli(), null, zone.id, "en-US")
        )
        else -> emptyList()
    }

    private class StubDao : TimeTrackerDao {
        override fun observeAllNodes(): Flow<List<ActivityNodeEntity>> = flowOf(emptyList())
        override suspend fun getAllNodes(): List<ActivityNodeEntity> = emptyList()
        override suspend fun insertNode(node: ActivityNodeEntity): Long = 1L
        override suspend fun updateNode(node: ActivityNodeEntity) = Unit
        override suspend fun getReferencedNodeIds(): List<Long> = emptyList()
        override suspend fun deleteNodesByIds(nodeIds: List<Long>) = Unit
        override fun observeActiveEntries(): Flow<List<TimeEntryEntity>> = flowOf(emptyList())
        override suspend fun getActiveEntries(): List<TimeEntryEntity> = emptyList()
        override suspend fun completeEntry(entryId: Long, endEpochMs: Long, updatedTranscript: String, updatedDebugTraceJson: String) = Unit
        override suspend fun updateEntryNode(entryId: Long, newNodeId: Long) = Unit
        override fun observeEntriesInRange(fromEpochMs: Long, toEpochMs: Long): Flow<List<TimeEntryEntity>> = flowOf(emptyList())
        override suspend fun getEntriesInRange(fromEpochMs: Long, toEpochMs: Long): List<TimeEntryEntity> = emptyList()
        override fun observeRecentEntries(limit: Int): Flow<List<TimeEntryEntity>> = flowOf(emptyList())
        override suspend fun insertEntry(entry: TimeEntryEntity): Long = 1L
        override suspend fun deleteEntry(entryId: Long) = Unit
        override suspend fun insertLog(log: AppLogEntity): Long = 1L
        override fun observeLogs(level: String, query: String, limit: Int): Flow<List<AppLogEntity>> = flowOf(emptyList())
        override suspend fun clearLogs() = Unit
    }
}
