package com.timetracker.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.timetracker.app.data.local.PersonDocument
import com.timetracker.app.domain.AiEngineMode
import com.timetracker.app.ui.components.PersonAvatar
import com.timetracker.app.ui.components.copyPickedAvatarToLocalStorage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    persons: List<PersonDocument>,
    aiEngineMode: AiEngineMode,
    geminiApiKey: String,
    appUsageSummary: com.timetracker.app.domain.AppUsageSummary = com.timetracker.app.domain.AppUsageSummary(),
    backupState: com.timetracker.app.ui.CloudBackupUiState = com.timetracker.app.ui.CloudBackupUiState(),
    onSavePersonProfile: (personId: String?, name: String, relationship: String, profilePicPath: String?, aliasesCsv: String) -> Unit,
    onSelectAiMode: (AiEngineMode) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onToggleAutoBackup: (Boolean) -> Unit = {},
    onBackupToDrive: (String) -> Unit = {},
    onRestoreFromDrive: (String) -> Unit = {},
    onExportBackupZip: (Uri) -> Unit = {},
    onImportBackupZip: (Uri) -> Unit = {},
    onBackupError: (String) -> Unit = {},
    onSeedDemo: () -> Unit,
    onNavigateBack: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var editingPerson by remember { mutableStateOf<PersonDocument?>(null) }
    var isAddingNewPerson by remember { mutableStateOf(false) }

    val sortedPersons = remember(persons) {
        persons.sortedWith(
            compareByDescending<PersonDocument> { it.relationshipToUser.equals("Self", ignoreCase = true) }
                .thenBy { it.name.lowercase() }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        floatingActionButton = {
            if (selectedTab == 0) {
                FloatingActionButton(onClick = { isAddingNewPerson = true }) {
                    Icon(Icons.Default.Add, contentDescription = "Add person")
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("People (${sortedPersons.size})") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("App") }
                )
            }

            when (selectedTab) {
                0 -> PeopleSettingsTab(
                    persons = sortedPersons,
                    onEditPerson = { editingPerson = it }
                )
                1 -> AppSettingsTab(
                    aiEngineMode = aiEngineMode,
                    geminiApiKey = geminiApiKey,
                    usageSummary = appUsageSummary,
                    backupState = backupState,
                    onSelectAiMode = onSelectAiMode,
                    onSaveApiKey = onSaveApiKey,
                    onToggleAutoBackup = onToggleAutoBackup,
                    onBackupToDrive = onBackupToDrive,
                    onRestoreFromDrive = onRestoreFromDrive,
                    onExportBackupZip = onExportBackupZip,
                    onImportBackupZip = onImportBackupZip,
                    onBackupError = onBackupError,
                    onSeedDemo = {
                        onSeedDemo()
                        onNavigateBack()
                    }
                )
            }
        }
    }

    if (editingPerson != null || isAddingNewPerson) {
        PersonProfileEditDialog(
            person = editingPerson,
            onSave = { name, relationship, picPath, aliasesCsv ->
                onSavePersonProfile(editingPerson?.id, name, relationship, picPath, aliasesCsv)
                editingPerson = null
                isAddingNewPerson = false
            },
            onDismiss = {
                editingPerson = null
                isAddingNewPerson = false
            }
        )
    }
}

