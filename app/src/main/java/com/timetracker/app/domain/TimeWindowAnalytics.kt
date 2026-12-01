package com.timetracker.app.domain

import com.timetracker.app.data.local.AttentionActivityDocument
import com.timetracker.app.data.local.PersonDocument
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class TimeWindowPreset(val label: String) {
    TODAY("Today"),
    DAILY("Daily"),
    WEEKLY("Weekly"),
    MONTHLY("Monthly"),
    YEARLY("Yearly"),
    CUSTOM("Custom")
}

data class CategorySlice(
    val rootNodeId: Long,
    val name: String,
    val colorHex: Long,
    val totalMinutes: Long,
    val percentage: Float
)

data class BarSegment(
    val personName: String,
    val colorHex: Long,
    val minutes: Long
)

data class BarBucket(
    val label: String,
    val totalMinutes: Long,
    val segments: List<BarSegment> = emptyList()
)

data class TimelineBlock(
    val entryId: Long,
    val label: String,
    val colorHex: Long,
    val startHourFraction: Float, // 0f..24f
    val endHourFraction: Float    // 0f..24f
)

data class TreeLeafSummary(
    val nodeId: Long,
    val canonicalName: String,
    val aliases: List<String>,
    val totalMinutes: Long,
    val sessionCount: Int
)

data class TreeActionSummary(
    val actionNodeId: Long,
    val actionName: String,
    val totalMinutes: Long,
    val details: List<TreeLeafSummary>
)

data class TreeBranchSummary(
    val rootNodeId: Long,
    val name: String, // Level 1: Person (UX projection)
    val colorHex: Long,
    val totalMinutes: Long,
    val percentage: Float,
    val actions: List<TreeActionSummary>
)

data class WindowAnalytics(
    val totalMinutes: Long,          // Merged wall-clock tracked minutes (no overlap double-counting)
    val totalAttentionMinutes: Long, // Total scaled attention minutes delivered across all people
    val windowTotalMinutes: Long,
    val untrackedMinutes: Long,
    val sessionCount: Int,
    val avgSessionMinutes: Long,
    val topCategoryName: String,
    val categorySlices: List<CategorySlice>,
    val barBuckets: List<BarBucket>,
    val timelineBlocks: List<TimelineBlock>,
    val treeBranches: List<TreeBranchSummary>
) {
    val attentionMultiplier: Float
        get() = if (totalMinutes > 0L) totalAttentionMinutes.toFloat() / totalMinutes.toFloat() else 1f
}

object TimeWindowAnalytics {

    const val UNTRACKED_NODE_ID = -1L
    const val UNTRACKED_COLOR_HEX = 0xFFCBD5E1L

    fun computeRange(
        preset: TimeWindowPreset,
        anchorDate: LocalDate,
        customStart: LocalDate,
        customEnd: LocalDate,
        zoneId: ZoneId
    ): Pair<Long, Long> {
        val (startDate, endExclusive) = when (preset) {
            TimeWindowPreset.TODAY -> {
                val today = LocalDate.now(zoneId)
                today to today.plusDays(1)
            }
            TimeWindowPreset.DAILY -> anchorDate to anchorDate.plusDays(1)
            TimeWindowPreset.WEEKLY -> {
                val monday = anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                monday to monday.plusDays(7)
            }
            TimeWindowPreset.MONTHLY -> {
                val first = anchorDate.withDayOfMonth(1)
                first to first.plusMonths(1)
            }
            TimeWindowPreset.YEARLY -> {
                val jan1 = anchorDate.withDayOfYear(1)
                jan1 to jan1.plusYears(1)
            }
            TimeWindowPreset.CUSTOM -> {
                val s = if (customStart <= customEnd) customStart else customEnd
                val e = if (customEnd >= customStart) customEnd else customStart
                s to e.plusDays(1)
            }
        }
        return startDate.atStartOfDay(zoneId).toInstant().toEpochMilli() to
            endExclusive.atStartOfDay(zoneId).toInstant().toEpochMilli()
    }

    /**
     * Merges overlapping [startTimestampUtc, endTimestampUtc] intervals so wall-clock tracked time
     * never double-counts concurrent multitasking sessions.
     */
    internal fun computeMergedWallClockMinutes(activities: List<AttentionActivityDocument>): Long {
        if (activities.isEmpty()) return 0L
        val intervals = activities
            .map { act ->
                val end = (act.endTimestampUtc ?: System.currentTimeMillis()).coerceAtLeast(act.startTimestampUtc)
                act.startTimestampUtc to end
            }
            .sortedBy { it.first }

        var totalMs = 0L
        var curStart = intervals[0].first
        var curEnd = intervals[0].second
        for (i in 1 until intervals.size) {
            val (s, e) = intervals[i]
            if (s <= curEnd) {
                if (e > curEnd) curEnd = e
            } else {
                totalMs += (curEnd - curStart)
                curStart = s
                curEnd = e
            }
        }
        totalMs += (curEnd - curStart)
        return (totalMs / 60_000L).coerceAtLeast(0L)
    }

