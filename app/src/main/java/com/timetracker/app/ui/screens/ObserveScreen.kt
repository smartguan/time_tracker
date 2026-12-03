package com.timetracker.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.timetracker.app.domain.BarBucket
import com.timetracker.app.domain.CategorySlice
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.TimelineBlock
import com.timetracker.app.domain.TreeBranchSummary
import com.timetracker.app.ui.ObserveUiState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObserveScreen(
    state: ObserveUiState,
    onSelectPreset: (TimeWindowPreset) -> Unit,
    onShiftAnchor: (Long) -> Unit,
    onSetCustomRange: (LocalDate, LocalDate) -> Unit
) {
    val expandedBranches = remember { mutableStateMapOf<Long, Boolean>() }
    var pickingStartDate by remember { mutableStateOf(false) }
    var pickingEndDate by remember { mutableStateOf(false) }
    val analytics = state.analytics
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
            val prefix = if (today in mon..sun) "This Week · " else "Week of "
            if (today in mon..sun) "$prefix${mon.format(fmt)} – ${sun.format(fmt)}"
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
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Time Window Selector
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

        // Custom Time Window Picker Controls
        if (state.preset == TimeWindowPreset.CUSTOM) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { pickingStartDate = true },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("From: ${state.customStart.format(shortDateFmt)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { pickingEndDate = true },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("To: ${state.customEnd.format(shortDateFmt)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Last 3d" to 2L, "Last 7d" to 6L, "Last 30d" to 29L).forEach { (label, daysBack) ->
                                FilterChip(
                                    selected = state.customStart == LocalDate.now().minusDays(daysBack) && state.customEnd == LocalDate.now(),
                                    onClick = { onSetCustomRange(LocalDate.now().minusDays(daysBack), LocalDate.now()) },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Date Navigation Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.preset != TimeWindowPreset.CUSTOM) {
                    IconButton(onClick = { onShiftAnchor(-1) }) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = "Previous period")
                    }
                } else {
                    Spacer(Modifier.width(48.dp))
                }
                Text(
                    text = windowTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (state.preset != TimeWindowPreset.CUSTOM) {
                    IconButton(onClick = { onShiftAnchor(1) }) {
                        Icon(Icons.Default.ChevronRight, contentDescription = "Next period")
                    }
                } else {
                    Spacer(Modifier.width(48.dp))
                }
            }
        }

        // High-Level Summary KPI Cards
        item {
            val trackedPct = ((analytics.totalMinutes.toFloat() / analytics.windowTotalMinutes.toFloat()) * 100f)
            val multiplierLabel = if (analytics.attentionMultiplier >= 1.05f) {
                " (${String.format(Locale.ROOT, "%.1fx", analytics.attentionMultiplier)})"
            } else {
                ""
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                KpiCard(
                    label = "Clock Time (${String.format(Locale.ROOT, "%.1f%%", trackedPct)})",
                    value = "${TimeWindowAnalytics.formatDuration(analytics.totalMinutes)} / ${TimeWindowAnalytics.formatDuration(analytics.windowTotalMinutes)}",
                    modifier = Modifier.weight(1.25f)
                )
                KpiCard(
                    label = "Attention Given$multiplierLabel",
                    value = TimeWindowAnalytics.formatDuration(analytics.totalAttentionMinutes),
                    modifier = Modifier.weight(1.0f)
                )
                KpiCard(
                    label = "Top Person",
                    value = analytics.topCategoryName,
                    modifier = Modifier.weight(0.85f)
                )
            }
        }

        if (analytics.sessionCount == 0) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Text(
                        text = "No recorded activities in this time window. Record activities by voice or switch to another date range.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        } else {
            // Animated Donut / Pie Chart
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Category Distribution (% of ${TimeWindowAnalytics.formatDuration(analytics.windowTotalMinutes)})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(14.dp))
                        AnimatedDonutChart(
                            slices = analytics.categorySlices,
                            totalLabel = TimeWindowAnalytics.formatDuration(analytics.totalMinutes),
                            subLabel = "of ${TimeWindowAnalytics.formatDuration(analytics.windowTotalMinutes)}"
                        )
                    }
                }
            }

            // 24-Hour Timeline Strip (Daily mode)
            if (state.preset == TimeWindowPreset.DAILY && analytics.timelineBlocks.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "24-Hour Day Timeline",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(10.dp))
                            DayTimelineStrip(blocks = analytics.timelineBlocks)
                        }
                    }
                }
            }

            // Bar Chart with Person Parameter Dropdown & Stacked Color Bars
            if (analytics.barBuckets.isNotEmpty()) {
                item {
                    val windowPeople = remember(analytics.treeBranches) {
                        analytics.treeBranches.map { it.name to it.colorHex }
                    }
                    var selectedBarPerson by remember { mutableStateOf("All") }
                    var personMenuExpanded by remember { mutableStateOf(false) }

                    // Reset to "All" if the previously selected person is not in the new time window
                    val effectivePerson = if (selectedBarPerson == "All" || windowPeople.any { it.first == selectedBarPerson }) {
                        selectedBarPerson
                    } else {
                        "All"
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Attention Given Trend",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Box {
                                    FilterChip(
                                        selected = effectivePerson != "All",
                                        onClick = { personMenuExpanded = true },
                                        label = { Text("Person: $effectivePerson") },
                                        trailingIcon = {
                                            Icon(
                                                Icons.Default.ArrowDropDown,
                                                contentDescription = "Select person",
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    )
                                    DropdownMenu(
                                        expanded = personMenuExpanded,
                                        onDismissRequest = { personMenuExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("All") },
                                            onClick = {
                                                selectedBarPerson = "All"
                                                personMenuExpanded = false
                                            }
                                        )
                                        windowPeople.forEach { (personName, colorHex) ->
                                            DropdownMenuItem(
                                                text = {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(10.dp)
                                                                .background(Color(colorHex), CircleShape)
                                                        )
                                                        Spacer(Modifier.width(8.dp))
                                                        Text(personName)
                                                    }
                                                },
                                                onClick = {
                                                    selectedBarPerson = personName
                                                    personMenuExpanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            AnimatedBarChart(
                                buckets = analytics.barBuckets,
                                selectedPerson = effectivePerson
                            )
                            if (effectivePerson == "All" && windowPeople.size > 1) {
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                                ) {
                                    windowPeople.forEach { (personName, colorHex) ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .background(Color(colorHex), CircleShape)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = personName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Hierarchical 3-Level Attention Tree
            item {
                Text(
                    text = "Attention Tree (People → Action → Detail)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            items(analytics.treeBranches, key = { it.rootNodeId }) { branch ->
                val isExpanded = expandedBranches[branch.rootNodeId] ?: true
                ActivityTreeBranchCard(
                    branch = branch,
                    isExpanded = isExpanded,
                    onToggle = { expandedBranches[branch.rootNodeId] = !isExpanded }
                )
            }
        }
    }
}

@Composable
private fun KpiCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AnimatedDonutChart(slices: List<CategorySlice>, totalLabel: String, subLabel: String) {
    var played by remember { mutableStateOf(false) }
    LaunchedEffect(slices) { played = true }
    val sweepProgress by animateFloatAsState(
        targetValue = if (played) 1f else 0f,
        animationSpec = tween(durationMillis = 700),
        label = "donutSweep"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(140.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                var startAngle = -90f
                val strokeWidth = 26.dp.toPx()
                val totalPct = slices.sumOf { it.percentage.toDouble() }.toFloat().coerceAtLeast(0.0001f)
                slices.forEach { slice ->
                    val sweep = (slice.percentage / totalPct) * 360f * sweepProgress
                    drawArc(
                        color = Color(slice.colorHex),
                        startAngle = startAngle,
                        sweepAngle = sweep.coerceAtLeast(1f),
                        useCenter = false,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                    )
                    startAngle += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(totalLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(subLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            slices.forEach { slice ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(Color(slice.colorHex), CircleShape)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = slice.name,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${TimeWindowAnalytics.formatDuration(slice.totalMinutes)} (${String.format(Locale.ROOT, "%.1f%%", slice.percentage * 100f)})",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun DayTimelineStrip(blocks: List<TimelineBlock>) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier = Modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(10.dp))
        ) {
            drawRoundRect(
                color = trackColor,
                size = size,
                cornerRadius = CornerRadius(10.dp.toPx())
            )
            blocks.forEach { block ->
                val left = (block.startHourFraction / 24f) * size.width
                val right = (block.endHourFraction / 24f) * size.width
                drawRoundRect(
                    color = Color(block.colorHex),
                    topLeft = Offset(left, 2.dp.toPx()),
                    size = Size((right - left).coerceAtLeast(4.dp.toPx()), size.height - 4.dp.toPx()),
                    cornerRadius = CornerRadius(6.dp.toPx())
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("12a", "6a", "12p", "6p", "12a").forEach { tick ->
                Text(tick, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun AnimatedBarChart(
    buckets: List<BarBucket>,
    selectedPerson: String = "All"
) {
    val displayedBuckets = remember(buckets, selectedPerson) {
        buckets.map { bucket ->
            if (selectedPerson == "All") {
                Triple(bucket.label, bucket.totalMinutes, bucket.segments)
            } else {
                val seg = bucket.segments.firstOrNull { it.personName.equals(selectedPerson, ignoreCase = true) }
                val mins = seg?.minutes ?: 0L
                val segList = if (seg != null && mins > 0L) listOf(seg) else emptyList()
                Triple(bucket.label, mins, segList)
            }
        }
    }

    val maxMins = (displayedBuckets.maxOfOrNull { it.second } ?: 1L).coerceAtLeast(1L)
    val emptyBarColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
    val fallbackBarColor = MaterialTheme.colorScheme.primary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(145.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Bottom
    ) {
        displayedBuckets.forEach { (label, mins, segments) ->
            val fraction by animateFloatAsState(
                targetValue = (mins.toFloat() / maxMins.toFloat()).coerceIn(0f, 1f),
                animationSpec = tween(550),
                label = "barHeight"
            )
            val barHeight = (90f * fraction).dp.coerceAtLeast(4.dp)

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom
            ) {
                if (mins > 0) {
                    Text(
                        text = TimeWindowAnalytics.formatDuration(mins),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
                Spacer(Modifier.height(4.dp))
                if (mins > 0 && segments.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .width(22.dp)
                            .height(barHeight)
                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                    ) {
                        segments.forEach { seg ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(seg.minutes.toFloat().coerceAtLeast(0.1f))
                                    .background(Color(seg.colorHex))
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .width(22.dp)
                            .height(barHeight)
                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                            .background(if (mins > 0) fallbackBarColor else emptyBarColor)
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ActivityTreeBranchCard(
    branch: TreeBranchSummary,
    isExpanded: Boolean,
    onToggle: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Level 1: People
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .background(Color(branch.colorHex), CircleShape)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = branch.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "People • ${branch.actions.size} action(s)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "${TimeWindowAnalytics.formatDuration(branch.totalMinutes)} (${String.format(Locale.ROOT, "%.1f%%", branch.percentage * 100f)})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null
                )
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, start = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Level 2: Action
                    branch.actions.forEach { action ->
                        val actionFraction = if (branch.totalMinutes > 0) {
                            action.totalMinutes.toFloat() / branch.totalMinutes.toFloat()
                        } else 0f

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "├─ ${action.actionName}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = TimeWindowAnalytics.formatDuration(action.totalMinutes),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { actionFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = Color(branch.colorHex)
                            )

                            // Level 3: Short Details
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, start = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                action.details.forEach { detail ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "└─ ${detail.canonicalName}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = "${TimeWindowAnalytics.formatDuration(detail.totalMinutes)} (${detail.sessionCount}x)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (detail.aliases.size > 1) {
                                        Text(
                                            text = "Merged: ${detail.aliases.joinToString(", ")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.padding(start = 16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
