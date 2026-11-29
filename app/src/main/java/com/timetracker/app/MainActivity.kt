package com.timetracker.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.timetracker.app.ui.TimeTrackerViewModel
import com.timetracker.app.ui.screens.LogsSettingsDialog
import com.timetracker.app.ui.screens.ObserveScreen
import com.timetracker.app.ui.screens.RecommendScreen
import com.timetracker.app.ui.screens.RecordScreen
import com.timetracker.app.ui.theme.TimeTrackerTheme
import com.timetracker.app.voice.VoiceCaptureManager

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TimeTrackerTheme {
                TimeTrackerRoot()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeTrackerRoot(vm: TimeTrackerViewModel = viewModel()) {
    val context = LocalContext.current
    val recordState by vm.recordState.collectAsState()
    val observeState by vm.observeState.collectAsState()
    val recommendState by vm.recommendState.collectAsState()
    val activeActivities by vm.activeActivities.collectAsState()
    val recentActivities by vm.recentActivities.collectAsState()
    val allPersons by vm.allPersons.collectAsState()
    val logs by vm.filteredLogs.collectAsState()
    val logFilter by vm.logFilter.collectAsState()
    val geminiApiKey by vm.geminiApiKey.collectAsState()
    val aiEngineMode by vm.aiEngineMode.collectAsState()
    val voiceLanguage by vm.voiceLanguage.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showLogsSettings by remember { mutableStateOf(false) }

    val voiceManager = remember { VoiceCaptureManager(context, vm.logger) }
    DisposableEffect(Unit) {
        onDispose { voiceManager.destroy() }
    }

    fun startVoiceCapture() {
        vm.setListening(true)
        voiceManager.startListening(
            language = voiceLanguage,
            onPartial = { vm.onPartialTranscript(it) },
            onFinalResult = { vm.parseTranscript(it) },
            onError = { err ->
                vm.setError(err)
                vm.logger.warn("UI", "Voice capture ended with error", mapOf("error" to err))
            }
        )
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startVoiceCapture()
        } else {
            vm.logger.warn("Permission", "RECORD_AUDIO denied by user")
        }
    }

    val tabs = listOf(
        Triple("Record", Icons.Default.Mic, 0),
        Triple("Observe", Icons.Default.BarChart, 1),
        Triple("Recommend", Icons.Default.Lightbulb, 2)
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Attention Tracker") },
                actions = {
                    IconButton(onClick = { showLogsSettings = true }) {
                        Icon(Icons.Default.BugReport, contentDescription = "Logs and settings")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEach { (title, icon, idx) ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(icon, contentDescription = title) },
                        label = { Text(title) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> RecordScreen(
                    state = recordState,
                    aiEngineLabel = aiEngineMode.label,
                    voiceLanguage = voiceLanguage,
                    activeActivities = activeActivities,
                    recentActivities = recentActivities,
                    allPersons = allPersons,
                    onSelectVoiceLanguage = vm::setVoiceLanguage,
                    onOpenSettings = { showLogsSettings = true },
                    onToggleMic = {
                        if (recordState.isListening) {
                            voiceManager.stopListening()
                            vm.setListening(false)
                        } else {
                            val hasPerm = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasPerm) {
                                startVoiceCapture()
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    onManualInputChanged = vm::onManualInputChanged,
                    onParseManual = { vm.parseTranscript(recordState.manualInput) },
                    onConfirmSave = vm::savePendingRange,
                    onDismissPending = vm::dismissPending,
                    onEndActiveNow = vm::endActiveActivityNow,
                    onDebugCopied = vm::notifyStatus,
                    onCorrectActivity = vm::correctActivityClassification,
                    onDeleteActivity = vm::deleteActivity,
                    onSeedDemo = vm::seedDemoDay
                )
                1 -> ObserveScreen(
                    state = observeState,
                    onSelectPreset = vm::selectWindowPreset,
                    onShiftAnchor = vm::shiftAnchorDate,
                    onSetCustomRange = vm::setCustomRange
                )
                2 -> RecommendScreen(
                    state = recommendState,
                    onRequestGeminiResearch = vm::requestGeminiResearch
                )
            }
        }
    }

    if (showLogsSettings) {
        LogsSettingsDialog(
            logs = logs,
            currentLevel = logFilter.first,
            currentQuery = logFilter.second,
            aiEngineMode = aiEngineMode,
            geminiApiKey = geminiApiKey,
            onSelectAiMode = vm::setAiEngineMode,
            onFilterChanged = vm::setLogFilter,
            onSaveApiKey = vm::saveGeminiApiKey,
            onClearLogs = vm::clearLogs,
            onSeedDemo = vm::seedDemoDay,
            onDismiss = { showLogsSettings = false }
        )
    }
}
