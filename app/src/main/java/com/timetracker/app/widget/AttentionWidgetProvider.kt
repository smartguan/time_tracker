package com.timetracker.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.timetracker.app.MainActivity
import com.timetracker.app.R
import com.timetracker.app.TimeTrackerApp
import com.timetracker.app.domain.TimeWindowAnalytics
import com.timetracker.app.domain.TimeWindowPreset
import com.timetracker.app.domain.formatPeopleLabel
import com.timetracker.app.notifications.ForgottenTimerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class AttentionWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAllWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_COMPLETE_ACTIVE) {
            val activityId = intent.getStringExtra(EXTRA_ACTIVITY_ID) ?: return
            val app = context.applicationContext as? TimeTrackerApp ?: return
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val target = app.store.getActiveActivities().firstOrNull { it.id == activityId }
                    if (target != null) {
                        val endMs = System.currentTimeMillis().coerceAtLeast(target.startTimestampUtc + 60_000L)
                        val mins = (endMs - target.startTimestampUtc) / 60_000L
                        val updatedTrace = runCatching { JSONObject(target.debugTraceJson) }
                            .getOrElse { JSONObject() }
                            .apply {
                                put("endMethod", "home_widget")
                                put("endIso", Instant.ofEpochMilli(endMs).atZone(ZoneId.systemDefault()).toString())
                                put("durationMinutes", mins)
                            }.toString()
                        app.store.upsertActivity(target.copy(endTimestampUtc = endMs, debugTraceJson = updatedTrace))
                        ForgottenTimerManager.cancelReminder(context, activityId)
                        app.logger.info("Widget", "Completed active activity from Home Screen Widget", mapOf("activityId" to activityId, "minutes" to mins))
                    }
                    val manager = AppWidgetManager.getInstance(context)
                    val ids = manager.getAppWidgetIds(ComponentName(context, AttentionWidgetProvider::class.java))
                    updateAllWidgetsSync(context, app, manager, ids)
                } finally {
                    pending.finish()
                }
            }
        }
    }

    private fun updateAllWidgets(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val app = context.applicationContext as? TimeTrackerApp ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                updateAllWidgetsSync(context, app, manager, appWidgetIds)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_COMPLETE_ACTIVE = "com.timetracker.app.action.WIDGET_COMPLETE_ACTIVE"
        const val EXTRA_ACTIVITY_ID = "extra_widget_activity_id"

        fun requestUpdate(context: Context) {
            val app = context.applicationContext as? TimeTrackerApp ?: return
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, AttentionWidgetProvider::class.java))
            if (ids.isEmpty()) return
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { updateAllWidgetsSync(context, app, manager, ids) }
            }
        }

        private suspend fun updateAllWidgetsSync(
            context: Context,
            app: TimeTrackerApp,
            manager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            if (appWidgetIds.isEmpty()) return

            val persons = app.store.getPersons()
            val personMap = persons.associateBy { it.id }
            val actives = app.store.getActiveActivities()

            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val (fromMs, toMs) = TimeWindowAnalytics.computeRange(
                preset = TimeWindowPreset.DAILY,
                anchorDate = today,
                customStart = today,
                customEnd = today,
                zoneId = zone
            )
            val todayCompleted = app.store.getActivities().filter { !it.isActive && it.startTimestampUtc in fromMs until toMs }
            val todayAnalytics = TimeWindowAnalytics.analyze(todayCompleted, persons, TimeWindowPreset.DAILY, zone, 1440L)

            val selfFirstName = persons
                .firstOrNull { it.relationshipToUser.equals("Self", ignoreCase = true) }
                ?.name?.trim()?.split(Regex("\\s+"))?.firstOrNull()
                ?.takeIf { it.isNotBlank() && !it.equals("Self", ignoreCase = true) }
            val appTitle = if (selfFirstName != null) "${selfFirstName}'s Attentions" else "Attention Tracker"

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openAppPi = PendingIntent.getActivity(
                context,
                100,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val autoVoiceIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_AUTO_START_VOICE, true)
            }
            val autoVoicePi = PendingIntent.getActivity(
                context,
                101,
                autoVoiceIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            fun formatPath(act: com.timetracker.app.data.local.AttentionActivityDocument): String {
                val peopleLabel = formatPeopleLabel(act.personIds.mapNotNull { personMap[it]?.name })
                return "$peopleLabel → ${act.actionType} → ${act.details}"
            }

            fun buildCompletePi(widgetId: Int, slot: Int, activityId: String): PendingIntent {
                val completeIntent = Intent(context, AttentionWidgetProvider::class.java).apply {
                    action = ACTION_COMPLETE_ACTIVE
                    putExtra(EXTRA_ACTIVITY_ID, activityId)
                }
                return PendingIntent.getBroadcast(
                    context,
                    (widgetId * 10) + 2000 + slot,
                    completeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }

            for (widgetId in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_attention)
                views.setOnClickPendingIntent(R.id.widget_root, openAppPi)
                views.setOnClickPendingIntent(R.id.widget_mic_btn, autoVoicePi)

                if (actives.isNotEmpty()) {
                    val first = actives[0]
                    val elapsedMs1 = (System.currentTimeMillis() - first.startTimestampUtc).coerceAtLeast(0L)
                    val base1 = SystemClock.elapsedRealtime() - elapsedMs1

                    val statusHeader = if (actives.size > 1) "● In Progress (${actives.size})" else "● In Progress"
                    views.setTextViewText(R.id.widget_status_label, statusHeader)
                    views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
                    views.setChronometer(R.id.widget_chronometer, base1, null, true)
                    views.setTextViewText(R.id.widget_primary_text, formatPath(first))

                    val extraCount = (actives.size - 3).coerceAtLeast(0)
                    val footer = buildString {
                        append("Today: ${TimeWindowAnalytics.formatDuration(todayAnalytics.totalMinutes)} · ${todayAnalytics.sessionCount} done")
                        if (extraCount > 0) append(" · +$extraCount more")
                    }
                    views.setTextViewText(R.id.widget_secondary_text, footer)
                    views.setViewVisibility(R.id.widget_complete_btn, View.VISIBLE)
                    views.setOnClickPendingIntent(R.id.widget_complete_btn, buildCompletePi(widgetId, 1, first.id))

                    // Row 2
                    if (actives.size >= 2) {
                        val second = actives[1]
                        val base2 = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - second.startTimestampUtc).coerceAtLeast(0L)
                        views.setViewVisibility(R.id.widget_active_row_2, View.VISIBLE)
                        views.setTextViewText(R.id.widget_active_text_2, formatPath(second))
                        views.setChronometer(R.id.widget_chronometer_2, base2, null, true)
                        views.setOnClickPendingIntent(R.id.widget_complete_btn_2, buildCompletePi(widgetId, 2, second.id))
                    } else {
                        views.setViewVisibility(R.id.widget_active_row_2, View.GONE)
                        views.setChronometer(R.id.widget_chronometer_2, SystemClock.elapsedRealtime(), null, false)
                    }

                    // Row 3
                    if (actives.size >= 3) {
                        val third = actives[2]
                        val base3 = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - third.startTimestampUtc).coerceAtLeast(0L)
                        views.setViewVisibility(R.id.widget_active_row_3, View.VISIBLE)
                        views.setTextViewText(R.id.widget_active_text_3, formatPath(third))
                        views.setChronometer(R.id.widget_chronometer_3, base3, null, true)
                        views.setOnClickPendingIntent(R.id.widget_complete_btn_3, buildCompletePi(widgetId, 3, third.id))
                    } else {
                        views.setViewVisibility(R.id.widget_active_row_3, View.GONE)
                        views.setChronometer(R.id.widget_chronometer_3, SystemClock.elapsedRealtime(), null, false)
                    }
                } else {
                    views.setTextViewText(
                        R.id.widget_status_label,
                        "Today · ${TimeWindowAnalytics.formatDuration(todayAnalytics.totalMinutes)}"
                    )
                    views.setViewVisibility(R.id.widget_chronometer, View.GONE)
                    views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
                    views.setTextViewText(R.id.widget_primary_text, appTitle)
                    views.setTextViewText(
                        R.id.widget_secondary_text,
                        if (todayAnalytics.sessionCount > 0) {
                            "${todayAnalytics.sessionCount} activities logged · Tap mic to speak"
                        } else {
                            "Tap mic to speak an activity"
                        }
                    )
                    views.setViewVisibility(R.id.widget_complete_btn, View.GONE)
                    views.setViewVisibility(R.id.widget_active_row_2, View.GONE)
                    views.setViewVisibility(R.id.widget_active_row_3, View.GONE)
                    views.setChronometer(R.id.widget_chronometer_2, SystemClock.elapsedRealtime(), null, false)
                    views.setChronometer(R.id.widget_chronometer_3, SystemClock.elapsedRealtime(), null, false)
                }

                manager.updateAppWidget(widgetId, views)
            }
        }
    }
}
