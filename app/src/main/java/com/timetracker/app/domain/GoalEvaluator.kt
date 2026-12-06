package com.timetracker.app.domain

import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.AttentionGoalDocument
import com.timetracker.app.data.local.GoalCadence
import com.timetracker.app.data.local.GoalDirection
import com.timetracker.app.data.local.PersonDocument
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class GoalStatus {
    MET,         // AT_LEAST target reached
    IN_PROGRESS, // AT_LEAST not reached yet
    ON_TRACK,    // AT_MOST currently within limit
    OVER_LIMIT   // AT_MOST exceeded limit
}

data class GoalHistorySlot(
    val label: String,
    val met: Boolean?, // true = met/under limit, false = missed/over limit, null = no data / still in progress
    val isCurrent: Boolean = false
)

data class GoalEvaluation(
    val goal: AttentionGoalDocument,
    val person: PersonDocument?,
    val currentMinutes: Long,
    val targetMinutes: Long,
    val progressFraction: Float,
    val status: GoalStatus,
    val streakCount: Int,
    val streakUnit: String,
    val recentHistory: List<GoalHistorySlot>,
    val displayTitle: String,
    val summaryLine: String
) {
    val isHealthy: Boolean
        get() = status == GoalStatus.MET || status == GoalStatus.ON_TRACK
}

object GoalEvaluator {

    fun defaultTitle(goal: AttentionGoalDocument, person: PersonDocument?): String {
        val dir = goal.goalDirection
        val filter = goal.actionFilter.trim()
        val personName = person?.name?.takeIf { it.isNotBlank() }
        val isSelf = person?.relationshipToUser.equals("Self", ignoreCase = true)

        return if (dir == GoalDirection.AT_MOST) {
            when {
                personName != null && filter.isNotBlank() ->
                    if (isSelf) "Limit $filter" else "Limit $filter with $personName"
                personName != null ->
                    "Limit time with $personName"
                filter.isNotBlank() ->
                    "Limit $filter"
                else ->
                    "Daily attention cap"
            }
        } else {
            when {
                personName != null && filter.isNotBlank() ->
                    if (isSelf) "$filter for $personName" else "$filter with $personName"
                personName != null ->
                    if (isSelf) "Self-care for $personName" else "Quality time with $personName"
                filter.isNotBlank() ->
                    filter
                else ->
                    "Intentional attention"
            }
        }
    }

    fun matchesGoal(goal: AttentionGoalDocument, activity: AttentionActivityDocument): Boolean {
        if (goal.personId != null && goal.personId !in activity.personIds) {
            return false
        }
        val filter = goal.actionFilter.trim()
        if (filter.isNotBlank()) {
            val matchAction = activity.actionType.contains(filter, ignoreCase = true)
            val matchDetails = activity.details.contains(filter, ignoreCase = true)
            if (!matchAction && !matchDetails) return false
        }
        return true
    }

