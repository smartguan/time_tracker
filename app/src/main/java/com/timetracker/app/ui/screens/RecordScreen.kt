package com.timetracker.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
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
    onCorrectActivity: (String, String, String, String, String, Long?, Long?) -> Unit,
    onDeleteActivity: (String) -> Unit,
    onSeedDemo: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    val personMap = allPersons.associateBy { it.id }
    val existingPeopleNames = remember(allPersons) {
        allPersons
            .map { it.name }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sortedWith(compareBy<String> { it.equals("Self", ignoreCase = true) }.thenBy { it.lowercase(Locale.ROOT) })
    }
    var editingActivity by remember { mutableStateOf<AttentionActivityDocument?>(null) }
    var confirmingDiscardActive by remember { mutableStateOf<AttentionActivityDocument?>(null) }
    var showInfoTooltip by remember { mutableStateOf(false) }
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

    val infiniteTransition = rememberInfiniteTransition(label = "micAnimations")
    val idleBreath by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.09f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "idleBreath"
    )
    val listenPulseOuter by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.34f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "listenPulseOuter"
    )
    val listenPulseInner by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "listenPulseInner"
    )

    val micInteractionSource = remember { MutableInteractionSource() }
    val isMicPressed by micInteractionSource.collectIsPressedAsState()
    val micPressScale by animateFloatAsState(
        targetValue = if (isMicPressed) 0.91f else 1.0f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 500f),
        label = "micPressScale"
    )

    fun formatPeople(act: AttentionActivityDocument): String =
        formatPeopleLabel(act.personIds.mapNotNull { personMap[it]?.name })

    fun formatActivityPath(act: AttentionActivityDocument): String =
        "${formatPeople(act)} → ${act.actionType} → ${act.details}"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (state.errorMessage != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.errorMessage,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // Playful, minimal Voice Recorder Hero Card (Light & Dark mode adaptive)
        item {
            val isDark = androidx.compose.foundation.isSystemInDarkTheme()
            val cardGradient = when {
                isDark && state.isListening -> Brush.linearGradient(listOf(Color(0xFF2E1422), Color(0xFF3F172E)))
                isDark -> Brush.linearGradient(listOf(Color(0xFF151E34), Color(0xFF1E1B4B)))
                state.isListening -> Brush.linearGradient(listOf(Color(0xFFFFF1F2), Color(0xFFFCE7F3)))
                else -> Brush.linearGradient(listOf(Color(0xFFEEF2FF), Color(0xFFE0F2FE)))
            }
            val orbGradient = if (state.isListening) {
                Brush.linearGradient(listOf(Color(0xFFEF4444), Color(0xFFEC4899)))
            } else {
                Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF6366F1), Color(0xFF8B5CF6)))
            }
            val haloColor = if (state.isListening) Color(0xFFEC4899) else Color(0xFF6366F1)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(cardGradient)
                    .border(
                        width = 1.dp,
                        color = haloColor.copy(alpha = if (isDark) 0.30f else 0.16f),
                        shape = RoundedCornerShape(28.dp)
                    )
            ) {
                // Top-right Info button with tap-only tooltip
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                ) {
                    IconButton(
                        onClick = { showInfoTooltip = !showInfoTooltip },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Voice tips & engine info",
                            tint = if (isDark) Color(0xFFA5B4FC) else haloColor.copy(alpha = 0.65f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showInfoTooltip,
                        onDismissRequest = { showInfoTooltip = false }
                    ) {
                        Column(
                            modifier = Modifier
                                .width(270.dp)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Voice Tips",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "• Start: \"Playing Minecraft with Bobby\"\n• End: \"Done playing Minecraft\"\n• Supports Cantonese & English",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "$aiEngineLabel · ${zone.id}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .clickable {
                                        showInfoTooltip = false
                                        onOpenSettings()
                                    }
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Playful breathing gradient orb button
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(124.dp)
                    ) {
                        // Outer soft halo
                        Box(
                            modifier = Modifier
                                .size(106.dp)
                                .scale(if (state.isListening) listenPulseOuter else idleBreath)
                                .background(
                                    color = haloColor.copy(alpha = if (state.isListening) 0.22f else 0.14f),
                                    shape = CircleShape
                                )
                        )
                        // Inner ripple halo
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .scale(if (state.isListening) listenPulseInner else (1f + (idleBreath - 1f) * 0.5f))
                                .background(
                                    color = haloColor.copy(alpha = if (state.isListening) 0.32f else 0.20f),
                                    shape = CircleShape
                                )
                        )
                        // Tactile gradient orb
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(86.dp)
                                .scale(micPressScale)
                                .shadow(
                                    elevation = if (isMicPressed) 3.dp else 12.dp,
                                    shape = CircleShape,
                                    ambientColor = haloColor,
                                    spotColor = haloColor
                                )
                                .clip(CircleShape)
                                .background(orbGradient)
                                .border(2.dp, Color.White.copy(alpha = 0.55f), CircleShape)
                                .clickable(
                                    interactionSource = micInteractionSource,
                                    indication = null,
                                    enabled = !state.isProcessingLlm
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleMic()
                                }
                        ) {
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
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = when {
                            state.isProcessingLlm -> "Understanding…"
                            state.isListening -> "Listening…"
                            activeActivities.isNotEmpty() -> "Speak to start or end"
                            else -> "Tap to speak"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    AnimatedVisibility(visible = state.liveTranscript.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            modifier = Modifier.padding(top = 10.dp)
                        ) {
                            Text(
                                text = "\"${state.liveTranscript}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    // Clean pill text input — adaptive Light & Dark contrast, no placeholder clutter
                    OutlinedTextField(
                        value = state.manualInput,
                        onValueChange = onManualInputChanged,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !state.isProcessingLlm,
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                            cursorColor = MaterialTheme.colorScheme.primary,
                            focusedBorderColor = haloColor.copy(alpha = 0.7f),
                            unfocusedBorderColor = haloColor.copy(alpha = if (isDark) 0.35f else 0.18f)
                        ),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Keyboard,
                                contentDescription = "Type activity",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = onParseManual,
                                enabled = state.manualInput.isNotBlank() && !state.isProcessingLlm
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Submit text",
                                    tint = if (state.manualInput.isNotBlank() && !state.isProcessingLlm) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    )
                }
            }
        }

        // Concise Glanceable Active Attention Strip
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
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(
                                        if (overloaded) MaterialTheme.colorScheme.tertiary else Color(0xFF10B981),
                                        CircleShape
                                    )
                            )
                            Text(
                                text = if (overloaded) {
                                    "In Progress (${activeActivities.size}) · Focus tip: wrap up one"
                                } else {
                                    "In Progress (${activeActivities.size})"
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
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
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
                                    Spacer(Modifier.width(4.dp))
                                    IconButton(
                                        onClick = { confirmingDiscardActive = active },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Discard activity",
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
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.statusMessage,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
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
                val activityPersons = act.personIds.mapNotNull { personMap[it] }
                val primaryPerson = activityPersons.firstOrNull()
                val primaryColor = primaryPerson?.colorHex ?: 0xFF3B82F6L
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
                var showItemMenu by remember(act.id) { mutableStateOf(false) }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { editingActivity = act },
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, top = 11.dp, bottom = 11.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.timetracker.app.ui.components.PersonAvatarGroup(
                            persons = activityPersons,
                            fallbackName = formatPeople(act),
                            fallbackColorHex = primaryColor,
                            size = 40.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = formatActivityPath(act),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(primaryColor).copy(alpha = 0.12f)
                                ) {
                                    Text(
                                        text = TimeWindowAnalytics.formatDuration(act.durationMinutes),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(primaryColor),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = timeRangeLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "\"${act.originalUtterance}\"",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showItemMenu = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "Activity options",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showItemMenu,
                                onDismissRequest = { showItemMenu = false }
                            ) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("Edit") },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showItemMenu = false
                                        editingActivity = act
                                    }
                                )
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("Copy Debug Log") },
                                    leadingIcon = { Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        showItemMenu = false
                                        val prettyTrace = runCatching {
                                            org.json.JSONObject(act.debugTraceJson).apply {
                                                put("activityDocument", act.toJson())
                                                put("resolvedPeople", org.json.JSONArray(act.personIds.mapNotNull { personMap[it]?.name }))
                                                put("displayPath", formatActivityPath(act))
                                                put("startTimeLocal", "$startDateStr $startStr")
                                                put("endTimeLocal", endStr)
                                                put("durationMinutes", act.durationMinutes)
                                            }.toString(2)
                                        }.getOrElse {
                                            act.toJson().toString(2)
                                        }
                                        clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(prettyTrace))
                                        onDebugCopied("Copied debug log for ${formatActivityPath(act)}")
                                    }
                                )
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = {
                                        showItemMenu = false
                                        onDeleteActivity(act.id)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    editingActivity?.let { act ->
        val context = androidx.compose.ui.platform.LocalContext.current
        val initialPeople = formatPeople(act)
        val isCompleted = act.endTimestampUtc != null
        val initialDurationMins = act.durationMinutes.coerceAtLeast(1L)
        var peopleDraft by remember(act.id) { mutableStateOf(initialPeople) }
        var actionDraft by remember(act.id) { mutableStateOf(act.actionType) }
        var detailDraft by remember(act.id) { mutableStateOf(act.details) }
        var startMsDraft by remember(act.id) { mutableLongStateOf(act.startTimestampUtc) }
        var hoursDraft by remember(act.id) { mutableStateOf((initialDurationMins / 60L).toString()) }
        var minutesDraft by remember(act.id) { mutableStateOf((initialDurationMins % 60L).toString()) }

        val parsedHours = hoursDraft.toLongOrNull()?.coerceIn(0L, 24L) ?: 0L
        val parsedMins = minutesDraft.toLongOrNull()?.coerceIn(0L, 59L) ?: 0L
        val editedTotalMins = (parsedHours * 60L) + parsedMins
        val durationValid = !isCompleted || editedTotalMins >= 1L
        val startZdtDraft = Instant.ofEpochMilli(startMsDraft).atZone(zone)

        val durationPresets = listOf(
            "15m" to 15L,
            "30m" to 30L,
            "45m" to 45L,
            "1h" to 60L,
            "1.5h" to 90L,
            "2h" to 120L
        )
        val startShiftPresets = listOf(
            "-1h" to -60L,
            "-30m" to -30L,
            "-15m" to -15L,
            "+15m" to 15L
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

                    // Editable Start Date & Time (works for both active & completed activities)
                    Text(
                        text = "Start Time",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                android.app.DatePickerDialog(
                                    context,
                                    { _, y, m, d ->
                                        val updated = startZdtDraft.withYear(y).withMonth(m + 1).withDayOfMonth(d)
                                        startMsDraft = updated.toInstant().toEpochMilli()
                                    },
                                    startZdtDraft.year,
                                    startZdtDraft.monthValue - 1,
                                    startZdtDraft.dayOfMonth
                                ).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(startZdtDraft.format(dateFormatter), maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                android.app.TimePickerDialog(
                                    context,
                                    { _, hourOfDay, minute ->
                                        var updated = startZdtDraft.withHour(hourOfDay).withMinute(minute).withSecond(0)
                                        val nowEpoch = System.currentTimeMillis()
                                        if (updated.toInstant().toEpochMilli() > nowEpoch + 5 * 60_000L &&
                                            updated.minusDays(1).toInstant().toEpochMilli() <= nowEpoch + 5 * 60_000L
                                        ) {
                                            updated = updated.minusDays(1)
                                        }
                                        startMsDraft = updated.toInstant().toEpochMilli()
                                    },
                                    startZdtDraft.hour,
                                    startZdtDraft.minute,
                                    false
                                ).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(startZdtDraft.format(timeFormatter), maxLines = 1)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        startShiftPresets.forEach { (label, deltaMins) ->
                            AssistChip(
                                onClick = { startMsDraft += deltaMins * 60_000L },
                                label = { Text(label) }
                            )
                        }
                    }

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
                        val previewEndZdt = Instant.ofEpochMilli(
                            startMsDraft + (editedTotalMins.coerceAtLeast(1L) * 60_000L)
                        ).atZone(zone)
                        val previewText = if (startZdtDraft.toLocalDate() == previewEndZdt.toLocalDate()) {
                            "${startZdtDraft.format(dateFormatter)} · ${startZdtDraft.format(timeFormatter)} – ${previewEndZdt.format(timeFormatter)}"
                        } else {
                            "${startZdtDraft.format(dateFormatter)}, ${startZdtDraft.format(timeFormatter)} – ${previewEndZdt.format(dateFormatter)}, ${previewEndZdt.format(timeFormatter)}"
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
                    } else {
                        Text(
                            text = "Started ${startZdtDraft.format(dateFormatter)} · ${startZdtDraft.format(timeFormatter)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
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
                            if (isCompleted) editedTotalMins else null,
                            startMsDraft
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

    confirmingDiscardActive?.let { activeToDiscard ->
        AlertDialog(
            onDismissRequest = { confirmingDiscardActive = null },
            title = { Text("Discard Running Activity?") },
            text = {
                Text("This will permanently remove \"${formatActivityPath(activeToDiscard)}\" instead of completing it.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteActivity(activeToDiscard.id)
                        confirmingDiscardActive = null
                    }
                ) {
                    Text("Discard")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDiscardActive = null }) {
                    Text("Keep Running")
                }
            }
        )
    }
}
