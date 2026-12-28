package com.dogukan.isler

import android.app.DatePickerDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val turkish = Locale.forLanguageTag("tr")
private val time = DateTimeFormatter.ofPattern("HH:mm", turkish)
private val dayAndTime = DateTimeFormatter.ofPattern("d MMMM EEEE HH:mm", turkish)
private val fullDate = DateTimeFormatter.ofPattern("d MMMM yyyy HH:mm", turkish)

fun Long.toLocal(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(this), ZoneId.systemDefault())
fun LocalDateTime.toMillis(): Long = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

fun formatWhen(millis: Long): String {
    val at = millis.toLocal()
    val today = LocalDate.now()
    return when (at.toLocalDate()) {
        today -> "Bugün ${at.format(time)}"
        today.plusDays(1) -> "Yarın ${at.format(time)}"
        today.minusDays(1) -> "Dün ${at.format(time)}"
        else -> at.format(if (at.year == today.year) dayAndTime else fullDate)
    }
}

/** The next time the clock shows [at]: today, or tomorrow if it has passed. */
fun nextOccurrence(at: LocalTime): Long {
    val now = LocalDateTime.now()
    val today = now.toLocalDate().atTime(at)
    return (if (today.isAfter(now)) today else today.plusDays(1)).toMillis()
}

fun pickDateTime(context: Context, initial: Long?, onPicked: (Long) -> Unit) {
    val start = (initial?.takeIf { it > System.currentTimeMillis() } ?: minutesFromNow(60)).toLocal()
    DatePickerDialog(context, { _, year, month, day ->
        TimePickerDialog(context, { _, hour, minute ->
            onPicked(LocalDateTime.of(year, month + 1, day, hour, minute).toMillis())
        }, start.hour, start.minute, DateFormat.is24HourFormat(context)).show()
    }, start.year, start.monthValue - 1, start.dayOfMonth).apply {
        datePicker.minDate = System.currentTimeMillis()
        datePicker.maxDate = LocalDateTime.now().plusYears(20).toMillis()
    }.show()
}

@Composable
fun AppIcon(@DrawableRes icon: Int, description: String?, tint: Color = LocalContentColor.current) =
    Icon(painterResource(icon), description, tint = tint)

@Composable
fun AppIconButton(@DrawableRes icon: Int, description: String, tint: Color = LocalContentColor.current, onClick: () -> Unit) =
    IconButton(onClick) { AppIcon(icon, description, tint) }

/** What still stands between the user and a reminder that rings on time. */
fun Context.missingPermissions(): Int {
    val notifications = getSystemService(NotificationManager::class.java)
    return listOf(
        notifications.areNotificationsEnabled(),
        Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent(),
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
    ).count { !it }
}
