package com.timetracker.app.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.timetracker.app.TimeTrackerApp
import com.timetracker.app.data.local.AppLogEntity
import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.AttentionGoalDocument
import com.timetracker.app.data.local.PersonDocument
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.domain.FactualSnapshot
import com.timetracker.app.domain.GoalEvaluation
import com.timetracker.app.domain.GoalEvaluator
import com.timetracker.app.domain.LlmInterpretation
import com.timetracker.app.domain.RecommendationItem
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.VoiceIntent
import com.timetracker.app.domain.WindowAnalytics
import com.timetracker.app.domain.formatPeopleLabel
import com.timetracker.app.domain.parsePeopleNames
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
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

data class RecordUiState(
    val isListening: Boolean = false,
    val isProcessingLlm: Boolean = false,
    val liveTranscript: String = "",
    val manualInput: String = "",
    val pendingRange: Pair<String, LlmInterpretation>? = null,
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
        totalAttentionMinutes = 0,
        windowTotalMinutes = 1440,
        untrackedMinutes = 1440,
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
    val preset: TimeWindowPreset = TimeWindowPreset.DAILY,
    val anchorDate: LocalDate = LocalDate.now(),
    val customStart: LocalDate = LocalDate.now().minusDays(6),
    val customEnd: LocalDate = LocalDate.now(),
    val snapshot: FactualSnapshot = FactualSnapshot(0, 0, 0, 0, 0, "None", 0, 0, 0),
    val onDeviceItems: List<RecommendationItem> = emptyList(),
    val aiItems: List<RecommendationItem> = emptyList(),
    val isFetchingAi: Boolean = false,
    val aiError: String? = null
)

