package com.timetracker.app.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.timetracker.app.TimeTrackerApp
import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.TimeEntryEntity
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.CategorizationOutcome
import com.timetracker.app.domain.FactualSnapshot
import com.timetracker.app.domain.LlmInterpretation
import com.timetracker.app.domain.RecommendationItem
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.VoiceIntent
import com.timetracker.app.domain.WindowAnalytics
import com.timetracker.app.voice.VoiceLanguage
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
    val isProcessingLlm: Boolean = false,
    val liveTranscript: String = "",
    val manualInput: String = "",
    val pendingRange: Pair<String, LlmInterpretation>? = null,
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

    private val _aiEngineMode = MutableStateFlow(
        runCatching { AiEngineMode.valueOf(prefs.getString("ai_engine_mode", AiEngineMode.ON_DEVICE_NANO.name)!!) }
            .getOrDefault(AiEngineMode.ON_DEVICE_NANO)
    )
    val aiEngineMode: StateFlow<AiEngineMode> = _aiEngineMode.asStateFlow()

    private val _voiceLanguage = MutableStateFlow(VoiceLanguage.CANTONESE)
    val voiceLanguage: StateFlow<VoiceLanguage> = _voiceLanguage.asStateFlow()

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

    init {
        viewModelScope.launch {
            runCatching { app.semanticEngine.pruneUnreferencedNodes() }
        }
    }

    // --- Record Actions (LLM-Powered Semantic Understanding) ---
    fun setListening(listening: Boolean) {
        _recordState.update { it.copy(isListening = listening, errorMessage = null) }
    }

    fun setError(message: String) {
        _recordState.update { it.copy(isListening = false, isProcessingLlm = false, errorMessage = message) }
    }

    fun onPartialTranscript(text: String) {
        _recordState.update { it.copy(liveTranscript = text) }
    }

    fun onManualInputChanged(text: String) {
        _recordState.update { it.copy(manualInput = text, errorMessage = null) }
    }

    fun setAiEngineMode(mode: AiEngineMode) {
        prefs.edit().putString("ai_engine_mode", mode.name).apply()
        _aiEngineMode.value = mode
        logger.info("Settings", "Switched AI engine mode", mapOf("mode" to mode.name))
    }

    fun setVoiceLanguage(language: VoiceLanguage) {
        prefs.edit().putString("voice_language", language.name).apply()
        _voiceLanguage.value = language
        logger.info("Settings", "Switched voice language", mapOf("language" to language.name))
    }

    fun parseTranscript(transcript: String) {
        val trimmed = transcript.trim()
        if (trimmed.isBlank()) return
        val apiKey = _geminiApiKey.value.trim()
        val mode = _aiEngineMode.value

        viewModelScope.launch {
            _recordState.update {
                it.copy(
                    isListening = false,
                    isProcessingLlm = true,
                    liveTranscript = trimmed,
                    errorMessage = null,
                    statusMessage = null
                )
            }

            val actives = dao.getActiveEntries()
            val nodes = dao.getAllNodes()
            val zone = ZoneId.systemDefault()
            val locale = Locale.getDefault()

            val result = app.semanticEngine.interpretUtterance(
                mode = mode,
                apiKey = apiKey,
                transcript = trimmed,
                activeEntries = actives,
                existingNodes = nodes,
                now = ZonedDateTime.now(zone),
                zoneId = zone,
                locale = locale
            )

            result.fold(
                onSuccess = { interp ->
                    when (interp.intent) {
                        VoiceIntent.START -> handleStartIntent(trimmed, interp, zone, locale)
                        VoiceIntent.END -> handleEndIntent(trimmed, interp, actives, nodes)
                        VoiceIntent.COMPLETE_RANGE -> {
                            _recordState.update {
                                it.copy(
                                    isProcessingLlm = false,
                                    pendingRange = trimmed to interp,
                                    statusMessage = interp.reasoning
                                )
                            }
                        }
                    }
                },
                onFailure = { ex ->
                    _recordState.update {
                        it.copy(
                            isProcessingLlm = false,
                            errorMessage = ex.message ?: "AI interpretation failed."
                        )
                    }
                }
            )
        }
    }

    private suspend fun handleStartIntent(
        rawTranscript: String,
        interp: LlmInterpretation,
        zone: ZoneId,
        locale: Locale
    ) {
        runCatching {
            val outcome = app.semanticEngine.persistTreeDecision(interp, interp.activityPhrase)
            val traceJson = org.json.JSONObject().apply {
                put("engineMode", _aiEngineMode.value.name)
                put("voiceLanguage", _voiceLanguage.value.bcp47 ?: _voiceLanguage.value.name)
                put("zoneId", zone.id)
                put("locale", locale.toLanguageTag())
                put("startTranscript", rawTranscript)
                put("startIso", java.time.Instant.ofEpochMilli(interp.startEpochMs).atZone(zone).toString())
                put("startIntent", interp.intent.name)
                put("treeAction", outcome.action.name)
                put("finalTreePath", outcome.fullPath)
                put("startReasoning", interp.reasoning)
                put("startRawLlmJson", interp.rawLlmJson)
            }.toString()

            dao.insertEntry(
                TimeEntryEntity(
                    nodeId = outcome.detailNode.id,
                    rawTranscript = rawTranscript,
                    startEpochMs = interp.startEpochMs,
                    endEpochMs = null,
                    zoneId = zone.id,
                    localeTag = locale.toLanguageTag(),
                    debugTraceJson = traceJson
                )
            )
            logger.info(
                "Record",
                "Started active activity via LLM",
                mapOf("path" to outcome.fullPath, "action" to outcome.action.name)
            )
            _recordState.update {
                it.copy(
                    isProcessingLlm = false,
                    liveTranscript = "",
                    manualInput = "",
                    pendingRange = null,
                    lastSavedOutcome = outcome,
                    statusMessage = "Started: ${outcome.fullPath}",
                    errorMessage = null
                )
            }
        }.onFailure { ex ->
            logger.error("Record", "Failed to persist START activity", ex)
            _recordState.update { it.copy(isProcessingLlm = false, errorMessage = "Start failed: ${ex.message}") }
        }
    }

    private suspend fun handleEndIntent(
        rawTranscript: String,
        interp: LlmInterpretation,
        actives: List<TimeEntryEntity>,
        nodes: List<ActivityNodeEntity>
    ) {
        if (actives.isEmpty()) {
            logger.warn("Record", "END intent received with no active session", mapOf("raw" to rawTranscript))
            _recordState.update {
                it.copy(
                    isProcessingLlm = false,
                    liveTranscript = "",
                    manualInput = "",
                    errorMessage = "No active activity running to end. Start an activity first."
                )
            }
            return
        }

        val target = interp.matchedActiveEntryId?.let { id -> actives.firstOrNull { it.id == id } }
            ?: actives.first()
        val endMs = (interp.endEpochMs ?: System.currentTimeMillis()).coerceAtLeast(target.startEpochMs + 60_000L)
        val combinedTranscript = "${target.rawTranscript} | End: $rawTranscript"
        val mins = (endMs - target.startEpochMs) / 60_000L

        val updatedTrace = runCatching { org.json.JSONObject(target.debugTraceJson) }
            .getOrElse { org.json.JSONObject() }
            .apply {
                put("endMethod", "voice_llm")
                put("endTranscript", rawTranscript)
                put("endIso", java.time.Instant.ofEpochMilli(endMs).atZone(ZoneId.systemDefault()).toString())
                put("matchedActiveEntryId", target.id)
                put("llmReturnedActiveEntryId", interp.matchedActiveEntryId ?: org.json.JSONObject.NULL)
                put("activeCandidatesCount", actives.size)
                put("endReasoning", interp.reasoning)
                put("endRawLlmJson", interp.rawLlmJson)
                put("durationMinutes", mins)
            }.toString()

        dao.completeEntry(target.id, endMs, combinedTranscript, updatedTrace)
        val leafName = nodes.firstOrNull { it.id == target.nodeId }?.canonicalName ?: "Activity"
        logger.info("Record", "Completed active activity via LLM", mapOf("entryId" to target.id, "activity" to leafName, "minutes" to mins))
        _recordState.update {
            it.copy(
                isProcessingLlm = false,
                liveTranscript = "",
                manualInput = "",
                pendingRange = null,
                statusMessage = "Ended $leafName (${TimeWindowAnalytics.formatDuration(mins)})",
                errorMessage = null
            )
        }
    }

    fun endActiveEntryNow(entryId: Long) {
        viewModelScope.launch {
            runCatching {
                val target = dao.getActiveEntries().firstOrNull { it.id == entryId } ?: return@launch
                val endMs = System.currentTimeMillis().coerceAtLeast(target.startEpochMs + 60_000L)
                val mins = (endMs - target.startEpochMs) / 60_000L
                val updatedTrace = runCatching { org.json.JSONObject(target.debugTraceJson) }
                    .getOrElse { org.json.JSONObject() }
                    .apply {
                        put("endMethod", "manual_button")
                        put("endIso", java.time.Instant.ofEpochMilli(endMs).atZone(ZoneId.systemDefault()).toString())
                        put("durationMinutes", mins)
                    }.toString()
                dao.completeEntry(entryId, endMs, target.rawTranscript, updatedTrace)
                logger.info("Record", "Completed active activity via End button", mapOf("entryId" to entryId, "minutes" to mins))
                _recordState.update {
                    it.copy(statusMessage = "Completed activity (${TimeWindowAnalytics.formatDuration(mins)})", errorMessage = null)
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to complete active entry", ex)
            }
        }
    }

    fun savePendingRange() {
        val (rawTranscript, interp) = _recordState.value.pendingRange ?: return
        viewModelScope.launch {
            runCatching {
                val outcome = app.semanticEngine.persistTreeDecision(interp, interp.activityPhrase)
                val endMs = (interp.endEpochMs ?: System.currentTimeMillis()).coerceAtLeast(interp.startEpochMs + 60_000L)
                val zone = ZoneId.systemDefault()
                val mins = (endMs - interp.startEpochMs) / 60_000L
                val traceJson = org.json.JSONObject().apply {
                    put("engineMode", _aiEngineMode.value.name)
                    put("voiceLanguage", _voiceLanguage.value.bcp47 ?: _voiceLanguage.value.name)
                    put("zoneId", zone.id)
                    put("startTranscript", rawTranscript)
                    put("startIso", java.time.Instant.ofEpochMilli(interp.startEpochMs).atZone(zone).toString())
                    put("endIso", java.time.Instant.ofEpochMilli(endMs).atZone(zone).toString())
                    put("intent", interp.intent.name)
                    put("treeAction", outcome.action.name)
                    put("finalTreePath", outcome.fullPath)
                    put("reasoning", interp.reasoning)
                    put("rawLlmJson", interp.rawLlmJson)
                    put("durationMinutes", mins)
                }.toString()
                dao.insertEntry(
                    TimeEntryEntity(
                        nodeId = outcome.detailNode.id,
                        rawTranscript = rawTranscript,
                        startEpochMs = interp.startEpochMs,
                        endEpochMs = endMs,
                        zoneId = zone.id,
                        localeTag = Locale.getDefault().toLanguageTag(),
                        debugTraceJson = traceJson
                    )
                )
                logger.info("Record", "Saved completed range via LLM", mapOf("path" to outcome.fullPath))
                _recordState.update {
                    it.copy(
                        pendingRange = null,
                        liveTranscript = "",
                        manualInput = "",
                        lastSavedOutcome = outcome,
                        statusMessage = "Saved: ${outcome.fullPath}",
                        errorMessage = null
                    )
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to save range entry", ex)
                _recordState.update { it.copy(errorMessage = "Save failed: ${ex.message}") }
            }
        }
    }

    fun notifyStatus(message: String) {
        _recordState.update { it.copy(statusMessage = message, errorMessage = null) }
    }

    fun dismissPending() {
        _recordState.update { it.copy(pendingRange = null, errorMessage = null) }
    }

    fun deleteEntry(entryId: Long) {
        viewModelScope.launch {
            dao.deleteEntry(entryId)
            app.semanticEngine.pruneUnreferencedNodes()
            logger.info("Record", "Deleted entry", mapOf("entryId" to entryId))
        }
    }

    fun correctEntryClassification(
        entryId: Long,
        oldPeopleName: String,
        newPeopleName: String,
        newActionName: String,
        newDetailName: String
    ) {
        val people = com.timetracker.app.domain.canonicalizePeopleLabel(newPeopleName, fallback = "")
        val action = newActionName.trim()
        val detail = newDetailName.trim()
        if (people.isBlank() || action.isBlank() || detail.isBlank()) return

        viewModelScope.launch {
            runCatching {
                val interp = LlmInterpretation(
                    intent = VoiceIntent.START,
                    activityPhrase = detail,
                    startEpochMs = System.currentTimeMillis(),
                    endEpochMs = null,
                    matchedActiveEntryId = null,
                    treeAction = com.timetracker.app.domain.TreeAction.ADD_TO_TREE,
                    mergeLeafId = null,
                    level1People = people,
                    level2Action = action,
                    level3Detail = detail,
                    reasoning = "User manual correction"
                )
                val outcome = app.semanticEngine.persistTreeDecision(interp, detail)

                // Learn phonetic ASR correction alias only on 1-to-1 person renames (e.g. "barbie" -> Bobby)
                val oldPeopleList = com.timetracker.app.domain.parsePeopleNames(oldPeopleName)
                val newPeopleList = com.timetracker.app.domain.parsePeopleNames(people)
                if (oldPeopleList.size == 1 && newPeopleList.size == 1) {
                    val oldNorm = oldPeopleList.first().lowercase(Locale.ROOT)
                    if (!oldNorm.equals(newPeopleList.first(), ignoreCase = true)) {
                        val mergedAliases = (outcome.peopleNode.aliases.split(",").map { it.trim() }.filter { it.isNotBlank() } + oldNorm)
                            .distinct()
                            .joinToString(",")
                        dao.updateNode(outcome.peopleNode.copy(aliases = mergedAliases))
                    }
                }

                dao.updateEntryNode(entryId, outcome.detailNode.id)
                app.semanticEngine.pruneUnreferencedNodes()
                logger.info(
                    "Record",
                    "User corrected entry classification",
                    mapOf("entryId" to entryId, "oldPeople" to oldPeopleName, "newPath" to outcome.fullPath)
                )
                _recordState.update {
                    it.copy(statusMessage = "Updated to ${outcome.fullPath}", errorMessage = null)
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to correct classification", ex)
                _recordState.update { it.copy(errorMessage = "Correction failed: ${ex.message}") }
            }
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
        logger.info("Settings", "Updated Gemini API key", mapOf("configured" to key.isNotBlank()))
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

            // Level 1: Son -> Level 2: Playing / Feeding / Sleep Soothing -> Level 3: Short Details
            val sonId = dao.insertNode(ActivityNodeEntity(parentId = null, canonicalName = "Son", colorHex = 0xFFEC4899))
            val feedActionId = dao.insertNode(ActivityNodeEntity(parentId = sonId, canonicalName = "Feeding", colorHex = 0xFFEC4899))
            val feedDetailId = dao.insertNode(ActivityNodeEntity(parentId = feedActionId, canonicalName = "Bottle milk", aliases = "feeding baby,baby eating", colorHex = 0xFFEC4899))
            val playActionId = dao.insertNode(ActivityNodeEntity(parentId = sonId, canonicalName = "Playing", colorHex = 0xFFEC4899))
            val ballPitDetailId = dao.insertNode(ActivityNodeEntity(parentId = playActionId, canonicalName = "Ball pit", aliases = "play in 波波池 with my son,ball pit with my boy", colorHex = 0xFFEC4899))
            val sleepActionId = dao.insertNode(ActivityNodeEntity(parentId = sonId, canonicalName = "Sleep Soothing", colorHex = 0xFFEC4899))
            val cuddleDetailId = dao.insertNode(ActivityNodeEntity(parentId = sleepActionId, canonicalName = "Cuddling to sleep", aliases = "cuddling baby to sleep", colorHex = 0xFFEC4899))

            // Level 1: Self -> Level 2: Coding -> Level 3: Attention Tracker app
            val selfId = dao.insertNode(ActivityNodeEntity(parentId = null, canonicalName = "Self", colorHex = 0xFF3B82F6))
            val codeActionId = dao.insertNode(ActivityNodeEntity(parentId = selfId, canonicalName = "Coding", colorHex = 0xFF3B82F6))
            val codeDetailId = dao.insertNode(ActivityNodeEntity(parentId = codeActionId, canonicalName = "Attention Tracker app", aliases = "deep work coding", colorHex = 0xFF3B82F6))

            fun addEntry(nodeId: Long, raw: String, h1: Int, m1: Int, h2: Int, m2: Int) = TimeEntryEntity(
                nodeId = nodeId,
                rawTranscript = raw,
                startEpochMs = today.atTime(h1, m1).atZone(zone).toInstant().toEpochMilli(),
                endEpochMs = today.atTime(h2, m2).atZone(zone).toInstant().toEpochMilli(),
                zoneId = zone.id,
                localeTag = localeTag
            )

            listOf(
                addEntry(feedDetailId, "Feeding baby | End: Done", 7, 30, 8, 0),
                addEntry(codeDetailId, "Deep work coding | End: Stop", 9, 0, 11, 0),
                addEntry(feedDetailId, "Baby eating | End: Finished", 12, 15, 12, 45),
                addEntry(ballPitDetailId, "Play in 波波池 with my son | End: Done", 15, 0, 16, 0),
                addEntry(cuddleDetailId, "Cuddling baby to sleep | End: Done", 22, 30, 23, 0)
            ).forEach { dao.insertEntry(it) }

            logger.info("Demo", "Loaded 3-level Attention Tree sample day", mapOf("count" to 5))
            _recordState.update { it.copy(statusMessage = "Loaded sample day (People → Action → Short Detail).") }
        }
    }

    private data class WindowConfig(
        val preset: TimeWindowPreset,
        val anchorDate: LocalDate,
        val customStart: LocalDate,
        val customEnd: LocalDate
    )
}
