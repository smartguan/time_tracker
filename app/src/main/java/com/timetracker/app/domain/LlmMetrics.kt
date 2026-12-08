package com.timetracker.app.domain

import com.timetracker.app.data.local.ActivityMetricDocument
import com.timetracker.app.data.local.BatteryUsageSampleDocument
import com.timetracker.app.data.local.RecommendationMetricDocument
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

data class LlmCallResult(
    val jsonText: String,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val totalTokens: Int = inputTokens + outputTokens,
    val estimatedCostUsd: Double = 0.0,
    val modelName: String = "",
    val processingStartTs: Long = 0L,
    val processingEndTs: Long = 0L
) {
    val processingDurationMs: Long
        get() = (processingEndTs - processingStartTs).coerceAtLeast(0L)
}

/**
 * Estimates LLM API cost in USD using published 2026 Gemini API Standard rates (per 1M tokens):
 * - On-Device Gemini Nano: $0.00 (local inference)
 * - gemini-3.1-flash-lite: $0.25 input / $1.50 output
 * - gemini-3.5-flash-lite: $0.30 input / $2.50 output
 * - gemini-3.8-flash / gemini-3.6-flash: $0.75 input / $3.75 output
 * - gemini-4-hydrogen: $1.50 input / $7.50 output
 * - gemini-2.5-flash-lite: $0.10 input / $0.40 output
 */
object LlmPricing {
    private const val DEFAULT_CLOUD_INPUT_PER_MILLION = 0.25
    private const val DEFAULT_CLOUD_OUTPUT_PER_MILLION = 1.50

    fun estimateCostUsd(mode: AiEngineMode, inputTokens: Int, outputTokens: Int): Double {
        if (mode == AiEngineMode.ON_DEVICE_NANO) return 0.0
        val inCost = (inputTokens.coerceAtLeast(0) / 1_000_000.0) * DEFAULT_CLOUD_INPUT_PER_MILLION
        val outCost = (outputTokens.coerceAtLeast(0) / 1_000_000.0) * DEFAULT_CLOUD_OUTPUT_PER_MILLION
        return inCost + outCost
    }

    fun estimateCostUsdForModel(modelName: String, inputTokens: Int, outputTokens: Int): Double {
        val m = modelName.lowercase(Locale.ROOT)
        if (m.contains("nano")) return 0.0
        val (inPerM, outPerM) = when {
            m.contains("3.1-flash-lite") -> 0.25 to 1.50
            m.contains("3.5-flash-lite") -> 0.30 to 2.50
            m.contains("2.5-flash-lite") -> 0.10 to 0.40
            m.contains("3.8-flash") || m.contains("3.6-flash") -> 0.75 to 3.75
            m.contains("4-hydrogen") -> 1.50 to 7.50
            else -> DEFAULT_CLOUD_INPUT_PER_MILLION to DEFAULT_CLOUD_OUTPUT_PER_MILLION
        }
        val inCost = (inputTokens.coerceAtLeast(0) / 1_000_000.0) * inPerM
        val outCost = (outputTokens.coerceAtLeast(0) / 1_000_000.0) * outPerM
        return inCost + outCost
    }

    fun formatUsd(amount: Double): String = when {
        amount <= 0.0 -> "$0.00"
        amount < 0.0001 -> String.format(Locale.US, "$%.6f", amount)
        amount < 0.01 -> String.format(Locale.US, "$%.4f", amount)
        else -> String.format(Locale.US, "$%.3f", amount)
    }
}

data class AppUsageSummary(
    val avgTokensPerDay: Double = 0.0,
    val avgCostUsdPerDay: Double = 0.0,
    val avgBatteryPctPerDay: Double = 0.0,
    val avgBatteryMahPerDay: Double = 0.0,
    val totalTokens: Long = 0L,
    val totalCostUsd: Double = 0.0,
    val llmActiveDays: Int = 0,
    val batteryActiveDays: Int = 0,
    val avgProcessingMs: Long = 0L,
    val activityMetricsCount: Int = 0,
    val recommendationMetricsCount: Int = 0
)

object AppUsageMetricsCalculator {

