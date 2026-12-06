package com.timetracker.app.notifications

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.timetracker.app.data.local.AttentionActivityDocument
import java.time.Instant
import java.time.ZoneId

/**
 * Schedules and cancels smart "Still doing this?" forgotten-timer reminders using
 * historical per-action median durations or sensible category defaults.
 */
object ForgottenTimerManager {
    const val CHANNEL_ID = "forgotten_timer_channel"
    const val ACTION_REMIND = "com.timetracker.app.action.FORGOTTEN_TIMER_REMIND"
    const val ACTION_DONE_NOW = "com.timetracker.app.action.FORGOTTEN_TIMER_DONE_NOW"
    const val ACTION_DONE_30M_AGO = "com.timetracker.app.action.FORGOTTEN_TIMER_DONE_30M_AGO"
    const val ACTION_SNOOZE = "com.timetracker.app.action.FORGOTTEN_TIMER_SNOOZE"
    const val EXTRA_ACTIVITY_ID = "extra_activity_id"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Activity Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Gentle reminders when an in-progress activity runs longer than usual."
            }
            nm.createNotificationChannel(channel)
        }
    }

    /**
     * Pure, unit-testable threshold calculation:
     * - Nighttime sleep (>= 21:00 or < 05:00) defaults to 10h (600m) so it won't wake the user.
     * - If >= 2 completed historical sessions exist for the same actionType, uses 2x median clamped to 30..180m.
     * - Otherwise falls back to category-appropriate defaults (30m short routines, 90m meals/errands, 120m general, 180m nap).
     */
    fun computeThresholdMinutes(
        actionType: String,
        details: String,
        startTimestampUtc: Long,
        historicalCompleted: List<AttentionActivityDocument>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        val blob = "$actionType $details".lowercase()
        val startHour = Instant.ofEpochMilli(startTimestampUtc).atZone(zoneId).hour

        val isSleep = blob.contains("sleep") || blob.contains("nap") || blob.contains("bedtime")
        if (isSleep) {
            return if (startHour >= 21 || startHour < 5) 600L else 180L
        }

        val pastDurations = historicalCompleted
            .filter { !it.isActive && it.actionType.equals(actionType, ignoreCase = true) && it.durationMinutes > 0L }
            .map { it.durationMinutes }
            .sorted()

        if (pastDurations.size >= 2) {
            val median = pastDurations[pastDurations.size / 2]
            return (median * 2L).coerceIn(30L, 180L)
        }

        return when {
            listOf("brush", "shower", "bath", "toilet", "restroom", "diaper", "chang", "wash").any { blob.contains(it) } -> 30L
            listOf("eat", "feed", "milk", "driv", "commut", "cook", "shop", "grocer", "deliver", "pick").any { blob.contains(it) } -> 90L
            else -> 120L
        }
    }

    fun scheduleReminder(
        context: Context,
        activityId: String,
        delayMinutes: Long
    ) {
        ensureChannel(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAtMs = System.currentTimeMillis() + (delayMinutes.coerceAtLeast(1L) * 60_000L)
        val pendingIntent = buildRemindPendingIntent(context, activityId)
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
    }

    fun cancelReminder(context: Context, activityId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        alarmManager?.cancel(buildRemindPendingIntent(context, activityId))
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(notificationIdFor(activityId))
    }

    fun notificationIdFor(activityId: String): Int = (activityId.hashCode() and 0x7FFFFFFF).coerceAtLeast(1000)

    private fun buildRemindPendingIntent(context: Context, activityId: String): PendingIntent {
        val intent = Intent(context, ForgottenTimerReceiver::class.java).apply {
            action = ACTION_REMIND
            putExtra(EXTRA_ACTIVITY_ID, activityId)
        }
        return PendingIntent.getBroadcast(
            context,
            notificationIdFor(activityId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
