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
    data class StartActivity(
        val rawTranscript: String,
        val activityPhrase: String,
        val startEpochMs: Long,
        val zoneId: String,
        val localeTag: String,
        val confidenceNote: String
    ) : ParseResult()

    data class EndActivity(
        val rawTranscript: String,
        val activityPhrase: String?, // null means end the current active activity
        val endEpochMs: Long,
        val zoneId: String,
        val localeTag: String,
        val confidenceNote: String
    ) : ParseResult()

    data class Success(val parsed: ParsedActivityInput) : ParseResult()
    data class Failure(val reason: String, val rawTranscript: String) : ParseResult()
}

/**
 * Parses natural voice utterances in the user's current ZoneId and Locale:
 * 1. Separate START commands (default flow):
 *    - "Feeding baby" / "Start feeding baby" / "Started feeding baby at 2:15 PM"
 * 2. Separate END commands:
 *    - "Done" / "Stop" / "End" / "Finished feeding baby" / "End feeding baby at 2:45 PM"
 * 3. Retrospective full ranges / durations (still supported):
 *    - "Feeding baby from 9:00 AM to 9:30 AM"
 *    - "Morning walk for 35 minutes"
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

    private val singleTimeRegex = Regex(
        pattern = """(?i)(?:at\s+|since\s+)?(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)|(?i)(?:at\s+|since\s+)(\d{1,2}):(\d{2})"""
    )

    private val endIntentRegex = Regex(
        pattern = """(?i)^(end|ended|ending|stop|stopped|stopping|finish|finished|finishing|done|complete|completed)(?:\s+(?:with|the))?(?:\s+(.*))?$"""
    )

    private val startPrefixRegex = Regex(
        pattern = """(?i)^(start|started|starting|begin|began|beginning|i'm|i\s+am|going\s+to|about\s+to)\s+"""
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
            return ParseResult.Failure("No speech detected. Say \"Start feeding baby\" or \"Done\".", transcript)
        }

        val localizedNow = now.withZoneSameInstant(zoneId)
        val nowMs = localizedNow.toInstant().toEpochMilli()
        val localeTag = locale.toLanguageTag()

        // 1. Explicit start -> end range (retrospective logging)
        val rangeMatch = timeRangeRegex.find(cleaned)
        if (rangeMatch != null) {
            return parseRangeMatch(cleaned, rangeMatch, localizedNow, zoneId, localeTag)
        }

        // 2. Duration-based retrospective utterance (e.g., "Morning walk for 35 minutes")
        val durMatch = durationRegex.find(cleaned)
        if (durMatch != null) {
            val hours = durMatch.groupValues[1].toLongOrNull() ?: 0L
            val mins = durMatch.groupValues[2].toLongOrNull() ?: 0L
            val totalMins = hours * 60 + mins
            if (totalMins > 0) {
                val activityPhrase = extractActivityPhrase(cleaned, durMatch.range)
                if (activityPhrase.isNotBlank()) {
                    val startMs = localizedNow.minusMinutes(totalMins).toInstant().toEpochMilli()
                    return ParseResult.Success(
                        ParsedActivityInput(
                            rawTranscript = cleaned,
                            activityPhrase = activityPhrase,
                            startEpochMs = startMs,
                            endEpochMs = nowMs,
                            zoneId = zoneId.id,
                            localeTag = localeTag,
                            confidenceNote = "Parsed duration ($totalMins min ending now)"
                        )
                    )
                }
            }
        }

        // 3. Separate END command (e.g., "Done", "End feeding baby", "Finished at 2:45 PM")
        val endMatch = endIntentRegex.find(cleaned)
        if (endMatch != null) {
            val remainder = endMatch.groupValues[2].trim()
            val (explicitTimeMs, cleanedPhrase) = extractOptionalSingleTime(remainder, localizedNow, zoneId)
            val endMs = explicitTimeMs ?: nowMs
            val phraseOrNull = cleanedPhrase.ifBlank { null }
            val note = if (explicitTimeMs != null) "End time parsed (${zoneId.id})" else "Ending now (${zoneId.id})"
            logger.trace("VoiceParser", "Parsed END command", mapOf("activity" to (phraseOrNull ?: "active"), "explicitTime" to (explicitTimeMs != null)))
            return ParseResult.EndActivity(
                rawTranscript = cleaned,
                activityPhrase = phraseOrNull,
                endEpochMs = endMs,
                zoneId = zoneId.id,
                localeTag = localeTag,
                confidenceNote = note
            )
        }

        // 4. Separate START command (default for any spoken activity name, with optional "at 2:15 PM")
        val withoutStartPrefix = cleaned.replace(startPrefixRegex, "").trim()
        val (explicitStartMs, activityPhrase) = extractOptionalSingleTime(withoutStartPrefix, localizedNow, zoneId)
        val finalPhrase = activityPhrase
            .replace(Regex("""(?i)^(i\s+was\s+|i\s+did\s+|log\s+|record\s+)"""), "")
            .trim(' ', ',', '.', '-', ':')

        if (finalPhrase.isBlank()) {
            logger.warn("VoiceParser", "Could not detect activity phrase for START", mapOf("raw" to cleaned))
            return ParseResult.Failure("Couldn't detect the activity name. Try \"Start feeding baby\".", cleaned)
        }

        val startMs = explicitStartMs ?: nowMs
        val note = if (explicitStartMs != null) "Start time parsed (${zoneId.id})" else "Starting now (${zoneId.id})"
        logger.trace("VoiceParser", "Parsed START command", mapOf("activity" to finalPhrase, "explicitTime" to (explicitStartMs != null)))
        return ParseResult.StartActivity(
            rawTranscript = cleaned,
            activityPhrase = finalPhrase,
            startEpochMs = startMs,
            zoneId = zoneId.id,
            localeTag = localeTag,
            confidenceNote = note
        )
    }

    private fun parseRangeMatch(
        cleaned: String,
        rangeMatch: MatchResult,
        localizedNow: ZonedDateTime,
        zoneId: ZoneId,
        localeTag: String
    ): ParseResult {
        return runCatching {
            val startHourRaw = rangeMatch.groupValues[1].toInt()
            val startMin = rangeMatch.groupValues[2].toIntOrNull() ?: 0
            val startMeridiem = normalizeMeridiem(rangeMatch.groupValues[3])

            val endHourRaw = rangeMatch.groupValues[4].toInt()
            val endMin = rangeMatch.groupValues[5].toIntOrNull() ?: 0
            val endMeridiem = normalizeMeridiem(rangeMatch.groupValues[6])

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

            if (!endZdt.isAfter(startZdt)) {
                endZdt = endZdt.plusDays(1)
                logger.info("VoiceParser", "Adjusted end time to next day for overnight span", mapOf("raw" to cleaned))
            }

            val activityPhrase = extractActivityPhrase(cleaned, rangeMatch.range)
            if (activityPhrase.isBlank()) {
                logger.warn("VoiceParser", "Missing activity phrase in time range", mapOf("raw" to cleaned))
                return ParseResult.Failure("Found the time range, but couldn't detect the activity name.", cleaned)
            }

            ParseResult.Success(
                ParsedActivityInput(
                    rawTranscript = cleaned,
                    activityPhrase = activityPhrase,
                    startEpochMs = startZdt.toInstant().toEpochMilli(),
                    endEpochMs = endZdt.toInstant().toEpochMilli(),
                    zoneId = zoneId.id,
                    localeTag = localeTag,
                    confidenceNote = "Parsed explicit time range (${zoneId.id})"
                )
            )
        }.getOrElse { ex ->
            logger.error("VoiceParser", "Failed to parse time range", ex, mapOf("raw" to cleaned))
            ParseResult.Failure("Could not interpret time values in \"$cleaned\".", cleaned)
        }
    }

    private fun extractOptionalSingleTime(
        text: String,
        localizedNow: ZonedDateTime,
        zoneId: ZoneId
    ): Pair<Long?, String> {
        val match = singleTimeRegex.find(text) ?: return null to text
        val parsedTimeMs = runCatching {
            val localTime = if (match.groupValues[1].isNotBlank()) {
                val h = match.groupValues[1].toInt()
                val m = match.groupValues[2].toIntOrNull() ?: 0
                val meridiem = normalizeMeridiem(match.groupValues[3])
                toLocalTime(h, m, meridiem)
            } else {
                val h = match.groupValues[4].toInt()
                val m = match.groupValues[5].toInt()
                toLocalTime(h, m, null)
            }
            ZonedDateTime.of(localizedNow.toLocalDate(), localTime, zoneId).toInstant().toEpochMilli()
        }.onFailure { ex ->
            logger.warn("VoiceParser", "Ignored invalid single time token", mapOf("raw" to text, "error" to ex.message))
        }.getOrNull()

        val stripped = extractActivityPhrase(text, match.range)
        return parsedTimeMs to stripped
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
            .replace(Regex("""(?i)\s+(at|from|between|for|since)$"""), "")
            .trim(' ', ',', '.', '-', ':')
    }
}
