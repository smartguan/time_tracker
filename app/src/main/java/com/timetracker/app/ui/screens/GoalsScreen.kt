package com.timetracker.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.timetracker.app.data.local.AttentionGoalDocument
import com.timetracker.app.data.local.GoalCadence
import com.timetracker.app.data.local.GoalDirection
import com.timetracker.app.data.local.PersonDocument
import com.timetracker.app.domain.GoalEvaluation
import com.timetracker.app.domain.GoalEvaluator
import com.timetracker.app.domain.GoalHistorySlot
import com.timetracker.app.domain.GoalStatus
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.ui.GoalsUiState
import com.timetracker.app.ui.components.PersonAvatar

private val EmeraldSuccess = Color(0xFF10B981)
private val AmberStreak = Color(0xFFF59E0B)

data class GoalTemplatePreset(
    val label: String,
    val subtitle: String,
    val personId: String?,
    val actionFilter: String,
    val direction: GoalDirection,
    val cadence: GoalCadence,
    val targetMinutes: Long
)

@Composable
fun GoalsScreen(
    state: GoalsUiState,
    onSaveGoal: (AttentionGoalDocument) -> Unit,
    onDeleteGoal: (String) -> Unit
) {
    var editingGoal by remember { mutableStateOf<AttentionGoalDocument?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    val dailyGoals = remember(state.evaluations) {
        state.evaluations.filter { it.goal.goalCadence == GoalCadence.DAILY }
    }
    val weeklyGoals = remember(state.evaluations) {
        state.evaluations.filter { it.goal.goalCadence == GoalCadence.WEEKLY }
    }

    val healthyCount = state.evaluations.count { it.isHealthy }
    val bestStreak = state.evaluations.maxByOrNull { it.streakCount }

    val suggestedTemplates = remember(state.persons) {
        buildSuggestedGoalTemplates(state.persons)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Summary Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Attention Goals",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (state.evaluations.isEmpty()) {
                                        "Turn tracking into intentional presence & healthy limits."
                                    } else {
                                        "$healthyCount of ${state.evaluations.size} goals on track right now"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (bestStreak != null && bestStreak.streakCount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = AmberStreak.copy(alpha = 0.16f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.LocalFireDepartment,
                                            contentDescription = null,
                                            tint = AmberStreak,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "${bestStreak.streakCount}${bestStreak.streakUnit} best",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = AmberStreak
                                        )
                                    }
                                }
                            }
                        }

                        if (state.evaluations.isEmpty()) {
                            Button(
                                onClick = {
                                    editingGoal = null
                                    showEditor = true
                                },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Create Your First Goal")
                            }
                        }
                    }
                }
            }

            // Daily Goals Section
            if (dailyGoals.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = "Daily Goals",
                        subtitle = "Resets each midnight · 7-day rhythm"
                    )
                }
                items(dailyGoals, key = { it.goal.id }) { eval ->
                    GoalProgressCard(
                        eval = eval,
                        onEdit = {
                            editingGoal = eval.goal
                            showEditor = true
                        },
                        onDelete = { onDeleteGoal(eval.goal.id) }
                    )
                }
            }

            // Weekly Goals Section
            if (weeklyGoals.isNotEmpty()) {
                item {
                    SectionHeader(
                        title = "Weekly Goals",
                        subtitle = "Mon – Sun · 4-week consistency"
                    )
                }
                items(weeklyGoals, key = { it.goal.id }) { eval ->
                    GoalProgressCard(
                        eval = eval,
                        onEdit = {
                            editingGoal = eval.goal
                            showEditor = true
                        },
                        onDelete = { onDeleteGoal(eval.goal.id) }
                    )
                }
            }

            // Quick-Start Personalized Templates
            if (suggestedTemplates.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeader(
                            title = if (state.evaluations.isEmpty()) "Quick Ideas (Tap to Customize)" else "Add Another Intention",
                            subtitle = "Personalized from your People profiles"
                        )
                        suggestedTemplates.forEach { preset ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        editingGoal = AttentionGoalDocument(
                                            personId = preset.personId,
                                            actionFilter = preset.actionFilter,
                                            direction = preset.direction.name,
                                            cadence = preset.cadence.name,
                                            targetMinutes = preset.targetMinutes,
                                            createdAtUtc = 0L
                                        )
                                        showEditor = true
                                    },
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 1.dp
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = preset.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = preset.subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Use template",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = {
                editingGoal = null
                showEditor = true
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp),
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary
        ) {
            Icon(Icons.Default.Add, contentDescription = "New Goal")
        }
    }

    if (showEditor) {
        GoalEditorDialog(
            initialGoal = editingGoal,
            persons = state.persons,
            suggestedActions = state.suggestedActions,
            onDismiss = { showEditor = false },
            onSave = { updated ->
                onSaveGoal(updated)
                showEditor = false
            }
        )
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(top = 4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GoalProgressCard(
    eval: GoalEvaluation,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val statusColor = when (eval.status) {
        GoalStatus.MET -> EmeraldSuccess
        GoalStatus.ON_TRACK -> EmeraldSuccess
        GoalStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
        GoalStatus.OVER_LIMIT -> MaterialTheme.colorScheme.error
    }

    val statusPillText = when (eval.status) {
        GoalStatus.MET -> "Met"
        GoalStatus.ON_TRACK -> "Within limit"
        GoalStatus.IN_PROGRESS -> "${(eval.progressFraction.coerceIn(0f, 1f) * 100).toInt()}%"
        GoalStatus.OVER_LIMIT -> "Over limit"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onEdit() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (eval.person != null) {
                    PersonAvatar(
                        name = eval.person.name,
                        profilePicPath = eval.person.profilePic,
                        colorHex = eval.person.colorHex,
                        size = 42.dp
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Group,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = eval.displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val ruleSummary = buildString {
                        append(eval.goal.goalCadence.label)
                        append(" · ")
                        append(eval.goal.goalDirection.label)
                        append(" ")
                        append(TimeWindowAnalytics.formatDuration(eval.targetMinutes))
                        if (eval.goal.actionFilter.isNotBlank()) {
                            append(" · #${eval.goal.actionFilter.trim()}")
                        }
                    }
                    Text(
                        text = ruleSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Streak badge
                if (eval.streakCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = AmberStreak.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.LocalFireDepartment,
                                contentDescription = null,
                                tint = AmberStreak,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${eval.streakCount}${eval.streakUnit}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = AmberStreak
                            )
                        }
                    }
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Goal options",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Edit Goal") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onEdit()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete Goal", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }

            // Progress Bar
            LinearProgressIndicator(
                progress = { eval.progressFraction.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = statusColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            // Numbers + Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = eval.summaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = statusColor.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (eval.status == GoalStatus.MET) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = statusColor, modifier = Modifier.size(12.dp))
                        } else if (eval.status == GoalStatus.OVER_LIMIT) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = statusColor, modifier = Modifier.size(12.dp))
                        }
                        Text(
                            text = statusPillText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor
                        )
                    }
                }
            }

            // Mini 7-Day / 4-Week Consistency Dots
            if (eval.recentHistory.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    eval.recentHistory.forEach { slot ->
                        HistoryDotItem(slot = slot)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryDotItem(slot: GoalHistorySlot) {
    val dotColor = when (slot.met) {
        true -> EmeraldSuccess
        false -> MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
        null -> MaterialTheme.colorScheme.surfaceVariant
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(if (slot.isCurrent) 14.dp else 12.dp)
                .clip(CircleShape)
                .background(dotColor)
                .then(
                    if (slot.isCurrent) {
                        Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                    } else {
                        Modifier
                    }
                )
        )
        Text(
            text = slot.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (slot.isCurrent) FontWeight.Bold else FontWeight.Normal,
            color = if (slot.isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GoalEditorDialog(
    initialGoal: AttentionGoalDocument?,
    persons: List<PersonDocument>,
    suggestedActions: List<String>,
    onDismiss: () -> Unit,
    onSave: (AttentionGoalDocument) -> Unit
) {
    val isEditingExisting = initialGoal != null && initialGoal.createdAtUtc > 0L
    var direction by remember { mutableStateOf(initialGoal?.goalDirection ?: GoalDirection.AT_LEAST) }
    var cadence by remember { mutableStateOf(initialGoal?.goalCadence ?: GoalCadence.DAILY) }
    var selectedPersonId by remember { mutableStateOf(initialGoal?.personId) }
    var actionFilter by remember { mutableStateOf(initialGoal?.actionFilter ?: "") }
    var customTitle by remember { mutableStateOf(initialGoal?.title ?: "") }

    val initialMins = initialGoal?.targetMinutes ?: 60L
    var hoursText by remember { mutableStateOf((initialMins / 60L).toString()) }
    var minutesText by remember { mutableStateOf((initialMins % 60L).toString()) }

    val computedMinutes = ((hoursText.toLongOrNull() ?: 0L).coerceAtLeast(0L) * 60L) +
        (minutesText.toLongOrNull() ?: 0L).coerceAtLeast(0L)

    val previewGoal = AttentionGoalDocument(
        id = initialGoal?.id ?: java.util.UUID.randomUUID().toString(),
        title = customTitle.trim(),
        personId = selectedPersonId,
        actionFilter = actionFilter.trim(),
        direction = direction.name,
        targetMinutes = computedMinutes.coerceAtLeast(1L),
        cadence = cadence.name,
        isEnabled = true,
        createdAtUtc = initialGoal?.createdAtUtc ?: System.currentTimeMillis()
    )
    val selectedPerson = persons.firstOrNull { it.id == selectedPersonId }
    val previewTitle = GoalEvaluator.defaultTitle(previewGoal, selectedPerson)

    val durationPresets = if (cadence == GoalCadence.DAILY) {
        listOf(30L to "30m", 60L to "1h", 120L to "2h", 480L to "8h", 540L to "9h")
    } else {
        listOf(120L to "2h", 150L to "2.5h", 180L to "3h", 300L to "5h", 600L to "10h")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Flag, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(if (isEditingExisting) "Edit Goal" else "New Attention Goal")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Direction: At least vs At most
                Text("Goal Type", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = direction == GoalDirection.AT_LEAST,
                        onClick = { direction = GoalDirection.AT_LEAST },
                        label = { Text("≥ At least (Target)") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = direction == GoalDirection.AT_MOST,
                        onClick = { direction = GoalDirection.AT_MOST },
                        label = { Text("≤ At most (Limit)") },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Cadence: Daily vs Weekly
                Text("Frequency", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = cadence == GoalCadence.DAILY,
                        onClick = { cadence = GoalCadence.DAILY },
                        label = { Text("Daily") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = cadence == GoalCadence.WEEKLY,
                        onClick = { cadence = GoalCadence.WEEKLY },
                        label = { Text("Weekly") },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Person Picker
                Text("Person", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedPersonId == null,
                        onClick = { selectedPersonId = null },
                        label = { Text("Anyone") }
                    )
                    persons.forEach { person ->
                        FilterChip(
                            selected = selectedPersonId == person.id,
                            onClick = { selectedPersonId = person.id },
                            label = { Text(person.name) }
                        )
                    }
                }

                // Optional Action / Keyword Filter
                OutlinedTextField(
                    value = actionFilter,
                    onValueChange = { actionFilter = it },
                    label = { Text("Action / Activity Filter (optional)") },
                    placeholder = { Text("e.g., Playing, Exercise, Work") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (suggestedActions.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        suggestedActions.forEach { act ->
                            FilterChip(
                                selected = actionFilter.equals(act, ignoreCase = true),
                                onClick = {
                                    actionFilter = if (actionFilter.equals(act, ignoreCase = true)) "" else act
                                },
                                label = { Text(act) }
                            )
                        }
                    }
                }

                // Target Duration
                Text("Target Time", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = hoursText,
                        onValueChange = { hoursText = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("Hours") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = minutesText,
                        onValueChange = { minutesText = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("Minutes") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    durationPresets.forEach { (mins, label) ->
                        FilterChip(
                            selected = computedMinutes == mins,
                            onClick = {
                                hoursText = (mins / 60L).toString()
                                minutesText = (mins % 60L).toString()
                            },
                            label = { Text(label) }
                        )
                    }
                }

                // Optional Custom Name
                OutlinedTextField(
                    value = customTitle,
                    onValueChange = { customTitle = it },
                    label = { Text("Custom Name (optional)") },
                    placeholder = { Text(previewTitle) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(previewGoal) },
                enabled = computedMinutes > 0L
            ) {
                Text("Save Goal")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun buildSuggestedGoalTemplates(persons: List<PersonDocument>): List<GoalTemplatePreset> {
    val templates = mutableListOf<GoalTemplatePreset>()
    val selfPerson = persons.firstOrNull { it.relationshipToUser.equals("Self", ignoreCase = true) }
    val nonSelf = persons.filterNot { it.relationshipToUser.equals("Self", ignoreCase = true) }

    nonSelf.firstOrNull()?.let { p1 ->
        templates += GoalTemplatePreset(
            label = "≥ 1h/day with ${p1.name}",
            subtitle = "Daily quality attention target",
            personId = p1.id,
            actionFilter = "",
            direction = GoalDirection.AT_LEAST,
            cadence = GoalCadence.DAILY,
            targetMinutes = 60L
        )
    }
    nonSelf.getOrNull(1)?.let { p2 ->
        templates += GoalTemplatePreset(
            label = "≥ 3h/week with ${p2.name}",
            subtitle = "Weekly relationship presence goal",
            personId = p2.id,
            actionFilter = "",
            direction = GoalDirection.AT_LEAST,
            cadence = GoalCadence.WEEKLY,
            targetMinutes = 180L
        )
    }
    templates += GoalTemplatePreset(
        label = "≥ 2h 30m/week · Exercise",
        subtitle = "WHO weekly physical activity guideline",
        personId = selfPerson?.id,
        actionFilter = "Exercise",
        direction = GoalDirection.AT_LEAST,
        cadence = GoalCadence.WEEKLY,
        targetMinutes = 150L
    )
    templates += GoalTemplatePreset(
        label = "≤ 9h/day · Work",
        subtitle = "Protect evening & family boundaries",
        personId = selfPerson?.id,
        actionFilter = "Work",
        direction = GoalDirection.AT_MOST,
        cadence = GoalCadence.DAILY,
        targetMinutes = 540L
    )
    return templates
}
