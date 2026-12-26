package dev.windsorcharge.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.windsorcharge.R
import dev.windsorcharge.core.Alert
import dev.windsorcharge.core.AlertType
import dev.windsorcharge.ui.MainActivity

class Notifier(private val context: Context) {
    companion object {
        const val CHANNEL_CHARGING = "charging"
        const val CHANNEL_ALERTS = "alerts"
    }

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CHARGING, "Charging", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Charging started and stopped"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Car alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "12 V battery low, MG login problems"
            }
        )
    }

    fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(alert: Alert) {
        if (!canNotify()) return
        val channel = when (alert.type) {
            AlertType.CHARGING_STARTED, AlertType.CHARGING_STOPPED -> CHANNEL_CHARGING
            AlertType.LOW_12V, AlertType.LOGIN_PROBLEM -> CHANNEL_ALERTS
        }
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(alert.title)
            .setContentText(alert.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Started and stopped share an id, so "stopped" replaces "started".
        val id = when (alert.type) {
            AlertType.CHARGING_STARTED, AlertType.CHARGING_STOPPED -> 1
            AlertType.LOW_12V -> 2
            AlertType.LOGIN_PROBLEM -> 3
        }
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the call: nothing to do.
        }
    }
}
