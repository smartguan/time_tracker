package com.timetracker.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.timetracker.app.domain.RecommendationItem
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.ui.RecommendUiState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecommendScreen(
    state: RecommendUiState,
    onSelectPreset: (TimeWindowPreset) -> Unit,
    onShiftAnchor: (Long) -> Unit,
    onSetCustomRange: (LocalDate, LocalDate) -> Unit,
    onRequestGeminiResearch: () -> Unit
) {
    val snap = state.snapshot
    var pickingStartDate by remember { mutableStateOf(false) }
    var pickingEndDate by remember { mutableStateOf(false) }
    val shortDateFmt = remember { DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault()) }

    val today = LocalDate.now()
    val windowTitle = when (state.preset) {
        TimeWindowPreset.DAILY -> when (state.anchorDate) {
            today -> "Today · ${state.anchorDate.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy"))}"
            today.minusDays(1) -> "Yesterday · ${state.anchorDate.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy"))}"
            else -> state.anchorDate.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy"))
        }
        TimeWindowPreset.WEEKLY -> {
            val mon = state.anchorDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
            val sun = mon.plusDays(6)
            val fmt = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
            if (today in mon..sun) "This Week · ${mon.format(fmt)} – ${sun.format(fmt)}"
            else "Week of ${mon.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))}"
        }
        TimeWindowPreset.MONTHLY -> {
            val formatted = state.anchorDate.format(DateTimeFormatter.ofPattern("MMMM yyyy"))
            if (state.anchorDate.year == today.year && state.anchorDate.month == today.month) "This Month · $formatted" else formatted
        }
        TimeWindowPreset.YEARLY -> {
            if (state.anchorDate.year == today.year) "This Year · ${state.anchorDate.year}" else state.anchorDate.year.toString()
        }
        TimeWindowPreset.CUSTOM -> "${state.customStart.format(shortDateFmt)} → ${state.customEnd.format(shortDateFmt)}"
    }

    if (pickingStartDate) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.customStart.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { pickingStartDate = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        onSetCustomRange(picked, maxOf(picked, state.customEnd))
                    }
                    pickingStartDate = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { pickingStartDate = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }

    if (pickingEndDate) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.customEnd.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { pickingEndDate = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        onSetCustomRange(minOf(state.customStart, picked), picked)
                    }
                    pickingEndDate = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { pickingEndDate = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Time Window Selector (matching Observe tab)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TimeWindowPreset.entries.forEach { preset ->
                    val isCurrentPeriodSelected = state.preset == preset && when (preset) {
                        TimeWindowPreset.DAILY -> state.anchorDate == today
                        TimeWindowPreset.WEEKLY -> {
                            val mon = state.anchorDate.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
                            today in mon..mon.plusDays(6)
                        }
                        TimeWindowPreset.MONTHLY -> state.anchorDate.year == today.year && state.anchorDate.month == today.month
                        TimeWindowPreset.YEARLY -> state.anchorDate.year == today.year
                        TimeWindowPreset.CUSTOM -> true
                    }
                    FilterChip(
                        selected = isCurrentPeriodSelected,
                        onClick = {
                            if (preset == TimeWindowPreset.CUSTOM) {
                                onSetCustomRange(state.customStart, state.customEnd)
                            } else {
                                onSelectPreset(preset)
                            }
                        },
                        label = { Text(preset.label) }
                    )
                }
            }
        }

        // Custom Range Picker or Date Stepper
        item {
            if (state.preset == TimeWindowPreset.CUSTOM) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { pickingStartDate = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(state.customStart.format(shortDateFmt), maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { pickingEndDate = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(state.customEnd.format(shortDateFmt), maxLines = 1)
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { onShiftAnchor(-1) }) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "Previous window")
                    }
                    Text(
                        text = windowTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(onClick = { onShiftAnchor(1) }) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "Next window")
                    }
                }
            }
        }

        // Strictly Factual Basis Card + Gemini Research CTA
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Factual Basis (${snap.sessionCount} activities in window)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Clock Time: ${TimeWindowAnalytics.formatDuration(snap.totalMinutes)} • " +
                            "Short (<15m): ${snap.fragmentedSessionsCount} • Long (>90m): ${snap.longUnbrokenSessionsCount} • " +
                            "Late-night: ${snap.lateNightSessionsCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onRequestGeminiResearch,
                        enabled = !state.isFetchingAi && snap.sessionCount > 0,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (state.isFetchingAi) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Analyzing ${snap.sessionCount} activities…")
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Analyze with Gemini Research AI")
                        }
                    }
                    if (state.aiError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = state.aiError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        if (state.aiItems.isNotEmpty()) {
            item {
                Text(
                    text = "Gemini Research AI Insights",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            items(state.aiItems) { item ->
                RecommendationCard(item)
            }
        }

        item {
            Text(
                text = "Evidence-Based Recommendations",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        items(state.onDeviceItems) { item ->
            RecommendationCard(item)
        }
    }
}

@Composable
private fun RecommendationCard(item: RecommendationItem) {
    val badgeColor = when (item.severity) {
        "HIGH" -> Color(0xFFDC2626)
        "MEDIUM" -> Color(0xFFD97706)
        else -> Color(0xFF4F46E5)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    color = badgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = item.severity,
                        color = badgeColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "Observed Fact: ${item.factualEvidence}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )

            Text(
                text = "Optimization Idea: ${item.actionableIdea}",
                style = MaterialTheme.typography.bodyMedium
            )

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Science,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${item.researchCitation} (${item.source})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
