package com.timetracker.app.domain

import com.timetracker.app.data.local.ActivityNodeEntity
import com.timetracker.app.data.local.TimeEntryEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek
import java.util.Locale

enum class TimeWindowPreset(val label: String) {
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

data class BarBucket(
    val label: String,
    val totalMinutes: Long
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
    val name: String, // Level 1: People
    val colorHex: Long,
    val totalMinutes: Long,
    val percentage: Float,
    val actions: List<TreeActionSummary>
)

data class WindowAnalytics(
    val totalMinutes: Long,
    val windowTotalMinutes: Long,
    val untrackedMinutes: Long,
    val sessionCount: Int,
    val avgSessionMinutes: Long,
    val topCategoryName: String,
    val categorySlices: List<CategorySlice>,
    val barBuckets: List<BarBucket>,
    val timelineBlocks: List<TimelineBlock>,
    val treeBranches: List<TreeBranchSummary>
)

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

    fun analyze(
        entries: List<TimeEntryEntity>,
        nodes: List<ActivityNodeEntity>,
        preset: TimeWindowPreset,
        zoneId: ZoneId,
        windowTotalMinutes: Long = defaultWindowMinutes(preset)
    ): WindowAnalytics {
        val nodeById = nodes.associateBy { it.id }

        // Resolve (Level 1 People, Level 2 Action, Level 3 Detail) for any node depth
        fun resolveHierarchy(node: ActivityNodeEntity?): Triple<ActivityNodeEntity, ActivityNodeEntity, ActivityNodeEntity>? {
            val leaf = node ?: return null
            val chain = mutableListOf(leaf)
            var current = leaf
            var guard = 0
            while (current.parentId != null && guard < 6) {
                val parent = nodeById[current.parentId] ?: break
                chain.add(0, parent)
                current = parent
                guard++
            }
            return when (chain.size) {
                1 -> Triple(chain[0], chain[0], chain[0])
                2 -> Triple(chain[0], chain[1], chain[1])
                else -> Triple(chain[0], chain[1], chain.last())
            }
        }

        val totalMinutes = entries.sumOf { it.durationMinutes }
        val effectiveWindowMins = windowTotalMinutes.coerceAtLeast(totalMinutes).coerceAtLeast(1L)
        val untrackedMins = (effectiveWindowMins - totalMinutes).coerceAtLeast(0L)
        val sessionCount = entries.size
        val avgSession = if (sessionCount > 0) totalMinutes / sessionCount else 0L

        // Group by Level 1 (People) -> Level 2 (Action) -> Level 3 (Detail)
        val resolvedEntries = entries.mapNotNull { entry ->
            val triple = resolveHierarchy(nodeById[entry.nodeId]) ?: return@mapNotNull null
            entry to triple
        }

        val treeBranches = resolvedEntries.groupBy { it.second.first.id }.mapNotNull { (peopleId, peopleItems) ->
            val peopleNode = nodeById[peopleId] ?: return@mapNotNull null
            val peopleMinutes = peopleItems.sumOf { it.first.durationMinutes }
            val pctOfWindow = peopleMinutes.toFloat() / effectiveWindowMins.toFloat()

            val actionSummaries = peopleItems.groupBy { it.second.second.id }.mapNotNull { (actionId, actionItems) ->
                val actionNode = nodeById[actionId] ?: return@mapNotNull null
                val actionMinutes = actionItems.sumOf { it.first.durationMinutes }

                val detailSummaries = actionItems.groupBy { it.second.third.id }.mapNotNull { (detailId, detailItems) ->
                    val detailNode = nodeById[detailId] ?: return@mapNotNull null
                    TreeLeafSummary(
                        nodeId = detailNode.id,
                        canonicalName = detailNode.canonicalName,
                        aliases = detailNode.aliases.split(",").map { it.trim() }.filter { it.isNotBlank() },
                        totalMinutes = detailItems.sumOf { it.first.durationMinutes },
                        sessionCount = detailItems.size
                    )
                }.sortedByDescending { it.totalMinutes }

                TreeActionSummary(
                    actionNodeId = actionNode.id,
                    actionName = actionNode.canonicalName,
                    totalMinutes = actionMinutes,
                    details = detailSummaries
                )
            }.sortedByDescending { it.totalMinutes }

            TreeBranchSummary(
                rootNodeId = peopleNode.id,
                name = peopleNode.canonicalName,
                colorHex = peopleNode.colorHex,
                totalMinutes = peopleMinutes,
                percentage = pctOfWindow,
                actions = actionSummaries
            )
        }.sortedByDescending { it.totalMinutes }

        val trackedSlices = treeBranches.map {
            CategorySlice(
                rootNodeId = it.rootNodeId,
                name = it.name,
                colorHex = it.colorHex,
                totalMinutes = it.totalMinutes,
                percentage = it.percentage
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

        val barBuckets = buildBarBuckets(entries, preset, zoneId)
        val timelineBlocks = if (preset == TimeWindowPreset.DAILY) {
            entries.mapNotNull { entry ->
                val leaf = nodeById[entry.nodeId] ?: return@mapNotNull null
                val endMs = entry.endEpochMs ?: System.currentTimeMillis()
                val startZdt = Instant.ofEpochMilli(entry.startEpochMs).atZone(zoneId)
                val endZdt = Instant.ofEpochMilli(endMs).atZone(zoneId)
                val startFrac = startZdt.hour + startZdt.minute / 60f
                val endFrac = (endZdt.hour + endZdt.minute / 60f).coerceAtLeast(startFrac + 0.15f).coerceAtMost(24f)
                TimelineBlock(
                    entryId = entry.id,
                    label = leaf.canonicalName,
                    colorHex = leaf.colorHex,
                    startHourFraction = startFrac,
                    endHourFraction = endFrac
                )
            }.sortedBy { it.startHourFraction }
        } else {
            emptyList()
        }

        return WindowAnalytics(
            totalMinutes = totalMinutes,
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
        TimeWindowPreset.DAILY -> 24L * 60L
        TimeWindowPreset.WEEKLY -> 7L * 24L * 60L
        TimeWindowPreset.MONTHLY -> 30L * 24L * 60L
        TimeWindowPreset.YEARLY -> 365L * 24L * 60L
        TimeWindowPreset.CUSTOM -> 24L * 60L
    }

    private fun buildBarBuckets(
        entries: List<TimeEntryEntity>,
        preset: TimeWindowPreset,
        zoneId: ZoneId
    ): List<BarBucket> {
        if (entries.isEmpty()) return emptyList()
        return when (preset) {
            TimeWindowPreset.DAILY -> {
                val buckets = mapOf(
                    "Morning\n(5-12)" to (5..11),
                    "Afternoon\n(12-17)" to (12..16),
                    "Evening\n(17-22)" to (17..21),
                    "Night\n(22-5)" to listOf(22, 23, 0, 1, 2, 3, 4)
                )
                buckets.map { (label, hours) ->
                    val mins = entries.filter {
                        val h = Instant.ofEpochMilli(it.startEpochMs).atZone(zoneId).hour
                        h in hours
                    }.sumOf { it.durationMinutes }
                    BarBucket(label, mins)
                }
            }
            TimeWindowPreset.WEEKLY -> {
                val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
                days.mapIndexed { idx, label ->
                    val dow = DayOfWeek.of(idx + 1)
                    val mins = entries.filter {
                        Instant.ofEpochMilli(it.startEpochMs).atZone(zoneId).dayOfWeek == dow
                    }.sumOf { it.durationMinutes }
                    BarBucket(label, mins)
                }
            }
            TimeWindowPreset.MONTHLY -> {
                (1..4).map { weekIdx ->
                    val minDay = (weekIdx - 1) * 7 + 1
                    val maxDay = if (weekIdx == 4) 31 else weekIdx * 7
                    val mins = entries.filter {
                        val dom = Instant.ofEpochMilli(it.startEpochMs).atZone(zoneId).dayOfMonth
                        dom in minDay..maxDay
                    }.sumOf { it.durationMinutes }
                    BarBucket("Wk $weekIdx", mins)
                }
            }
            TimeWindowPreset.YEARLY -> {
                val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
                months.mapIndexed { idx, label ->
                    val mins = entries.filter {
                        Instant.ofEpochMilli(it.startEpochMs).atZone(zoneId).monthValue == idx + 1
                    }.sumOf { it.durationMinutes }
                    BarBucket(label, mins)
                }
            }
            TimeWindowPreset.CUSTOM -> {
                val fmt = DateTimeFormatter.ofPattern("MM/dd", Locale.getDefault())
                entries.groupBy {
                    Instant.ofEpochMilli(it.startEpochMs).atZone(zoneId).toLocalDate()
                }.toSortedMap().map { (date, list) ->
                    BarBucket(date.format(fmt), list.sumOf { it.durationMinutes })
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
