package dev.windsorcharge.sync

import androidx.room.withTransaction
import dev.windsorcharge.core.AlertMemory
import dev.windsorcharge.core.AlertRules
import dev.windsorcharge.core.CapacityLearning
import dev.windsorcharge.core.CarCare
import dev.windsorcharge.core.CareState
import dev.windsorcharge.core.CarReading
import dev.windsorcharge.core.ChargeLedger
import dev.windsorcharge.data.MetaKeys
import dev.windsorcharge.data.WindsorDatabase
import dev.windsorcharge.data.int
import dev.windsorcharge.data.long
import dev.windsorcharge.data.put
import dev.windsorcharge.data.toCore
import dev.windsorcharge.data.toEntity
import dev.windsorcharge.mg.CarSource
import dev.windsorcharge.notify.Notifier
import dev.windsorcharge.settings.SecureStore
import dev.windsorcharge.settings.SettingsStore
import io.windsor.telematics.LoginRejectedException
import io.windsor.telematics.LoginThrottledException
import io.windsor.telematics.MgClient
import io.windsor.telematics.OtpRequiredException
import io.windsor.telematics.SessionExpiredException
import io.windsor.telematics.TelematicsException
import io.windsor.telematics.VehicleUnreachableException
import java.io.IOException
import java.text.DateFormat
import java.time.ZoneId
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class Trigger { SCHEDULED, MANUAL }

sealed interface SyncOutcome {
    data class Skipped(val reason: String) : SyncOutcome
    data class Ok(val reading: CarReading) : SyncOutcome
    data class Failed(val message: String) : SyncOutcome
}

/**
 * One poll, start to finish: the guards that keep MG happy, the read, the ledger, storage and
 * alerts. Used by the background worker and by "Refresh now".
 */
