package com.timetracker.app.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

private val EmeraldJoy = Color(0xFF10B981)
private val MintGlow = Color(0xFF34D399)
private val WarmAmber = Color(0xFFF59E0B)
private val SoftCoral = Color(0xFFFB7185)
private val WarmRose = Color(0xFFEC4899)
private val ElectricIndigo = Color(0xFF6366F1)

data class GoalTemplatePreset(
    val label: String,
    val subtitle: String,
    val person: PersonDocument?,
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

    val suggestedTemplates = remember(state.persons) {
        buildSuggestedGoalTemplates(state.persons)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Warm, Playful Family Momentum Hero Card
            item {
                FamilyGoalsHeroCard(
                    evaluations = state.evaluations,
                    onCreateFirst = {
                        editingGoal = null
                        showEditor = true
                    }
                )
            }

            // Daily Family Intentions
            if (dailyGoals.isNotEmpty()) {
                item {
                    SectionHeader(
                        emoji = "☀️",
                        title = "Daily Rhythms",
                        subtitle = "Little moments every day · 7-day heartbeat"
                    )
                }
                items(dailyGoals, key = { it.goal.id }) { eval ->
                    FamilyGoalCard(
                        eval = eval,
                        onEdit = {
                            editingGoal = eval.goal
                            showEditor = true
                        },
                        onDelete = { onDeleteGoal(eval.goal.id) }
                    )
                }
            }

            // Weekly Family Intentions
            if (weeklyGoals.isNotEmpty()) {
                item {
                    SectionHeader(
                        emoji = "🌿",
                        title = "Weekly Intentions",
                        subtitle = "Steady balance across Mon – Sun"
                    )
                }
                items(weeklyGoals, key = { it.goal.id }) { eval ->
                    FamilyGoalCard(
                        eval = eval,
                        onEdit = {
                            editingGoal = eval.goal
                            showEditor = true
                        },
                        onDelete = { onDeleteGoal(eval.goal.id) }
                    )
                }
            }

            // Personalized Family Ideas Strip
            if (suggestedTemplates.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionHeader(
                            emoji = "✨",
                            title = if (state.evaluations.isEmpty()) "Family Goal Ideas" else "Inspire Another Intention",
                            subtitle = "Tap any card to personalize & start"
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            suggestedTemplates.forEach { preset ->
                                TemplateIdeaCard(
                                    preset = preset,
                                    onClick = {
                                        editingGoal = AttentionGoalDocument(
                                            personId = preset.personId,
                                            actionFilter = preset.actionFilter,
                                            direction = preset.direction.name,
                                            cadence = preset.cadence.name,
                                            targetMinutes = preset.targetMinutes,
                                            createdAtUtc = 0L
                                        )
                                        showEditor = true
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        ExtendedFloatingActionButton(
            onClick = {
                editingGoal = null
                showEditor = true
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp),
            shape = RoundedCornerShape(18.dp),
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            text = { Text("New Goal", fontWeight = FontWeight.SemiBold) }
        )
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
private fun FamilyGoalsHeroCard(
    evaluations: List<GoalEvaluation>,
    onCreateFirst: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val totalCount = evaluations.size
    val metOrHealthyCount = evaluations.count { it.isHealthy }
    val metTargetsCount = evaluations.count { it.status == GoalStatus.MET }
    val bestStreak = evaluations.maxByOrNull { it.streakCount }
    val recentWins = evaluations.sumOf { eval -> eval.recentHistory.count { it.met == true } }

    // Overall visual ring momentum: blend current period progress + recent wins so morning isn't a sad 0%
    val rawMomentum = if (evaluations.isEmpty()) {
        0f
    } else {
        evaluations.map { eval ->
            when (eval.status) {
                GoalStatus.MET -> 1f
                GoalStatus.IN_PROGRESS -> eval.progressFraction.coerceIn(0f, 1f)
                GoalStatus.ON_TRACK -> 1f
                GoalStatus.OVER_LIMIT -> 0.25f
            }
        }.average().toFloat()
    }
    val displayRingProgress by animateFloatAsState(
        targetValue = if (rawMomentum > 0f) rawMomentum else if (recentWins > 0) 0.14f else 0f,
        animationSpec = tween(durationMillis = 800, easing = FastOutSlowInEasing),
        label = "heroRing"
    )

    val heroGradient = if (isDark) {
        Brush.linearGradient(
            colors = listOf(
                Color(0xFF1E2448),
                Color(0xFF281F44),
                Color(0xFF1F2B3E)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color(0xFFEEF2FF),
                Color(0xFFFDF2F8),
                Color(0xFFFFFBEB)
            )
        )
    }

    val headline = when {
        evaluations.isEmpty() -> "Make Every Moment Count"
        metOrHealthyCount == totalCount && totalCount > 0 -> "Showing Up Beautifully!"
        metTargetsCount > 0 -> "Lovely Momentum Today!"
        bestStreak != null && bestStreak.streakCount >= 3 -> "${bestStreak.streakCount}-Day Rhythm Going Strong!"
        recentWins > 0 -> "Fresh Day, Warm Intentions"
        else -> "Your Family Rhythm"
    }

    val subCopy = when {
        evaluations.isEmpty() -> "Set gentle daily & weekly goals for the people you love—and for yourself."
        metOrHealthyCount == totalCount -> "Every active intention is right on track. Take a moment to appreciate it."
        metTargetsCount > 0 -> "$metTargetsCount of $totalCount goals already celebrated today—keep the warmth going."
        bestStreak != null && bestStreak.streakCount > 0 ->
            "You've kept a ${bestStreak.streakCount}${bestStreak.streakUnit} streak alive and hit $recentWins recent moments."
        recentWins > 0 -> "$recentWins fulfilling moments completed recently. Ready for today's first one!"
        else -> "Every small logged moment lights up your family rhythm."
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        border = BorderStroke(
            width = 1.dp,
            color = if (isDark) Color.White.copy(alpha = 0.08f) else ElectricIndigo.copy(alpha = 0.14f)
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(heroGradient)
                .padding(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = if (isDark) Color(0xFFFBBF24) else WarmRose,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "FAMILY INTENTIONS",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                color = if (isDark) Color(0xFFA5B4FC) else ElectricIndigo
                            )
                        }
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = subCopy,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (evaluations.isNotEmpty()) {
                        // Playful Multi-Tone Circular Progress Ring
                        Box(
                            modifier = Modifier.size(68.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val trackColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.75f)
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val stroke = 8.dp.toPx()
                                val inset = stroke / 2f
                                val arcSize = Size(size.width - stroke, size.height - stroke)
                                drawArc(
                                    color = trackColor,
                                    startAngle = -90f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = arcSize,
                                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                                )
                                drawArc(
                                    brush = Brush.sweepGradient(
                                        colors = listOf(ElectricIndigo, WarmRose, WarmAmber, EmeraldJoy, ElectricIndigo)
                                    ),
                                    startAngle = -90f,
                                    sweepAngle = (displayRingProgress * 360f).coerceIn(0f, 360f),
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = arcSize,
                                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "$metOrHealthyCount/$totalCount",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "today",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (evaluations.isNotEmpty()) {
                    // Rewarding Stat Pills
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (bestStreak != null && bestStreak.streakCount > 0) {
                            HeroPillBadge(
                                icon = Icons.Default.LocalFireDepartment,
                                iconTint = WarmAmber,
                                bgColor = if (isDark) WarmAmber.copy(alpha = 0.18f) else Color(0xFFFEF3C7),
                                textColor = if (isDark) Color(0xFFFCD34D) else Color(0xFFB45309),
                                text = "${bestStreak.streakCount}${bestStreak.streakUnit} best streak"
                            )
                        }
                        if (recentWins > 0) {
                            HeroPillBadge(
                                icon = Icons.Default.Favorite,
                                iconTint = WarmRose,
                                bgColor = if (isDark) WarmRose.copy(alpha = 0.18f) else Color(0xFFFCE7F3),
                                textColor = if (isDark) Color(0xFFF9A8D4) else Color(0xFFBE185D),
                                text = "$recentWins moments celebrated"
                            )
                        }
                        HeroPillBadge(
                            icon = Icons.Default.WbSunny,
                            iconTint = EmeraldJoy,
                            bgColor = if (isDark) EmeraldJoy.copy(alpha = 0.18f) else Color(0xFFD1FAE5),
                            textColor = if (isDark) Color(0xFF6EE7B7) else Color(0xFF047857),
                            text = "${evaluations.size} active goals"
                        )
                    }
                } else {
                    Button(
                        onClick = onCreateFirst,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Create Your First Family Goal")
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroPillBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    bgColor: Color,
    textColor: Color,
    text: String
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bgColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(14.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
        }
    }
}

@Composable
private fun SectionHeader(emoji: String, title: String, subtitle: String) {
    Row(
        modifier = Modifier.padding(top = 2.dp, start = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(text = emoji, fontSize = 18.sp)
        Column {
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
}

@Composable
private fun FamilyGoalCard(
    eval: GoalEvaluation,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    var menuExpanded by remember { mutableStateOf(false) }

    val personAccent = remember(eval.person?.colorHex) {
        eval.person?.colorHex?.let { Color(it) } ?: ElectricIndigo
    }

    val ringColor = when (eval.status) {
        GoalStatus.MET -> EmeraldJoy
        GoalStatus.ON_TRACK -> EmeraldJoy
        GoalStatus.IN_PROGRESS -> personAccent
        GoalStatus.OVER_LIMIT -> SoftCoral
    }

    val animatedProgress by animateFloatAsState(
        targetValue = eval.progressFraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "goalProgress"
    )

    val cardBg = when {
        eval.status == GoalStatus.MET && !isDark -> Color(0xFFF0FDF4)
        eval.status == GoalStatus.MET && isDark -> Color(0xFF0E2920)
        eval.status == GoalStatus.OVER_LIMIT && !isDark -> Color(0xFFFFF1F2)
        eval.status == GoalStatus.OVER_LIMIT && isDark -> Color(0xFF2D161C)
        else -> MaterialTheme.colorScheme.surface
    }

    val borderColor = when (eval.status) {
        GoalStatus.MET -> EmeraldJoy.copy(alpha = if (isDark) 0.45f else 0.35f)
        GoalStatus.OVER_LIMIT -> SoftCoral.copy(alpha = if (isDark) 0.45f else 0.35f)
        else -> personAccent.copy(alpha = if (isDark) 0.22f else 0.14f)
    }

    val statusPillText = when (eval.status) {
        GoalStatus.MET -> "✨ Goal Met"
        GoalStatus.ON_TRACK -> "✓ Safe"
        GoalStatus.IN_PROGRESS -> {
            val pct = (eval.progressFraction.coerceIn(0f, 1f) * 100).toInt()
            if (pct == 0) "Start" else "$pct%"
        }
        GoalStatus.OVER_LIMIT -> "Over cap"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onEdit() },
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isDark) 0.dp else 1.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top Row: Avatar with live progress halo + warm title + streak pill + menu
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Avatar wrapped in animated circular ring
                Box(
                    modifier = Modifier.size(54.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val haloTrack = ringColor.copy(alpha = 0.18f)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 4.dp.toPx()
                        val inset = stroke / 2f
                        val arcSize = Size(size.width - stroke, size.height - stroke)
                        drawArc(
                            color = haloTrack,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round)
                        )
                        val sweep = when (eval.status) {
                            GoalStatus.MET -> 360f
                            else -> (animatedProgress * 360f).coerceAtLeast(if (eval.currentMinutes > 0L) 18f else 0f)
                        }
                        if (sweep > 0f) {
                            drawArc(
                                color = ringColor,
                                startAngle = -90f,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = stroke, cap = StrokeCap.Round)
                            )
                        }
                    }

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

                    // Celebratory checkmark badge when Met
                    if (eval.status == GoalStatus.MET) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(EmeraldJoy)
                                .border(2.dp, cardBg, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Met",
                                tint = Color.White,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = eval.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val targetPill = if (eval.goal.goalDirection == GoalDirection.AT_MOST) {
                            "Under ${TimeWindowAnalytics.formatDuration(eval.targetMinutes)}${eval.goal.goalCadence.unitSuffix}"
                        } else {
                            "${TimeWindowAnalytics.formatDuration(eval.targetMinutes)}${eval.goal.goalCadence.unitSuffix}"
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = personAccent.copy(alpha = if (isDark) 0.22f else 0.11f)
                        ) {
                            Text(
                                text = targetPill,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color.White.copy(alpha = 0.9f) else personAccent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        if (eval.goal.actionFilter.isNotBlank()) {
                            Text(
                                text = "#${eval.goal.actionFilter.trim()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Warm Streak Pill
                if (eval.streakCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isDark) WarmAmber.copy(alpha = 0.20f) else Color(0xFFFEF3C7)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.LocalFireDepartment,
                                contentDescription = null,
                                tint = WarmAmber,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "${eval.streakCount}${eval.streakUnit}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isDark) Color(0xFFFCD34D) else Color(0xFFB45309)
                            )
                        }
                    }
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(30.dp)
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

            // Custom Smooth Gradient Pill Progress Bar
            val barTrack = if (isDark) Color.White.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
            val barBrush = when (eval.status) {
                GoalStatus.MET, GoalStatus.ON_TRACK -> Brush.horizontalGradient(listOf(EmeraldJoy, MintGlow))
                GoalStatus.OVER_LIMIT -> Brush.horizontalGradient(listOf(SoftCoral, Color(0xFFEF4444)))
                GoalStatus.IN_PROGRESS -> Brush.horizontalGradient(listOf(personAccent, ElectricIndigo))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(11.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(barTrack)
            ) {
                if (animatedProgress > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress.coerceAtLeast(0.05f))
                            .clip(RoundedCornerShape(999.dp))
                            .background(barBrush)
                    )
                }
            }

            // Warm Progress Summary + Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = eval.summaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = if (eval.status == GoalStatus.MET) {
                        if (isDark) MintGlow else Color(0xFF047857)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = ringColor.copy(alpha = if (isDark) 0.22f else 0.13f)
                ) {
                    Text(
                        text = statusPillText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isDark && eval.status == GoalStatus.MET) MintGlow else ringColor,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }

            // Guilt-Free, Rewarding 7-Day / 4-Week Rhythm Strip
            if (eval.recentHistory.isNotEmpty()) {
                val isCapGoal = eval.goal.goalDirection == GoalDirection.AT_MOST
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = if (isDark) Color.White.copy(alpha = 0.04f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        eval.recentHistory.forEach { slot ->
                            RewardingRhythmDot(
                                slot = slot,
                                accentColor = personAccent,
                                isCapGoal = isCapGoal
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RewardingRhythmDot(
    slot: GoalHistorySlot,
    accentColor: Color,
    isCapGoal: Boolean
) {
    val isDark = isSystemInDarkTheme()
    val emptyFill = if (isDark) Color.White.copy(alpha = 0.12f) else Color(0xFFE2E8F0)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(if (slot.isCurrent) 24.dp else 22.dp)
                .clip(CircleShape)
                .background(
                    when {
                        slot.met == true -> EmeraldJoy
                        slot.met == false && isCapGoal -> SoftCoral.copy(alpha = 0.85f)
                        slot.isCurrent -> accentColor.copy(alpha = 0.14f)
                        else -> emptyFill
                    }
                )
                .then(
                    if (slot.isCurrent && slot.met != true) {
                        Modifier.border(2.dp, accentColor, CircleShape)
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            when {
                slot.met == true -> Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Goal hit",
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
                slot.met == false && isCapGoal -> Icon(
                    imageVector = Icons.Default.PriorityHigh,
                    contentDescription = "Over cap",
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
                slot.isCurrent -> Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
            }
        }
        Text(
            text = slot.label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 11.sp,
            fontWeight = if (slot.isCurrent) FontWeight.ExtraBold else FontWeight.Medium,
            color = if (slot.isCurrent) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TemplateIdeaCard(
    preset: GoalTemplatePreset,
    onClick: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val accent = preset.person?.colorHex?.let { Color(it) } ?: ElectricIndigo

    Surface(
        modifier = Modifier
            .width(205.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, accent.copy(alpha = if (isDark) 0.28f else 0.18f)),
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (preset.person != null) {
                    PersonAvatar(
                        name = preset.person.name,
                        profilePicPath = preset.person.profilePic,
                        colorHex = preset.person.colorHex,
                        size = 34.dp
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Flag, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = accent.copy(alpha = 0.14f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Use template",
                        tint = accent,
                        modifier = Modifier.padding(5.dp).size(16.dp)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = preset.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = preset.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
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

                Text("Who", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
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

    nonSelf.forEachIndexed { idx, p ->
        if (idx == 0) {
            templates += GoalTemplatePreset(
                label = "Play with ${p.name}",
                subtitle = "30m/day of dedicated play",
                person = p,
                personId = p.id,
                actionFilter = "Playing",
                direction = GoalDirection.AT_LEAST,
                cadence = GoalCadence.DAILY,
                targetMinutes = 30L
            )
        } else if (idx == 1) {
            templates += GoalTemplatePreset(
                label = "Quality time · ${p.name}",
                subtitle = "1h/day of presence together",
                person = p,
                personId = p.id,
                actionFilter = "",
                direction = GoalDirection.AT_LEAST,
                cadence = GoalCadence.DAILY,
                targetMinutes = 60L
            )
        } else if (idx == 2) {
            templates += GoalTemplatePreset(
                label = "Cuddles & care · ${p.name}",
                subtitle = "1h/day of devoted care",
                person = p,
                personId = p.id,
                actionFilter = "",
                direction = GoalDirection.AT_LEAST,
                cadence = GoalCadence.DAILY,
                targetMinutes = 60L
            )
        }
    }
    templates += GoalTemplatePreset(
        label = "Weekly Exercise",
        subtitle = "2.5h/week for energy & health",
        person = selfPerson,
        personId = selfPerson?.id,
        actionFilter = "Exercise",
        direction = GoalDirection.AT_LEAST,
        cadence = GoalCadence.WEEKLY,
        targetMinutes = 150L
    )
    templates += GoalTemplatePreset(
        label = "Protect Evenings",
        subtitle = "Keep Work under 9h/day",
        person = selfPerson,
        personId = selfPerson?.id,
        actionFilter = "Work",
        direction = GoalDirection.AT_MOST,
        cadence = GoalCadence.DAILY,
        targetMinutes = 540L
    )
    return templates
}