    fun evaluateAll(
        goals: List<AttentionGoalDocument>,
        activities: List<AttentionActivityDocument>,
        persons: List<PersonDocument>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<GoalEvaluation> {
        val personById = persons.associateBy { it.id }
        return goals
            .filter { it.isEnabled }
            .map { goal -> evaluate(goal, activities, personById[goal.personId], nowMs, zoneId) }
    }

    fun evaluate(
        goal: AttentionGoalDocument,
        activities: List<AttentionActivityDocument>,
        person: PersonDocument?,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): GoalEvaluation {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val direction = goal.goalDirection
        val cadence = goal.goalCadence
        val target = goal.targetMinutes.coerceAtLeast(1L)

        val (currentStartMs, currentEndMs) = periodBounds(cadence, today, 0, zoneId)
        val currentMinutes = sumMatchingMinutesInRange(goal, activities, currentStartMs, currentEndMs, nowMs)
        val rawFraction = currentMinutes.toFloat() / target.toFloat()

        val status = when (direction) {
            GoalDirection.AT_LEAST -> if (currentMinutes >= target) GoalStatus.MET else GoalStatus.IN_PROGRESS
            GoalDirection.AT_MOST -> if (currentMinutes > target) GoalStatus.OVER_LIMIT else GoalStatus.ON_TRACK
        }

        val streakUnit = if (cadence == GoalCadence.DAILY) "d" else "w"
        val streakCount = computeStreak(goal, activities, today, nowMs, zoneId, currentMinutes, status)
        val history = buildRecentHistory(goal, activities, today, nowMs, zoneId, currentMinutes, status)

        val title = goal.title.trim().ifBlank { defaultTitle(goal, person) }
        val periodWord = if (cadence == GoalCadence.DAILY) "today" else "this week"
        val currentFmt = TimeWindowAnalytics.formatDuration(currentMinutes)
        val targetFmt = TimeWindowAnalytics.formatDuration(target)
        val summaryLine = when (status) {
            GoalStatus.MET -> {
                val extra = currentMinutes - target
                if (extra > 0L) "$currentFmt $periodWord · +${TimeWindowAnalytics.formatDuration(extra)} bonus!"
                else "$currentFmt $periodWord · Goal reached!"
            }
            GoalStatus.IN_PROGRESS -> {
                val rem = (target - currentMinutes).coerceAtLeast(0L)
                if (currentMinutes == 0L) {
                    "Ready for $targetFmt $periodWord"
                } else {
                    "$currentFmt of $targetFmt · ${TimeWindowAnalytics.formatDuration(rem)} to go"
                }
            }
            GoalStatus.ON_TRACK -> {
                val buffer = (target - currentMinutes).coerceAtLeast(0L)
                "$currentFmt of $targetFmt cap · ${TimeWindowAnalytics.formatDuration(buffer)} buffer"
            }
            GoalStatus.OVER_LIMIT -> {
                val over = (currentMinutes - target).coerceAtLeast(1L)
                "$currentFmt of $targetFmt cap · ${TimeWindowAnalytics.formatDuration(over)} over"
            }
        }

        return GoalEvaluation(
            goal = goal,
            person = person,
            currentMinutes = currentMinutes,
            targetMinutes = target,
            progressFraction = rawFraction,
            status = status,
            streakCount = streakCount,
            streakUnit = streakUnit,
            recentHistory = history,
            displayTitle = title,
            summaryLine = summaryLine
        )
    }

    private fun periodBounds(
        cadence: GoalCadence,
        today: LocalDate,
        offsetBack: Int,
        zoneId: ZoneId
    ): Pair<Long, Long> {
        return when (cadence) {
            GoalCadence.DAILY -> {
                val day = today.minusDays(offsetBack.toLong())
                val start = day.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val end = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                start to end
            }
            GoalCadence.WEEKLY -> {
                val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val weekStart = thisMonday.minusWeeks(offsetBack.toLong())
                val start = weekStart.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val end = weekStart.plusWeeks(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                start to end
            }
        }
    }

    private fun sumMatchingMinutesInRange(
        goal: AttentionGoalDocument,
        activities: List<AttentionActivityDocument>,
        rangeStartMs: Long,
        rangeEndMs: Long,
        nowMs: Long
    ): Long {
        var totalMs = 0L
        activities.forEach { act ->
            if (!matchesGoal(goal, act)) return@forEach
            val actStart = act.startTimestampUtc
            val actEnd = (act.endTimestampUtc ?: nowMs).coerceAtLeast(actStart)
            if (actEnd <= rangeStartMs || actStart >= rangeEndMs) return@forEach
            val clippedStart = maxOf(actStart, rangeStartMs)
            val clippedEnd = minOf(actEnd, rangeEndMs)
            if (clippedEnd > clippedStart) {
                totalMs += (clippedEnd - clippedStart)
            }
        }
        return totalMs / 60_000L
    }

    private fun hasAnyLoggedActivityInRange(
        activities: List<AttentionActivityDocument>,
        rangeStartMs: Long,
        rangeEndMs: Long,
        nowMs: Long
    ): Boolean {
        return activities.any { act ->
            val actStart = act.startTimestampUtc
            val actEnd = (act.endTimestampUtc ?: nowMs).coerceAtLeast(actStart)
            actEnd > rangeStartMs && actStart < rangeEndMs
        }
    }

    private fun computeStreak(
        goal: AttentionGoalDocument,
        activities: List<AttentionActivityDocument>,
        today: LocalDate,
        nowMs: Long,
        zoneId: ZoneId,
        currentMinutes: Long,
        currentStatus: GoalStatus
    ): Int {
        val direction = goal.goalDirection
        val cadence = goal.goalCadence
        val target = goal.targetMinutes.coerceAtLeast(1L)
        val maxLookback = if (cadence == GoalCadence.DAILY) 90 else 52

        // If user already exceeded an AT_MOST limit in the current period, streak resets to 0 immediately
        if (direction == GoalDirection.AT_MOST && currentStatus == GoalStatus.OVER_LIMIT) {
            return 0
        }

        var streak = 0
        // For AT_LEAST, count current period immediately once met
        if (direction == GoalDirection.AT_LEAST && currentMinutes >= target) {
            streak += 1
        }

        for (offset in 1..maxLookback) {
            val (pStart, pEnd) = periodBounds(cadence, today, offset, zoneId)
            val mins = sumMatchingMinutesInRange(goal, activities, pStart, pEnd, nowMs)
            val passed = when (direction) {
                GoalDirection.AT_LEAST -> mins >= target
                GoalDirection.AT_MOST -> hasAnyLoggedActivityInRange(activities, pStart, pEnd, nowMs) && mins <= target
            }
            if (passed) {
                streak += 1
            } else {
                break
            }
        }
        return streak
    }

    private fun buildRecentHistory(
        goal: AttentionGoalDocument,
        activities: List<AttentionActivityDocument>,
        today: LocalDate,
        nowMs: Long,
        zoneId: ZoneId,
        currentMinutes: Long,
        currentStatus: GoalStatus
    ): List<GoalHistorySlot> {
        val direction = goal.goalDirection
        val cadence = goal.goalCadence
        val target = goal.targetMinutes.coerceAtLeast(1L)
        val slotCount = if (cadence == GoalCadence.DAILY) 7 else 4

        return (slotCount - 1 downTo 0).map { offset ->
            val isCurrent = offset == 0
            val label = when (cadence) {
                GoalCadence.DAILY -> {
                    val day = today.minusDays(offset.toLong())
                    day.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault())
                }
                GoalCadence.WEEKLY -> if (isCurrent) "Now" else "W-$offset"
            }

            if (isCurrent) {
                val metState: Boolean? = when (currentStatus) {
                    GoalStatus.MET -> true
                    GoalStatus.OVER_LIMIT -> false
                    GoalStatus.IN_PROGRESS -> null
                    GoalStatus.ON_TRACK -> if (currentMinutes > 0L) true else null
                }
                GoalHistorySlot(label = label, met = metState, isCurrent = true)
            } else {
                val (pStart, pEnd) = periodBounds(cadence, today, offset, zoneId)
                val hasAny = hasAnyLoggedActivityInRange(activities, pStart, pEnd, nowMs)
                val mins = sumMatchingMinutesInRange(goal, activities, pStart, pEnd, nowMs)
                val metState: Boolean? = when (direction) {
                    GoalDirection.AT_LEAST -> if (!hasAny && mins == 0L) null else (mins >= target)
                    GoalDirection.AT_MOST -> if (!hasAny) null else (mins <= target)
                }
                GoalHistorySlot(label = label, met = metState, isCurrent = false)
            }
        }
    }
}
