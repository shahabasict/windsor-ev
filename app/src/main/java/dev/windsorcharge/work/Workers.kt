package dev.windsorcharge.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.windsorcharge.WindsorApp
import dev.windsorcharge.core.PollPolicy
import dev.windsorcharge.data.MetaKeys
import dev.windsorcharge.data.int
import dev.windsorcharge.data.long
import dev.windsorcharge.data.put
import dev.windsorcharge.data.toCore
import dev.windsorcharge.sync.Trigger
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Polling is a chain of one-time jobs: each run reads the car once and schedules the next one
 * with [PollPolicy] (periodic work can't run more often than every 15 minutes). A 6-hourly
 * watchdog restarts the chain if it ever dies.
 */
object PollScheduler {
    const val POLL_WORK = "windsorcharge-poll"
    const val WATCHDOG_WORK = "windsorcharge-watchdog"
    /** Demo mode steps through its script this fast. */
    const val DEMO_DELAY_MS = 20_000L
    /** The first poll after the app starts or settings change. Never immediate. */
    const val START_DELAY_MS = 2 * 60_000L

    fun schedule(context: Context, delayMs: Long, demo: Boolean) {
        val request = OneTimeWorkRequestBuilder<PollWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .apply {
                if (!demo) setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(POLL_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(POLL_WORK)
    }

    fun ensureWatchdog(context: Context) {
        val request = PeriodicWorkRequestBuilder<WatchdogWorker>(6, TimeUnit.HOURS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WATCHDOG_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Starts the chain unless a poll is already waiting or running. */
    suspend fun ensureRunning(context: Context) {
        val app = context.applicationContext as WindsorApp
        val settings = app.graph.settings.current
        if (!settings.demoMode && (settings.paused || app.graph.secure.credentials() == null)) return
        val infos = withContext(Dispatchers.IO) {
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(POLL_WORK).get()
        }
        if (infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.BLOCKED }) return
        restart(context)
    }

    /**
     * Schedules the next poll from [PollPolicy] and the latest reading. Used after every poll,
     * scheduled or manual, so a manual read pushes the next background read back instead of
     * leaving one queued minutes later.
     */
    suspend fun scheduleFromPolicy(context: Context) {
        val app = context.applicationContext as WindsorApp
        val graph = app.graph
        val settings = graph.settings.current
        if (settings.demoMode) {
            schedule(context, DEMO_DELAY_MS, demo = true)
            return
        }
        val dao = graph.db.dao()
        val now = System.currentTimeMillis()
        val decision = PollPolicy.next(
            PollPolicy.Input(
                now = now,
                zone = ZoneId.systemDefault(),
                lastReading = dao.latestReading(settings.source)?.toCore(),
                loginBlockedUntil = dao.long(MetaKeys.LOGIN_BLOCKED_UNTIL),
                paused = settings.paused || graph.secure.credentials() == null,
                consecutiveFailures = dao.int(MetaKeys.FAILURES) ?: 0,
            )
        )
        when (decision) {
            PollPolicy.Decision.Paused -> {
                // Nothing to schedule. (Not cancel(): this may run inside the poll worker itself;
                // pausing and signing out cancel the chain through restart().)
                dao.put(MetaKeys.NEXT_POLL_AT, null)
                dao.put(MetaKeys.NEXT_POLL_REASON, "paused")
            }
            is PollPolicy.Decision.After -> {
                schedule(context, decision.delayMs, demo = false)
                dao.put(MetaKeys.NEXT_POLL_AT, now + decision.delayMs)
                dao.put(MetaKeys.NEXT_POLL_REASON, decision.reason)
            }
        }
    }

    /** Replaces whatever is scheduled with a fresh start (after a settings change). */
    suspend fun restart(context: Context) {
        val app = context.applicationContext as WindsorApp
        val settings = app.graph.settings.current
        when {
            settings.demoMode -> schedule(context, DEMO_DELAY_MS, demo = true)
            settings.paused || app.graph.secure.credentials() == null -> cancel(context)
            else -> {
                val blocked = app.graph.db.dao().long(MetaKeys.LOGIN_BLOCKED_UNTIL)
                val now = System.currentTimeMillis()
                val delay = if (blocked != null && blocked > now) blocked - now + 60_000 else START_DELAY_MS
                schedule(context, delay, demo = false)
                app.graph.db.dao().put(MetaKeys.NEXT_POLL_AT, now + delay)
            }
        }
    }
}

class PollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as WindsorApp
        try {
            app.graph.engine.sync(Trigger.SCHEDULED)
        } finally {
            PollScheduler.scheduleFromPolicy(applicationContext)
        }
        return Result.success()
    }
}

class WatchdogWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        PollScheduler.ensureRunning(applicationContext)
        return Result.success()
    }
}
