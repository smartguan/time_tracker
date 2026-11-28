package com.timetracker.app.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.timetracker.app.TimeTrackerApp
import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.domain.CategorizationOutcome
import com.timetracker.app.domain.FactualSnapshot
import com.timetracker.app.domain.ParseResult
import com.timetracker.app.domain.ParsedActivityInput
import com.timetracker.app.domain.RecommendationItem
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.WindowAnalytics
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

data class RecordUiState(
    val isListening: Boolean = false,
    val liveTranscript: String = "",
    val manualInput: String = "",
    val pendingParsed: ParsedActivityInput? = null,
    val lastSavedOutcome: CategorizationOutcome? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

data class ObserveUiState(
    val preset: TimeWindowPreset = TimeWindowPreset.DAILY,
    val anchorDate: LocalDate = LocalDate.now(),
    val customStart: LocalDate = LocalDate.now().minusDays(6),
    val customEnd: LocalDate = LocalDate.now(),
    val analytics: WindowAnalytics = WindowAnalytics(
        totalMinutes = 0,
        windowTotalMinutes = 24L * 60L,
        untrackedMinutes = 24L * 60L,
        sessionCount = 0,
        avgSessionMinutes = 0,
        topCategoryName = "None",
        categorySlices = emptyList(),
        barBuckets = emptyList(),
        timelineBlocks = emptyList(),
        treeBranches = emptyList()
    )
)

data class RecommendUiState(
    val snapshot: FactualSnapshot = FactualSnapshot(0, 0, 0, 0, 0, "None", 0, 0, 0),
    val onDeviceItems: List<RecommendationItem> = emptyList(),
    val aiItems: List<RecommendationItem> = emptyList(),
    val isFetchingAi: Boolean = false,
    val aiError: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class TimeTrackerViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TimeTrackerApp
    private val dao = app.database.dao()
    val logger = app.logger
    private val prefs = application.getSharedPreferences("time_tracker_prefs", Context.MODE_PRIVATE)

    private val _recordState = MutableStateFlow(RecordUiState())
    val recordState: StateFlow<RecordUiState> = _recordState.asStateFlow()

    private val _windowConfig = MutableStateFlow(
        WindowConfig(
            preset = TimeWindowPreset.DAILY,
            anchorDate = LocalDate.now(),
            customStart = LocalDate.now().minusDays(6),
            customEnd = LocalDate.now()
        )
    )

    private val _logFilter = MutableStateFlow("ALL" to "")
    val logFilter: StateFlow<Pair<String, String>> = _logFilter.asStateFlow()

    private val _geminiApiKey = MutableStateFlow(prefs.getString("gemini_api_key", "") ?: "")
    val geminiApiKey: StateFlow<String> = _geminiApiKey.asStateFlow()

    private val _aiRecommendations = MutableStateFlow<Triple<List<RecommendationItem>, Boolean, String?>>(
        Triple(emptyList(), false, null)
    )

    val allNodes: StateFlow<List<ActivityNodeEntity>> = dao.observeAllNodes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeEntries: StateFlow<List<TimeEntryEntity>> = dao.observeActiveEntries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentEntries: StateFlow<List<TimeEntryEntity>> = dao.observeRecentEntries(30)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredLogs: StateFlow<List<AppLogEntity>> = _logFilter
        .flatMapLatest { (level, query) -> dao.observeLogs(level = level, query = query, limit = 200) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val windowEntriesFlow = _windowConfig.flatMapLatest { cfg ->
        val zone = ZoneId.systemDefault()
        val (fromMs, toMs) = TimeWindowAnalytics.computeRange(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            zoneId = zone
        )
        dao.observeEntriesInRange(fromMs, toMs)
    }

    val observeState: StateFlow<ObserveUiState> = combine(
        _windowConfig,
        windowEntriesFlow,
        allNodes
    ) { cfg, entries, nodes ->
        val zone = ZoneId.systemDefault()
        val (fromMs, toMs) = TimeWindowAnalytics.computeRange(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            zoneId = zone
        )
        val windowMinutes = ((toMs - fromMs) / 60_000L).coerceAtLeast(1L)
        val analytics = TimeWindowAnalytics.analyze(entries, nodes, cfg.preset, zone, windowMinutes)
        ObserveUiState(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            analytics = analytics
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ObserveUiState())

    val recommendState: StateFlow<RecommendUiState> = combine(
        windowEntriesFlow,
        allNodes,
        _aiRecommendations
    ) { entries, nodes, aiTriple ->
        val zone = ZoneId.systemDefault()
        val snapshot = app.recommendationEngine.buildFactualSnapshot(entries, nodes, zone)
        val onDevice = app.recommendationEngine.generateOnDeviceRecommendations(snapshot)
        RecommendUiState(
            snapshot = snapshot,
            onDeviceItems = onDevice,
            aiItems = aiTriple.first,
            isFetchingAi = aiTriple.second,
            aiError = aiTriple.third
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RecommendUiState())

    // --- Record Actions ---
    fun setListening(listening: Boolean) {
        _recordState.update { it.copy(isListening = listening, errorMessage = null) }
    }

    fun onPartialTranscript(text: String) {
        _recordState.update { it.copy(liveTranscript = text) }
    }

    fun onManualInputChanged(text: String) {
        _recordState.update { it.copy(manualInput = text, errorMessage = null) }
    }

    fun parseTranscript(transcript: String) {
        val result = app.voiceParser.parse(
            transcript = transcript,
            now = ZonedDateTime.now(),
            zoneId = ZoneId.systemDefault(),
            locale = Locale.getDefault()
        )
        when (result) {
            is ParseResult.StartActivity -> startActivityImmediately(result)
            is ParseResult.EndActivity -> endActivityFromVoice(result)
            is ParseResult.Success -> {
                _recordState.update {
                    it.copy(
                        isListening = false,
                        liveTranscript = transcript,
                        manualInput = transcript,
                        pendingParsed = result.parsed,
                        errorMessage = null,
                        statusMessage = result.parsed.confidenceNote
                    )
                }
            }
            is ParseResult.Failure -> {
                _recordState.update {
                    it.copy(
                        isListening = false,
                        liveTranscript = transcript,
                        pendingParsed = null,
                        errorMessage = result.reason
                    )
                }
            }
        }
    }

    private fun startActivityImmediately(cmd: ParseResult.StartActivity) {
        viewModelScope.launch {
            runCatching {
                val outcome = app.categorizer.categorizeAndPersist(cmd.activityPhrase)
                dao.insertEntry(
                    TimeEntryEntity(
                        nodeId = outcome.leafNode.id,
                        rawTranscript = cmd.rawTranscript,
                        startEpochMs = cmd.startEpochMs,
                        endEpochMs = null,
                        zoneId = cmd.zoneId,
                        localeTag = cmd.localeTag
                    )
                )
                logger.info(
                    "Record",
                    "Started active activity",
                    mapOf(
                        "branch" to outcome.parentNode.canonicalName,
                        "leaf" to outcome.leafNode.canonicalName,
                        "matchType" to outcome.matchType.name
                    )
                )
                _recordState.update {
                    it.copy(
                        isListening = false,
                        liveTranscript = "",
                        manualInput = "",
                        pendingParsed = null,
                        lastSavedOutcome = outcome,
                        statusMessage = "Started: ${outcome.parentNode.canonicalName} → ${outcome.leafNode.canonicalName}",
                        errorMessage = null
                    )
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to start activity", ex)
                _recordState.update { it.copy(isListening = false, errorMessage = "Start failed: ${ex.message}") }
            }
        }
    }

    private fun endActivityFromVoice(cmd: ParseResult.EndActivity) {
        viewModelScope.launch {
            runCatching {
                val actives = dao.getActiveEntries()
                if (actives.isEmpty()) {
                    logger.warn("Record", "END voice command received with no active session", mapOf("raw" to cmd.rawTranscript))
                    _recordState.update {
                        it.copy(
                            isListening = false,
                            liveTranscript = "",
                            manualInput = "",
                            errorMessage = "No active activity running to end. Start one first (e.g. \"Feeding baby\")."
                        )
                    }
                    return@launch
                }

                val nodesById = dao.getAllNodes().associateBy { it.id }
                val target = if (cmd.activityPhrase != null) {
                    val needle = cmd.activityPhrase.lowercase(Locale.ROOT)
                    actives.maxByOrNull { entry ->
                        val node = nodesById[entry.nodeId] ?: return@maxByOrNull 0.0
                        val candidates = listOf(node.canonicalName) + node.aliases.split(",")
                        val semanticScore = candidates.maxOf { app.categorizer.semanticPhraseSimilarity(needle, it) }
                        val substrBoost = if (node.canonicalName.lowercase(Locale.ROOT).contains(needle) ||
                            node.aliases.lowercase(Locale.ROOT).contains(needle)
                        ) 0.5 else 0.0
                        semanticScore + substrBoost
                    }?.takeIf { entry ->
                        val node = nodesById[entry.nodeId] ?: return@takeIf false
                        val candidates = listOf(node.canonicalName) + node.aliases.split(",")
                        candidates.any { app.categorizer.semanticPhraseSimilarity(needle, it) >= 0.4 } ||
                            node.canonicalName.lowercase(Locale.ROOT).contains(needle) ||
                            node.aliases.lowercase(Locale.ROOT).contains(needle)
                    } ?: actives.first()
                } else {
                    actives.first()
                }

                val safeEndMs = cmd.endEpochMs.coerceAtLeast(target.startEpochMs + 60_000L)
                val combinedTranscript = "${target.rawTranscript} | End: ${cmd.rawTranscript}"
                dao.completeEntry(target.id, safeEndMs, combinedTranscript)
                val leafName = nodesById[target.nodeId]?.canonicalName ?: "Activity"
                val mins = (safeEndMs - target.startEpochMs) / 60_000L
                logger.info(
                    "Record",
                    "Completed active activity via voice",
                    mapOf("entryId" to target.id, "activity" to leafName, "minutes" to mins)
                )
                _recordState.update {
                    it.copy(
                        isListening = false,
                        liveTranscript = "",
                        manualInput = "",
                        pendingParsed = null,
                        statusMessage = "Ended $leafName (${TimeWindowAnalytics.formatDuration(mins)})",
                        errorMessage = null
                    )
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to end active activity", ex)
                _recordState.update { it.copy(isListening = false, errorMessage = "End failed: ${ex.message}") }
            }
        }
    }

    fun endActiveEntryNow(entryId: Long) {
        viewModelScope.launch {
            runCatching {
                val target = dao.getActiveEntries().firstOrNull { it.id == entryId } ?: return@launch
                val endMs = System.currentTimeMillis().coerceAtLeast(target.startEpochMs + 60_000L)
                dao.completeEntry(entryId, endMs, target.rawTranscript)
                val mins = (endMs - target.startEpochMs) / 60_000L
                logger.info("Record", "Completed active activity via End Now button", mapOf("entryId" to entryId, "minutes" to mins))
                _recordState.update {
                    it.copy(statusMessage = "Completed activity (${TimeWindowAnalytics.formatDuration(mins)})", errorMessage = null)
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to complete active entry", ex)
            }
        }
    }

    fun savePendingActivity() {
        val pending = _recordState.value.pendingParsed ?: return
        viewModelScope.launch {
            runCatching {
                val outcome = app.categorizer.categorizeAndPersist(pending.activityPhrase)
                dao.insertEntry(
                    TimeEntryEntity(
                        nodeId = outcome.leafNode.id,
                        rawTranscript = pending.rawTranscript,
                        startEpochMs = pending.startEpochMs,
                        endEpochMs = pending.endEpochMs,
                        zoneId = pending.zoneId,
                        localeTag = pending.localeTag
                    )
                )
                logger.info(
                    "Record",
                    "Saved time entry",
                    mapOf(
                        "branch" to outcome.parentNode.canonicalName,
                        "leaf" to outcome.leafNode.canonicalName,
                        "matchType" to outcome.matchType.name
                    )
                )
                _recordState.update {
                    it.copy(
                        pendingParsed = null,
                        liveTranscript = "",
                        manualInput = "",
                        lastSavedOutcome = outcome,
                        statusMessage = "Saved under ${outcome.parentNode.canonicalName} → ${outcome.leafNode.canonicalName}",
                        errorMessage = null
                    )
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to save time entry", ex)
                _recordState.update { it.copy(errorMessage = "Save failed: ${ex.message}") }
            }
        }
    }

    fun dismissPending() {
        _recordState.update { it.copy(pendingParsed = null, errorMessage = null) }
    }

    fun deleteEntry(entryId: Long) {
        viewModelScope.launch {
            dao.deleteEntry(entryId)
            logger.info("Record", "Deleted entry", mapOf("entryId" to entryId))
        }
    }

    // --- Observe Window Actions ---
    fun selectWindowPreset(preset: TimeWindowPreset) {
        _windowConfig.update { it.copy(preset = preset) }
    }

    fun shiftAnchorDate(delta: Long) {
        _windowConfig.update { cfg ->
            val next = when (cfg.preset) {
                TimeWindowPreset.DAILY -> cfg.anchorDate.plusDays(delta)
                TimeWindowPreset.WEEKLY -> cfg.anchorDate.plusWeeks(delta)
                TimeWindowPreset.MONTHLY -> cfg.anchorDate.plusMonths(delta)
                TimeWindowPreset.YEARLY -> cfg.anchorDate.plusYears(delta)
                TimeWindowPreset.CUSTOM -> cfg.anchorDate
            }
            cfg.copy(anchorDate = next)
        }
    }

    fun setCustomRange(start: LocalDate, end: LocalDate) {
        _windowConfig.update { it.copy(preset = TimeWindowPreset.CUSTOM, customStart = start, customEnd = end) }
    }

    // --- Recommend Actions ---
    fun requestGeminiResearch() {
        val key = _geminiApiKey.value.trim()
        if (key.isBlank()) {
            _aiRecommendations.value = Triple(emptyList(), false, "Add a Gemini API key in Settings (top-right) to enable AI research synthesis.")
            return
        }
        val snapshot = recommendState.value.snapshot
        val analytics = observeState.value.analytics
        if (snapshot.sessionCount == 0) {
            _aiRecommendations.value = Triple(emptyList(), false, "Log activities first so recommendations stay strictly factual.")
            return
        }
        viewModelScope.launch {
            _aiRecommendations.value = Triple(_aiRecommendations.value.first, true, null)
            val result = app.recommendationEngine.fetchGeminiResearchRecommendations(key, snapshot, analytics)
            result.fold(
                onSuccess = { list -> _aiRecommendations.value = Triple(list, false, null) },
                onFailure = { ex -> _aiRecommendations.value = Triple(emptyList(), false, ex.message ?: "Request failed") }
            )
        }
    }

    // --- Settings & Logs ---
    fun saveGeminiApiKey(key: String) {
        prefs.edit().putString("gemini_api_key", key.trim()).apply()
        _geminiApiKey.value = key.trim()
        logger.info("Settings", "Updated Gemini API key preference", mapOf("configured" to key.isNotBlank()))
    }

    fun setLogFilter(level: String, query: String) {
        _logFilter.value = level to query
    }

    fun clearLogs() {
        viewModelScope.launch { dao.clearLogs() }
    }

    fun seedDemoDay() {
        viewModelScope.launch {
            val today = LocalDate.now()
            val zone = ZoneId.systemDefault()
            val localeTag = Locale.getDefault().toLanguageTag()
            val samples = listOf(
                Triple("Feeding baby from 7:30 AM to 8:00 AM", 7 to 30, 8 to 0),
                Triple("Deep work coding from 9:00 AM to 11:00 AM", 9 to 0, 11 to 0),
                Triple("Baby eating from 12:15 PM to 12:45 PM", 12 to 15, 12 to 45),
                Triple("Cuddling baby to sleep from 1:00 PM to 1:35 PM", 13 to 0, 13 to 35),
                Triple("Team standup meeting from 2:00 PM to 2:10 PM", 14 to 0, 14 to 10),
                Triple("Quick email triage from 3:00 PM to 3:10 PM", 15 to 0, 15 to 10),
                Triple("Evening walk from 5:30 PM to 6:05 PM", 17 to 30, 18 to 5),
                Triple("Cuddling baby to sleep from 10:30 PM to 11:00 PM", 22 to 30, 23 to 0)
            )
            for ((transcript, startHm, endHm) in samples) {
                val parsed = app.voiceParser.parse(transcript, today.atTime(12, 0).atZone(zone), zone)
                if (parsed is ParseResult.Success) {
                    val outcome = app.categorizer.categorizeAndPersist(parsed.parsed.activityPhrase)
                    dao.insertEntry(
                        TimeEntryEntity(
                            nodeId = outcome.leafNode.id,
                            rawTranscript = transcript,
                            startEpochMs = today.atTime(startHm.first, startHm.second).atZone(zone).toInstant().toEpochMilli(),
                            endEpochMs = today.atTime(endHm.first, endHm.second).atZone(zone).toInstant().toEpochMilli(),
                            zoneId = zone.id,
                            localeTag = localeTag
                        )
                    )
                }
            }
            logger.info("Demo", "Seeded sample activities for today", mapOf("count" to samples.size))
            _recordState.update { it.copy(statusMessage = "Loaded sample day (note how \"Baby eating\" merged with \"Feeding Baby\"!)") }
        }
    }

    private data class WindowConfig(
        val preset: TimeWindowPreset,
        val anchorDate: LocalDate,
        val customStart: LocalDate,
        val customEnd: LocalDate
    )
}