data class CloudBackupUiState(
    val isAutoBackupEnabled: Boolean = false,
    val isBusy: Boolean = false,
    val lastBackupEpochMs: Long = 0L,
    val lastBackupSizeBytes: Long = 0L,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

data class GoalsUiState(
    val evaluations: List<GoalEvaluation> = emptyList(),
    val persons: List<PersonDocument> = emptyList(),
    val suggestedActions: List<String> = emptyList()
)

@OptIn(ExperimentalCoroutinesApi::class)
class TimeTrackerViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TimeTrackerApp
    private val store = app.store
    val logger = app.logger
    private val prefs = application.getSharedPreferences("time_tracker_prefs", Context.MODE_PRIVATE)

    private val _recordState = MutableStateFlow(RecordUiState())
    val recordState: StateFlow<RecordUiState> = _recordState.asStateFlow()

    private var lastKnownToday: LocalDate = LocalDate.now()

    private val _windowConfig = MutableStateFlow(
        WindowConfig(
            preset = TimeWindowPreset.DAILY,
            anchorDate = lastKnownToday,
            customStart = lastKnownToday.minusDays(6),
            customEnd = lastKnownToday
        )
    )

    private val _recommendWindowConfig = MutableStateFlow(
        WindowConfig(
            preset = TimeWindowPreset.DAILY,
            anchorDate = lastKnownToday,
            customStart = lastKnownToday.minusDays(6),
            customEnd = lastKnownToday
        )
    )

    /**
     * Automatically advances Observe and Recommend windows when the calendar date rolls over
     * while the app stays alive in memory overnight.
     */
    fun syncDateIfRolledOver() {
        val nowToday = LocalDate.now()
        if (nowToday == lastKnownToday) return
        val prevToday = lastKnownToday
        lastKnownToday = nowToday

        _windowConfig.update { cfg ->
            if (cfg.preset != TimeWindowPreset.CUSTOM && cfg.anchorDate == prevToday) {
                cfg.copy(anchorDate = nowToday)
            } else {
                cfg
            }
        }
        _recommendWindowConfig.update { cfg ->
            if (cfg.preset != TimeWindowPreset.CUSTOM && cfg.anchorDate == prevToday) {
                cfg.copy(anchorDate = nowToday)
            } else {
                cfg
            }
        }
    }

    private val _aiEngineMode = MutableStateFlow(
        runCatching {
            AiEngineMode.valueOf(prefs.getString("ai_engine_mode", AiEngineMode.ON_DEVICE_NANO.name) ?: AiEngineMode.ON_DEVICE_NANO.name)
        }.getOrDefault(AiEngineMode.ON_DEVICE_NANO)
    )
    val aiEngineMode: StateFlow<AiEngineMode> = _aiEngineMode.asStateFlow()

    private val _voiceLanguage = MutableStateFlow(VoiceLanguage.CANTONESE)
    val voiceLanguage: StateFlow<VoiceLanguage> = _voiceLanguage.asStateFlow()

    private val _geminiApiKey = MutableStateFlow(prefs.getString("gemini_api_key", "") ?: "")
    val geminiApiKey: StateFlow<String> = _geminiApiKey.asStateFlow()

    private val driveBackupClient = com.timetracker.app.data.backup.GoogleDriveBackupClient()
    private val _backupState = MutableStateFlow(
        CloudBackupUiState(
            isAutoBackupEnabled = prefs.getBoolean("drive_auto_backup", false),
            lastBackupEpochMs = prefs.getLong("drive_last_backup_ms", 0L),
            lastBackupSizeBytes = prefs.getLong("drive_last_backup_bytes", 0L)
        )
    )
    val backupState: StateFlow<CloudBackupUiState> = _backupState.asStateFlow()

    private val _aiRecommendations = MutableStateFlow<Triple<List<RecommendationItem>, Boolean, String?>>(
        Triple(emptyList(), false, null)
    )

    private val _hasCompletedOnboarding = MutableStateFlow(
        prefs.getBoolean("onboarding_completed", false)
    )
    val hasCompletedOnboarding: StateFlow<Boolean> = _hasCompletedOnboarding.asStateFlow()

    val allPersons: StateFlow<List<PersonDocument>> = store.observePersons()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeActivities: StateFlow<List<AttentionActivityDocument>> = store.observeActiveActivities()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentActivities: StateFlow<List<AttentionActivityDocument>> = store.observeRecentCompletedActivities(30)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val windowActivitiesFlow = _windowConfig.flatMapLatest { cfg ->
        val zone = ZoneId.systemDefault()
        val (fromMs, toMs) = TimeWindowAnalytics.computeRange(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            zoneId = zone
        )
        store.observeCompletedActivitiesInRange(fromMs, toMs)
    }

    private val recommendWindowActivitiesFlow = _recommendWindowConfig.flatMapLatest { cfg ->
        val zone = ZoneId.systemDefault()
        val (fromMs, toMs) = TimeWindowAnalytics.computeRange(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            zoneId = zone
        )
        store.observeCompletedActivitiesInRange(fromMs, toMs)
    }

    val observeState: StateFlow<ObserveUiState> = combine(
        _windowConfig,
        windowActivitiesFlow,
        allPersons
    ) { cfg, activities, persons ->
        val zone = ZoneId.systemDefault()
        val (fromMs, toMs) = TimeWindowAnalytics.computeRange(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            zoneId = zone
        )
        val windowMinutes = ((toMs - fromMs) / 60_000L).coerceAtLeast(1L)
        val analytics = TimeWindowAnalytics.analyze(activities, persons, cfg.preset, zone, windowMinutes)
        ObserveUiState(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            analytics = analytics
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ObserveUiState())

    val recommendState: StateFlow<RecommendUiState> = combine(
        _recommendWindowConfig,
        recommendWindowActivitiesFlow,
        allPersons,
        _aiRecommendations
    ) { cfg, activities, persons, aiTriple ->
        val zone = ZoneId.systemDefault()
        val snapshot = app.recommendationEngine.buildFactualSnapshot(activities, persons, zone)
        val onDevice = app.recommendationEngine.generateOnDeviceRecommendations(snapshot)
        RecommendUiState(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            snapshot = snapshot,
            onDeviceItems = onDevice,
            aiItems = aiTriple.first,
            isFetchingAi = aiTriple.second,
            aiError = aiTriple.third
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RecommendUiState())

    val appUsageSummary: StateFlow<com.timetracker.app.domain.AppUsageSummary> = combine(
        store.observeActivityMetrics(),
        store.observeRecommendationMetrics(),
        store.observeBatteryMetrics()
    ) { activityMetrics, recommendationMetrics, batterySamples ->
        com.timetracker.app.domain.AppUsageMetricsCalculator.summarize(
            activityMetrics = activityMetrics,
            recommendationMetrics = recommendationMetrics,
            batterySamples = batterySamples,
            zoneId = ZoneId.systemDefault()
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.timetracker.app.domain.AppUsageSummary())

    val goalsState: StateFlow<GoalsUiState> = combine(
        store.observeGoals(),
        store.observeActivities(),
        allPersons
    ) { goals, activities, persons ->
        val evaluations = GoalEvaluator.evaluateAll(
            goals = goals,
            activities = activities,
            persons = persons,
            nowMs = System.currentTimeMillis(),
            zoneId = ZoneId.systemDefault()
        )
        val topActions = activities
            .map { it.actionType.trim() }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(8)
        GoalsUiState(
            evaluations = evaluations,
            persons = persons,
            suggestedActions = topActions
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), GoalsUiState())

    init {
        viewModelScope.launch {
            runCatching { app.semanticEngine.sanitizeConflictingPersonAliases() }
            runCatching { app.semanticEngine.pruneUnreferencedPersons() }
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

    fun parseTranscript(rawTranscript: String) {
        val cleaned = rawTranscript.trim()
        if (cleaned.isBlank()) {
            _recordState.update { it.copy(isListening = false, errorMessage = "Please speak or enter an activity.") }
            return
        }

        val mode = _aiEngineMode.value
        val key = _geminiApiKey.value.trim()
        if (mode == AiEngineMode.CLOUD_FLASH_LITE && key.isBlank()) {
            _recordState.update {
                it.copy(
                    isListening = false,
                    errorMessage = "Cloud mode needs a free Gemini API key (Settings → Get Free API Key), or switch to On-Device Gemini Nano."
                )
            }
            return
        }

        val capturedAtMs = System.currentTimeMillis()
        app.appScope.launch {
            _recordState.update {
                it.copy(
                    isListening = false,
                    isProcessingLlm = true,
                    liveTranscript = cleaned,
                    errorMessage = null,
                    statusMessage = "Understanding with ${mode.label}..."
                )
            }

            val actives = store.getActiveActivities()
            val persons = store.getPersons()
            val zone = ZoneId.systemDefault()
            val locale = Locale.getDefault()

            val result = app.semanticEngine.interpretUtterance(
                mode = mode,
                apiKey = key,
                transcript = cleaned,
                activeActivities = actives,
                existingPersons = persons,
                now = Instant.ofEpochMilli(capturedAtMs).atZone(zone),
                zoneId = zone,
                locale = locale
            )

            result.fold(
                onSuccess = { interp ->
                    when (interp.intent) {
                        VoiceIntent.START -> handleStart(cleaned, interp, zone)
                        VoiceIntent.END -> handleEnd(cleaned, interp, actives, persons)
                        VoiceIntent.COMPLETE_RANGE -> {
                            _recordState.update {
                                it.copy(
                                    isProcessingLlm = false,
                                    pendingRange = cleaned to interp,
                                    statusMessage = null,
                                    errorMessage = null
                                )
                            }
                        }
                    }
                },
                onFailure = { ex ->
                    val lower = cleaned.lowercase(Locale.ROOT)
                    val looksLikeStopCommand = actives.isNotEmpty() && listOf("done", "stop", "finish", "完", "搞掂", "到咗").any { lower.contains(it) }
                    if (!looksLikeStopCommand) {
                        val fallback = app.semanticEngine.buildOfflineFallbackStart(cleaned, persons, capturedAtMs)
                        handleStart(cleaned, fallback, zone)
                        logger.warn(
                            "Record",
                            "AI failed; saved activity via offline fallback so entry was not lost",
                            mapOf("raw" to cleaned, "error" to (ex.message ?: "unknown"))
                        )
                        _recordState.update {
                            it.copy(
                                statusMessage = "Started (offline fallback): ${fallback.displayPath}",
                                errorMessage = null
                            )
                        }
                    } else {
                        _recordState.update {
                            it.copy(
                                isProcessingLlm = false,
                                statusMessage = null,
                                errorMessage = ex.message ?: "LLM understanding failed."
                            )
                        }
                    }
                }
            )
        }
    }

    private suspend fun handleStart(
        rawTranscript: String,
        interp: LlmInterpretation,
        zone: ZoneId
    ) {
        val resolvedPersons = app.semanticEngine.resolveOrCreatePersons(interp.people)
        val displayPeople = formatPeopleLabel(resolvedPersons.map { it.name })
        val displayPath = "$displayPeople → ${interp.actionType} → ${interp.details}"

        val traceJson = JSONObject().apply {
            put("engineMode", _aiEngineMode.value.name)
            put("voiceLanguage", _voiceLanguage.value.bcp47 ?: _voiceLanguage.value.name)
            put("zoneId", zone.id)
            put("startTranscript", rawTranscript)
            put("startIso", Instant.ofEpochMilli(interp.startEpochMs).atZone(zone).toString())
            put("startIntent", interp.intent.name)
            put("resolvedPersonIds", JSONArray(resolvedPersons.map { it.id }))
            put("resolvedPeople", JSONArray(resolvedPersons.map { it.name }))
            put("actionType", interp.actionType)
            put("details", interp.details)
            put("startReasoning", interp.reasoning)
            put("startRawLlmJson", interp.rawLlmJson)
        }.toString()

        val activity = AttentionActivityDocument(
            personIds = resolvedPersons.map { it.id },
            actionType = interp.actionType,
            details = interp.details,
            originalUtterance = rawTranscript,
            startTimestampUtc = interp.startEpochMs,
            endTimestampUtc = null,
            zoneId = zone.id,
            debugTraceJson = traceJson
        )
        store.upsertActivity(activity)
        val thresholdMins = com.timetracker.app.notifications.ForgottenTimerManager.computeThresholdMinutes(
            actionType = activity.actionType,
            details = activity.details,
            startTimestampUtc = activity.startTimestampUtc,
            historicalCompleted = store.getActivities(),
            zoneId = zone
        )
        com.timetracker.app.notifications.ForgottenTimerManager.scheduleReminder(app, activity.id, thresholdMins)
        com.timetracker.app.notifications.LiveActivityNotificationManager.sync(app)
        com.timetracker.app.widget.AttentionWidgetProvider.requestUpdate(app)
        interp.callMetrics?.let { m ->
            store.upsertActivityMetric(
                com.timetracker.app.data.local.ActivityMetricDocument(
                    activityId = activity.id,
                    startLlmTokenCount = m.totalTokens,
                    startLlmInputTokens = m.inputTokens,
                    startLlmOutputTokens = m.outputTokens,
                    startEstimatedCostUsd = m.estimatedCostUsd,
                    startProcessingStartTs = m.processingStartTs,
                    startProcessingEndTs = m.processingEndTs,
                    engineMode = _aiEngineMode.value.name,
                    modelName = m.modelName,
                    createdAtUtc = m.processingEndTs.takeIf { it > 0L } ?: System.currentTimeMillis()
                )
            )
        }
        logger.info("Record", "Started active attention activity", mapOf("id" to activity.id, "path" to displayPath, "remindMin" to thresholdMins))
        _recordState.update {
            it.copy(
                isProcessingLlm = false,
                liveTranscript = "",
                manualInput = "",
                pendingRange = null,
                statusMessage = "Started: $displayPath",
                errorMessage = null
            )
        }
    }

    private suspend fun handleEnd(
        rawTranscript: String,
        interp: LlmInterpretation,
        actives: List<AttentionActivityDocument>,
        persons: List<PersonDocument>
    ) {
        if (actives.isEmpty()) {
            _recordState.update {
                it.copy(
                    isProcessingLlm = false,
                    statusMessage = null,
                    errorMessage = "No active activity in progress to end."
                )
            }
            return
        }

        val personById = persons.associateBy { it.id }
        val target = actives.firstOrNull { it.id == interp.matchedActiveActivityId }
            ?: actives.firstOrNull { act ->
                val searchBlob = (act.actionType + " " + act.details + " " + act.originalUtterance + " " +
                    act.personIds.mapNotNull { personById[it]?.name }.joinToString(" ")).lowercase(Locale.ROOT)
                searchBlob.contains(interp.details.lowercase(Locale.ROOT)) ||
                    searchBlob.contains(interp.actionType.lowercase(Locale.ROOT))
            }
            ?: actives.first()

        val endMs = (interp.endEpochMs ?: System.currentTimeMillis()).coerceAtLeast(target.startTimestampUtc + 60_000L)
        val mins = (endMs - target.startTimestampUtc) / 60_000L
        val combinedUtterance = "${target.originalUtterance} | End: $rawTranscript"
        val updatedTrace = runCatching { JSONObject(target.debugTraceJson) }
            .getOrElse { JSONObject() }
            .apply {
                put("endMethod", "voice_llm")
                put("endTranscript", rawTranscript)
                put("endIso", Instant.ofEpochMilli(endMs).atZone(ZoneId.systemDefault()).toString())
                put("matchedActiveActivityId", target.id)
                put("llmReturnedActiveActivityId", interp.matchedActiveActivityId ?: JSONObject.NULL)
                put("activeCandidatesCount", actives.size)
                put("endReasoning", interp.reasoning)
                put("endRawLlmJson", interp.rawLlmJson)
                put("durationMinutes", mins)
            }.toString()

        store.upsertActivity(
            target.copy(
                endTimestampUtc = endMs,
                originalUtterance = combinedUtterance,
                debugTraceJson = updatedTrace
            )
        )
        com.timetracker.app.notifications.ForgottenTimerManager.cancelReminder(app, target.id)
        com.timetracker.app.notifications.LiveActivityNotificationManager.sync(app)
        com.timetracker.app.widget.AttentionWidgetProvider.requestUpdate(app)
        triggerAutoBackupIfEnabled()
        interp.callMetrics?.let { m ->
            val existing = store.getActivityMetricByActivityId(target.id)
            val updatedMetric = (existing ?: com.timetracker.app.data.local.ActivityMetricDocument(
                activityId = target.id,
                engineMode = _aiEngineMode.value.name,
                modelName = m.modelName,
                createdAtUtc = m.processingEndTs.takeIf { it > 0L } ?: System.currentTimeMillis()
            )).copy(
                endLlmTokenCount = m.totalTokens,
                endLlmInputTokens = m.inputTokens,
                endLlmOutputTokens = m.outputTokens,
                endEstimatedCostUsd = m.estimatedCostUsd,
                endProcessingStartTs = m.processingStartTs,
                endProcessingEndTs = m.processingEndTs
            )
            store.upsertActivityMetric(updatedMetric)
        }
        val label = target.details.ifBlank { target.actionType }
        logger.info("Record", "Completed active activity via LLM", mapOf("activityId" to target.id, "activity" to label, "minutes" to mins))
        _recordState.update {
            it.copy(
                isProcessingLlm = false,
                liveTranscript = "",
                manualInput = "",
                pendingRange = null,
                statusMessage = "Ended $label (${TimeWindowAnalytics.formatDuration(mins)})",
                errorMessage = null
            )
        }
    }

    fun endActiveActivityNow(activityId: String) {
        viewModelScope.launch {
            runCatching {
                val target = store.getActiveActivities().firstOrNull { it.id == activityId } ?: return@launch
                val endMs = System.currentTimeMillis().coerceAtLeast(target.startTimestampUtc + 60_000L)
                val mins = (endMs - target.startTimestampUtc) / 60_000L
                val updatedTrace = runCatching { JSONObject(target.debugTraceJson) }
                    .getOrElse { JSONObject() }
                    .apply {
                        put("endMethod", "manual_button")
                        put("endIso", Instant.ofEpochMilli(endMs).atZone(ZoneId.systemDefault()).toString())
                        put("durationMinutes", mins)
                    }.toString()
                store.upsertActivity(target.copy(endTimestampUtc = endMs, debugTraceJson = updatedTrace))
                com.timetracker.app.notifications.ForgottenTimerManager.cancelReminder(app, activityId)
                com.timetracker.app.notifications.LiveActivityNotificationManager.sync(app)
                com.timetracker.app.widget.AttentionWidgetProvider.requestUpdate(app)
                triggerAutoBackupIfEnabled()
                logger.info("Record", "Completed active activity via End button", mapOf("activityId" to activityId, "minutes" to mins))
                _recordState.update {
                    it.copy(statusMessage = "Completed activity (${TimeWindowAnalytics.formatDuration(mins)})", errorMessage = null)
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to complete active activity", ex)
            }
        }
    }

    fun savePendingRange() {
        val (rawTranscript, interp) = _recordState.value.pendingRange ?: return
        viewModelScope.launch {
            runCatching {
                val resolvedPersons = app.semanticEngine.resolveOrCreatePersons(interp.people)
                val displayPeople = formatPeopleLabel(resolvedPersons.map { it.name })
                val displayPath = "$displayPeople → ${interp.actionType} → ${interp.details}"
                val endMs = (interp.endEpochMs ?: System.currentTimeMillis()).coerceAtLeast(interp.startEpochMs + 60_000L)
                val zone = ZoneId.systemDefault()
                val mins = (endMs - interp.startEpochMs) / 60_000L

                val traceJson = JSONObject().apply {
                    put("engineMode", _aiEngineMode.value.name)
                    put("voiceLanguage", _voiceLanguage.value.bcp47 ?: _voiceLanguage.value.name)
                    put("zoneId", zone.id)
                    put("startTranscript", rawTranscript)
                    put("startIso", Instant.ofEpochMilli(interp.startEpochMs).atZone(zone).toString())
                    put("endIso", Instant.ofEpochMilli(endMs).atZone(zone).toString())
                    put("intent", interp.intent.name)
                    put("resolvedPeople", JSONArray(resolvedPersons.map { it.name }))
                    put("actionType", interp.actionType)
                    put("details", interp.details)
                    put("reasoning", interp.reasoning)
                    put("rawLlmJson", interp.rawLlmJson)
                    put("durationMinutes", mins)
                }.toString()

                val rangeActivity = AttentionActivityDocument(
                    personIds = resolvedPersons.map { it.id },
                    actionType = interp.actionType,
                    details = interp.details,
                    originalUtterance = rawTranscript,
                    startTimestampUtc = interp.startEpochMs,
                    endTimestampUtc = endMs,
                    zoneId = zone.id,
                    debugTraceJson = traceJson
                )
                store.upsertActivity(rangeActivity)
                interp.callMetrics?.let { m ->
                    store.upsertActivityMetric(
                        com.timetracker.app.data.local.ActivityMetricDocument(
                            activityId = rangeActivity.id,
                            startLlmTokenCount = m.totalTokens,
                            startLlmInputTokens = m.inputTokens,
                            startLlmOutputTokens = m.outputTokens,
                            startEstimatedCostUsd = m.estimatedCostUsd,
                            startProcessingStartTs = m.processingStartTs,
                            startProcessingEndTs = m.processingEndTs,
                            engineMode = _aiEngineMode.value.name,
                            modelName = m.modelName,
                            createdAtUtc = m.processingEndTs.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                    )
                }
                logger.info("Record", "Saved completed range via LLM", mapOf("path" to displayPath))
                _recordState.update {
                    it.copy(
                        pendingRange = null,
                        liveTranscript = "",
                        manualInput = "",
                        statusMessage = "Saved: $displayPath",
                        errorMessage = null
                    )
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to save range activity", ex)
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

    fun deleteActivity(activityId: String) {
        viewModelScope.launch {
            store.deleteActivity(activityId)
            com.timetracker.app.notifications.ForgottenTimerManager.cancelReminder(app, activityId)
            com.timetracker.app.notifications.LiveActivityNotificationManager.sync(app)
            com.timetracker.app.widget.AttentionWidgetProvider.requestUpdate(app)
            app.semanticEngine.pruneUnreferencedPersons()
            logger.info("Record", "Deleted activity", mapOf("activityId" to activityId))
        }
    }

    fun correctActivityClassification(
        activityId: String,
        oldPeopleLabel: String,
        newPeopleInput: String,
        newActionType: String,
        newDetails: String,
        newDurationMinutes: Long? = null,
        newStartTimestampUtc: Long? = null
    ) {
        val parsedNewPeople = parsePeopleNames(newPeopleInput)
        val action = newActionType.trim()
        val detail = newDetails.trim()
        if (parsedNewPeople.isEmpty() || action.isBlank() || detail.isBlank()) return

        viewModelScope.launch {
            runCatching {
                val allActivities = store.getActivities()
                val target = allActivities.firstOrNull { it.id == activityId } ?: return@launch
                val allPersonsSnapshot = store.getPersons()
                val resolvedPersons = app.semanticEngine.resolveOrCreatePersons(parsedNewPeople)

                // Learn phonetic ASR alias ONLY when reassigning from an unconfigured ASR typo
                // (e.g. "barbie" -> Bobby), NEVER when reassigning between two real people (e.g. Chloe -> Bobby).
                val oldPeopleList = parsePeopleNames(oldPeopleLabel)
                if (oldPeopleList.size == 1 && resolvedPersons.size == 1) {
                    val oldNorm = oldPeopleList.first().trim().lowercase(Locale.ROOT)
                    val targetPerson = resolvedPersons.first()
                    if (oldNorm.isNotBlank() && !oldNorm.equals(targetPerson.name, ignoreCase = true)) {
                        val oldPerson = allPersonsSnapshot.firstOrNull { it.name.equals(oldNorm, ignoreCase = true) }
                        val isRealConfiguredPerson = oldPerson != null && (
                            oldPerson.relationshipToUser.isNotBlank() ||
                                oldPerson.profilePic != null ||
                                allActivities.any { it.id != activityId && oldPerson.id in it.personIds }
                            )
                        if (!isRealConfiguredPerson) {
                            val mergedAliases = (targetPerson.aliases + oldNorm).distinct()
                            store.upsertPerson(targetPerson.copy(aliases = mergedAliases))
                        }
                    }
                }

                val updatedStartMs = newStartTimestampUtc ?: target.startTimestampUtc
                val updatedEndMs = if (target.endTimestampUtc != null) {
                    val effectiveDurationMins = (newDurationMinutes ?: target.durationMinutes).coerceAtLeast(1L)
                    updatedStartMs + (effectiveDurationMins * 60_000L)
                } else {
                    null
                }
                val timeChanged = updatedStartMs != target.startTimestampUtc || updatedEndMs != target.endTimestampUtc
                val updatedTrace = if (timeChanged) {
                    runCatching { JSONObject(target.debugTraceJson) }
                        .getOrElse { JSONObject() }
                        .apply {
                            put("startIso", Instant.ofEpochMilli(updatedStartMs).atZone(ZoneId.systemDefault()).toString())
                            if (updatedEndMs != null) {
                                put("endIso", Instant.ofEpochMilli(updatedEndMs).atZone(ZoneId.systemDefault()).toString())
                                put("durationMinutes", (updatedEndMs - updatedStartMs) / 60_000L)
                            }
                            put("timeEditedManually", true)
                        }.toString()
                } else {
                    target.debugTraceJson
                }

                store.upsertActivity(
                    target.copy(
                        personIds = resolvedPersons.map { it.id },
                        actionType = action,
                        details = detail,
                        startTimestampUtc = updatedStartMs,
                        endTimestampUtc = updatedEndMs,
                        debugTraceJson = updatedTrace
                    )
                )
                app.semanticEngine.pruneUnreferencedPersons()
                val newPath = "${formatPeopleLabel(resolvedPersons.map { it.name })} → $action → $detail"
                logger.info(
                    "Record",
                    "User updated activity",
                    mapOf(
                        "activityId" to activityId,
                        "oldPeople" to oldPeopleLabel,
                        "newPath" to newPath,
                        "durationMinutes" to (newDurationMinutes ?: target.durationMinutes)
                    )
                )
                val durationSuffix = if (updatedEndMs != null) {
                    " (${TimeWindowAnalytics.formatDuration((updatedEndMs - updatedStartMs) / 60_000L)})"
                } else ""
                _recordState.update {
                    it.copy(statusMessage = "Updated: $newPath$durationSuffix", errorMessage = null)
                }
            }.onFailure { ex ->
                logger.error("Record", "Failed to update activity", ex)
                _recordState.update { it.copy(errorMessage = "Update failed: ${ex.message}") }
            }
        }
    }

    // --- Observe Window Actions ---
    fun selectWindowPreset(preset: TimeWindowPreset) {
        _windowConfig.update { cfg ->
            cfg.copy(preset = preset, anchorDate = LocalDate.now())
        }
    }

    fun shiftAnchorDate(delta: Long) {
        _windowConfig.update { cfg ->
            when (cfg.preset) {
                TimeWindowPreset.DAILY -> cfg.copy(anchorDate = cfg.anchorDate.plusDays(delta))
                TimeWindowPreset.WEEKLY -> cfg.copy(anchorDate = cfg.anchorDate.plusWeeks(delta))
                TimeWindowPreset.MONTHLY -> cfg.copy(anchorDate = cfg.anchorDate.plusMonths(delta))
                TimeWindowPreset.YEARLY -> cfg.copy(anchorDate = cfg.anchorDate.plusYears(delta))
                TimeWindowPreset.CUSTOM -> cfg
            }
        }
    }

    fun setCustomRange(start: LocalDate, end: LocalDate) {
        _windowConfig.update { it.copy(preset = TimeWindowPreset.CUSTOM, customStart = start, customEnd = end) }
    }

    // --- Recommend Window & AI Actions ---
    fun selectRecommendWindowPreset(preset: TimeWindowPreset) {
        _recommendWindowConfig.update { cfg ->
            cfg.copy(preset = preset, anchorDate = LocalDate.now())
        }
        _aiRecommendations.update { Triple(it.first, it.second, null) }
    }

    fun shiftRecommendAnchorDate(delta: Long) {
        _recommendWindowConfig.update { cfg ->
            when (cfg.preset) {
                TimeWindowPreset.DAILY -> cfg.copy(anchorDate = cfg.anchorDate.plusDays(delta))
                TimeWindowPreset.WEEKLY -> cfg.copy(anchorDate = cfg.anchorDate.plusWeeks(delta))
                TimeWindowPreset.MONTHLY -> cfg.copy(anchorDate = cfg.anchorDate.plusMonths(delta))
                TimeWindowPreset.YEARLY -> cfg.copy(anchorDate = cfg.anchorDate.plusYears(delta))
                TimeWindowPreset.CUSTOM -> cfg
            }
        }
        _aiRecommendations.update { Triple(it.first, it.second, null) }
    }

    fun setRecommendCustomRange(start: LocalDate, end: LocalDate) {
        _recommendWindowConfig.update { it.copy(preset = TimeWindowPreset.CUSTOM, customStart = start, customEnd = end) }
        _aiRecommendations.update { Triple(it.first, it.second, null) }
    }

    // --- Attention Goals Actions ---
    fun saveGoal(goal: AttentionGoalDocument) {
        viewModelScope.launch {
            runCatching {
                val normalized = goal.copy(
                    title = goal.title.trim(),
                    actionFilter = goal.actionFilter.trim(),
                    targetMinutes = goal.targetMinutes.coerceAtLeast(1L),
                    createdAtUtc = if (goal.createdAtUtc > 0L) goal.createdAtUtc else System.currentTimeMillis()
                )
                store.upsertGoal(normalized)
                triggerAutoBackupIfEnabled()
                logger.info(
                    "Goals",
                    "Saved attention goal",
                    mapOf(
                        "goalId" to normalized.id,
                        "cadence" to normalized.cadence,
                        "direction" to normalized.direction,
                        "targetMinutes" to normalized.targetMinutes
                    )
                )
            }.onFailure { ex ->
                logger.error("Goals", "Failed to save attention goal", ex)
            }
        }
    }

    fun deleteGoal(goalId: String) {
        viewModelScope.launch {
            runCatching {
                store.deleteGoal(goalId)
                triggerAutoBackupIfEnabled()
                logger.info("Goals", "Deleted attention goal", mapOf("goalId" to goalId))
            }.onFailure { ex ->
                logger.error("Goals", "Failed to delete attention goal", ex)
            }
        }
    }

    fun requestGeminiResearch() {
        val key = _geminiApiKey.value.trim()
        if (key.isBlank()) {
            _aiRecommendations.value = Triple(emptyList(), false, "Add a Gemini API key in Settings (top-right) to enable AI research synthesis.")
            return
        }
        val cfg = _recommendWindowConfig.value
        val zone = ZoneId.systemDefault()
        val (fromMs, toMs) = TimeWindowAnalytics.computeRange(
            preset = cfg.preset,
            anchorDate = cfg.anchorDate,
            customStart = cfg.customStart,
            customEnd = cfg.customEnd,
            zoneId = zone
        )
        val windowMinutes = ((toMs - fromMs) / 60_000L).coerceAtLeast(1L)
        val windowLabel = when (cfg.preset) {
            TimeWindowPreset.DAILY -> "${cfg.anchorDate} (${cfg.preset.label})"
            TimeWindowPreset.WEEKLY -> "Week of ${cfg.anchorDate} (${cfg.preset.label})"
            TimeWindowPreset.MONTHLY -> "${cfg.anchorDate.month} ${cfg.anchorDate.year} (${cfg.preset.label})"
            TimeWindowPreset.YEARLY -> "${cfg.anchorDate.year} (${cfg.preset.label})"
            TimeWindowPreset.CUSTOM -> "${cfg.customStart} → ${cfg.customEnd} (Custom)"
        }

        viewModelScope.launch {
            val persons = store.getPersons()
            val allActivities = store.getActivities()
            val activities = allActivities
                .filter { !it.isActive && it.startTimestampUtc in fromMs until toMs }
                .sortedBy { it.startTimestampUtc }
            if (activities.isEmpty()) {
                _aiRecommendations.value = Triple(emptyList(), false, "No completed activities in this time window. Pick another window or log activities first.")
                return@launch
            }
            val snapshot = app.recommendationEngine.buildFactualSnapshot(activities, persons, zone)
            val analytics = TimeWindowAnalytics.analyze(activities, persons, cfg.preset, zone, windowMinutes)
            val goalEvaluations = GoalEvaluator.evaluateAll(
                goals = store.getGoals(),
                activities = allActivities,
                persons = persons,
                nowMs = System.currentTimeMillis(),
                zoneId = zone
            )

            _aiRecommendations.value = Triple(_aiRecommendations.value.first, true, null)
            val result = app.recommendationEngine.fetchGeminiResearchRecommendations(
                apiKey = key,
                snapshot = snapshot,
                analytics = analytics,
                persons = persons,
                activities = activities,
                goalEvaluations = goalEvaluations,
                windowLabel = windowLabel,
                zoneId = zone,
                onMetricRecorded = { metric -> store.insertRecommendationMetric(metric) }
            )
            result.fold(
                onSuccess = { list -> _aiRecommendations.value = Triple(list, false, null) },
                onFailure = { ex -> _aiRecommendations.value = Triple(emptyList(), false, ex.message ?: "Request failed") }
            )
        }
    }

    // --- FRE Onboarding & People Profiles ---
    fun completeOnboarding(userName: String, profilePicPath: String?) {
        val trimmed = userName.trim().ifBlank { "Self" }
        viewModelScope.launch {
            val existingSelf = store.getPersons().firstOrNull {
                it.relationshipToUser.equals("Self", ignoreCase = true)
            }
            val selfPerson = (existingSelf ?: PersonDocument(
                name = trimmed,
                relationshipToUser = "Self",
                colorHex = 0xFF3B82F6L
            )).copy(
                name = trimmed,
                relationshipToUser = "Self",
                profilePic = profilePicPath ?: existingSelf?.profilePic,
                aliases = ((existingSelf?.aliases ?: emptyList()) + listOf("self", "me", "myself", "i"))
                    .map { it.lowercase(Locale.ROOT) }
                    .distinct()
            )
            store.upsertPerson(selfPerson)
            prefs.edit().putBoolean("onboarding_completed", true).apply()
            _hasCompletedOnboarding.value = true
            logger.info("Onboarding", "Completed FRE onboarding", mapOf("selfName" to trimmed))
        }
    }

    fun savePersonProfile(
        personId: String?,
        name: String,
        relationshipToUser: String,
        profilePicPath: String?,
        aliasesCsv: String
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) return
        val parsedAliases = aliasesCsv.split(",")
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotBlank() }
            .distinct()

        viewModelScope.launch {
            val all = store.getPersons()
            val existing = personId?.let { id -> all.firstOrNull { it.id == id } }
            val palette = listOf(
                0xFFEC4899L, 0xFF3B82F6L, 0xFF10B981L, 0xFFF59E0BL,
                0xFF8B5CF6L, 0xFF06B6D4L, 0xFF6366F1L, 0xFFF97316L
            )
            val isSelf = existing?.relationshipToUser.equals("Self", ignoreCase = true) ||
                relationshipToUser.equals("Self", ignoreCase = true)
            val finalAliases = if (isSelf) {
                (parsedAliases + listOf("self", "me", "myself", "i")).distinct()
            } else {
                parsedAliases
            }

            val updated = if (existing != null) {
                existing.copy(
                    name = trimmedName,
                    relationshipToUser = if (isSelf) "Self" else relationshipToUser.trim(),
                    profilePic = profilePicPath,
                    aliases = finalAliases
                )
            } else {
                PersonDocument(
                    name = trimmedName,
                    relationshipToUser = relationshipToUser.trim(),
                    profilePic = profilePicPath,
                    aliases = finalAliases,
                    colorHex = palette[all.size % palette.size]
                )
            }
            store.upsertPerson(updated)
            logger.info("People", "Saved person profile", mapOf("id" to updated.id, "name" to updated.name))
        }
    }

    // --- App Settings & Cloud Backup (Google Drive + Portable ZIP) ---
    fun saveGeminiApiKey(key: String) {
        prefs.edit().putString("gemini_api_key", key.trim()).apply()
        _geminiApiKey.value = key.trim()
        logger.info("Settings", "Updated Gemini API key", mapOf("configured" to key.isNotBlank()))
    }

    fun setAutoBackupEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("drive_auto_backup", enabled).apply()
        _backupState.update { it.copy(isAutoBackupEnabled = enabled, errorMessage = null) }
    }

    fun reportBackupError(message: String) {
        _backupState.update { it.copy(isBusy = false, statusMessage = null, errorMessage = message) }
    }

    fun backupToGoogleDrive(accessToken: String) {
        viewModelScope.launch {
            _backupState.update { it.copy(isBusy = true, statusMessage = "Uploading backup to Google Drive…", errorMessage = null) }
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val zipBytes = com.timetracker.app.data.backup.BackupArchiveManager.createBackupZipBytes(app.filesDir)
                    driveBackupClient.uploadBackup(accessToken, zipBytes).getOrThrow()
                }
            }
            result.fold(
                onSuccess = { meta ->
                    val nowMs = System.currentTimeMillis()
                    prefs.edit()
                        .putLong("drive_last_backup_ms", nowMs)
                        .putLong("drive_last_backup_bytes", meta.sizeBytes)
                        .apply()
                    logger.info("Backup", "Uploaded backup to Google Drive appDataFolder", mapOf("bytes" to meta.sizeBytes))
                    _backupState.update {
                        it.copy(
                            isBusy = false,
                            lastBackupEpochMs = nowMs,
                            lastBackupSizeBytes = meta.sizeBytes,
                            statusMessage = "Backed up to Google Drive (${com.timetracker.app.domain.StorageUsageInspector.formatBytes(meta.sizeBytes)}).",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { ex ->
                    logger.error("Backup", "Google Drive upload failed", ex)
                    _backupState.update {
                        it.copy(isBusy = false, statusMessage = null, errorMessage = ex.message ?: "Google Drive backup failed.")
                    }
                }
            )
        }
    }

    fun restoreFromGoogleDrive(accessToken: String) {
        viewModelScope.launch {
            _backupState.update { it.copy(isBusy = true, statusMessage = "Downloading backup from Google Drive…", errorMessage = null) }
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val zipBytes = driveBackupClient.downloadLatestBackup(accessToken).getOrThrow()
                    val restored = com.timetracker.app.data.backup.BackupArchiveManager.restoreBackupZipBytes(app.filesDir, zipBytes)
                    store.reloadFromDisk()
                    restored
                }
            }
            result.fold(
                onSuccess = { restored ->
                    com.timetracker.app.notifications.LiveActivityNotificationManager.sync(app)
                    com.timetracker.app.widget.AttentionWidgetProvider.requestUpdate(app)
                    logger.info("Backup", "Restored backup from Google Drive", mapOf("files" to restored.restoredFilesCount))
                    _backupState.update {
                        it.copy(
                            isBusy = false,
                            statusMessage = "Restored ${restored.restoredFilesCount} files from Google Drive.",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { ex ->
                    logger.error("Backup", "Google Drive restore failed", ex)
                    _backupState.update {
                        it.copy(isBusy = false, statusMessage = null, errorMessage = ex.message ?: "Google Drive restore failed.")
                    }
                }
            )
        }
    }

    fun exportBackupToUri(uri: android.net.Uri) {
        viewModelScope.launch {
            _backupState.update { it.copy(isBusy = true, statusMessage = "Exporting backup archive…", errorMessage = null) }
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val zipBytes = com.timetracker.app.data.backup.BackupArchiveManager.createBackupZipBytes(app.filesDir)
                    app.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(zipBytes)
                        out.flush()
                    } ?: throw IllegalStateException("Could not open destination file.")
                    zipBytes.size.toLong()
                }
            }
            result.fold(
                onSuccess = { size ->
                    val nowMs = System.currentTimeMillis()
                    prefs.edit()
                        .putLong("drive_last_backup_ms", nowMs)
                        .putLong("drive_last_backup_bytes", size)
                        .apply()
                    _backupState.update {
                        it.copy(
                            isBusy = false,
                            lastBackupEpochMs = nowMs,
                            lastBackupSizeBytes = size,
                            statusMessage = "Exported backup (${com.timetracker.app.domain.StorageUsageInspector.formatBytes(size)}).",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { ex ->
                    _backupState.update {
                        it.copy(isBusy = false, statusMessage = null, errorMessage = ex.message ?: "Export failed.")
                    }
                }
            )
        }
    }

    fun importBackupFromUri(uri: android.net.Uri) {
        viewModelScope.launch {
            _backupState.update { it.copy(isBusy = true, statusMessage = "Restoring from backup file…", errorMessage = null) }
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val zipBytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Could not read selected backup file.")
                    val restored = com.timetracker.app.data.backup.BackupArchiveManager.restoreBackupZipBytes(app.filesDir, zipBytes)
                    store.reloadFromDisk()
                    restored
                }
            }
            result.fold(
                onSuccess = { restored ->
                    com.timetracker.app.notifications.LiveActivityNotificationManager.sync(app)
                    com.timetracker.app.widget.AttentionWidgetProvider.requestUpdate(app)
                    _backupState.update {
                        it.copy(
                            isBusy = false,
                            statusMessage = "Restored ${restored.restoredFilesCount} files from backup archive.",
                            errorMessage = null
                        )
                    }
                },
                onFailure = { ex ->
                    _backupState.update {
                        it.copy(isBusy = false, statusMessage = null, errorMessage = ex.message ?: "Restore failed.")
                    }
                }
            )
        }
    }

    /**
     * Silently uploads a Google Drive backup if Auto-Backup is enabled and >= 15 minutes
     * have elapsed since the previous backup (never interrupts the user with UI dialogs).
     */
    fun triggerAutoBackupIfEnabled() {
        val state = _backupState.value
        if (!state.isAutoBackupEnabled || state.isBusy) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - state.lastBackupEpochMs < 15 * 60_000L) return

        val authRequest = com.google.android.gms.auth.api.identity.AuthorizationRequest.builder()
            .setRequestedScopes(listOf(com.google.android.gms.common.api.Scope(com.timetracker.app.data.backup.GoogleDriveBackupClient.DRIVE_APPDATA_SCOPE)))
            .build()
        com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(app)
            .authorize(authRequest)
            .addOnSuccessListener { authResult ->
                val token = authResult.accessToken
                if (!authResult.hasResolution() && !token.isNullOrBlank()) {
                    backupToGoogleDrive(token)
                }
            }
    }

    fun seedDemoDay() {
        viewModelScope.launch {
            val today = LocalDate.now()
            val zone = ZoneId.systemDefault()

            val bobby = app.semanticEngine.resolveOrCreatePersons(listOf("Bobby")).first()
                .let { p -> p.copy(relationshipToUser = "Son", colorHex = 0xFFEC4899L).also { store.upsertPerson(it) } }
            val self = app.semanticEngine.resolveOrCreatePersons(listOf("Self")).first()
                .let { p -> p.copy(relationshipToUser = "Self", colorHex = 0xFF3B82F6L).also { store.upsertPerson(it) } }

            fun addAct(personIds: List<String>, action: String, details: String, raw: String, h1: Int, m1: Int, h2: Int, m2: Int) =
                AttentionActivityDocument(
                    personIds = personIds,
                    actionType = action,
                    details = details,
                    originalUtterance = raw,
                    startTimestampUtc = today.atTime(h1, m1).atZone(zone).toInstant().toEpochMilli(),
                    endTimestampUtc = today.atTime(h2, m2).atZone(zone).toInstant().toEpochMilli(),
                    zoneId = zone.id
                )

            listOf(
                addAct(listOf(bobby.id, self.id), "Cooking", "Breakfast", "Cooking breakfast for myself and Bobby | End: Done", 7, 30, 8, 0),
                addAct(listOf(self.id), "Work", "Company tasks", "做公司d野 | End: Done", 9, 0, 11, 0),
                addAct(listOf(bobby.id), "Playing", "Ball pit", "我同Bobby去波波池玩 | End: 玩完", 15, 0, 16, 0),
                addAct(listOf(bobby.id), "Sleeping", "Sleep soothing", "Taking Bobby to sleep | End: Bobby瞓咗喇", 22, 0, 22, 30)
            ).forEach { store.upsertActivity(it) }

            logger.info("Demo", "Loaded sample day in NoSQL JSON store", mapOf("count" to 4))
            _recordState.update { it.copy(statusMessage = "Loaded sample day (including multi-person Breakfast).") }
        }
    }

    private data class WindowConfig(
        val preset: TimeWindowPreset,
        val anchorDate: LocalDate,
        val customStart: LocalDate,
        val customEnd: LocalDate
    )
}