    /**
     * Pure UX projection: groups flat AttentionActivityDocuments into the 3-level
     * Attention Tree (Person -> Action -> Details). Every participating person receives
     * the full duration of the activity (scaled attention delivered), while wall-clock
     * tracked time is computed from merged non-overlapping intervals.
     */
    fun analyze(
        activities: List<AttentionActivityDocument>,
        persons: List<PersonDocument>,
        preset: TimeWindowPreset,
        zoneId: ZoneId,
        windowTotalMinutes: Long = defaultWindowMinutes(preset)
    ): WindowAnalytics {
        val personById = persons.associateBy { it.id }

        val totalMinutes = computeMergedWallClockMinutes(activities)
        val effectiveWindowMins = windowTotalMinutes.coerceAtLeast(totalMinutes).coerceAtLeast(1L)
        val untrackedMins = (effectiveWindowMins - totalMinutes).coerceAtLeast(0L)
        val sessionCount = activities.size
        val rawSumMinutes = activities.sumOf { it.durationMinutes }
        val avgSession = if (sessionCount > 0) rawSumMinutes / sessionCount else 0L

        data class AttributedItem(
            val personId: String,
            val personName: String,
            val colorHex: Long,
            val actionType: String,
            val details: String,
            val attributedMinutes: Long
        )

        val attributedItems = activities.flatMap { act ->
            val resolvedPersons = act.personIds.mapNotNull { personById[it] }
                .ifEmpty { listOf(PersonDocument(id = "self", name = "Self", relationshipToUser = "Self")) }
            resolvedPersons.map { person ->
                AttributedItem(
                    personId = person.id,
                    personName = person.name,
                    colorHex = person.colorHex,
                    actionType = act.actionType,
                    details = act.details,
                    attributedMinutes = act.durationMinutes
                )
            }
        }

        val treeBranches = attributedItems.groupBy { it.personId }.map { (personId, personItems) ->
            val firstPerson = personItems.first()
            val personMinutes = personItems.sumOf { it.attributedMinutes }
            val pctOfWindow = personMinutes.toFloat() / effectiveWindowMins.toFloat()

            val actionSummaries = personItems.groupBy { it.actionType.lowercase(Locale.ROOT) }.map { (_, actionItems) ->
                val displayAction = actionItems.first().actionType
                val actionMinutes = actionItems.sumOf { it.attributedMinutes }

                val detailSummaries = actionItems.groupBy { it.details.lowercase(Locale.ROOT) }.map { (_, detailItems) ->
                    val displayDetail = detailItems.first().details
                    TreeLeafSummary(
                        nodeId = ("$personId|$displayAction|$displayDetail").hashCode().toLong(),
                        canonicalName = displayDetail,
                        aliases = emptyList(),
                        totalMinutes = detailItems.sumOf { it.attributedMinutes },
                        sessionCount = detailItems.size
                    )
                }.sortedByDescending { it.totalMinutes }

                TreeActionSummary(
                    actionNodeId = ("$personId|$displayAction").hashCode().toLong(),
                    actionName = displayAction,
                    totalMinutes = actionMinutes,
                    details = detailSummaries
                )
            }.sortedByDescending { it.totalMinutes }

            TreeBranchSummary(
                rootNodeId = personId.hashCode().toLong(),
                name = firstPerson.personName,
                colorHex = firstPerson.colorHex,
                totalMinutes = personMinutes,
                percentage = pctOfWindow,
                actions = actionSummaries
            )
        }.sortedByDescending { it.totalMinutes }

        val totalAttentionMinutes = treeBranches.sumOf { it.totalMinutes }
        val trackedWindowShare = totalMinutes.toFloat() / effectiveWindowMins.toFloat()

        val trackedSlices = treeBranches.map { branch ->
            val shareOfTracked = if (totalAttentionMinutes > 0L) {
                branch.totalMinutes.toFloat() / totalAttentionMinutes.toFloat()
            } else {
                0f
            }
            CategorySlice(
                rootNodeId = branch.rootNodeId,
                name = branch.name,
                colorHex = branch.colorHex,
                totalMinutes = branch.totalMinutes,
                percentage = shareOfTracked * trackedWindowShare
            )
        }

        val slices = if (untrackedMins > 0L) {
            trackedSlices + CategorySlice(
                rootNodeId = UNTRACKED_NODE_ID,
                name = "Untracked",
                colorHex = UNTRACKED_COLOR_HEX,
                totalMinutes = untrackedMins,
                percentage = untrackedMins.toFloat() / effectiveWindowMins.toFloat()
            )
        } else {
            trackedSlices
        }

        val barBuckets = buildBarBuckets(activities, personById, preset, zoneId)
        val timelineBlocks = if (preset == TimeWindowPreset.DAILY) {
            activities.map { act ->
                val primaryColor = act.personIds.firstOrNull()?.let { personById[it]?.colorHex } ?: 0xFF3B82F6L
                val endMs = act.endTimestampUtc ?: System.currentTimeMillis()
                val startZdt = Instant.ofEpochMilli(act.startTimestampUtc).atZone(zoneId)
                val endZdt = Instant.ofEpochMilli(endMs).atZone(zoneId)
                val startFrac = startZdt.hour + startZdt.minute / 60f
                val endFrac = (endZdt.hour + endZdt.minute / 60f).coerceAtLeast(startFrac + 0.15f).coerceAtMost(24f)
                TimelineBlock(
                    entryId = act.id.hashCode().toLong(),
                    label = act.details.ifBlank { act.actionType },
                    colorHex = primaryColor,
                    startHourFraction = startFrac,
                    endHourFraction = endFrac
                )
            }.sortedBy { it.startHourFraction }
        } else {
            emptyList()
        }

        return WindowAnalytics(
            totalMinutes = totalMinutes,
            totalAttentionMinutes = totalAttentionMinutes,
            windowTotalMinutes = effectiveWindowMins,
            untrackedMinutes = untrackedMins,
            sessionCount = sessionCount,
            avgSessionMinutes = avgSession,
            topCategoryName = treeBranches.firstOrNull()?.name ?: "None",
            categorySlices = slices,
            barBuckets = barBuckets,
            timelineBlocks = timelineBlocks,
            treeBranches = treeBranches
        )
    }

