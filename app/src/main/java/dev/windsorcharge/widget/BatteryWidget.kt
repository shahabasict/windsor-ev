package dev.windsorcharge.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import dev.windsorcharge.R
import dev.windsorcharge.WindsorApp
import dev.windsorcharge.core.CarReading
import dev.windsorcharge.core.Format
import dev.windsorcharge.data.toCore
import dev.windsorcharge.ui.MainActivity
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/**
 * The home-screen widget: battery %, range, charging, and when the car was last read. It never
 * reads the car itself: the app redraws it after every stored reading ([WidgetUpdater.update]).
 * Tapping it opens the app.
 */
class BatteryWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        val app = context.applicationContext as WindsorApp
        app.graph.scope.launch {
            try {
                WidgetUpdater.update(context)
            } finally {
                pending.finish()
            }
        }
    }
}

object WidgetUpdater {
    /** Redraws every WindsorCharge widget from the latest stored reading. Safe to call any time. */
    suspend fun update(context: Context) {
        val app = context.applicationContext as WindsorApp
        val manager = AppWidgetManager.getInstance(app)
        val ids = manager.getAppWidgetIds(ComponentName(app, BatteryWidget::class.java))
        if (ids.isEmpty()) return
        val settings = app.graph.settings.current
        val latest = app.graph.db.dao().latestReading(settings.source)?.toCore()
        val views = render(app, latest, demo = settings.demoMode, hasAccount = app.graph.secure.credentials() != null)
        ids.forEach { manager.updateAppWidget(it, views) }
    }

    private fun render(context: Context, r: CarReading?, demo: Boolean, hasAccount: Boolean): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_battery)
        val open = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        views.setOnClickPendingIntent(R.id.widget_root, open)
        views.setTextViewText(R.id.widget_soc, if (r?.soc != null) Format.percent(r.soc) else "--%")
        views.setTextViewText(R.id.widget_range, r?.rangeKm?.let { "${Format.km(it)} range" } ?: "")
        views.setTextViewText(R.id.widget_status, statusLine(r, demo, hasAccount))
        views.setTextViewText(
            R.id.widget_updated,
            r?.let { "Read ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.polledAt))}" + if (demo) " · demo" else "" } ?: "",
        )
        return views
    }

    fun statusLine(r: CarReading?, demo: Boolean, hasAccount: Boolean): String = when {
        r == null && !demo && !hasAccount -> "Open the app to set up"
        r == null -> "No reading yet"
        r.isCharging == true -> "Charging" + (r.powerKw?.takeIf { it > 0 }?.let { " · ${Format.kw(it)}" } ?: "") +
            (r.chargeRemainingMin?.let { " · full in ${Format.duration(it * 60_000L)}" } ?: "")
        r.isPluggedIn == true -> "Plugged in"
        r.isPluggedIn == false -> "Not plugged in"
        else -> ""
    }
}
