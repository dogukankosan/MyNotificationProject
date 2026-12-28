package com.dogukan.isler

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps one system alarm set for the nearest reminder. When it fires, everything due is shown and the next one is set,
 * so a reminder missed while the phone was off is still shown on the next start.
 */
class Reminders(private val context: Context, private val dao: TaskDao) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val mutex = Mutex()

    fun createChannels() {
        fun channel(id: String, name: String, sound: String, usage: Int) =
            NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    // By name: numeric resource ids can change in the next version.
                    Uri.parse("android.resource://${context.packageName}/raw/$sound"),
                    AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 120, 180, 120)
                enableLights(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        // Android never changes the sound of an existing channel, so the old loud ones are replaced.
        for (old in listOf("reminder", "alarm")) notifications.deleteNotificationChannel(old)
        notifications.createNotificationChannels(
            listOf(
                channel(REMINDER, "Hatırlatmalar", "soft_reminder", AudioAttributes.USAGE_NOTIFICATION),
                channel(ALARM, "Önemli işler (alarm)", "soft_alarm", AudioAttributes.USAGE_ALARM),
            )
        )
    }

    // setAlarmClock is the only alarm type that Doze and HyperOS battery saving do not delay.
    @SuppressLint("MissingPermission")
    suspend fun refresh() = mutex.withLock {
        val now = System.currentTimeMillis()
        for (task in dao.due(now)) {
            show(task)
            dao.markNotified(task.id, task.remindAt!!)
        }
        val fire = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReminderReceiver::class.java).setAction(ACTION_FIRE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val next = dao.nextReminder(now)
        if (next == null) alarms.cancel(fire)
        else alarms.setAlarmClock(
            AlarmManager.AlarmClockInfo(next, PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)),
            fire,
        )
    }

    fun dismiss(taskId: String) = notifications.cancel(taskId, 0)

    private fun show(task: Task) {
        val open = PendingIntent.getActivity(
            context, 0, EditorActivity.editIntent(context, task.id).setData(Uri.parse("task:${task.id}")), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, if (task.important) ALARM else REMINDER)
            .setSmallIcon(R.drawable.ic_alarm)
            .setColor(context.getColor(R.color.brand))
            .setContentTitle(task.title)
            .setContentText(task.note ?: "Hatırlatma")
            .setStyle(NotificationCompat.BigTextStyle().bigText(task.note ?: "Hatırlatma"))
            .setWhen(task.remindAt!!).setShowWhen(true)
            .setContentIntent(open)
            .setAutoCancel(!task.important)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_check, "Tamamla", action(ACTION_DONE, task.id))
            .addAction(R.drawable.ic_alarm, "10 dk", action(ACTION_SNOOZE_10, task.id))
            .addAction(R.drawable.ic_alarm, "1 saat", action(ACTION_SNOOZE_60, task.id))
        if (task.important) {
            val ring = PendingIntent.getActivity(
                context, 0,
                Intent(context, AlarmActivity::class.java).setData(Uri.parse("task:${task.id}"))
                    .putExtra(EXTRA_ID, task.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setCategory(NotificationCompat.CATEGORY_ALARM).setOngoing(true).setFullScreenIntent(ring, true).setContentIntent(ring)
        } else {
            builder.setCategory(NotificationCompat.CATEGORY_REMINDER)
        }
        val notification = builder.build()
        if (task.important) notification.flags = notification.flags or Notification.FLAG_INSISTENT // repeat until handled
        notifications.notify(task.id, 0, notification)
    }

    private fun action(action: String, taskId: String) = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(action).setData(Uri.parse("task:$taskId")).putExtra(EXTRA_ID, taskId),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val REMINDER = "reminder-soft"
        const val ALARM = "alarm-soft"
        const val ACTION_FIRE = "fire"
        const val ACTION_DONE = "done"
        const val ACTION_SNOOZE_10 = "snooze10"
        const val ACTION_SNOOZE_60 = "snooze60"
        const val EXTRA_ID = "taskId"
    }
}

fun minutesFromNow(minutes: Int) = System.currentTimeMillis() + minutes * 60_000L

private fun BroadcastReceiver.runAsync(context: Context, block: suspend (App) -> Unit) {
    val pending = goAsync()
    context.app.scope.launch { try { block(context.app) } finally { pending.finish() } }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = runAsync(context) { app ->
        val id = intent.getStringExtra(Reminders.EXTRA_ID)
        when (intent.action) {
            Reminders.ACTION_DONE -> app.repository.setDone(id!!, true)
            Reminders.ACTION_SNOOZE_10 -> app.repository.remindAt(id!!, minutesFromNow(10))
            Reminders.ACTION_SNOOZE_60 -> app.repository.remindAt(id!!, minutesFromNow(60))
            else -> app.reminders.refresh()
        }
    }
}

/** Alarms are lost on reboot and shift when the clock changes. */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = runAsync(context) {
        it.reminders.refresh()
        TaskWidget.refresh(context)
    }
}
