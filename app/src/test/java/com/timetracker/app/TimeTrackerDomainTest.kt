package com.timetracker.app

import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.data.local.TimeTrackerDao
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.LlmTransport
import com.timetracker.app.domain.RecommendationEngine
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.TreeAction
import com.timetracker.app.domain.VoiceIntent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class TimeTrackerDomainTest {

    private val testZone = ZoneId.of("America/Los_Angeles")
    private val fixedNow = ZonedDateTime.of(2026, 11, 28, 15, 0, 0, 0, testZone)

    @Test
    fun llmSemanticEngine_handlesMultilingualStartMergeAndEnd() = runTest {
        val fakeDao = InMemoryDao()
        var cannedJson = """
            {
              "intent": "START",
              "activityPhrase": "play in 波波池 with my son",
              "startTimeIso": "2026-11-28T15:00:00-08:00",
              "endTimeIso": null,
              "matchedActiveEntryId": null,
              "treeAction": "CREATE_NEW_BRANCH",
              "targetLeafId": null,
              "targetParentId": null,
              "parentName": "Parenting",
              "leafName": "Ball Pit Play",
              "reasoning": "波波池 means ball pit; playing with son belongs under Parenting."
            }
        """.trimIndent()

        val fakeTransport = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = cannedJson
        }
        val engine = LlmSemanticEngine(fakeDao, fakeTransport)

        // 1. Mixed-language START ("play in 波波池 with my son") dynamically grows Parenting -> Ball Pit Play
        val startResult = engine.interpretUtterance(
            apiKey = "test-key",
            transcript = "play in 波波池 with my son",
            activeEntries = emptyList(),
            existingNodes = fakeDao.getAllNodes(),
            now = fixedNow,
            zoneId = testZone,
            locale = Locale.US
        ).getOrThrow()
        assertEquals(VoiceIntent.START, startResult.intent)
        val created = engine.persistTreeDecision(startResult, startResult.activityPhrase)
        assertEquals("Parenting", created.parentNode.canonicalName)
        assertEquals("Ball Pit Play", created.leafNode.canonicalName)
        assertEquals(TreeAction.CREATE_NEW_BRANCH, created.action)

        // 2. Later differently-worded phrase ("ball pit with my boy") merges into the EXACT SAME leaf node
        cannedJson = """
            {
              "intent": "START",
              "activityPhrase": "ball pit with my boy",
              "startTimeIso": "2026-11-28T16:00:00-08:00",
              "endTimeIso": null,
              "matchedActiveEntryId": null,
              "treeAction": "MERGE_EXISTING_LEAF",
              "targetLeafId": ${created.leafNode.id},
              "targetParentId": ${created.parentNode.id},
              "parentName": "Parenting",
              "leafName": "Ball Pit Play",
              "reasoning": "Semantically identical to Ball Pit Play (波波池)."
            }
        """.trimIndent()

        val mergeResult = engine.interpretUtterance(
            apiKey = "test-key",
            transcript = "ball pit with my boy",
            activeEntries = emptyList(),
            existingNodes = fakeDao.getAllNodes(),
            now = fixedNow,
            zoneId = testZone,
            locale = Locale.US
        ).getOrThrow()
        val merged = engine.persistTreeDecision(mergeResult, mergeResult.activityPhrase)
        assertEquals(created.leafNode.id, merged.leafNode.id)
        assertEquals(TreeAction.MERGE_EXISTING_LEAF, merged.action)
        assertTrue(merged.leafNode.aliases.contains("ball pit with my boy"))
        assertTrue(merged.leafNode.aliases.contains("play in 波波池 with my son"))

        // 3. Separate multilingual END ("玩完波波池了") matches the active entry ID
        cannedJson = """
            {
              "intent": "END",
              "activityPhrase": "Ball Pit Play",
              "startTimeIso": "2026-11-28T15:00:00-08:00",
              "endTimeIso": "2026-11-28T15:45:00-08:00",
              "matchedActiveEntryId": 99,
              "treeAction": "MERGE_EXISTING_LEAF",
              "targetLeafId": ${created.leafNode.id},
              "targetParentId": ${created.parentNode.id},
              "parentName": "Parenting",
              "leafName": "Ball Pit Play",
              "reasoning": "User finished playing in the ball pit."
            }
        """.trimIndent()
        val activeEntry = TimeEntryEntity(
            id = 99L,
            nodeId = created.leafNode.id,
            rawTranscript = "play in 波波池 with my son",
            startEpochMs = fixedNow.toInstant().toEpochMilli(),
            endEpochMs = null,
            zoneId = testZone.id,
            localeTag = "en-US"
        )
        val endResult = engine.interpretUtterance(
            apiKey = "test-key",
            transcript = "玩完波波池了",
            activeEntries = listOf(activeEntry),
            existingNodes = fakeDao.getAllNodes(),
            now = fixedNow.plusMinutes(45),
            zoneId = testZone,
            locale = Locale.US
        ).getOrThrow()
        assertEquals(VoiceIntent.END, endResult.intent)
        assertEquals(99L, endResult.matchedActiveEntryId)
    }

    @Test
    fun analyticsAndRecommender_produceFactualMetricsWithUntrackedSlice() {
        val rootBaby = ActivityNodeEntity(id = 1, parentId = null, canonicalName = "Baby Sitting")
        val leafFeed = ActivityNodeEntity(id = 2, parentId = 1, canonicalName = "Feeding Baby", aliases = "feeding baby,baby eating")
        val leafCuddle = ActivityNodeEntity(id = 3, parentId = 1, canonicalName = "Cuddling Baby to Sleep")
        val rootWork = ActivityNodeEntity(id = 4, parentId = null, canonicalName = "Work")
        val leafCode = ActivityNodeEntity(id = 5, parentId = 4, canonicalName = "Deep Work Coding")
        val nodes = listOf(rootBaby, leafFeed, leafCuddle, rootWork, leafCode)

        val day = LocalDate.of(2026, 11, 28)
        fun entry(id: Long, nodeId: Long, h1: Int, m1: Int, h2: Int, m2: Int) = TimeEntryEntity(
            id = id,
            nodeId = nodeId,
            rawTranscript = "test",
            startEpochMs = day.atTime(h1, m1).atZone(testZone).toInstant().toEpochMilli(),
            endEpochMs = day.atTime(h2, m2).atZone(testZone).toInstant().toEpochMilli(),
            zoneId = testZone.id,
            localeTag = "en-US"
        )

        val entries = listOf(
            entry(1, 2, 8, 0, 8, 30),   // 30m feeding
            entry(2, 5, 9, 0, 11, 0),   // 120m coding (> 90m unbroken)
            entry(3, 3, 22, 30, 23, 0)  // 30m late-night cuddling
        )

        val analytics = TimeWindowAnalytics.analyze(entries, nodes, TimeWindowPreset.DAILY, testZone, 24L * 60L)
        assertEquals(180L, analytics.totalMinutes)
        assertEquals(1440L, analytics.windowTotalMinutes)
        assertEquals(1260L, analytics.untrackedMinutes)
        assertEquals(3, analytics.sessionCount)
        assertEquals("Work", analytics.topCategoryName)
        assertEquals(2, analytics.treeBranches.size)
        assertEquals(3, analytics.categorySlices.size)
        val untrackedSlice = analytics.categorySlices.first { it.rootNodeId == TimeWindowAnalytics.UNTRACKED_NODE_ID }
        assertEquals(1260L, untrackedSlice.totalMinutes)
        assertEquals(1260f / 1440f, untrackedSlice.percentage, 0.001f)

        val recommender = RecommendationEngine()
        val snap = recommender.buildFactualSnapshot(entries, nodes, testZone)
        assertEquals(1, snap.longUnbrokenSessionsCount)
        assertEquals(1, snap.lateNightSessionsCount)

        val recs = recommender.generateOnDeviceRecommendations(snap)
        assertTrue(recs.any { it.title.contains("90") || it.title.contains("Unbroken") })
        assertTrue(recs.any { it.title.contains("Late-Night") })
    }

    private class InMemoryDao : TimeTrackerDao {
        private var nextNodeId = 1L
        private val nodes = mutableListOf<ActivityNodeEntity>()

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

        override fun observeActiveEntries(): Flow<List<TimeEntryEntity>> = flowOf(emptyList())
        override suspend fun getActiveEntries(): List<TimeEntryEntity> = emptyList()
        override suspend fun completeEntry(entryId: Long, endEpochMs: Long, updatedTranscript: String) = Unit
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
