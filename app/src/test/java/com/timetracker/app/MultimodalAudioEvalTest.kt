package com.timetracker.app

import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.InMemoryAttentionStore
import com.timetracker.app.data.local.PersonDocument
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.GeminiHttpTransport
import com.timetracker.app.domain.LlmSemanticEngine
import com.timetracker.app.domain.VoiceIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Offline & Live Multimodal Direct-Audio Evaluation Suite backed by `evals/golden_dataset.json`
 * and pre-generated neural Cantonese/English/Mandarin audio clips in `evals/audio/<id>.mp3`.
 *
 * - Offline: validates every golden case has a non-empty audio clip in `evals/audio/`.
 * - Live (when `GEMINI_API_KEY` is set): feeds raw audio directly into
 *   `LlmSemanticEngine.interpretAudio(...)` and reports pass rate side-by-side with text evals.
 */
class MultimodalAudioEvalTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val fixedNow = ZonedDateTime.of(2026, 11, 28, 20, 10, 0, 0, zone)

    private fun resolveEvalsDir(): File {
        val candidates = listOf(File("../evals"), File("evals"))
        return candidates.firstOrNull { it.isDirectory && File(it, "golden_dataset.json").exists() }
            ?: error("Could not locate evals/ directory from ${File(".").absolutePath}")
    }

    @Test
    fun offlineAudioDatasetIntegrity_whenAudioDirPopulated() {
        val evalsDir = resolveEvalsDir()
        val golden = JSONObject(File(evalsDir, "golden_dataset.json").readText())
        val cases = golden.getJSONArray("cases")
        val audioDir = File(evalsDir, "audio")
        if (!audioDir.isDirectory || audioDir.listFiles().isNullOrEmpty()) {
            println("[AudioEval] evals/audio/ not populated locally (synthesized in CI with GEMINI_API_KEY).")
            return
        }

        for (i in 0 until cases.length()) {
            val id = cases.getJSONObject(i).getString("id")
            val mp3 = File(audioDir, "$id.mp3")
            val wav = File(audioDir, "$id.wav")
            val audioFile = if (mp3.exists()) mp3 else wav
            assertTrue("Missing audio clip for golden case '$id' (.mp3 or .wav)", audioFile.exists())
            assertTrue("Audio clip for '$id' is empty", audioFile.length() > 1000L)
        }
    }

    @Test
    fun liveMultimodalAudioEval_whenApiKeyProvided() = runTest(timeout = kotlin.time.Duration.parse("12m")) {
        val apiKey = System.getenv("GEMINI_API_KEY").orEmpty().trim()
        if (apiKey.isBlank()) {
            println("[AudioEval] GEMINI_API_KEY not set — skipping live multimodal audio scoring.")
            return@runTest
        }

        val evalsDir = resolveEvalsDir()
        val golden = JSONObject(File(evalsDir, "golden_dataset.json").readText())
        val minPassRate = golden.optDouble("minPassRate", 0.90)
        val cases = golden.getJSONArray("cases")
        val audioDir = File(evalsDir, "audio")
        val engine = LlmSemanticEngine(InMemoryAttentionStore(), GeminiHttpTransport())

        var passed = 0
        val failures = mutableListOf<String>()

        for (i in 0 until cases.length()) {
            if (i > 0) withContext(Dispatchers.IO) { Thread.sleep(1500) }
            val c = cases.getJSONObject(i)
            val id = c.getString("id")
            val mp3 = File(audioDir, "$id.mp3")
            val wav = File(audioDir, "$id.wav")
            val audioFile = if (mp3.exists()) mp3 else wav
            val mimeType = if (audioFile.extension.equals("wav", ignoreCase = true)) "audio/wav" else "audio/mpeg"
            val audioBytes = audioFile.readBytes()
            val existingPersons = presetPersons(
                c.optString("existingTreePreset", "").ifBlank { c.optString("activeSessionPreset", "") }
            )
            val activeActivities = presetActives(c.optString("activeSessionPreset", ""))

            val result = engine.interpretAudio(
                mode = AiEngineMode.CLOUD_FLASH_LITE,
                apiKey = apiKey,
                audioBytes = audioBytes,
                mimeType = mimeType,
                activeActivities = activeActivities,
                existingPersons = existingPersons,
                now = fixedNow,
                zoneId = zone,
                locale = Locale.US
            )

            if (result.isFailure) {
                val msg = "[FAIL] [AUDIO] $id: LLM error = ${result.exceptionOrNull()?.message}"
                println(msg)
                failures += msg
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
            if (c.has("expectedMatchedActiveEntryId")) {
                val expActive = c.getLong("expectedMatchedActiveEntryId").toString()
                if (interp.matchedActiveActivityId != expActive) {
                    caseErrors += "matchedActiveActivityId=${interp.matchedActiveActivityId} (expected $expActive)"
                }
            }

            if (caseErrors.isEmpty()) {
                passed++
                println("[PASS] [AUDIO] $id (heard='${interp.transcript}') -> ${interp.intent} | ${interp.displayPath}")
            } else {
                val msg = "[FAIL] [AUDIO] $id (heard='${interp.transcript}', ${interp.displayPath}): ${caseErrors.joinToString("; ")}"
                println(msg)
                failures += msg
            }
        }

        val passRate = passed.toDouble() / cases.length().toDouble()
        println("[AudioEval] Score: $passed / ${cases.length()} (${String.format(Locale.ROOT, "%.1f%%", passRate * 100)})")
        assertTrue(
            "Multimodal audio eval pass rate ${(passRate * 100).toInt()}% < required ${(minPassRate * 100).toInt()}%:\n${failures.joinToString("\n")}",
            passRate >= minPassRate
        )
    }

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
            AttentionActivityDocument("501", listOf("p-bobby"), "Playing", "Ball pit", "我同Bobby去波波池玩", fixedNow.minusMinutes(30).toInstant().toEpochMilli(), null, zone.id)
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
