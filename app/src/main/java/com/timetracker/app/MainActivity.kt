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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.timetracker.app.ui.TimeTrackerViewModel
import com.timetracker.app.ui.screens.GoalsScreen
import com.timetracker.app.ui.screens.ObserveScreen
import com.timetracker.app.ui.screens.OnboardingScreen
import com.timetracker.app.ui.screens.RecommendScreen
import com.timetracker.app.ui.screens.RecordScreen
import com.timetracker.app.ui.screens.SettingsScreen
import com.timetracker.app.ui.theme.TimeTrackerTheme
import com.timetracker.app.voice.VoiceCaptureManager

class MainActivity : ComponentActivity() {
    private val autoVoiceRequestCounter = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        consumeAutoVoiceIntent(intent)
        setContent {
            TimeTrackerTheme {
                TimeTrackerRoot(autoVoiceTrigger = autoVoiceRequestCounter.intValue)
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeAutoVoiceIntent(intent)
    }

    private fun consumeAutoVoiceIntent(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTO_START_VOICE, false) == true) {
            intent.removeExtra(EXTRA_AUTO_START_VOICE)
            autoVoiceRequestCounter.intValue += 1
        }
    }

    override fun onResume() {
        super.onResume()
        (application as? TimeTrackerApp)?.batteryUsageTracker?.onForegroundStart()
    }

    override fun onPause() {
        (application as? TimeTrackerApp)?.batteryUsageTracker?.onForegroundEnd()
        super.onPause()
    }

    companion object {
        const val EXTRA_AUTO_START_VOICE = "extra_auto_start_voice"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeTrackerRoot(
    autoVoiceTrigger: Int = 0,
    vm: TimeTrackerViewModel = viewModel()
) {
    val context = LocalContext.current
    val hasCompletedOnboarding by vm.hasCompletedOnboarding.collectAsState()
    val recordState by vm.recordState.collectAsState()
    val observeState by vm.observeState.collectAsState()
    val goalsState by vm.goalsState.collectAsState()
    val recommendState by vm.recommendState.collectAsState()
    val activeActivities by vm.activeActivities.collectAsState()
    val recentActivities by vm.recentActivities.collectAsState()
    val allPersons by vm.allPersons.collectAsState()
    val geminiApiKey by vm.geminiApiKey.collectAsState()
    val aiEngineMode by vm.aiEngineMode.collectAsState()
    val voiceLanguage by vm.voiceLanguage.collectAsState()
    val appUsageSummary by vm.appUsageSummary.collectAsState()
    val backupState by vm.backupState.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(selectedTab) {
        vm.syncDateIfRolledOver()
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                vm.syncDateIfRolledOver()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    androidx.compose.runtime.LaunchedEffect(showSettings) {
        if (showSettings) {
            (context.applicationContext as? TimeTrackerApp)?.batteryUsageTracker?.checkpointNow()
        }
    }

    // Request POST_NOTIFICATIONS gracefully on Android 13+ when an activity is in progress
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            com.timetracker.app.notifications.LiveActivityNotificationManager.sync(context)
        }
    }
    var askedNotificationPermission by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(activeActivities.isNotEmpty(), hasCompletedOnboarding) {
        if (hasCompletedOnboarding && activeActivities.isNotEmpty() && !askedNotificationPermission &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
        ) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                askedNotificationPermission = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    if (!hasCompletedOnboarding) {
        OnboardingScreen(
            onComplete = { userName, profilePicPath ->
                vm.completeOnboarding(userName, profilePicPath)
            }
        )
        return
    }

    if (showSettings) {
        SettingsScreen(
            persons = allPersons,
            aiEngineMode = aiEngineMode,
            geminiApiKey = geminiApiKey,
            appUsageSummary = appUsageSummary,
            backupState = backupState,
            onSavePersonProfile = vm::savePersonProfile,
            onSelectAiMode = vm::setAiEngineMode,
            onSaveApiKey = vm::saveGeminiApiKey,
            onToggleAutoBackup = vm::setAutoBackupEnabled,
            onBackupToDrive = vm::backupToGoogleDrive,
            onRestoreFromDrive = vm::restoreFromGoogleDrive,
            onExportBackupZip = vm::exportBackupToUri,
            onImportBackupZip = vm::importBackupFromUri,
            onBackupError = vm::reportBackupError,
            onSeedDemo = vm::seedDemoDay,
            onNavigateBack = { showSettings = false }
        )
        return
    }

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

    // Trigger voice capture immediately when launched from Home Screen Widget's Mic button
    androidx.compose.runtime.LaunchedEffect(autoVoiceTrigger) {
        if (autoVoiceTrigger > 0) {
            showSettings = false
            selectedTab = 0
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
    }

    val tabs = listOf(
        Triple("Record", Icons.Default.Mic, 0),
        Triple("Observe", Icons.Default.BarChart, 1),
        Triple("Goals", Icons.Default.Flag, 2),
        Triple("Recommend", Icons.Default.Lightbulb, 3)
    )

    val selfPerson = remember(allPersons) {
        allPersons.firstOrNull { it.relationshipToUser.equals("Self", ignoreCase = true) }
    }
    val selfFirstName = remember(selfPerson) {
        selfPerson?.name
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.firstOrNull()
            ?.takeIf { it.isNotBlank() && !it.equals("Self", ignoreCase = true) }
    }
    val appBarTitle = if (selfFirstName != null) "${selfFirstName}'s Attentions" else "Attention Tracker"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)
                    ) {
                        if (selfPerson != null) {
                            com.timetracker.app.ui.components.PersonAvatar(
                                name = selfPerson.name,
                                profilePicPath = selfPerson.profilePic,
                                colorHex = selfPerson.colorHex,
                                size = 32.dp
                            )
                        }
                        Text(appBarTitle)
                    }
                },
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEach { (label, icon, index) ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> RecordScreen(
                    state = recordState,
                    aiEngineLabel = aiEngineMode.label,
                    voiceLanguage = voiceLanguage,
                    activeActivities = activeActivities,
                    recentActivities = recentActivities,
                    allPersons = allPersons,
                    onSelectVoiceLanguage = vm::setVoiceLanguage,
                    onOpenSettings = { showSettings = true },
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
                2 -> GoalsScreen(
                    state = goalsState,
                    onSaveGoal = vm::saveGoal,
                    onDeleteGoal = vm::deleteGoal
                )
                3 -> RecommendScreen(
                    state = recommendState,
                    onSelectPreset = vm::selectRecommendWindowPreset,
                    onShiftAnchor = vm::shiftRecommendAnchorDate,
                    onSetCustomRange = vm::setRecommendCustomRange,
                    onRequestGeminiResearch = vm::requestGeminiResearch
                )
            }
        }
    }
}
