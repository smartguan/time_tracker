package com.timetracker.app.domain

import com.timetracker.app.logging.NoOpLogger
import com.timetracker.app.logging.TelemetryLogger
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

data class ParsedActivityInput(
    val rawTranscript: String,
    val activityPhrase: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val zoneId: String,
    val localeTag: String,
    val confidenceNote: String
)

sealed class ParseResult {
    data class Success(val parsed: ParsedActivityInput) : ParseResult()
    data class Failure(val reason: String, val rawTranscript: String) : ParseResult()
}

/**
 * Parses natural voice utterances containing an activity name and a start/end time range
 * (or duration) in the user's current ZoneId and Locale.
 *
 * Supported examples:
 * - "Feeding baby from 9:00 AM to 9:30 AM"
 * - "Baby eating 2pm to 2:45pm"
 * - "Cuddling baby to sleep from 14:00 to 14:35"
 * - "From 10:15 to 11:00 deep work coding"
 * - "Morning walk for 35 minutes"
 */
class VoiceInputParser(
    private val logger: TelemetryLogger = NoOpLogger
) {
    private val timeRangeRegex = Regex(
        pattern = """(?i)(?:from\s+|between\s+)?(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?\s*(?:to|until|til|and|-|–)\s*(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)?"""
    )

    private val durationRegex = Regex(
        pattern = """(?i)(?:for\s+)?(?:(\d+)\s*(?:hours?|hrs?|h)\s*)?(?:(\d+)\s*(?:minutes?|mins?|m))"""
    )

    fun parse(
        transcript: String,
        now: ZonedDateTime = ZonedDateTime.now(),
        zoneId: ZoneId = now.zone,
        locale: Locale = Locale.getDefault()
    ): ParseResult {
        val cleaned = transcript.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isBlank()) {
            logger.warn("VoiceParser", "Empty transcript received")
            return ParseResult.Failure("No speech detected. Try saying: \"Feeding baby from 9:00 AM to 9:30 AM\"", transcript)
        }

        val localizedNow = now.withZoneSameInstant(zoneId)

        // 1. Try explicit start -> end time range
        val rangeMatch = timeRangeRegex.find(cleaned)
        if (rangeMatch != null) {
            return runCatching {
                val startHourRaw = rangeMatch.groupValues[1].toInt()
                val startMin = rangeMatch.groupValues[2].toIntOrNull() ?: 0
                val startMeridiem = normalizeMeridiem(rangeMatch.groupValues[3])

                val endHourRaw = rangeMatch.groupValues[4].toInt()
                val endMin = rangeMatch.groupValues[5].toIntOrNull() ?: 0
                val endMeridiem = normalizeMeridiem(rangeMatch.groupValues[6])

                // Infer missing meridiem from the other side if one is specified
                val resolvedEndMeridiem = endMeridiem ?: startMeridiem
                val resolvedStartMeridiem = startMeridiem ?: if (endMeridiem != null && startHourRaw <= endHourRaw && endHourRaw <= 12) {
                    endMeridiem
                } else if (endMeridiem == "PM" && startHourRaw in 1..11 && startHourRaw > endHourRaw) {
                    "AM"
                } else {
                    null
                }

                val startTime = toLocalTime(startHourRaw, startMin, resolvedStartMeridiem)
                val endTime = toLocalTime(endHourRaw, endMin, resolvedEndMeridiem)

                val baseDate = localizedNow.toLocalDate()
                var startZdt = ZonedDateTime.of(baseDate, startTime, zoneId)
                var endZdt = ZonedDateTime.of(baseDate, endTime, zoneId)

                // Handle overnight rollover (e.g., 11:30 PM to 12:15 AM)
                if (!endZdt.isAfter(startZdt)) {
                    endZdt = endZdt.plusDays(1)
                    logger.info(
                        "VoiceParser",
                        "Adjusted end time to next day for overnight span",
                        mapOf("raw" to cleaned, "start" to startZdt.toString(), "end" to endZdt.toString())
                    )
                }

                val activityPhrase = extractActivityPhrase(cleaned, rangeMatch.range)
                if (activityPhrase.isBlank()) {
                    logger.warn("VoiceParser", "Missing activity phrase in time range", mapOf("raw" to cleaned))
                    return ParseResult.Failure("Found the time range, but couldn't detect the activity name.", cleaned)
                }

                val parsed = ParsedActivityInput(
                    rawTranscript = cleaned,
                    activityPhrase = activityPhrase,
                    startEpochMs = startZdt.toInstant().toEpochMilli(),
                    endEpochMs = endZdt.toInstant().toEpochMilli(),
                    zoneId = zoneId.id,
                    localeTag = locale.toLanguageTag(),
                    confidenceNote = "Parsed explicit time range (${zoneId.id})"
                )
                logger.trace(
                    "VoiceParser",
                    "Parsed time range successfully",
                    mapOf("activity" to activityPhrase, "minutes" to ((parsed.endEpochMs - parsed.startEpochMs) / 60_000))
                )
                ParseResult.Success(parsed)
            }.getOrElse { ex ->
                logger.error("VoiceParser", "Failed to parse time range", ex, mapOf("raw" to cleaned))
                ParseResult.Failure("Could not interpret time values in \"$cleaned\".", cleaned)
            }
        }

        // 2. Fallback: duration-based phrase (e.g., "Feeding baby for 30 minutes")
        val durMatch = durationRegex.find(cleaned)
        if (durMatch != null) {
            val hours = durMatch.groupValues[1].toLongOrNull() ?: 0L
            val mins = durMatch.groupValues[2].toLongOrNull() ?: 0L
            val totalMins = hours * 60 + mins
            if (totalMins > 0) {
                val activityPhrase = extractActivityPhrase(cleaned, durMatch.range)
                if (activityPhrase.isNotBlank()) {
                    val endZdt = localizedNow
                    val startZdt = localizedNow.minusMinutes(totalMins)
                    val parsed = ParsedActivityInput(
                        rawTranscript = cleaned,
                        activityPhrase = activityPhrase,
                        startEpochMs = startZdt.toInstant().toEpochMilli(),
                        endEpochMs = endZdt.toInstant().toEpochMilli(),
                        zoneId = zoneId.id,
                        localeTag = locale.toLanguageTag(),
                        confidenceNote = "Parsed duration ($totalMins min ending now)"
                    )
                    logger.trace(
                        "VoiceParser",
                        "Parsed duration utterance",
                        mapOf("activity" to activityPhrase, "minutes" to totalMins)
                    )
                    return ParseResult.Success(parsed)
                }
            }
        }

        logger.warn("VoiceParser", "Unparseable utterance logged for future iteration", mapOf("raw" to cleaned))
        return ParseResult.Failure(
            "Include start & end time (e.g. \"Feeding baby 9:00 AM to 9:30 AM\") or duration (\"Feeding baby for 30 minutes\").",
            cleaned
        )
    }

    private fun normalizeMeridiem(raw: String): String? {
        val clean = raw.replace(".", "").uppercase(Locale.ROOT)
        return when (clean) {
            "AM" -> "AM"
            "PM" -> "PM"
            else -> null
        }
    }

    private fun toLocalTime(hourRaw: Int, minute: Int, meridiem: String?): LocalTime {
        require(minute in 0..59) { "Invalid minute: $minute" }
        val hour24 = when (meridiem) {
            "AM" -> {
                require(hourRaw in 1..12) { "Invalid AM hour: $hourRaw" }
                if (hourRaw == 12) 0 else hourRaw
            }
            "PM" -> {
                require(hourRaw in 1..12) { "Invalid PM hour: $hourRaw" }
                if (hourRaw == 12) 12 else hourRaw + 12
            }
            else -> {
                require(hourRaw in 0..23) { "Invalid 24h hour: $hourRaw" }
                hourRaw
            }
        }
        return LocalTime.of(hour24, minute)
    }

    private fun extractActivityPhrase(fullText: String, matchRange: IntRange): String {
        val before = fullText.substring(0, matchRange.first).trim()
        val after = fullText.substring(matchRange.last + 1).trim()
        val combined = listOf(before, after).filter { it.isNotBlank() }.joinToString(" ")
        return combined
            .replace(Regex("""(?i)^(i\s+was\s+|i\s+did\s+|spent\s+time\s+|tracked\s+|log\s+|record\s+)"""), "")
            .replace(Regex("""(?i)\s+(at|from|between|for)$"""), "")
            .trim(' ', ',', '.', '-', ':')
    }
}