    fun summarize(
        activityMetrics: List<ActivityMetricDocument>,
        recommendationMetrics: List<RecommendationMetricDocument>,
        batterySamples: List<BatteryUsageSampleDocument>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): AppUsageSummary {
        val tokensByDay = mutableMapOf<LocalDate, Long>()
        val costByDay = mutableMapOf<LocalDate, Double>()
        val durationsMs = mutableListOf<Long>()

        fun addDayUsage(tsMs: Long, tokens: Int, cost: Double) {
            if (tokens <= 0 && cost <= 0.0) return
            val day = Instant.ofEpochMilli(tsMs.takeIf { it > 0L } ?: System.currentTimeMillis())
                .atZone(zoneId)
                .toLocalDate()
            tokensByDay[day] = (tokensByDay[day] ?: 0L) + tokens.coerceAtLeast(0)
            costByDay[day] = (costByDay[day] ?: 0.0) + cost.coerceAtLeast(0.0)
        }

        activityMetrics.forEach { m ->
            val startTs = m.startProcessingStartTs.takeIf { it > 0L } ?: m.createdAtUtc
            addDayUsage(startTs, m.startLlmTokenCount, m.startEstimatedCostUsd)
            if (m.startProcessingStartTs > 0L && m.startProcessingEndTs >= m.startProcessingStartTs) {
                durationsMs += (m.startProcessingEndTs - m.startProcessingStartTs)
            }

            if (m.endLlmTokenCount > 0 || m.endEstimatedCostUsd > 0.0) {
                val endTs = m.endProcessingStartTs?.takeIf { it > 0L } ?: m.createdAtUtc
                addDayUsage(endTs, m.endLlmTokenCount, m.endEstimatedCostUsd)
            }
            val endStart = m.endProcessingStartTs
            val endEnd = m.endProcessingEndTs
            if (endStart != null && endEnd != null && endStart > 0L && endEnd >= endStart) {
                durationsMs += (endEnd - endStart)
            }
        }

        recommendationMetrics.forEach { r ->
            val ts = r.processingStartTs.takeIf { it > 0L } ?: r.createdAtUtc
            addDayUsage(ts, r.llmTokenCount, r.estimatedCostUsd)
            if (r.processingStartTs > 0L && r.processingEndTs >= r.processingStartTs) {
                durationsMs += (r.processingEndTs - r.processingStartTs)
            }
        }

        val llmDays = tokensByDay.keys.union(costByDay.keys).size
        val totalTokens = tokensByDay.values.sum()
        val totalCost = costByDay.values.sum()

        val batteryPctByDay = mutableMapOf<String, Double>()
        val batteryMahByDay = mutableMapOf<String, Double>()
        batterySamples.forEach { s ->
            val key = s.dateIso.ifBlank {
                Instant.ofEpochMilli(s.startTimestampUtc).atZone(zoneId).toLocalDate().toString()
            }
            batteryPctByDay[key] = (batteryPctByDay[key] ?: 0.0) + s.deltaPercent.coerceAtLeast(0.0)
            batteryMahByDay[key] = (batteryMahByDay[key] ?: 0.0) + s.deltaMah.coerceAtLeast(0.0)
        }
        val batteryDays = batteryPctByDay.size

        return AppUsageSummary(
            avgTokensPerDay = if (llmDays > 0) totalTokens.toDouble() / llmDays else 0.0,
            avgCostUsdPerDay = if (llmDays > 0) totalCost / llmDays else 0.0,
            avgBatteryPctPerDay = if (batteryDays > 0) batteryPctByDay.values.sum() / batteryDays else 0.0,
            avgBatteryMahPerDay = if (batteryDays > 0) batteryMahByDay.values.sum() / batteryDays else 0.0,
            totalTokens = totalTokens,
            totalCostUsd = totalCost,
            llmActiveDays = llmDays,
            batteryActiveDays = batteryDays,
            avgProcessingMs = if (durationsMs.isNotEmpty()) durationsMs.average().toLong() else 0L,
            activityMetricsCount = activityMetrics.size,
            recommendationMetricsCount = recommendationMetrics.size
        )
    }
}
