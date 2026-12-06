package com.timetracker.app.notifications

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.timetracker.app.MainActivity
import com.timetracker.app.R
import com.timetracker.app.TimeTrackerApp
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.formatPeopleLabel
import com.timetracker.app.widget.AttentionWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class ForgottenTimerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val activityId = intent.getStringExtra(ForgottenTimerManager.EXTRA_ACTIVITY_ID) ?: return
        val action = intent.action ?: return
        val app = context.applicationContext as? TimeTrackerApp ?: return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    ForgottenTimerManager.ACTION_REMIND -> handleRemind(context, app, activityId)
                    ForgottenTimerManager.ACTION_DONE_NOW -> completeFromNotification(context, app, activityId, offsetBackMinutes = 0L)
                    ForgottenTimerManager.ACTION_DONE_30M_AGO -> completeFromNotification(context, app, activityId, offsetBackMinutes = 30L)
                    ForgottenTimerManager.ACTION_SNOOZE -> {
                        ForgottenTimerManager.cancelReminder(context, activityId)
                        ForgottenTimerManager.scheduleReminder(context, activityId, delayMinutes = 60L)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun handleRemind(context: Context, app: TimeTrackerApp, activityId: String) {
        val active = app.store.getActiveActivities().firstOrNull { it.id == activityId } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ForgottenTimerManager.ensureChannel(context)
        val personMap = app.store.getPersons().associateBy { it.id }
        val peopleLabel = formatPeopleLabel(active.personIds.mapNotNull { personMap[it]?.name })
        val path = "$peopleLabel → ${active.actionType} → ${active.details}"
        val zone = ZoneId.systemDefault()
        val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
        val startedStr = Instant.ofEpochMilli(active.startTimestampUtc).atZone(zone).format(timeFmt)
        val elapsedMins = ((System.currentTimeMillis() - active.startTimestampUtc) / 60_000L).coerceAtLeast(1L)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context,
            ForgottenTimerManager.notificationIdFor(activityId),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun actionPi(actionName: String, reqOffset: Int): PendingIntent {
            val i = Intent(context, ForgottenTimerReceiver::class.java).apply {
                this.action = actionName
                putExtra(ForgottenTimerManager.EXTRA_ACTIVITY_ID, activityId)
            }
            return PendingIntent.getBroadcast(
                context,
                ForgottenTimerManager.notificationIdFor(activityId) + reqOffset,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val title = "Still doing \"${active.details.ifBlank { active.actionType }}\"?"
        val body = "$path · Started at $startedStr (${TimeWindowAnalytics.formatDuration(elapsedMins)} ago)"

        val notification = NotificationCompat.Builder(context, ForgottenTimerManager.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_mic)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .addAction(0, "Done Now", actionPi(ForgottenTimerManager.ACTION_DONE_NOW, 1))
            .addAction(0, "Ended 30m Ago", actionPi(ForgottenTimerManager.ACTION_DONE_30M_AGO, 2))
            .addAction(0, "Still Going", actionPi(ForgottenTimerManager.ACTION_SNOOZE, 3))
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(ForgottenTimerManager.notificationIdFor(activityId), notification)
    }

    private suspend fun completeFromNotification(
        context: Context,
        app: TimeTrackerApp,
        activityId: String,
        offsetBackMinutes: Long
    ) {
        val target = app.store.getActiveActivities().firstOrNull { it.id == activityId }
        if (target != null) {
            val rawEnd = System.currentTimeMillis() - (offsetBackMinutes * 60_000L)
            val endMs = rawEnd.coerceAtLeast(target.startTimestampUtc + 60_000L)
            val mins = (endMs - target.startTimestampUtc) / 60_000L
            val updatedTrace = runCatching { JSONObject(target.debugTraceJson) }
                .getOrElse { JSONObject() }
                .apply {
                    put("endMethod", if (offsetBackMinutes > 0) "notification_30m_ago" else "notification_done_now")
                    put("endIso", Instant.ofEpochMilli(endMs).atZone(ZoneId.systemDefault()).toString())
                    put("durationMinutes", mins)
                }.toString()
            app.store.upsertActivity(target.copy(endTimestampUtc = endMs, debugTraceJson = updatedTrace))
            app.logger.info("Notification", "Completed activity from forgotten-timer notification", mapOf("activityId" to activityId, "offsetBackMin" to offsetBackMinutes))
        }
        ForgottenTimerManager.cancelReminder(context, activityId)
        LiveActivityNotificationManager.syncNow(context, app)
        AttentionWidgetProvider.requestUpdate(context)
    }
}
