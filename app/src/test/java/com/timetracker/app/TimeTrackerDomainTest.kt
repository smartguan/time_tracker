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
    fun llmSemanticEngine_classifies3LevelAttentionTreeAndMergesMultilingual() = runTest {
        val fakeDao = InMemoryDao()
        var cannedJson = """
            {
              "intent": "START",
              "activityPhrase": "play in 波波池 with my son",
              "startTimeIso": "2026-11-28T15:00:00-08:00",
              "endTimeIso": null,
              "matchedActiveEntryId": null,
              "treeAction": "ADD_TO_TREE",
              "mergeLeafId": null,
              "level1People": "Son",
              "level2Action": "Playing",
              "level3Detail": "Ball pit",
              "reasoning": "波波池 means ball pit; attention paid to Son."
            }
        """.trimIndent()

        val fakeTransport = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = cannedJson
        }
        val engine = LlmSemanticEngine(fakeDao, fakeTransport)

        // 1. Mixed-language START ("play in 波波池 with my son") -> Son -> Playing -> Ball pit
        val startResult = engine.interpretUtterance(
            mode = AiEngineMode.CLOUD_FLASH_LITE,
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
        assertEquals("Son", created.peopleNode.canonicalName)
        assertEquals("Playing", created.actionNode.canonicalName)
        assertEquals("Ball pit", created.detailNode.canonicalName)
        assertEquals("Son → Playing → Ball pit", created.fullPath)

        // 2. Differently worded phrase ("ball pit with my boy") merges onto the EXACT SAME Level 3 node
        cannedJson = """
            {
              "intent": "START",
              "activityPhrase": "ball pit with my boy",
              "startTimeIso": "2026-11-28T16:00:00-08:00",
              "endTimeIso": null,
              "matchedActiveEntryId": null,
              "treeAction": "MERGE_EXISTING_LEAF",
              "mergeLeafId": ${created.detailNode.id},
              "level1People": "Son",
              "level2Action": "Playing",
              "level3Detail": "Ball pit",
              "reasoning": "Same activity as 波波池."
            }
        """.trimIndent()

        val mergeResult = engine.interpretUtterance(
            mode = AiEngineMode.CLOUD_FLASH_LITE,
            apiKey = "test-key",
            transcript = "ball pit with my boy",
            activeEntries = emptyList(),
            existingNodes = fakeDao.getAllNodes(),
            now = fixedNow,
            zoneId = testZone,
            locale = Locale.US
        ).getOrThrow()
        val merged = engine.persistTreeDecision(mergeResult, mergeResult.activityPhrase)
        assertEquals(created.detailNode.id, merged.detailNode.id)
        assertEquals(TreeAction.MERGE_EXISTING_LEAF, merged.action)
        assertTrue(merged.detailNode.aliases.contains("ball pit with my boy"))
        assertTrue(merged.detailNode.aliases.contains("play in 波波池 with my son"))
    }

    @Test
    fun analyticsAndRecommender_aggregate3LevelAttentionTreeWithUntrackedSlice() {
        val son = ActivityNodeEntity(id = 1, parentId = null, canonicalName = "Son")
        val feeding = ActivityNodeEntity(id = 2, parentId = 1, canonicalName = "Feeding")
        val milk = ActivityNodeEntity(id = 3, parentId = 2, canonicalName = "Bottle milk", aliases = "feeding baby,baby eating")
        val soothing = ActivityNodeEntity(id = 4, parentId = 1, canonicalName = "Sleep Soothing")
        val cuddle = ActivityNodeEntity(id = 5, parentId = 4, canonicalName = "Cuddling to sleep")

        val self = ActivityNodeEntity(id = 6, parentId = null, canonicalName = "Self")
        val coding = ActivityNodeEntity(id = 7, parentId = 6, canonicalName = "Coding")
        val appDetail = ActivityNodeEntity(id = 8, parentId = 7, canonicalName = "Attention Tracker app")

        val nodes = listOf(son, feeding, milk, soothing, cuddle, self, coding, appDetail)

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
            entry(1, 3, 8, 0, 8, 30),   // 30m Son -> Feeding -> Bottle milk
            entry(2, 8, 9, 0, 11, 0),   // 120m Self -> Coding -> Attention Tracker app (> 90m)
            entry(3, 5, 22, 30, 23, 0)  // 30m Son -> Sleep Soothing -> Cuddling to sleep (late-night)
        )

        val analytics = TimeWindowAnalytics.analyze(entries, nodes, TimeWindowPreset.DAILY, testZone, 24L * 60L)
        assertEquals(180L, analytics.totalMinutes)
        assertEquals(1440L, analytics.windowTotalMinutes)
        assertEquals(1260L, analytics.untrackedMinutes)
        assertEquals(3, analytics.sessionCount)
        assertEquals("Self", analytics.topCategoryName)
        assertEquals(2, analytics.treeBranches.size) // Self & Son

        val sonBranch = analytics.treeBranches.first { it.name == "Son" }
        assertEquals(60L, sonBranch.totalMinutes)
        assertEquals(2, sonBranch.actions.size) // Feeding & Sleep Soothing

        val untrackedSlice = analytics.categorySlices.first { it.rootNodeId == TimeWindowAnalytics.UNTRACKED_NODE_ID }
        assertEquals(1260L, untrackedSlice.totalMinutes)
        assertEquals(1260f / 1440f, untrackedSlice.percentage, 0.001f)

        val recommender = RecommendationEngine()
        val snap = recommender.buildFactualSnapshot(entries, nodes, testZone)
        assertEquals(1, snap.longUnbrokenSessionsCount)
        assertEquals(1, snap.lateNightSessionsCount)
    }

    @Test
    fun pruneUnreferencedNodes_removesOrphanedPeopleActionDetailTree() = runTest {
        val dao = InMemoryDao()
        val fakeTransport = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = "{}"
        }
        val engine = LlmSemanticEngine(dao, fakeTransport)

        // Create Barbie -> Sleeping -> Sleep and Bobby -> Playing -> Minecraft
        val barbie = dao.insertNode(ActivityNodeEntity(parentId = null, canonicalName = "Barbie"))
        val barbieSleepAction = dao.insertNode(ActivityNodeEntity(parentId = barbie, canonicalName = "Sleeping"))
        val barbieSleepDetail = dao.insertNode(ActivityNodeEntity(parentId = barbieSleepAction, canonicalName = "Sleep"))

        val bobby = dao.insertNode(ActivityNodeEntity(parentId = null, canonicalName = "Bobby"))
        val bobbyPlayAction = dao.insertNode(ActivityNodeEntity(parentId = bobby, canonicalName = "Playing"))
        val bobbyMinecraftDetail = dao.insertNode(ActivityNodeEntity(parentId = bobbyPlayAction, canonicalName = "Minecraft"))

        // Entry initially points to Barbie -> Sleeping -> Sleep
        val entryId = dao.insertEntry(
            TimeEntryEntity(
                nodeId = barbieSleepDetail,
                rawTranscript = "taking Barbie to sleep",
                startEpochMs = 1_000L,
                endEpochMs = 61_000L,
                zoneId = testZone.id,
                localeTag = "en-US"
            )
        )
        // Reassign entry to Bobby -> Playing -> Minecraft, leaving Barbie completely unreferenced
        dao.updateEntryNode(entryId, bobbyMinecraftDetail)

        val removedCount = engine.pruneUnreferencedNodes()
        assertEquals(3, removedCount)
        val remainingNames = dao.getAllNodes().map { it.canonicalName }
        assertTrue("Bobby" in remainingNames)
        assertTrue("Playing" in remainingNames)
        assertTrue("Minecraft" in remainingNames)
        assertTrue("Barbie" !in remainingNames)
    }

    @Test
    fun multiPeopleActivity_canonicalizesAndSplitsTimeEvenlyInObserve() {
        assertEquals("Bobby & Self", com.timetracker.app.domain.canonicalizePeopleLabel("Self, Bobby"))
        assertEquals("Bobby & Self", com.timetracker.app.domain.canonicalizePeopleLabel("myself and Bobby".replace("myself", "Self")))
        assertEquals("Bobby & Wife & Self", com.timetracker.app.domain.canonicalizePeopleLabel("Self + Wife, Bobby"))

        val nodes = listOf(
            ActivityNodeEntity(id = 1, parentId = null, canonicalName = "Bobby & Self", colorHex = 0xFF3B82F6),
            ActivityNodeEntity(id = 2, parentId = 1, canonicalName = "Cooking", colorHex = 0xFF3B82F6),
            ActivityNodeEntity(id = 3, parentId = 2, canonicalName = "Breakfast", colorHex = 0xFF3B82F6),
            ActivityNodeEntity(id = 4, parentId = null, canonicalName = "Bobby", colorHex = 0xFFEC4899),
            ActivityNodeEntity(id = 5, parentId = 4, canonicalName = "Playing", colorHex = 0xFFEC4899),
            ActivityNodeEntity(id = 6, parentId = 5, canonicalName = "Minecraft", colorHex = 0xFFEC4899)
        )
        val entries = listOf(
            TimeEntryEntity(
                id = 10,
                nodeId = 3, // Bobby & Self -> Cooking -> Breakfast (20m => 10m Bobby + 10m Self)
                rawTranscript = "Cooking breakfast for myself and Bobby",
                startEpochMs = fixedNow.withHour(8).withMinute(0).toInstant().toEpochMilli(),
                endEpochMs = fixedNow.withHour(8).withMinute(20).toInstant().toEpochMilli(),
                zoneId = testZone.id,
                localeTag = "en-US"
            ),
            TimeEntryEntity(
                id = 11,
                nodeId = 6, // Bobby -> Playing -> Minecraft (30m)
                rawTranscript = "Playing Minecraft with Bobby",
                startEpochMs = fixedNow.withHour(9).withMinute(0).toInstant().toEpochMilli(),
                endEpochMs = fixedNow.withHour(9).withMinute(30).toInstant().toEpochMilli(),
                zoneId = testZone.id,
                localeTag = "en-US"
            )
        )

        val analytics = TimeWindowAnalytics.analyze(entries, nodes, TimeWindowPreset.DAILY, testZone, 1440L)
        assertEquals(50L, analytics.totalMinutes)
        assertEquals(1390L, analytics.untrackedMinutes)
        assertEquals(2, analytics.treeBranches.size) // Bobby (40m) and Self (10m)

        val bobbyBranch = analytics.treeBranches.first { it.name == "Bobby" }
        val selfBranch = analytics.treeBranches.first { it.name == "Self" }
        assertEquals(40L, bobbyBranch.totalMinutes)
        assertEquals(10L, selfBranch.totalMinutes)
        assertEquals(2, bobbyBranch.actions.size) // Playing (30m) + Cooking (10m)
        assertEquals(1, selfBranch.actions.size) // Cooking (10m)
    }

    @Test
    fun persistTreeDecision_doesNotMergeAcrossDifferentPeople() = runTest {
        val dao = InMemoryDao()
        val selfNode = dao.insertNode(ActivityNodeEntity(id = 14, parentId = null, canonicalName = "Self"))
        val cookingNode = dao.insertNode(ActivityNodeEntity(id = 15, parentId = selfNode, canonicalName = "Cooking"))
        val breakfastLeaf = dao.insertNode(ActivityNodeEntity(id = 16, parentId = cookingNode, canonicalName = "Breakfast"))

        val engine = LlmSemanticEngine(
            dao = dao,
            transport = object : LlmTransport {
                override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = "{}"
            }
        )

        // Exact scenario from debug log: LLM returns MERGE_EXISTING_LEAF pointing to Self's leaf (id=16)
        // while level1People is "Bobby & Self". Must NOT collapse into Self!
        val interp = com.timetracker.app.domain.LlmInterpretation(
            intent = VoiceIntent.START,
            activityPhrase = "cooking breakfast for Bobby and myself",
            startEpochMs = 1_000L,
            endEpochMs = null,
            matchedActiveEntryId = null,
            treeAction = TreeAction.MERGE_EXISTING_LEAF,
            mergeLeafId = breakfastLeaf,
            level1People = "Bobby & Self",
            level2Action = "Cooking",
            level3Detail = "Breakfast",
            reasoning = "Expanding breakfast to include Bobby"
        )

        val outcome = engine.persistTreeDecision(interp, interp.activityPhrase)
        assertEquals("Bobby & Self → Cooking → Breakfast", outcome.fullPath)
        assertEquals("Bobby & Self", outcome.peopleNode.canonicalName)
        assertTrue(outcome.detailNode.id != breakfastLeaf)
    }

    private class InMemoryDao : TimeTrackerDao {
        private var nextNodeId = 1L
        private var nextEntryId = 1L
        private val nodes = mutableListOf<ActivityNodeEntity>()
        private val entries = mutableListOf<TimeEntryEntity>()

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

        override suspend fun getReferencedNodeIds(): List<Long> = entries.map { it.nodeId }.distinct()

        override suspend fun deleteNodesByIds(nodeIds: List<Long>) {
            val toDelete = nodeIds.toSet()
            nodes.removeAll { it.id in toDelete }
        }

        override fun observeActiveEntries(): Flow<List<TimeEntryEntity>> = flowOf(entries.filter { it.endEpochMs == null })
        override suspend fun getActiveEntries(): List<TimeEntryEntity> = entries.filter { it.endEpochMs == null }
        override suspend fun completeEntry(entryId: Long, endEpochMs: Long, updatedTranscript: String, updatedDebugTraceJson: String) = Unit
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