@Composable
private fun PeopleSettingsTab(
    persons: List<PersonDocument>,
    onEditPerson: (PersonDocument) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Configure your own profile and every person detected in your attention activities.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        items(persons, key = { it.id }) { person ->
            val isSelf = person.relationshipToUser.equals("Self", ignoreCase = true)
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onEditPerson(person) },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelf) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surface
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PersonAvatar(
                        name = person.name,
                        profilePicPath = person.profilePic,
                        colorHex = person.colorHex,
                        size = 48.dp
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = person.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            val badgeText = if (isSelf) "You" else person.relationshipToUser
                            if (badgeText.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = badgeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        val displayAliases = person.aliases.filterNot { it in setOf("self", "me", "myself", "i") }
                        if (displayAliases.isNotEmpty()) {
                            Text(
                                text = "Voice aliases: ${displayAliases.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (!isSelf && person.relationshipToUser.isBlank()) {
                            Text(
                                text = "Tap to set relationship or photo",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = { onEditPerson(person) }) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Edit ${person.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(64.dp)) }
    }
}

@Composable
private fun AppSettingsTab(
    aiEngineMode: AiEngineMode,
    geminiApiKey: String,
    usageSummary: com.timetracker.app.domain.AppUsageSummary,
    backupState: com.timetracker.app.ui.CloudBackupUiState,
    onSelectAiMode: (AiEngineMode) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onToggleAutoBackup: (Boolean) -> Unit,
    onBackupToDrive: (String) -> Unit,
    onRestoreFromDrive: (String) -> Unit,
    onExportBackupZip: (Uri) -> Unit,
    onImportBackupZip: (Uri) -> Unit,
    onBackupError: (String) -> Unit,
    onSeedDemo: () -> Unit
) {
    val context = LocalContext.current
    var apiKeyDraft by remember(geminiApiKey) { mutableStateOf(geminiApiKey) }
    var savedBanner by remember { mutableStateOf(false) }
    var pendingDriveAction by remember { mutableStateOf<String?>(null) } // "BACKUP" or "RESTORE"

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        val action = pendingDriveAction
        pendingDriveAction = null
        if (activityResult.resultCode == android.app.Activity.RESULT_OK && activityResult.data != null) {
            runCatching {
                val authResult = com.google.android.gms.auth.api.identity.Identity
                    .getAuthorizationClient(context)
                    .getAuthorizationResultFromIntent(activityResult.data)
                val token = authResult.accessToken
                if (token.isNullOrBlank()) {
                    onBackupError("Google Drive authorization returned no access token.")
                } else if (action == "BACKUP") {
                    onBackupToDrive(token)
                } else if (action == "RESTORE") {
                    onRestoreFromDrive(token)
                }
            }.onFailure { ex ->
                onBackupError(ex.message ?: "Google Drive authorization failed.")
            }
        } else {
            onBackupError("Google Drive sign-in was cancelled.")
        }
    }

    fun launchDriveAuthorized(action: String) {
        val request = com.google.android.gms.auth.api.identity.AuthorizationRequest.builder()
            .setRequestedScopes(
                listOf(
                    com.google.android.gms.common.api.Scope(
                        com.timetracker.app.data.backup.GoogleDriveBackupClient.DRIVE_APPDATA_SCOPE
                    )
                )
            )
            .build()
        com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(context)
            .authorize(request)
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pendingIntent = result.pendingIntent
                    if (pendingIntent != null) {
                        pendingDriveAction = action
                        val senderReq = androidx.activity.result.IntentSenderRequest
                            .Builder(pendingIntent.intentSender)
                            .build()
                        driveAuthLauncher.launch(senderReq)
                    } else {
                        onBackupError("Unable to open Google Drive consent prompt.")
                    }
                } else {
                    val token = result.accessToken
                    if (token.isNullOrBlank()) {
                        onBackupError("No Google Drive access token received.")
                    } else if (action == "BACKUP") {
                        onBackupToDrive(token)
                    } else {
                        onRestoreFromDrive(token)
                    }
                }
            }
            .addOnFailureListener { ex ->
                onBackupError(
                    "Google Drive OAuth not configured for this build yet (${ex.message?.take(80) ?: "error"}). Use Export/Import ZIP below to save directly to Drive!"
                )
            }
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) onExportBackupZip(uri)
    }

    val importZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportBackupZip(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "AI Model Engine",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = aiEngineMode == AiEngineMode.ON_DEVICE_NANO,
                            onClick = { onSelectAiMode(AiEngineMode.ON_DEVICE_NANO) },
                            label = { Text("On-Device Nano") }
                        )
                        FilterChip(
                            selected = aiEngineMode == AiEngineMode.CLOUD_FLASH_LITE,
                            onClick = { onSelectAiMode(AiEngineMode.CLOUD_FLASH_LITE) },
                            label = { Text("Cloud Flash-Lite") }
                        )
                    }
                    Text(
                        text = if (aiEngineMode == AiEngineMode.ON_DEVICE_NANO) {
                            "Uses Samsung S26 on-device Gemini Nano (no API key, free, offline)."
                        } else {
                            "Uses Cloud gemini-3.5-flash-lite (free tier on AI Studio, best Cantonese + English accuracy)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Daily Usage & Cost",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    val avgTokensLabel = if (usageSummary.llmActiveDays > 0) {
                        String.format(java.util.Locale.US, "%,.0f", usageSummary.avgTokensPerDay)
                    } else "—"
                    val avgCostLabel = if (usageSummary.llmActiveDays > 0) {
                        com.timetracker.app.domain.LlmPricing.formatUsd(usageSummary.avgCostUsdPerDay)
                    } else "—"
                    val avgBatteryLabel = if (usageSummary.batteryActiveDays > 0) {
                        val mahFormatted = if (usageSummary.avgBatteryMahPerDay < 10.0) {
                            String.format(java.util.Locale.US, "%.1f", usageSummary.avgBatteryMahPerDay)
                        } else {
                            String.format(java.util.Locale.US, "%.0f", usageSummary.avgBatteryMahPerDay)
                        }
                        String.format(
                            java.util.Locale.US,
                            "%.2f%% (~%s mAh)",
                            usageSummary.avgBatteryPctPerDay,
                            mahFormatted
                        )
                    } else "Collecting…"

                    var showStorageDialog by remember { mutableStateOf(false) }
                    val storageBreakdown by androidx.compose.runtime.produceState(
                        initialValue = com.timetracker.app.domain.StorageUsageBreakdown(),
                        key1 = usageSummary
                    ) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.timetracker.app.domain.StorageUsageInspector.inspect(
                                filesDir = context.filesDir,
                                cacheDir = context.cacheDir
                            )
                        }
                    }

                    MetricRow(
                        label = "Avg LLM Tokens / Day",
                        value = avgTokensLabel
                    )
                    MetricRow(
                        label = "Avg Estimated LLM $ / Day",
                        value = avgCostLabel
                    )
                    MetricRow(
                        label = "Avg Battery Usage / Day",
                        value = avgBatteryLabel
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showStorageDialog = true }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Storage Usage",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${com.timetracker.app.domain.StorageUsageInspector.formatBytes(storageBreakdown.totalBytes)} ›",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (showStorageDialog) {
                        StorageBreakdownDialog(
                            breakdown = storageBreakdown,
                            onDismiss = { showStorageDialog = false }
                        )
                    }

                    val latencyText = if (usageSummary.avgProcessingMs > 0L) {
                        String.format(java.util.Locale.US, "%.2fs avg LLM latency", usageSummary.avgProcessingMs / 1000.0)
                    } else {
                        "No LLM calls recorded yet"
                    }
                    Text(
                        text = "$latencyText · ${usageSummary.activityMetricsCount} activities · ${usageSummary.recommendationMetricsCount} recommendations",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Cloud Backup (Google Drive private appDataFolder + Portable ZIP)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Cloud Backup (Google Drive)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    // Clear backup status banner
                    val hasBackup = backupState.lastBackupEpochMs > 0L
                    val statusHeadline = if (hasBackup) {
                        val fmt = java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a", java.util.Locale.getDefault())
                        val ts = java.time.Instant.ofEpochMilli(backupState.lastBackupEpochMs)
                            .atZone(java.time.ZoneId.systemDefault())
                            .format(fmt)
                        val size = com.timetracker.app.domain.StorageUsageInspector.formatBytes(backupState.lastBackupSizeBytes)
                        "Last backed up $ts · $size"
                    } else {
                        "Not backed up to Google Drive yet"
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = if (hasBackup) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (hasBackup) Icons.Default.CloudDone else Icons.Default.CloudOff,
                                contentDescription = null,
                                tint = if (hasBackup) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = statusHeadline,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (hasBackup) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Stored privately in your own Google Drive app folder.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Auto-Backup to Google Drive",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Automatically syncs after completed activities",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = backupState.isAutoBackupEnabled,
                            onCheckedChange = { enabled ->
                                onToggleAutoBackup(enabled)
                                if (enabled && backupState.lastBackupEpochMs == 0L) {
                                    launchDriveAuthorized("BACKUP")
                                }
                            },
                            enabled = !backupState.isBusy
                        )
                    }

                    // Primary Google Drive actions (rectangular rounded buttons with icons so they don't look like selectable chips)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { launchDriveAuthorized("BACKUP") },
                            enabled = !backupState.isBusy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (backupState.isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.CloudUpload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (backupState.isBusy) "Syncing with Google Drive…" else "Back Up to Google Drive Now")
                        }

                        OutlinedButton(
                            onClick = { launchDriveAuthorized("RESTORE") },
                            enabled = !backupState.isBusy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Restore from Google Drive")
                        }
                    }

                    if (backupState.statusMessage != null) {
                        Text(
                            text = backupState.statusMessage,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (backupState.errorMessage != null) {
                        Text(
                            text = backupState.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    Text(
                        text = "Manual File Backup",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { exportZipLauncher.launch("attention_tracker_backup.zip") },
                            enabled = !backupState.isBusy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.UploadFile,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Export .zip")
                        }
                        FilledTonalButton(
                            onClick = { importZipLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
                            enabled = !backupState.isBusy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import .zip")
                        }
                    }
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Gemini API Key (Cloud Mode)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = apiKeyDraft,
                            onValueChange = {
                                apiKeyDraft = it
                                savedBanner = false
                            },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            placeholder = { Text("Paste Gemini API Key") }
                        )
                        Button(onClick = {
                            onSaveApiKey(apiKeyDraft)
                            savedBanner = true
                        }) {
                            Text("Save")
                        }
                    }
                    if (savedBanner) {
                        Text(
                            text = "API key saved.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Get Free API Key")
                        }
                        OutlinedButton(
                            onClick = onSeedDemo,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Load Sample Day")
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "App Version",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "v${com.timetracker.app.BuildConfig.VERSION_NAME} (build ${com.timetracker.app.BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun StorageBreakdownDialog(
    breakdown: com.timetracker.app.domain.StorageUsageBreakdown,
    onDismiss: () -> Unit
) {
    val dbBuckets = breakdown.buckets.filter { it.category == "DB Table" }
    val logBuckets = breakdown.buckets.filter { it.category == "System Log" }
    val otherBuckets = breakdown.buckets.filter { it.category != "DB Table" && it.category != "System Log" }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Storage Breakdown") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Total: ${com.timetracker.app.domain.StorageUsageInspector.formatBytes(breakdown.totalBytes)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                Text(
                    text = "DB Tables (${com.timetracker.app.domain.StorageUsageInspector.formatBytes(breakdown.dbTablesBytes)})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                dbBuckets.forEach { bucket ->
                    StorageBucketRow(bucket = bucket, totalBytes = breakdown.totalBytes)
                }

                if (logBuckets.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "System Logs (${com.timetracker.app.domain.StorageUsageInspector.formatBytes(breakdown.systemLogBytes)})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    logBuckets.forEach { bucket ->
                        StorageBucketRow(bucket = bucket, totalBytes = breakdown.totalBytes)
                    }
                }

                if (otherBuckets.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Media & Cache",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    otherBuckets.forEach { bucket ->
                        StorageBucketRow(bucket = bucket, totalBytes = breakdown.totalBytes)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun StorageBucketRow(
    bucket: com.timetracker.app.domain.StorageBucket,
    totalBytes: Long
) {
    val pct = if (totalBytes > 0L) ((bucket.bytes.toDouble() / totalBytes.toDouble()) * 100.0).toInt() else 0
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = bucket.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            val countSuffix = bucket.itemCount?.let { "$it items · " } ?: ""
            Text(
                text = "$countSuffix${bucket.fileName}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = com.timetracker.app.domain.StorageUsageInspector.formatBytes(bucket.bytes),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PersonProfileEditDialog(
    person: PersonDocument?,
    onSave: (name: String, relationship: String, profilePicPath: String?, aliasesCsv: String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isSelf = person?.relationshipToUser.equals("Self", ignoreCase = true)

    var nameDraft by remember(person?.id) { mutableStateOf(person?.name ?: "") }
    var relationshipDraft by remember(person?.id) { mutableStateOf(person?.relationshipToUser ?: "") }
    var profilePicDraft by remember(person?.id) { mutableStateOf(person?.profilePic) }
    var aliasesDraft by remember(person?.id) {
        val visibleAliases = (person?.aliases ?: emptyList()).filterNot { it in setOf("self", "me", "myself", "i") }
        mutableStateOf(visibleAliases.joinToString(", "))
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val key = person?.id ?: "person"
            profilePicDraft = copyPickedAvatarToLocalStorage(context, uri, key)
        }
    }

    val relationshipPresets = listOf("Spouse", "Son", "Daughter", "Parent", "Friend", "Colleague")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (person == null) "Add Person" else if (isSelf) "Edit Your Profile" else "Edit ${person.name}") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.clickable { imagePicker.launch("image/*") },
                    contentAlignment = Alignment.BottomEnd
                ) {
                    PersonAvatar(
                        name = nameDraft.ifBlank { "?" },
                        profilePicPath = profilePicDraft,
                        colorHex = person?.colorHex ?: 0xFF3B82F6L,
                        size = 76.dp
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.CameraAlt,
                                contentDescription = "Pick photo",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }

                if (profilePicDraft != null) {
                    TextButton(onClick = { profilePicDraft = null }) {
                        Text("Remove Photo")
                    }
                }

                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (!isSelf) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        relationshipPresets.forEach { preset ->
                            FilterChip(
                                selected = relationshipDraft.equals(preset, ignoreCase = true),
                                onClick = { relationshipDraft = preset },
                                label = { Text(preset) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = relationshipDraft,
                        onValueChange = { relationshipDraft = it },
                        label = { Text("Relationship to you") },
                        placeholder = { Text("e.g. Son, Spouse, Colleague") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = aliasesDraft,
                    onValueChange = { aliasesDraft = it },
                    label = { Text("Voice Aliases (optional, comma-separated)") },
                    placeholder = { Text("e.g. barbie") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(nameDraft, if (isSelf) "Self" else relationshipDraft, profilePicDraft, aliasesDraft) },
                enabled = nameDraft.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
