package com.timetracker.app.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.timetracker.app.MainActivity
import com.timetracker.app.R
import com.timetracker.app.TimeTrackerApp
import com.timetracker.app.domain.formatPeopleLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Maintains a quiet, persistent live-timer notification on the Lock Screen & shade
 * whenever one or more activities are In Progress, with 1-tap Done and Speak actions.
 */
object LiveActivityNotificationManager {
    const val CHANNEL_ID = "live_activity_card_channel"
    private const val NOTIFICATION_ID = 9001

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Live Active Activity",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Shows your currently running activity and live timer on the lock screen."
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun sync(context: Context) {
        val app = context.applicationContext as? TimeTrackerApp ?: return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { syncNow(context.applicationContext, app) }
        }
    }

    suspend fun syncNow(context: Context, app: TimeTrackerApp) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val actives = app.store.getActiveActivities()
        if (actives.isEmpty()) {
            nm.cancel(NOTIFICATION_ID)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)
        val personMap = app.store.getPersons().associateBy { it.id }
        val active = actives.first()
        val peopleLabel = formatPeopleLabel(active.personIds.mapNotNull { personMap[it]?.name })
        val path = "$peopleLabel → ${active.actionType} → ${active.details}"
        val title = if (actives.size > 1) "$path (+${actives.size - 1} more)" else path

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context,
            9001,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val doneIntent = Intent(context, ForgottenTimerReceiver::class.java).apply {
            action = ForgottenTimerManager.ACTION_DONE_NOW
            putExtra(ForgottenTimerManager.EXTRA_ACTIVITY_ID, active.id)
        }
        val donePi = PendingIntent.getBroadcast(
            context,
            9002,
            doneIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val speakIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_AUTO_START_VOICE, true)
        }
        val speakPi = PendingIntent.getActivity(
            context,
            9003,
            speakIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_mic)
            .setContentTitle(title)
            .setContentText("In progress · Tap Done when finished")
            .setWhen(active.startTimestampUtc)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(contentPi)
            .addAction(0, "Done", donePi)
            .addAction(0, "Speak", speakPi)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }
}