    private fun defaultWindowMinutes(preset: TimeWindowPreset): Long = when (preset) {
        TimeWindowPreset.TODAY, TimeWindowPreset.DAILY -> 24L * 60L
        TimeWindowPreset.WEEKLY -> 7L * 24L * 60L
        TimeWindowPreset.MONTHLY -> 30L * 24L * 60L
        TimeWindowPreset.YEARLY -> 365L * 24L * 60L
        TimeWindowPreset.CUSTOM -> 24L * 60L
    }

    private fun buildBarBuckets(
        activities: List<AttentionActivityDocument>,
        personById: Map<String, PersonDocument>,
        preset: TimeWindowPreset,
        zoneId: ZoneId
    ): List<BarBucket> {
        if (activities.isEmpty()) return emptyList()

        fun makeBucket(label: String, bucketActs: List<AttentionActivityDocument>): BarBucket {
            val segments = bucketActs
                .flatMap { act ->
                    val participants = act.personIds.mapNotNull { personById[it] }
                        .ifEmpty { listOf(PersonDocument(id = "self", name = "Self", relationshipToUser = "Self")) }
                    participants.map { p -> p to act.durationMinutes }
                }
                .groupBy { it.first.id }
                .map { (_, items) ->
                    val person = items.first().first
                    BarSegment(
                        personName = person.name,
                        colorHex = person.colorHex,
                        minutes = items.sumOf { it.second }
                    )
                }
                .filter { it.minutes > 0L }
                .sortedByDescending { it.minutes }
            val attentionTotal = segments.sumOf { it.minutes }
            return BarBucket(label = label, totalMinutes = attentionTotal, segments = segments)
        }

        return when (preset) {
            TimeWindowPreset.TODAY, TimeWindowPreset.DAILY -> {
                val buckets = mapOf(
                    "Morning\n(5-12)" to (5..11),
                    "Afternoon\n(12-17)" to (12..16),
                    "Evening\n(17-22)" to (17..21),
                    "Night\n(22-5)" to listOf(22, 23, 0, 1, 2, 3, 4)
                )
                buckets.map { (label, hours) ->
                    val filtered = activities.filter {
                        val h = Instant.ofEpochMilli(it.startTimestampUtc).atZone(zoneId).hour
                        h in hours
                    }
                    makeBucket(label, filtered)
                }
            }
            TimeWindowPreset.WEEKLY -> {
                val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
                days.mapIndexed { idx, label ->
                    val dow = DayOfWeek.of(idx + 1)
                    val filtered = activities.filter {
                        Instant.ofEpochMilli(it.startTimestampUtc).atZone(zoneId).dayOfWeek == dow
                    }
                    makeBucket(label, filtered)
                }
            }
            TimeWindowPreset.MONTHLY -> {
                (1..4).map { weekIdx ->
                    val minDay = (weekIdx - 1) * 7 + 1
                    val maxDay = if (weekIdx == 4) 31 else weekIdx * 7
                    val filtered = activities.filter {
                        val dom = Instant.ofEpochMilli(it.startTimestampUtc).atZone(zoneId).dayOfMonth
                        dom in minDay..maxDay
                    }
                    makeBucket("Wk $weekIdx", filtered)
                }
            }
            TimeWindowPreset.YEARLY -> {
                val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
                months.mapIndexed { idx, label ->
                    val filtered = activities.filter {
                        Instant.ofEpochMilli(it.startTimestampUtc).atZone(zoneId).monthValue == idx + 1
                    }
                    makeBucket(label, filtered)
                }
            }
            TimeWindowPreset.CUSTOM -> {
                val fmt = DateTimeFormatter.ofPattern("MM/dd", Locale.getDefault())
                activities.groupBy {
                    Instant.ofEpochMilli(it.startTimestampUtc).atZone(zoneId).toLocalDate()
                }.toSortedMap().map { (date, list) ->
                    makeBucket(date.format(fmt), list)
                }.take(10)
            }
        }
    }

    fun formatDuration(minutes: Long): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }
}