class SyncEngine(
    private val db: WindsorDatabase,
    private val settings: SettingsStore,
    private val secure: SecureStore,
    private val mgSource: CarSource,
    private val fakeSource: CarSource,
    private val notifier: Notifier,
    /** Called after every stored reading (the home-screen widget redraws). */
    private val onRecorded: suspend () -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val dao = db.dao()
    private val mutex = Mutex()

    companion object {
        /** Never ask MG more often than this, whatever triggered the poll. */
        const val MIN_GAP_MS = 2 * 60_000L
        const val LOGIN_BLOCK_MS = 6 * 3_600_000L
        const val SIGNED_OUT_BLOCK_MS = 60 * 60_000L
    }

    suspend fun sync(trigger: Trigger): SyncOutcome = mutex.withLock {
        val s = settings.current
        val now = clock()
        val demo = s.demoMode
        if (!demo) {
            if (s.paused && trigger == Trigger.SCHEDULED) return SyncOutcome.Skipped("Sync is paused")
            if (secure.credentials() == null) return SyncOutcome.Skipped("Add your MG side account in Settings")
            val blocked = dao.long(MetaKeys.LOGIN_BLOCKED_UNTIL)
            if (blocked != null && blocked > now) {
                return SyncOutcome.Skipped("MG login is on hold until ${time(blocked)}")
            }
            val lastAttempt = dao.long(MetaKeys.LAST_ATTEMPT_AT)
            if (lastAttempt != null && now - lastAttempt in 0 until MIN_GAP_MS) {
                return SyncOutcome.Skipped("Asked the car less than 2 minutes ago")
            }
            dao.put(MetaKeys.LAST_ATTEMPT_AT, now)
        }

        val reading = try {
            (if (demo) fakeSource else mgSource).read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail(e, now)
        }
        record(reading, now)
        SyncOutcome.Ok(reading)
    }

    private suspend fun record(raw: CarReading, now: Long) {
        val s = settings.current
        val source = raw.source
        raw.capacityKwh?.let { dao.put(MetaKeys.CAR_CAPACITY, it) }
        // Learn the pack size from energy ÷ SoC (the Windsor doesn't send its size). Real car only.
        if (source == "mg") {
            CapacityLearning.sample(raw.soc, raw.batteryEnergyKwh)?.let { sample ->
                val samples = CapacityLearning.append(CapacityLearning.parse(dao.meta(MetaKeys.CAPACITY_SAMPLES)), sample)
                dao.put(MetaKeys.CAPACITY_SAMPLES, CapacityLearning.format(samples))
                dao.put(MetaKeys.CAPACITY_LEARNED, CapacityLearning.learned(samples))
            }
        }
        val capacity = ChargeLedger.effectiveCapacity(
            s.capacityOverrideKwh,
            raw.capacityKwh ?: dao.meta(MetaKeys.CAR_CAPACITY)?.toDoubleOrNull()
                ?: (if (source == "mg") dao.meta(MetaKeys.CAPACITY_LEARNED)?.toDoubleOrNull() else null),
        )
        val recorded = db.withTransaction {
            val state = ChargeLedger.State(
                open = dao.openSession(source)?.toCore(),
                lastClosed = dao.latestClosed(source)?.toCore(),
                previous = dao.latestReading(source)?.toCore(),
            )
            val result = ChargeLedger.observe(state, raw, capacity)
            dao.insertReading(result.reading.toEntity())
            for (e in result.events) {
                val entity = e.session.toEntity()
                if (e.session.id == 0L) dao.insertSession(entity) else dao.updateSession(entity)
            }
            result
        }
        val events = recorded.events

        val memory = AlertMemory(
            lastLow12vAt = dao.long(MetaKeys.LOW12V_ALERT_AT),
            loginProblemShown = dao.meta(MetaKeys.LOGIN_PROBLEM_SHOWN),
        )
        val alerts = AlertRules.evaluate(events, raw, null, memory, s.alerts, now)
        alerts.alerts.forEach { notifier.show(it) }
        dao.put(MetaKeys.LOW12V_ALERT_AT, alerts.memory.lastLow12vAt)
        dao.put(MetaKeys.LOGIN_PROBLEM_SHOWN, alerts.memory.loginProblemShown)

        // Battery care: low battery, tips, 12 V trend, charge won't finish by morning. Kept per dataset.
        val care = CarCare.evaluate(recorded.reading, recorded.state.open, loadCare(source), s.alerts, ZoneId.systemDefault())
        care.alerts.forEach { notifier.show(it) }
        saveCare(source, care.state)

        dao.put(MetaKeys.LAST_SUCCESS_AT, now)
        dao.put(MetaKeys.LAST_ERROR, null)
        dao.put(MetaKeys.LOGIN_PROBLEM, null)
        dao.put(MetaKeys.FAILURES, 0)
        dao.put(MetaKeys.LAST_SERVER, raw.server)
        onRecorded()
    }

    private suspend fun loadCare(source: String): CareState =
        CareState.decode(CareState.KEYS.associateWith { dao.meta(MetaKeys.care(source, it)) })

    private suspend fun saveCare(source: String, state: CareState) {
        state.encode().forEach { (k, v) -> dao.put(MetaKeys.care(source, k), v) }
    }

    private suspend fun fail(e: Exception, now: Long): SyncOutcome.Failed {
        var loginProblem: String? = null
        val message = when (e) {
            is OtpRequiredException -> {
                dao.put(MetaKeys.LOGIN_BLOCKED_UNTIL, now + LOGIN_BLOCK_MS)
                "MG wants an SMS code because two-step login is on for this account. Turn it off in the MG app, then sign in again here."
                    .also { loginProblem = it }
            }
            is LoginRejectedException -> {
                dao.put(MetaKeys.LOGIN_BLOCKED_UNTIL, now + LOGIN_BLOCK_MS)
                "MG rejected the login. Check the phone number and password. To protect the daily login limit, the app won't try again until ${time(now + LOGIN_BLOCK_MS)}."
                    .also { loginProblem = it }
            }
            is SessionExpiredException -> {
                secure.clearSession()
                dao.put(MetaKeys.LOGIN_BLOCKED_UNTIL, now + SIGNED_OUT_BLOCK_MS)
                "Signed out: this account was signed in somewhere else (an MG app?). Use a side account that no MG app uses. Trying again at ${time(now + SIGNED_OUT_BLOCK_MS)}."
                    .also { loginProblem = it }
            }
            is LoginThrottledException -> {
                dao.put(MetaKeys.LOGIN_BLOCKED_UNTIL, e.retryAtMs)
                "Signed in to MG ${MgClient.MAX_LOGINS_PER_HOUR} times in the last hour, so something else (an MG app?) may be using this account. To protect the daily login limit, the app waits until ${time(e.retryAtMs)}."
                    .also { loginProblem = it }
            }
            is VehicleUnreachableException -> "The car didn't answer in time (asleep or no mobile signal). Will try again."
            is TelematicsException -> "MG: ${e.message ?: "request failed"}"
            is IOException -> "No connection to MG (${e.javaClass.simpleName})"
            is IllegalStateException -> e.message ?: "Not set up"
            is IllegalArgumentException -> e.message ?: "Invalid settings"
            else -> "Unexpected error: ${e.javaClass.simpleName}"
        }
        dao.put(MetaKeys.LAST_ERROR, message)
        dao.put(MetaKeys.LOGIN_PROBLEM, loginProblem)
        dao.put(MetaKeys.FAILURES, (dao.int(MetaKeys.FAILURES) ?: 0) + 1)

        if (loginProblem != null) {
            val memory = AlertMemory(loginProblemShown = dao.meta(MetaKeys.LOGIN_PROBLEM_SHOWN))
            val r = AlertRules.evaluate(emptyList(), null, loginProblem, memory, settings.current.alerts, now)
            r.alerts.forEach { notifier.show(it) }
            dao.put(MetaKeys.LOGIN_PROBLEM_SHOWN, r.memory.loginProblemShown)
        }
        return SyncOutcome.Failed(message)
    }

    /** Lifts a login block, after the user fixed the account. */
    suspend fun clearLoginBlock() {
        dao.put(MetaKeys.LOGIN_BLOCKED_UNTIL, null)
        dao.put(MetaKeys.LOGIN_PROBLEM, null)
        dao.put(MetaKeys.LAST_ERROR, null)
        dao.put(MetaKeys.FAILURES, 0)
    }

    private fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
}
