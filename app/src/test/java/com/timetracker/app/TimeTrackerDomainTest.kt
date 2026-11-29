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
    fun llmSemanticEngine_interpretsMultimodalAudioWithContextTranscript() = runTest {
        val store = InMemoryAttentionStore()
        val bobby = PersonDocument(id = "p-bobby", name = "Bobby", relationshipToUser = "Son")
        store.upsertPerson(bobby)
        val activeDrive = AttentionActivityDocument(
            id = "act-drive-1",
            personIds = listOf(bobby.id),
            actionType = "Driving",
            details = "Legoland",
            originalUtterance = "開車帶Bobby去Legoland玩",
            startTimestampUtc = fixedNow.minusMinutes(65).toInstant().toEpochMilli(),
            endTimestampUtc = null,
            zoneId = testZone.id
        )

        var capturedBytesSize = 0
        var capturedMime = ""
        var capturedPrompt = ""
        val fakeTransport = object : LlmTransport {
            override suspend fun generateJson(mode: AiEngineMode, apiKey: String, prompt: String): String = "{}"
            override suspend fun generateJsonFromAudio(
                mode: AiEngineMode,
                apiKey: String,
                prompt: String,
                audioBytes: ByteArray,
                mimeType: String
            ): String {
                capturedBytesSize = audioBytes.size
                capturedMime = mimeType
                capturedPrompt = prompt
                return """
                    {
                      "intent": "END",
                      "transcript": "我哋到咗Legoland啦",
                      "activityPhrase": "arrived at Legoland",
                      "startTimeIso": "2026-11-28T15:00:00-08:00",
                      "endTimeIso": "2026-11-28T15:00:00-08:00",
                      "matchedActiveActivityId": "act-drive-1",
                      "people": ["Bobby"],
                      "actionType": "Driving",
                      "details": "Legoland",
                      "reasoning": "Audio says arrived at Legoland, completing active Driving session."
                    }
                """.trimIndent()
            }
        }

        val engine = LlmSemanticEngine(store, fakeTransport)
        val result = engine.interpretAudio(
            mode = AiEngineMode.CLOUD_FLASH_LITE,
            apiKey = "test-key",
            audioBytes = byteArrayOf(1, 2, 3, 4, 5),
            mimeType = "audio/mp4",
            activeActivities = listOf(activeDrive),
            existingPersons = listOf(bobby),
            now = fixedNow,
            zoneId = testZone,
            locale = Locale.US
        ).getOrThrow()

        assertEquals(5, capturedBytesSize)
        assertEquals("audio/mp4", capturedMime)
        assertTrue(capturedPrompt.contains("Legoland"))
        assertTrue(capturedPrompt.contains("Bobby"))
        assertEquals(VoiceIntent.END, result.intent)
        assertEquals("act-drive-1", result.matchedActiveActivityId)
        assertEquals("我哋到咗Legoland啦", result.transcript)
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
}
