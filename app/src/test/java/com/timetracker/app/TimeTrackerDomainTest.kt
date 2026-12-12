package com.timetracker.app

import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.InMemoryAttentionStore
import com.timetracker.app.data.local.JsonFileAttentionStore
import com.timetracker.app.data.local.PersonDocument
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.LlmTransport
import com.timetracker.app.domain.RecommendationEngine
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.VoiceIntent
import com.timetracker.app.domain.canonicalizePeopleLabel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class TimeTrackerDomainTest {

    private val testZone = ZoneId.of("America/Los_Angeles")
    private val fixedNow = ZonedDateTime.of(2026, 11, 28, 15, 0, 0, 0, testZone)

    @Test
    fun llmSemanticEngine_classifiesMultiPeopleAndResolvesPersons() = runTest {
        val store = InMemoryAttentionStore()
        val cannedJson = """
            {
              "intent": "START",
              "activityPhrase": "cooking breakfast for myself and Bobby",
              "startTimeIso": "2026-11-28T15:00:00-08:00",
              "endTimeIso": null,
              "matchedActiveActivityId": null,
              "people": ["Bobby", "Self"],
              "actionType": "Cooking",
              "details": "Breakfast",
              "reasoning": "Cooking breakfast serves both Bobby and Self."
            }
        """.trimIndent()

        val fakeTransport = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = cannedJson
        }
        val engine = LlmSemanticEngine(store, fakeTransport)

        val result = engine.interpretUtterance(
            mode = AiEngineMode.CLOUD_FLASH_LITE,
            apiKey = "test-key",
            transcript = "cooking breakfast for myself and Bobby",
            activeActivities = emptyList(),
            existingPersons = emptyList(),
            now = fixedNow,
            zoneId = testZone,
            locale = Locale.US
        ).getOrThrow()

        assertEquals(VoiceIntent.START, result.intent)
        assertEquals(listOf("Bobby", "Self"), result.people)
        assertEquals("Cooking", result.actionType)
        assertEquals("Breakfast", result.details)
        assertEquals("Bobby & Self → Cooking → Breakfast", result.displayPath)

        val resolvedPersons = engine.resolveOrCreatePersons(result.people)
        assertEquals(2, resolvedPersons.size)
        assertEquals(2, store.getPersons().size)
        assertEquals("Self", resolvedPersons.first { it.name == "Self" }.relationshipToUser)
    }

    @Test
    fun analyticsAndRecommendations_attributesFullDurationToAllParticipatingPeople() {
        val bobby = PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son", colorHex = 0xFFEC4899L)
        val self = PersonDocument(id = "p-self", name = "Seth", relationshipToUser = "Self", colorHex = 0xFF3B82F6L)
        val persons = listOf(bobby, self)

        val activities = listOf(
            // 20m Eating Breakfast for Bobby & Seth => full 20m for Bobby AND full 20m for Seth
            AttentionActivityDocument(
                id = "a-1",
                personIds = listOf(bobby.id, self.id),
                actionType = "Eating",
                details = "Breakfast",
                originalUtterance = "同bobby一齊食早餐",
                startTimestampUtc = fixedNow.withHour(8).withMinute(0).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.withHour(8).withMinute(20).toInstant().toEpochMilli(),
                zoneId = testZone.id
            ),
            // 120m Work (long unbroken session > 90m)
            AttentionActivityDocument(
                id = "a-2",
                personIds = listOf(self.id),
                actionType = "Work",
                details = "Company tasks",
                originalUtterance = "做公司d野",
                startTimestampUtc = fixedNow.withHour(9).withMinute(0).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.withHour(11).withMinute(0).toInstant().toEpochMilli(),
                zoneId = testZone.id
            ),
            // 30m Late-night Sleep Soothing for Bobby
            AttentionActivityDocument(
                id = "a-3",
                personIds = listOf(bobby.id),
                actionType = "Sleeping",
                details = "Sleep soothing",
                originalUtterance = "Taking Bobby to sleep",
                startTimestampUtc = fixedNow.withHour(22).withMinute(30).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.withHour(23).withMinute(0).toInstant().toEpochMilli(),
                zoneId = testZone.id
            )
        )

        val analytics = TimeWindowAnalytics.analyze(activities, persons, TimeWindowPreset.DAILY, testZone, 1440L)
        assertEquals(170L, analytics.totalMinutes)
        assertEquals(1440L, analytics.windowTotalMinutes)
        assertEquals(1270L, analytics.untrackedMinutes)
        assertEquals(3, analytics.sessionCount)
        assertEquals(2, analytics.treeBranches.size)

        val selfBranch = analytics.treeBranches.first { it.name == "Seth" }
        val bobbyBranch = analytics.treeBranches.first { it.name == "Bobby" }
        assertEquals(140L, selfBranch.totalMinutes) // 120m Work + full 20m Breakfast
        assertEquals(50L, bobbyBranch.totalMinutes) // 30m Sleeping + full 20m Breakfast
        assertEquals(2, selfBranch.actions.size)
        assertEquals(2, bobbyBranch.actions.size)

        val recommender = RecommendationEngine()
        val snap = recommender.buildFactualSnapshot(activities, persons, testZone)
        assertEquals(1, snap.longUnbrokenSessionsCount)
        assertEquals(1, snap.lateNightSessionsCount)

        val morningBucket = analytics.barBuckets.first { it.label.startsWith("Morning") }
        assertEquals(160L, morningBucket.totalMinutes) // 20m Bobby + 140m Seth Attention Given
        assertEquals(20L, morningBucket.segments.first { it.personName == "Bobby" }.minutes)
        assertEquals(140L, morningBucket.segments.first { it.personName == "Seth" }.minutes)
        assertEquals(0xFFEC4899L, morningBucket.segments.first { it.personName == "Bobby" }.colorHex)
        assertEquals(190L, analytics.totalAttentionMinutes) // 140m Seth + 50m Bobby
        assertEquals(1.0f, analytics.categorySlices.sumOf { it.percentage.toDouble() }.toFloat(), 0.001f)
    }

    @Test
    fun overlappingAndMultiPersonSessions_doNotInflateWallClockTrackedTime() {
        val bobby = PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son", colorHex = 0xFF10B981L)
        val wife = PersonDocument(id = "p-wife", name = "Wife", relationshipToUser = "Spouse", colorHex = 0xFFEC4899L)
        // 1h buying groceries for both Bobby and Wife (10:00-11:00) + overlapping 30m phone call (10:30-11:00)
        val activities = listOf(
            AttentionActivityDocument(
                id = "a-groceries",
                personIds = listOf(bobby.id, wife.id),
                actionType = "Shopping",
                details = "Groceries",
                originalUtterance = "Buying groceries for Bobby and Wife",
                startTimestampUtc = fixedNow.withHour(10).withMinute(0).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.withHour(11).withMinute(0).toInstant().toEpochMilli(),
                zoneId = testZone.id
            ),
            AttentionActivityDocument(
                id = "a-overlap",
                personIds = listOf(wife.id),
                actionType = "Calling",
                details = "Phone call",
                originalUtterance = "Calling wife",
                startTimestampUtc = fixedNow.withHour(10).withMinute(30).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.withHour(11).withMinute(0).toInstant().toEpochMilli(),
                zoneId = testZone.id
            )
        )

        val analytics = TimeWindowAnalytics.analyze(activities, listOf(bobby, wife), TimeWindowPreset.DAILY, testZone, 1440L)
        assertEquals(60L, analytics.totalMinutes)           // Exact merged wall-clock: 1h (NOT 1.5h!)
        assertEquals(1380L, analytics.untrackedMinutes)     // Exact remaining 23h
        assertEquals(150L, analytics.totalAttentionMinutes) // 60m Bobby + 90m Wife = 2.5h scaled attention (2.5x)
        assertEquals(2.5f, analytics.attentionMultiplier, 0.01f)
        assertEquals(1.0f, analytics.categorySlices.sumOf { it.percentage.toDouble() }.toFloat(), 0.001f)
    }

    @Test
    fun pruneUnreferencedPersons_removesOrphanedPersonAfterReassignment() = runTest {
        val store = InMemoryAttentionStore()
        val engine = LlmSemanticEngine(
            store = store,
            transport = object : LlmTransport {
                override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = "{}"
            }
        )

        val barbie = PersonDocument(id = "p-barbie", name = "Barbie")
        val bobby = PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son", aliases = listOf("barbie"))
        store.upsertPerson(barbie)
        store.upsertPerson(bobby)

        val act = AttentionActivityDocument(
            id = "a-sleep",
            personIds = listOf(barbie.id),
            actionType = "Sleeping",
            details = "Sleep",
            originalUtterance = "taking Barbie to sleep",
            startTimestampUtc = 1_000L,
            endTimestampUtc = 61_000L
        )
        store.upsertActivity(act)

        // Reassign activity to Bobby and prune
        store.upsertActivity(act.copy(personIds = listOf(bobby.id)))
        val removed = engine.pruneUnreferencedPersons()
        assertEquals(1, removed)
        assertEquals(listOf("Bobby"), store.getPersons().map { it.name })

        // Verify alias "barbie" resolves to Bobby on future inputs
        val resolved = engine.resolveOrCreatePersons(listOf("Barbie"))
        assertEquals(listOf("p-bobby"), resolved.map { it.id })
    }

    @Test
    fun onboardedSelfProfile_resolvesSelfAndIsProtectedFromPruning() = runTest {
        val store = InMemoryAttentionStore()
        val engine = LlmSemanticEngine(
            store = store,
            transport = object : LlmTransport {
                override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = "{}"
            }
        )

        val seth = PersonDocument(
            id = "p-seth",
            name = "Seth",
            relationshipToUser = "Self",
            aliases = listOf("self", "me", "myself", "i")
        )
        store.upsertPerson(seth)

        // Even with 0 activities, Seth (Self) must NOT be pruned
        assertEquals(0, engine.pruneUnreferencedPersons())
        assertEquals(listOf("Seth"), store.getPersons().map { it.name })

        // Resolving "Self" and "Bobby" must map "Self" -> Seth (not create a duplicate "Self")
        val resolved = engine.resolveOrCreatePersons(listOf("Bobby", "Self"))
        assertEquals(listOf("Bobby", "Seth"), resolved.map { it.name })
        assertEquals(2, store.getPersons().size)
    }

    @Test
    fun jsonFileAttentionStore_persistsAndReloadsPersonsAndActivities() = runTest {
        assertEquals("Bobby & Self", canonicalizePeopleLabel("myself and Bobby"))
        val tempDir = Files.createTempDirectory("attention_nosql_test").toFile()
        try {
            val store1 = JsonFileAttentionStore(tempDir)
            val bobby = PersonDocument(
                id = "p-1",
                name = "Bobby",
                relationshipToUser = "Son",
                profilePic = "content://avatar/bobby.png",
                aliases = listOf("barbie")
            )
            val self = PersonDocument(id = "p-2", name = "Self", relationshipToUser = "Self")
            store1.upsertPerson(bobby)
            store1.upsertPerson(self)

            val activity = AttentionActivityDocument(
                id = "act-1",
                personIds = listOf(bobby.id, self.id),
                actionType = "Cooking",
                details = "Breakfast",
                originalUtterance = "cooking breakfast for myself and Bobby",
                startTimestampUtc = 1_700_000_000_000L,
                endTimestampUtc = 1_700_000_900_000L
            )
            store1.upsertActivity(activity)

            // Reload from disk in a fresh JsonFileAttentionStore instance
            val store2 = JsonFileAttentionStore(tempDir)
            assertEquals(2, store2.getPersons().size)
            assertEquals("content://avatar/bobby.png", store2.getPersons().first { it.id == "p-1" }.profilePic)
            assertEquals("Son", store2.getPersons().first { it.id == "p-1" }.relationshipToUser)

            val reloadedAct = store2.getActivities().single()
            assertEquals("act-1", reloadedAct.id)
            assertEquals(listOf("p-1", "p-2"), reloadedAct.personIds)
            assertEquals("Cooking", reloadedAct.actionType)
            assertEquals("Breakfast", reloadedAct.details)
            assertEquals("cooking breakfast for myself and Bobby", reloadedAct.originalUtterance)
            assertEquals(1_700_000_000_000L, reloadedAct.startTimestampUtc)
            assertEquals(1_700_000_900_000L, reloadedAct.endTimestampUtc)
            assertTrue(tempDir.resolve("persons.json").exists())
            assertTrue(tempDir.resolve("attention_activities.json").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun recommendations_recognizesUserSelfAndCapsPercentageAt100() {
        val seth = PersonDocument(id = "p-seth", name = "Seth", relationshipToUser = "Self", colorHex = 0xFF3B82F6L)
        val bobby = PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son", colorHex = 0xFF10B981L)
        val activities = listOf(
            // 3h solo work for Seth
            AttentionActivityDocument(
                id = "a-work",
                personIds = listOf(seth.id),
                actionType = "Work",
                details = "Deep focus",
                originalUtterance = "Working",
                startTimestampUtc = fixedNow.withHour(9).withMinute(0).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.withHour(12).withMinute(0).toInstant().toEpochMilli(),
                zoneId = testZone.id
            ),
            // Overlapping 30m snack for Seth & Bobby (previously caused >100% against wall-clock time)
            AttentionActivityDocument(
                id = "a-snack",
                personIds = listOf(seth.id, bobby.id),
                actionType = "Eating",
                details = "Snack",
                originalUtterance = "Snack with Bobby",
                startTimestampUtc = fixedNow.withHour(11).withMinute(30).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.withHour(12).withMinute(0).toInstant().toEpochMilli(),
                zoneId = testZone.id
            )
        )

        val engine = RecommendationEngine()
        val snap = engine.buildFactualSnapshot(activities, listOf(seth, bobby), testZone)
        assertEquals("Seth", snap.userSelfName)
        assertEquals("Seth", snap.topCategoryName)
        assertTrue(snap.topCategoryIsSelf)
        assertTrue(snap.topCategoryPercent in 70..100)

        val recs = engine.generateOnDeviceRecommendations(snap)
        assertTrue(recs.any { it.title == "Most Attention Spent on Solo Activities" })
        assertTrue(recs.none { it.actionableIdea.contains("outside \"Seth\"", ignoreCase = true) })
    }

    @Test
    fun activityAndRecommendationMetrics_persistAndComputeDailyAverages() = runTest {
        val tempDir = Files.createTempDirectory("attention_metrics_test").toFile()
        try {
            val store1 = JsonFileAttentionStore(tempDir)
            val day1Start = fixedNow.withHour(9).withMinute(0).toInstant().toEpochMilli()
            val day1End = fixedNow.withHour(10).withMinute(0).toInstant().toEpochMilli()
            val day2Start = fixedNow.plusDays(1).withHour(14).withMinute(0).toInstant().toEpochMilli()

            store1.upsertActivityMetric(
                com.timetracker.app.data.local.ActivityMetricDocument(
                    activityId = "act-1",
                    startLlmTokenCount = 600,
                    startLlmInputTokens = 500,
                    startLlmOutputTokens = 100,
                    endLlmTokenCount = 400,
                    endLlmInputTokens = 320,
                    endLlmOutputTokens = 80,
                    startEstimatedCostUsd = 0.00009,
                    endEstimatedCostUsd = 0.000064,
                    startProcessingStartTs = day1Start,
                    startProcessingEndTs = day1Start + 1200L,
                    endProcessingStartTs = day1End,
                    endProcessingEndTs = day1End + 800L,
                    engineMode = AiEngineMode.CLOUD_FLASH_LITE.name,
                    modelName = "gemini-3.5-flash-lite",
                    createdAtUtc = day1Start
                )
            )
            store1.insertRecommendationMetric(
                com.timetracker.app.data.local.RecommendationMetricDocument(
                    createdAtUtc = day2Start,
                    engineMode = AiEngineMode.CLOUD_FLASH_LITE.name,
                    modelName = "gemini-3.5-flash-lite",
                    llmInputTokens = 800,
                    llmOutputTokens = 200,
                    llmTokenCount = 1000,
                    estimatedCostUsd = 0.00016,
                    processingStartTs = day2Start,
                    processingEndTs = day2Start + 1600L
                )
            )
            store1.insertBatterySample(
                com.timetracker.app.data.local.BatteryUsageSampleDocument(
                    dateIso = "2026-11-28",
                    startTimestampUtc = day1Start,
                    endTimestampUtc = day1Start + 60_000L,
                    deltaPercent = 0.4,
                    deltaMah = 20.0
                )
            )
            store1.insertBatterySample(
                com.timetracker.app.data.local.BatteryUsageSampleDocument(
                    dateIso = "2026-11-29",
                    startTimestampUtc = day2Start,
                    endTimestampUtc = day2Start + 60_000L,
                    deltaPercent = 0.6,
                    deltaMah = 30.0
                )
            )

            // Reload from disk in a fresh store instance
            val store2 = JsonFileAttentionStore(tempDir)
            assertEquals(1, store2.getActivityMetrics().size)
            assertEquals(400, store2.getActivityMetricByActivityId("act-1")?.endLlmTokenCount)
            assertEquals(1, store2.getRecommendationMetrics().size)
            assertTrue(tempDir.resolve("activity_metrics.json").exists())
            assertTrue(tempDir.resolve("recommendation_metrics.json").exists())
            assertTrue(tempDir.resolve("battery_metrics.json").exists())

            val summary = com.timetracker.app.domain.AppUsageMetricsCalculator.summarize(
                activityMetrics = store2.getActivityMetrics(),
                recommendationMetrics = store2.getRecommendationMetrics(),
                batterySamples = listOf(
                    com.timetracker.app.data.local.BatteryUsageSampleDocument(
                        dateIso = "2026-11-28",
                        startTimestampUtc = day1Start,
                        endTimestampUtc = day1Start + 60_000L,
                        deltaPercent = 0.4,
                        deltaMah = 20.0
                    ),
                    com.timetracker.app.data.local.BatteryUsageSampleDocument(
                        dateIso = "2026-11-29",
                        startTimestampUtc = day2Start,
                        endTimestampUtc = day2Start + 60_000L,
                        deltaPercent = 0.6,
                        deltaMah = 30.0
                    )
                ),
                zoneId = testZone
            )
            // Day 1: 600 + 400 = 1000 tokens; Day 2: 1000 tokens -> avg 1000/day across 2 days
            assertEquals(2, summary.llmActiveDays)
            assertEquals(2000L, summary.totalTokens)
            assertEquals(1000.0, summary.avgTokensPerDay, 0.01)
            assertEquals(0.000157, summary.avgCostUsdPerDay, 0.000001)
            assertEquals(0.5, summary.avgBatteryPctPerDay, 0.01)
            assertEquals(25.0, summary.avgBatteryMahPerDay, 0.01)
            assertEquals(1200L, summary.avgProcessingMs) // (1200 + 800 + 1600) / 3 = 1200ms
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun storageUsageInspector_reportsDbTablesSystemLogsAndAvatars() = runTest {
        val tempRoot = Files.createTempDirectory("attention_storage_test").toFile()
        try {
            val nosqlDir = tempRoot.resolve("nosql")
            val store = JsonFileAttentionStore(nosqlDir)
            store.upsertPerson(PersonDocument(id = "p-1", name = "Seth", relationshipToUser = "Self"))
            store.insertLog(com.timetracker.app.data.local.AppLogEntity(level = "INFO", tag = "Test", message = "Hello"))

            val avatarsDir = tempRoot.resolve("avatars").apply { mkdirs() }
            avatarsDir.resolve("self.jpg").writeBytes(ByteArray(2048) { 1 })

            val breakdown = com.timetracker.app.domain.StorageUsageInspector.inspect(tempRoot)
            assertTrue(breakdown.dbTablesBytes > 0L)
            assertTrue(breakdown.systemLogBytes > 0L)
            assertEquals(1, breakdown.buckets.first { it.fileName == "persons.json" }.itemCount)
            assertEquals(1, breakdown.buckets.first { it.fileName == "app_logs.json" }.itemCount)
            assertEquals(2048L, breakdown.buckets.first { it.fileName == "avatars/" }.bytes)
            assertTrue(breakdown.totalBytes >= breakdown.dbTablesBytes + breakdown.systemLogBytes + 2048L)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun forgottenTimerManager_computesSmartCategoryAndHistoricalThresholds() {
        val afternoon = fixedNow.withHour(14).withMinute(0).toInstant().toEpochMilli()
        val bedtime = fixedNow.withHour(22).withMinute(30).toInstant().toEpochMilli()

        // Default category thresholds
        assertEquals(30L, com.timetracker.app.notifications.ForgottenTimerManager.computeThresholdMinutes("Brushing", "Teeth", afternoon, emptyList(), testZone))
        assertEquals(90L, com.timetracker.app.notifications.ForgottenTimerManager.computeThresholdMinutes("Driving", "Pick up family", afternoon, emptyList(), testZone))
        assertEquals(120L, com.timetracker.app.notifications.ForgottenTimerManager.computeThresholdMinutes("Work", "Deep focus", afternoon, emptyList(), testZone))
        assertEquals(180L, com.timetracker.app.notifications.ForgottenTimerManager.computeThresholdMinutes("Sleeping", "Nap", afternoon, emptyList(), testZone))
        assertEquals(600L, com.timetracker.app.notifications.ForgottenTimerManager.computeThresholdMinutes("Sleeping", "Night sleep", bedtime, emptyList(), testZone))

        // Historical median adaptation: 2x median of [40m, 50m, 60m] -> median 50m -> 100m
        val history = listOf(40L, 50L, 60L).mapIndexed { idx, mins ->
            AttentionActivityDocument(
                id = "h-$idx",
                personIds = listOf("p-self"),
                actionType = "Playing",
                details = "Minecraft",
                originalUtterance = "playing",
                startTimestampUtc = afternoon,
                endTimestampUtc = afternoon + mins * 60_000L
            )
        }
        assertEquals(100L, com.timetracker.app.notifications.ForgottenTimerManager.computeThresholdMinutes("Playing", "Minecraft", afternoon, history, testZone))
    }

    @Test
    fun backupArchiveManager_roundTripsNoSqlStoreAndAvatarsAndReloadsDisk() = runTest {
        val sourceRoot = Files.createTempDirectory("attention_backup_src").toFile()
        val destRoot = Files.createTempDirectory("attention_backup_dst").toFile()
        try {
            val srcStore = JsonFileAttentionStore(sourceRoot.resolve("nosql"))
            srcStore.upsertPerson(PersonDocument(id = "p-self", name = "Seth", relationshipToUser = "Self"))
            srcStore.upsertPerson(PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son"))
            srcStore.upsertActivity(
                AttentionActivityDocument(
                    id = "a-backup-1",
                    personIds = listOf("p-bobby"),
                    actionType = "Reading",
                    details = "Bedtime story",
                    originalUtterance = "Reading bedtime story to Bobby",
                    startTimestampUtc = fixedNow.minusMinutes(25).toInstant().toEpochMilli(),
                    endTimestampUtc = fixedNow.toInstant().toEpochMilli(),
                    zoneId = testZone.id
                )
            )
            val srcAvatar = sourceRoot.resolve("avatars").apply { mkdirs() }.resolve("p-self.jpg")
            srcAvatar.writeBytes(byteArrayOf(10, 20, 30, 40, 50))

            // Pack ZIP archive
            val zipBytes = com.timetracker.app.data.backup.BackupArchiveManager.createBackupZipBytes(sourceRoot)
            assertTrue(zipBytes.isNotEmpty())

            // Prepare an existing destination store with different initial data, then restore & hot-reload
            val dstStore = JsonFileAttentionStore(destRoot.resolve("nosql"))
            assertTrue(dstStore.getPersons().isEmpty())

            val restored = com.timetracker.app.data.backup.BackupArchiveManager.restoreBackupZipBytes(destRoot, zipBytes)
            assertTrue(restored.restoredFilesCount >= 3)
            assertTrue(restored.totalBytes > 0L)

            dstStore.reloadFromDisk()
            assertEquals(2, dstStore.getPersons().size)
            assertEquals(1, dstStore.getActivities().size)
            assertEquals("Bedtime story", dstStore.getActivities().first().details)
            val dstAvatar = destRoot.resolve("avatars/p-self.jpg")
            assertTrue(dstAvatar.exists())
            assertEquals(5, dstAvatar.readBytes().size)
        } finally {
            sourceRoot.deleteRecursively()
            destRoot.deleteRecursively()
        }
    }

    @Test
    fun goalEvaluator_tracksDailyWeeklyMinMaxGoalsStreaksAndPersistence() = runTest {
        val bobby = PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son")
        val self = PersonDocument(id = "p-self", name = "Seth", relationshipToUser = "Self")
        val nowMs = fixedNow.toInstant().toEpochMilli()

        // 3 consecutive days of 60m with Bobby (today, yesterday, 2 days ago) + 120m Work today (over 90m cap)
        val activities = listOf(
            AttentionActivityDocument(
                id = "g-1",
                personIds = listOf(bobby.id),
                actionType = "Playing",
                details = "Lego",
                originalUtterance = "playing lego with Bobby",
                startTimestampUtc = fixedNow.minusHours(2).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.minusHours(1).toInstant().toEpochMilli(),
                zoneId = testZone.id
            ),
            AttentionActivityDocument(
                id = "g-2",
                personIds = listOf(bobby.id),
                actionType = "Reading",
                details = "Storybook",
                originalUtterance = "reading with Bobby",
                startTimestampUtc = fixedNow.minusDays(1).minusHours(2).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.minusDays(1).minusHours(1).toInstant().toEpochMilli(),
                zoneId = testZone.id
            ),
            AttentionActivityDocument(
                id = "g-3",
                personIds = listOf(bobby.id),
                actionType = "Playing",
                details = "Park",
                originalUtterance = "park with Bobby",
                startTimestampUtc = fixedNow.minusDays(2).minusHours(2).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.minusDays(2).minusHours(1).toInstant().toEpochMilli(),
                zoneId = testZone.id
            ),
            AttentionActivityDocument(
                id = "g-work-today",
                personIds = listOf(self.id),
                actionType = "Work",
                details = "Deep focus",
                originalUtterance = "working",
                startTimestampUtc = fixedNow.minusHours(5).toInstant().toEpochMilli(),
                endTimestampUtc = fixedNow.minusHours(3).toInstant().toEpochMilli(),
                zoneId = testZone.id
            )
        )

        val dailyBobbyGoal = com.timetracker.app.data.local.AttentionGoalDocument(
            id = "goal-bobby-daily",
            personId = bobby.id,
            direction = com.timetracker.app.data.local.GoalDirection.AT_LEAST.name,
            cadence = com.timetracker.app.data.local.GoalCadence.DAILY.name,
            targetMinutes = 60L
        )
        val workCapGoal = com.timetracker.app.data.local.AttentionGoalDocument(
            id = "goal-work-cap",
            personId = self.id,
            actionFilter = "Work",
            direction = com.timetracker.app.data.local.GoalDirection.AT_MOST.name,
            cadence = com.timetracker.app.data.local.GoalCadence.DAILY.name,
            targetMinutes = 90L
        )
        val weeklyPlayingGoal = com.timetracker.app.data.local.AttentionGoalDocument(
            id = "goal-bobby-playing-week",
            personId = bobby.id,
            actionFilter = "Playing",
            direction = com.timetracker.app.data.local.GoalDirection.AT_LEAST.name,
            cadence = com.timetracker.app.data.local.GoalCadence.WEEKLY.name,
            targetMinutes = 120L
        )

        val evals = com.timetracker.app.domain.GoalEvaluator.evaluateAll(
            goals = listOf(dailyBobbyGoal, workCapGoal, weeklyPlayingGoal),
            activities = activities,
            persons = listOf(bobby, self),
            nowMs = nowMs,
            zoneId = testZone
        )

        val bobbyEval = evals.first { it.goal.id == "goal-bobby-daily" }
        assertEquals(60L, bobbyEval.currentMinutes)
        assertEquals(com.timetracker.app.domain.GoalStatus.MET, bobbyEval.status)
        assertEquals(3, bobbyEval.streakCount)
        assertEquals(7, bobbyEval.recentHistory.size)

        val workEval = evals.first { it.goal.id == "goal-work-cap" }
        assertEquals(120L, workEval.currentMinutes)
        assertEquals(com.timetracker.app.domain.GoalStatus.OVER_LIMIT, workEval.status)
        assertEquals(0, workEval.streakCount)

        val weeklyEval = evals.first { it.goal.id == "goal-bobby-playing-week" }
        assertEquals(120L, weeklyEval.currentMinutes) // Today 60m Playing + 2 days ago 60m Playing (same Mon-Sun week)
        assertEquals(com.timetracker.app.domain.GoalStatus.MET, weeklyEval.status)
        assertEquals(4, weeklyEval.recentHistory.size)

        // Verify JSON persistence & reloadFromDisk
        val tempDir = Files.createTempDirectory("attention_goals_test").toFile()
        try {
            val store1 = JsonFileAttentionStore(tempDir)
            store1.upsertGoal(dailyBobbyGoal)
            store1.upsertGoal(workCapGoal)
            assertEquals(2, store1.getGoals().size)

            val store2 = JsonFileAttentionStore(tempDir)
            assertEquals(2, store2.getGoals().size)
            store2.deleteGoal(workCapGoal.id)
            assertEquals(1, store2.getGoals().size)

            store1.reloadFromDisk()
            assertEquals(1, store1.getGoals().size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun midnightWrapAndOfflineFallback_preservesSleepEntryAndFixesFutureDate() = runTest {
        val store = InMemoryAttentionStore()
        // At 02:05 AM on Dec 8, LLM accidentally returns 2026-12-08T23:30:00 (future) instead of Dec 7 23:30
        val twoAmDec8 = ZonedDateTime.of(2026, 12, 8, 2, 5, 0, 0, testZone)
        val buggyFutureJson = """
            {
              "intent": "COMPLETE_RANGE",
              "activityPhrase": "sleeping",
              "startTimeIso": "2026-12-08T23:30:00-08:00",
              "endTimeIso": "2026-12-09T02:00:00-08:00",
              "matchedActiveActivityId": null,
              "people": ["Self"],
              "actionType": "Sleeping",
              "details": "Sleep",
              "reasoning": "Slept from 11:30 PM to 2:00 AM"
            }
        """.trimIndent()
        val engine = LlmSemanticEngine(
            store = store,
            transport = object : LlmTransport {
                override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = buggyFutureJson
            }
        )
        val interp = engine.interpretUtterance(
            mode = AiEngineMode.CLOUD_FLASH_LITE,
            apiKey = "test",
            transcript = "瞓覺",
            activeActivities = emptyList(),
            existingPersons = emptyList(),
            now = twoAmDec8,
            zoneId = testZone
        ).getOrThrow()

        val startZdt = java.time.Instant.ofEpochMilli(interp.startEpochMs).atZone(testZone)
        val endZdt = java.time.Instant.ofEpochMilli(interp.endEpochMs!!).atZone(testZone)
        assertEquals(7, startZdt.dayOfMonth)
        assertEquals(23, startZdt.hour)
        assertEquals(8, endZdt.dayOfMonth)
        assertEquals(2, endZdt.hour)

        // Verify offline fallback classifies Cantonese/Mandarin sleep cleanly without losing the entry
        val fallback = engine.buildOfflineFallbackStart(
            rawTranscript = "瞓覺",
            existingPersons = listOf(PersonDocument(id = "p-self", name = "Seth", relationshipToUser = "Self")),
            capturedAtMs = twoAmDec8.toInstant().toEpochMilli()
        )
        assertEquals(VoiceIntent.START, fallback.intent)
        assertEquals("Sleeping", fallback.actionType)
        assertEquals("Sleep", fallback.details)
        assertEquals(listOf("Self"), fallback.people)

        val brushFallback = engine.buildOfflineFallbackStart(
            rawTranscript = "刷牙",
            existingPersons = emptyList(),
            capturedAtMs = twoAmDec8.toInstant().toEpochMilli()
        )
        assertEquals("Brushing", brushFallback.actionType)
        assertEquals("Teeth", brushFallback.details)
    }

    @Test
    fun hybridTransport_fallsBackToNanoWhenCloudQuotaExceeded() = runTest {
        val failingCloud = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String {
                throw IllegalStateException("Gemini free-tier quota exceeded (HTTP 429)")
            }
        }
        val workingNano = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String =
                """{"intent":"START","people":["Self"],"actionType":"Brushing","details":"Teeth"}"""
        }
        val hybrid = com.timetracker.app.domain.HybridLlmTransport(
            nanoTransport = workingNano,
            cloudTransport = failingCloud
        )
        val result = hybrid.generateJsonWithMetrics(AiEngineMode.CLOUD_FLASH_LITE, "test-key", "刷牙")
        assertTrue(result.jsonText.contains("Brushing"))
    }

    @Test
    fun llmPricing_usesAccurate2026PerModelRates() {
        assertEquals(0.0, com.timetracker.app.domain.LlmPricing.estimateCostUsdForModel("gemini-nano", 1_000_000, 1_000_000), 1e-9)
        assertEquals(1.75, com.timetracker.app.domain.LlmPricing.estimateCostUsdForModel("gemini-3.1-flash-lite", 1_000_000, 1_000_000), 1e-6)
        assertEquals(2.80, com.timetracker.app.domain.LlmPricing.estimateCostUsdForModel("gemini-3.5-flash-lite", 1_000_000, 1_000_000), 1e-6)
        assertEquals(4.50, com.timetracker.app.domain.LlmPricing.estimateCostUsdForModel("gemini-3.8-flash", 1_000_000, 1_000_000), 1e-6)
        assertEquals(9.00, com.timetracker.app.domain.LlmPricing.estimateCostUsdForModel("gemini-4-hydrogen", 1_000_000, 1_000_000), 1e-6)
    }

    @Test
    fun emptyActives_coercesFalseEndToStartButPreservesBareStopCommand() = runTest {
        val store = InMemoryAttentionStore()
        val falseEndTransport = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String =
                """{"intent":"END","activityPhrase":"taking Bobby to school","startTimeIso":"2026-11-28T15:00:00-08:00","endTimeIso":"2026-11-28T15:00:00-08:00","matchedActiveActivityId":null,"people":["Bobby"],"actionType":"Driving","details":"School","reasoning":"end particle"}"""
        }
        val engine = LlmSemanticEngine(store, falseEndTransport)

        val schoolStart = engine.interpretUtterance(
            mode = AiEngineMode.CLOUD_FLASH_LITE,
            apiKey = "test",
            transcript = "帶bobby返學啦",
            activeActivities = emptyList(),
            existingPersons = listOf(PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son")),
            now = fixedNow,
            zoneId = testZone
        ).getOrThrow()
        assertEquals(VoiceIntent.START, schoolStart.intent)
        assertEquals(null, schoolStart.endEpochMs)
        assertEquals("Driving", schoolStart.actionType)

        val bareDone = engine.interpretUtterance(
            mode = AiEngineMode.CLOUD_FLASH_LITE,
            apiKey = "test",
            transcript = "done",
            activeActivities = emptyList(),
            existingPersons = emptyList(),
            now = fixedNow,
            zoneId = testZone
        ).getOrThrow()
        assertEquals(VoiceIntent.END, bareDone.intent)
    }

    @Test
    fun exactPersonName_winsOverConflictingAliasAndSanitizerHealsStore() = runTest {
        val store = InMemoryAttentionStore()
        // Simulate polluted state: Bobby appears first in persons.json with "chloe" accidentally in aliases
        val bobby = PersonDocument(
            id = "p-bobby",
            name = "Bobby",
            relationshipToUser = "Son",
            aliases = listOf("barbie", "chloe")
        )
        val chloe = PersonDocument(
            id = "p-chloe",
            name = "Chloe",
            relationshipToUser = "Daughter"
        )
        store.upsertPerson(bobby)
        store.upsertPerson(chloe)

        val engine = LlmSemanticEngine(
            store = store,
            transport = object : LlmTransport {
                override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = "{}"
            }
        )

        // Exact name "Chloe" MUST resolve to Chloe (p-chloe), NOT Bobby!
        val resolvedChloe = engine.resolveOrCreatePersons(listOf("Chloe"))
        assertEquals(listOf("p-chloe"), resolvedChloe.map { it.id })

        // Genuine phonetic alias "Barbie" still resolves to Bobby
        val resolvedBarbie = engine.resolveOrCreatePersons(listOf("Barbie"))
        assertEquals(listOf("p-bobby"), resolvedBarbie.map { it.id })

        // Sanitizer removes conflicting real person name "chloe" from Bobby's aliases but preserves "barbie"
        val removed = engine.sanitizeConflictingPersonAliases()
        assertEquals(1, removed)
        val healedBobby = store.getPersons().first { it.id == "p-bobby" }
        assertEquals(listOf("barbie"), healedBobby.aliases)
    }
}
