package com.timetracker.app.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.PersonDocument
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.canonicalizePeopleLabel
import com.timetracker.app.domain.formatPeopleLabel
import com.timetracker.app.domain.parsePeopleNames
import com.timetracker.app.ui.RecordUiState
import com.timetracker.app.voice.VoiceLanguage
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun RecordScreen(
    state: RecordUiState,
    aiEngineLabel: String,
    voiceLanguage: VoiceLanguage,
    activeActivities: List<AttentionActivityDocument>,
    recentActivities: List<AttentionActivityDocument>,
    allPersons: List<PersonDocument>,
    onSelectVoiceLanguage: (VoiceLanguage) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleMic: () -> Unit,
    onManualInputChanged: (String) -> Unit,
    onParseManual: () -> Unit,
    onConfirmSave: () -> Unit,
    onDismissPending: () -> Unit,
    onEndActiveNow: (String) -> Unit,
    onDebugCopied: (String) -> Unit,
    onCorrectActivity: (String, String, String, String, String, Long?) -> Unit,
    onDeleteActivity: (String) -> Unit,
    onSeedDemo: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    val personMap = allPersons.associateBy { it.id }
    val existingPeopleNames = remember(allPersons) {
        allPersons
            .map { it.name }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sortedWith(compareBy<String> { it.equals("Self", ignoreCase = true) }.thenBy { it.lowercase(Locale.ROOT) })
    }
    var editingActivity by remember { mutableStateOf<AttentionActivityDocument?>(null) }
    val zone = ZoneId.systemDefault()
    val locale = Locale.getDefault()
    val dateFormatter = DateTimeFormatter.ofPattern("MMM d", locale)
    val timeFormatter = DateTimeFormatter.ofPattern("h:mm a", locale)

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(activeActivities.isNotEmpty()) {
        while (activeActivities.isNotEmpty()) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "micPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (state.isListening) 1.18f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    fun formatPeople(act: AttentionActivityDocument): String =
        formatPeopleLabel(act.personIds.mapNotNull { personMap[it]?.name })

    fun formatActivityPath(act: AttentionActivityDocument): String =
        "${formatPeople(act)} → ${act.actionType} → ${act.details}"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (state.errorMessage != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.errorMessage,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        // Voice Recorder Card FIRST — always in immediate thumb reach for voice Start & End
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    AssistChip(
                        onClick = onOpenSettings,
                        label = { Text("${zone.id} • $aiEngineLabel") }
                    )
                    Spacer(Modifier.height(14.dp))

                    Box(contentAlignment = Alignment.Center) {
                        if (state.isListening) {
                            Box(
                                modifier = Modifier
                                    .size(104.dp)
                                    .scale(pulseScale)
                                    .background(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                        CircleShape
                                    )
                            )
                        }
                        Surface(
                            onClick = onToggleMic,
                            enabled = !state.isProcessingLlm,
                            shape = CircleShape,
                            color = if (state.isListening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(84.dp),
                            shadowElevation = 6.dp
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (state.isProcessingLlm) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        strokeWidth = 3.dp,
                                        modifier = Modifier.size(34.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (state.isListening) Icons.Default.Stop else Icons.Default.Mic,
                                        contentDescription = if (state.isListening) "Stop listening" else "Start voice recording",
                                        tint = Color.White,
                                        modifier = Modifier.size(38.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = when {
                            state.isProcessingLlm -> "Understanding & classifying with AI..."
                            state.isListening -> "Listening..."
                            activeActivities.isNotEmpty() -> "Speak to start or end any activity"
                            else -> "Tap to speak an activity"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Start: \"Playing Minecraft with Bobby\" • End: \"Done playing Minecraft\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (state.liveTranscript.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Text(
                                text = "\"${state.liveTranscript}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = state.manualInput,
                            onValueChange = onManualInputChanged,
                            modifier = Modifier.weight(1f),
                            enabled = !state.isProcessingLlm,
                            placeholder = { Text("Or type: \"Done playing Minecraft\"") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = onParseManual,
                            enabled = state.manualInput.isNotBlank() && !state.isProcessingLlm
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Submit text")
                        }
                    }
                }
            }
        }

        // Compact Glanceable Active Attention Strip (voice-first, low cognitive load)
        if (activeActivities.isNotEmpty()) {
            item {
                val overloaded = activeActivities.size >= 3
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (overloaded) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (overloaded) {
                                    "⚡ ${activeActivities.size} active — consider focusing on fewer"
                                } else {
                                    "In Progress (${activeActivities.size}) • Say \"Done <activity>\" to end"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (overloaded) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            )
                        }
                        activeActivities.forEach { active ->
                            val elapsedSec = ((nowMs - active.startTimestampUtc) / 1000L).coerceAtLeast(0L)
                            val elapsedFormatted = String.format(
                                Locale.ROOT,
                                "%02d:%02d",
                                elapsedSec / 60,
                                elapsedSec % 60
                            )
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = formatActivityPath(active),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { editingActivity = active }
                                    )
                                    Text(
                                        text = elapsedFormatted,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    IconButton(
                                        onClick = { onEndActiveNow(active.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.StopCircle,
                                            contentDescription = "Complete activity",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(2.dp))
                                    IconButton(
                                        onClick = { onDeleteActivity(active.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Cancel activity",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.statusMessage != null && state.pendingRange == null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.statusMessage,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        state.pendingRange?.let { (_, interp) ->
            item {
                val endMs = interp.endEpochMs ?: System.currentTimeMillis()
                val startStr = Instant.ofEpochMilli(interp.startEpochMs).atZone(zone).format(timeFormatter)
                val endStr = Instant.ofEpochMilli(endMs).atZone(zone).format(timeFormatter)
                val mins = ((endMs - interp.startEpochMs) / 60_000L).coerceAtLeast(0L)

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Confirm AI-Parsed Activity",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = interp.displayPath,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "$startStr – $endStr (${TimeWindowAnalytics.formatDuration(mins)})",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (interp.reasoning.isNotBlank()) {
                            Text(
                                text = interp.reasoning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = onConfirmSave, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Save Activity")
                            }
                            OutlinedButton(onClick = onDismissPending) {
                                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Cancel")
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Completed Activities",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (recentActivities.isEmpty()) {
                    AssistChip(onClick = onSeedDemo, label = { Text("Load Sample Day") })
                }
            }
        }

        if (recentActivities.isEmpty()) {
            item {
                Text(
                    text = "No completed activities yet. Start an activity by voice or load a sample day.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(recentActivities, key = { it.id }) { act ->
                val primaryColor = act.personIds.firstOrNull()?.let { personMap[it]?.colorHex } ?: 0xFF3B82F6L
                val startZdt = Instant.ofEpochMilli(act.startTimestampUtc).atZone(zone)
                val endZdt = act.endTimestampUtc?.let { Instant.ofEpochMilli(it).atZone(zone) }
                val startDateStr = startZdt.format(dateFormatter)
                val startStr = startZdt.format(timeFormatter)
                val endStr = endZdt?.format(timeFormatter) ?: "Now"
                val timeRangeLabel = when {
                    endZdt == null -> "$startDateStr · $startStr – Now"
                    startZdt.toLocalDate() == endZdt.toLocalDate() -> "$startDateStr · $startStr – $endStr"
                    else -> "$startDateStr, $startStr – ${endZdt.format(dateFormatter)}, $endStr"
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .background(Color(primaryColor), CircleShape)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { editingActivity = act }
                        ) {
                            Text(
                                text = formatActivityPath(act),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "$timeRangeLabel • ${TimeWindowAnalytics.formatDuration(act.durationMinutes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "\"${act.originalUtterance}\"",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { editingActivity = act }) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "Correct people or activity",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            val prettyTrace = runCatching {
                                org.json.JSONObject(act.debugTraceJson).apply {
                                    put("activityDocument", act.toJson())
                                    put("resolvedPeople", org.json.JSONArray(act.personIds.mapNotNull { personMap[it]?.name }))
                                    put("displayPath", formatActivityPath(act))
                                    put("startTimeLocal", startStr)
                                    put("endTimeLocal", endStr)
                                    put("durationMinutes", act.durationMinutes)
                                }.toString(2)
                            }.getOrElse {
                                act.toJson().toString(2)
                            }
                            clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(prettyTrace))
                            onDebugCopied("Copied debug log for ${formatActivityPath(act)}")
                        }) {
                            Icon(
                                Icons.Default.BugReport,
                                contentDescription = "Copy debug logs",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = { onDeleteActivity(act.id) }) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete activity",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    editingActivity?.let { act ->
        val initialPeople = formatPeople(act)
        val isCompleted = act.endTimestampUtc != null
        val initialDurationMins = act.durationMinutes.coerceAtLeast(1L)
        var peopleDraft by remember(act.id) { mutableStateOf(initialPeople) }
        var actionDraft by remember(act.id) { mutableStateOf(act.actionType) }
        var detailDraft by remember(act.id) { mutableStateOf(act.details) }
        var hoursDraft by remember(act.id) { mutableStateOf((initialDurationMins / 60L).toString()) }
        var minutesDraft by remember(act.id) { mutableStateOf((initialDurationMins % 60L).toString()) }

        val parsedHours = hoursDraft.toLongOrNull()?.coerceIn(0L, 24L) ?: 0L
        val parsedMins = minutesDraft.toLongOrNull()?.coerceIn(0L, 59L) ?: 0L
        val editedTotalMins = (parsedHours * 60L) + parsedMins
        val durationValid = !isCompleted || editedTotalMins >= 1L

        val durationPresets = listOf(
            "15m" to 15L,
            "30m" to 30L,
            "45m" to 45L,
            "1h" to 60L,
            "1.5h" to 90L,
            "2h" to 120L
        )

        AlertDialog(
            onDismissRequest = { editingActivity = null },
            title = { Text("Edit Activity") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (existingPeopleNames.isNotEmpty()) {
                        val selectedPeople = parsePeopleNames(peopleDraft)
                        Text(
                            text = "Tap one or more people:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            existingPeopleNames.forEach { name ->
                                val isSelected = selectedPeople.any { it.equals(name, ignoreCase = true) }
                                FilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        val updated = if (isSelected) {
                                            selectedPeople.filterNot { it.equals(name, ignoreCase = true) }
                                        } else {
                                            selectedPeople + name
                                        }
                                        peopleDraft = canonicalizePeopleLabel(
                                            updated.joinToString(" & "),
                                            fallback = ""
                                        )
                                    },
                                    label = { Text(name) }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = peopleDraft,
                        onValueChange = { peopleDraft = it },
                        label = { Text("People (e.g. Bobby & Self)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = actionDraft,
                        onValueChange = { actionDraft = it },
                        label = { Text("Action Type") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = detailDraft,
                        onValueChange = { detailDraft = it },
                        label = { Text("Details") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (isCompleted) {
                        Text(
                            text = "Duration",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            durationPresets.forEach { (label, presetMins) ->
                                FilterChip(
                                    selected = editedTotalMins == presetMins,
                                    onClick = {
                                        hoursDraft = (presetMins / 60L).toString()
                                        minutesDraft = (presetMins % 60L).toString()
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = hoursDraft,
                                onValueChange = { input ->
                                    hoursDraft = input.filter { it.isDigit() }.take(2)
                                },
                                label = { Text("Hours") },
                                singleLine = true,
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = minutesDraft,
                                onValueChange = { input ->
                                    minutesDraft = input.filter { it.isDigit() }.take(2)
                                },
                                label = { Text("Minutes") },
                                singleLine = true,
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                                ),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        val previewStartZdt = Instant.ofEpochMilli(act.startTimestampUtc).atZone(zone)
                        val previewEndZdt = Instant.ofEpochMilli(
                            act.startTimestampUtc + (editedTotalMins.coerceAtLeast(1L) * 60_000L)
                        ).atZone(zone)
                        val previewText = if (previewStartZdt.toLocalDate() == previewEndZdt.toLocalDate()) {
                            "${previewStartZdt.format(dateFormatter)} · ${previewStartZdt.format(timeFormatter)} – ${previewEndZdt.format(timeFormatter)}"
                        } else {
                            "${previewStartZdt.format(dateFormatter)}, ${previewStartZdt.format(timeFormatter)} – ${previewEndZdt.format(dateFormatter)}, ${previewEndZdt.format(timeFormatter)}"
                        }
                        Text(
                            text = if (durationValid) {
                                "$previewText (${TimeWindowAnalytics.formatDuration(editedTotalMins)})"
                            } else {
                                "Duration must be at least 1 minute"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (durationValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCorrectActivity(
                            act.id,
                            initialPeople,
                            peopleDraft,
                            actionDraft,
                            detailDraft,
                            if (isCompleted) editedTotalMins else null
                        )
                        editingActivity = null
                    },
                    enabled = peopleDraft.isNotBlank() && actionDraft.isNotBlank() && detailDraft.isNotBlank() && durationValid
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingActivity = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}
