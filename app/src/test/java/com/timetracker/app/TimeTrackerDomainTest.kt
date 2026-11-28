package com.timetracker.app

import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.data.local.TimeTrackerDao
import com.timetracker.app.domain.ActivityTreeCategorizer
import com.timetracker.app.domain.MatchType
import com.timetracker.app.domain.ParseResult
import com.timetracker.app.domain.RecommendationEngine
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.VoiceInputParser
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
    fun voiceParser_parsesExplicitTimeRangeAndDuration() {
        val parser = VoiceInputParser()

        val r1 = parser.parse("Feeding baby from 9:00 AM to 9:30 AM", fixedNow, testZone, Locale.US)
        assertTrue(r1 is ParseResult.Success)
        val p1 = (r1 as ParseResult.Success).parsed
        assertEquals("Feeding baby", p1.activityPhrase)
        assertEquals(30L, (p1.endEpochMs - p1.startEpochMs) / 60_000L)
        assertEquals("America/Los_Angeles", p1.zoneId)

        val r2 = parser.parse("Cuddling baby to sleep 14:00 to 14:35", fixedNow, testZone, Locale.US)
        assertTrue(r2 is ParseResult.Success)
        val p2 = (r2 as ParseResult.Success).parsed
        assertEquals("Cuddling baby to sleep", p2.activityPhrase)
        assertEquals(35L, (p2.endEpochMs - p2.startEpochMs) / 60_000L)

        val r3 = parser.parse("Morning walk for 45 minutes", fixedNow, testZone, Locale.US)
        assertTrue(r3 is ParseResult.Success)
        val p3 = (r3 as ParseResult.Success).parsed
        assertEquals("Morning walk", p3.activityPhrase)
        assertEquals(45L, (p3.endEpochMs - p3.startEpochMs) / 60_000L)
    }

    @Test
    fun voiceParser_parsesSeparateStartAndEndCommands() {
        val parser = VoiceInputParser()

        val startNow = parser.parse("Start feeding baby", fixedNow, testZone, Locale.US)
        assertTrue(startNow is ParseResult.StartActivity)
        assertEquals("feeding baby", (startNow as ParseResult.StartActivity).activityPhrase)
        assertEquals(fixedNow.toInstant().toEpochMilli(), startNow.startEpochMs)

        val startAtTime = parser.parse("Feeding baby at 2:15 PM", fixedNow, testZone, Locale.US)
        assertTrue(startAtTime is ParseResult.StartActivity)
        assertEquals("Feeding baby", (startAtTime as ParseResult.StartActivity).activityPhrase)
        assertEquals(
            ZonedDateTime.of(2026, 11, 28, 14, 15, 0, 0, testZone).toInstant().toEpochMilli(),
            startAtTime.startEpochMs
        )

        val endGeneric = parser.parse("Done", fixedNow, testZone, Locale.US)
        assertTrue(endGeneric is ParseResult.EndActivity)
        assertEquals(null, (endGeneric as ParseResult.EndActivity).activityPhrase)

        val endNamed = parser.parse("Finished feeding baby at 2:45 PM", fixedNow, testZone, Locale.US)
        assertTrue(endNamed is ParseResult.EndActivity)
        assertEquals("feeding baby", (endNamed as ParseResult.EndActivity).activityPhrase)
        assertEquals(
            ZonedDateTime.of(2026, 11, 28, 14, 45, 0, 0, testZone).toInstant().toEpochMilli(),
            endNamed.endEpochMs
        )
    }

    @Test
    fun categorizer_groupsBabyActivitiesAndMergesSynonymsAndGrowsDynamically() = runTest {
        val fakeDao = InMemoryDao()
        val categorizer = ActivityTreeCategorizer(fakeDao)

        // 1. "feeding baby" creates Baby Sitting -> Feeding Baby
        val feedOutcome = categorizer.categorizeAndPersist("feeding baby")
        assertEquals("Baby Sitting", feedOutcome.parentNode.canonicalName)
        assertEquals("Feeding Baby", feedOutcome.leafNode.canonicalName)
        assertEquals(MatchType.NEW_BRANCH_AND_LEAF, feedOutcome.matchType)

        // 2. "baby eating" merges into the EXACT SAME leaf node
        val eatOutcome = categorizer.categorizeAndPersist("baby eating")
        assertEquals(feedOutcome.parentNode.id, eatOutcome.parentNode.id)
        assertEquals(feedOutcome.leafNode.id, eatOutcome.leafNode.id)
        assertEquals(MatchType.SEMANTIC_MERGED_NODE, eatOutcome.matchType)
        assertTrue(eatOutcome.leafNode.aliases.contains("baby eating"))

        // 3. "cuddling baby to sleep" adds a sibling leaf under "Baby Sitting"
        val cuddleOutcome = categorizer.categorizeAndPersist("cuddling baby to sleep")
        assertEquals(feedOutcome.parentNode.id, cuddleOutcome.parentNode.id)
        assertEquals("Cuddling Baby To Sleep", cuddleOutcome.leafNode.canonicalName)
        assertEquals(MatchType.NEW_LEAF_UNDER_EXISTING_PARENT, cuddleOutcome.matchType)

        // 4. Unseen domain dynamically grows a new branch & leaf
        val violinOutcome = categorizer.categorizeAndPersist("practicing violin")
        assertEquals(MatchType.NEW_BRANCH_AND_LEAF, violinOutcome.matchType)
        assertTrue(violinOutcome.parentNode.id != feedOutcome.parentNode.id)
    }

    @Test
    fun analyticsAndRecommender_produceFactualMetricsAndGroundedInsights() {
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
        // Slices include 2 tracked branches + 1 Untracked slice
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
