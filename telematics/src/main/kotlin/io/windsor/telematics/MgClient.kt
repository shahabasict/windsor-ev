package io.windsor.telematics

// Server choice ported from mg_ismart_india_client/client.py (MIT, John Lazarus), v1.6.1,
// reduced to what a read-only charging tracker needs: login, vehicle list and status reads.
// No remote commands exist here on purpose.

import io.windsor.telematics.internal.NewServer
import io.windsor.telematics.internal.NewServerHttp
import io.windsor.telematics.internal.NewTransport
import io.windsor.telematics.internal.Reply
import io.windsor.telematics.internal.UseOldServer
import io.windsor.telematics.internal.clean
import io.windsor.telematics.internal.hashVin
import io.windsor.telematics.internal.isFiller
import io.windsor.telematics.internal.loginForm
import io.windsor.telematics.internal.newCharge
import io.windsor.telematics.internal.newServerCall
import io.windsor.telematics.internal.newStatus
import io.windsor.telematics.internal.normalizePhone
import io.windsor.telematics.internal.vehicleList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The car did not answer in time (a sleeping or out-of-signal car), or MG said it can't reach it. */
class VehicleUnreachableException(message: String) : TelematicsException(message)

/**
 * More than [MgClient.MAX_LOGINS_PER_HOUR] logins in an hour: something else (an MG app?) keeps taking
 * the session, and each login spends MG's daily allowance. Nothing more is sent until [retryAtMs].
 * (The guard is from Volta, Apache-2.0.)
 */
class LoginThrottledException(val retryAtMs: Long) :
    TelematicsException("Signed in ${MgClient.MAX_LOGINS_PER_HOUR} times in the last hour; waiting before the next login")

/** Which MG server answered. */
enum class MgServer { NEW, OLD }

/** A status read, with the server that gave it. */
data class MgReading(val status: Status, val server: MgServer)

/**
 * Everything worth persisting between process starts, so the app does not spend one of MG's
 * daily logins every time Android restarts it. Holds tokens: store it encrypted, never log it.
 */
data class MgSessionState(
    val newToken: String? = null,
    val oldSession: TelematicsClient.Session? = null,
    /** Epoch seconds until which the newer server is skipped (outage or account not there). */
    val newServerSkippedUntil: Long = 0,
    /** Epoch ms of recent logins that MG answered, for the hourly login cap. */
    val recentLogins: List<Long> = emptyList(),
)

/**
 * A read-only MG iSMART India client that uses MG's newer server first and falls back to the
 * older one (via [TelematicsClient]), like mg-ismart-india-client's `server="auto"`:
 *
 *  - newer server down: the older one is used for 5 minutes, then the newer is tried again;
 *  - newer server doesn't have the account or the car: the older one is used for an hour;
 *  - a login the newer server refuses with a clear reason (password, locked, too many attempts,
 *    SMS code) is final and is not tried on the older one, since failed logins count against
 *    MG's daily limit.
 *
 * Not thread-safe: guard it with one Mutex and keep one instance per process.
 */
class MgClient internal constructor(
    phone: String,
    private val password: String,
    private val vin: String?,
    saved: MgSessionState?,
    private val newTransport: NewTransport,
    private val oldFactory: (TelematicsClient.Session?) -> TelematicsClient,
    private val clockMs: () -> Long,
    private val sleep: suspend (Long) -> Unit,
    private val statusBudgetMs: Long,
    private val chargeBudgetMs: Long,
) {
    companion object {
        /** Logins (either server) allowed in any hour before the client stops and waits. */
        const val MAX_LOGINS_PER_HOUR = 3
        private const val HOUR_MS = 3_600_000L
        /** Password characters the MG app sends at most. */
        private const val PASSWORD_MAX_LEN = 16
        private const val NEW_POLL_DELAY_MS = 3_000L
        private const val RETRY_DELAY_MS = 1_500L
        private const val OLD_SERVER_SECONDS = 60 * 60L
        private const val OUTAGE_SECONDS = 5 * 60L

        /**
         * @param statusBudgetMs how long to wait for a sleeping car's status (MG's own app waits
         *   about a minute; 45 s is the Python client's default).
         */
        fun create(
            phone: String,
            password: String,
            vin: String? = null,
            saved: MgSessionState? = null,
            statusBudgetMs: Long = 60_000,
            chargeBudgetMs: Long = 15_000,
        ): MgClient {
            val normalized = normalizePhone(phone)
            return MgClient(
                phone = normalized,
                password = password,
                vin = vin?.trim()?.takeIf { it.isNotEmpty() },
                saved = saved,
                newTransport = NewServerHttp(),
                oldFactory = { session -> TelematicsClient.create(normalized, password, vin?.trim()?.takeIf { it.isNotEmpty() }, session) },
                clockMs = { System.currentTimeMillis() },
                sleep = { delay(it) },
                statusBudgetMs = statusBudgetMs,
                chargeBudgetMs = chargeBudgetMs,
            )
        }

        internal fun forTesting(
            phone: String,
            password: String,
            vin: String?,
            saved: MgSessionState?,
            newTransport: NewTransport,
            oldFactory: (TelematicsClient.Session?) -> TelematicsClient,
            clockMs: () -> Long,
            sleep: suspend (Long) -> Unit,
            statusBudgetMs: Long = 45_000,
            chargeBudgetMs: Long = 15_000,
        ) = MgClient(normalizePhone(phone), password, vin, saved, newTransport, oldFactory, clockMs, sleep, statusBudgetMs, chargeBudgetMs)
    }

    private val phone = normalizePhone(phone)
    private var newToken: String? = saved?.newToken
    private var newSkippedUntil: Long = saved?.newServerSkippedUntil ?: 0
    private var oldSession: TelematicsClient.Session? = saved?.oldSession
    private var old: TelematicsClient? = null
    private var newCars: Map<String, JsonObject>? = null
    private var newRefusedUnknown = false
    private val recentLogins = ArrayDeque(saved?.recentLogins.orEmpty())

    /** Throws [LoginThrottledException] when another login would pass the hourly cap. */
    private fun checkLoginAllowed() {
        val now = clockMs()
        while (recentLogins.isNotEmpty() && now - recentLogins.first() >= HOUR_MS) recentLogins.removeFirst()
        if (recentLogins.size >= MAX_LOGINS_PER_HOUR) throw LoginThrottledException(recentLogins.first() + HOUR_MS)
    }

    private fun recordLogin() {
        recentLogins.addLast(clockMs())
    }

    /** Logins actually sent to MG by this instance (either server). */
    var loginsSent: Int = 0
        private set

    /** The state to persist after each call. */
    fun sessionState(): MgSessionState = MgSessionState(
        newToken = newToken,
        oldSession = old?.currentSession() ?: oldSession,
        newServerSkippedUntil = newSkippedUntil,
        recentLogins = recentLogins.toList(),
    )

    /** Forgets every session (the next call logs in afresh). */
    fun clearSessions() {
        newToken = null
        oldSession = null
        old?.clearSession()
        old = null
    }

    private fun nowSec() = clockMs() / 1000

    private fun newSkipped() = nowSec() < newSkippedUntil

    private fun skipNew(err: UseOldServer?) {
        val outage = err != null && err.outage
        newSkippedUntil = nowSec() + if (outage) OUTAGE_SECONDS else OLD_SERVER_SECONDS
        newCars = null
    }

    /**
     * Reads the car's status, with the charging status attached when MG sends it
     * ([Status.charge] is null when it does not: routine, not an error).
     *
     * @throws LoginRejectedException the credentials were refused (stop for hours, don't retry).
     * @throws OtpRequiredException the account has two-step login on.
     * @throws VehicleUnreachableException the car did not answer in time.
     * @throws SessionExpiredException someone signed in elsewhere with this account.
     * @throws TelematicsException any other MG or network failure.
     */
    suspend fun read(includeCharge: Boolean = true): MgReading {
        if (!newSkipped()) {
            try {
                val car = newCar()
                if (car != null) return MgReading(newStatusRead(car, includeCharge), MgServer.NEW)
                skipNew(null)
            } catch (e: UseOldServer) {
                skipNew(e)
            }
        }
        return MgReading(oldRead(includeCharge), MgServer.OLD)
    }

    // --- older server ------------------------------------------------------------------------

    private suspend fun oldRead(includeCharge: Boolean): Status {
        val client = old ?: oldFactory(oldSession).also { old = it }
        val hadSession = client.currentSession() != null
        if (!hadSession) checkLoginAllowed()
        try {
            val status = client.status(includeCharge = includeCharge)
            if (!hadSession) {
                loginsSent++
                recordLogin()
            }
            return status
        } catch (e: LoginRejectedException) {
            if (!hadSession) {
                loginsSent++
                recordLogin()
            }
            if (newRefusedUnknown || newSkipped()) {
                // The newer server didn't say the password is wrong. Still treated as a refusal,
                // so the caller backs off for hours rather than spending more daily logins.
                throw LoginRejectedException(e.message ?: "MG refused the login")
            }
            throw e
        } catch (e: TelematicsException) {
            if (!hadSession && client.currentSession() != null) {
                loginsSent++ // logged in, then the read failed
                recordLogin()
            }
            throw if (e.message?.contains("not ready", ignoreCase = true) == true) VehicleUnreachableException(e.message!!) else e
        } catch (e: java.io.IOException) {
            throw TelematicsException("No connection to MG's older server", e)
        }
    }

    // --- newer server: login and requests ----------------------------------------------------

    private suspend fun newLogin() {
        newRefusedUnknown = false
        checkLoginAllowed()
        val form = loginForm(phone, password.take(PASSWORD_MAX_LEN), nowSec())
        loginsSent++
        // A login that got an answer may have cost a daily attempt: never repeat one that did.
        val reply = send("POST", NewServer.LOGIN_PATH, token = null, form = form, retry = { !it.clientError })
        recordLogin() // MG answered, so it counts
        val token = (reply.data as? JsonObject)?.get("access_token")?.let { (it as? JsonPrimitive)?.contentOrNull }
        if (reply.code == 0 && !token.isNullOrEmpty()) {
            newToken = token
            return
        }
        if (reply.code == 0 || reply.code == NewServer.CODE_UNAVAILABLE) throw UseOldServer("MG's newer server is not available")
        if (reply.code == NewServer.CODE_NOT_REGISTERED) throw UseOldServer("The account is not on MG's newer server", outage = false)
        val message = reply.message.orEmpty()
        if (NewServer.MFA_TEXT.containsMatchIn(message)) {
            throw OtpRequiredException("MG wants an SMS code: turn off two-step login for this account in the MG app", reply.code)
        }
        if (NewServer.REFUSED_TEXT.containsMatchIn(message)) {
            throw LoginRejectedException("MG refused the login (${sanitize(message)})")
        }
        newRefusedUnknown = true
        throw UseOldServer("MG's newer server refused the login", outage = false)
    }

    /** Keeps a server message short and free of the password before it reaches the UI. */
    private fun sanitize(message: String): String =
        message.replace(password, "***").replace(phone, "***").take(120)

    /** Sends a request, and once more if the server itself failed (when [retry] allows). */
    private suspend fun send(
        method: String,
        path: String,
        token: String?,
        params: List<Pair<String, String>>? = null,
        form: List<Pair<String, String>>? = null,
        eventId: String? = null,
        retry: (UseOldServer) -> Boolean = { true },
    ): Reply {
        var repeated = false
        while (true) {
            try {
                return withContext(Dispatchers.IO) {
                    newServerCall(newTransport, method, path, token, clockMs(), params, form, eventId)
                }
            } catch (e: UseOldServer) {
                if (repeated || !retry(e)) throw e
            }
            repeated = true
            sleep(RETRY_DELAY_MS)
        }
    }

    /** A signed-in request; signs in again once when the session has ended. */
    private suspend fun signedIn(
        path: String,
        params: List<Pair<String, String>>? = null,
        eventId: String? = null,
        mayLogin: Boolean = true,
    ): Reply {
        if (newToken == null) newLogin()
        var event = eventId
        for (repeated in listOf(false, true)) {
            val reply = send("GET", path, newToken, params = params, eventId = event)
            if (!reply.signedOut) return reply
            if (repeated || !mayLogin) break
            newToken = null
            newLogin()
            event = event?.let { "0" } // an event id belongs to its session
        }
        throw SessionExpiredException("MG session remains invalid after login")
    }

    private fun raiseForCode(reply: Reply, unreachable: String) {
        when (reply.code) {
            0 -> return
            NewServer.CODE_CAR_NOT_REACHED -> throw VehicleUnreachableException(unreachable)
            NewServer.CODE_UNAVAILABLE -> throw UseOldServer("MG's newer server is not available")
            NewServer.CODE_NOT_REGISTERED -> throw UseOldServer("MG's newer server is not available", outage = false)
            else -> throw TelematicsException("MG error code ${reply.code}")
        }
    }

    /** The bound car on the newer server, or null when that server does not have it. */
    private suspend fun newCar(): JsonObject? {
        val cars = newCars ?: run {
            val reply = signedIn(NewServer.LIST_PATH)
            raiseForCode(reply, "Vehicle list was not ready")
            vehicleList(reply.data)
                .mapNotNull { car -> carVin(car)?.let { it to car } }
                .toMap()
                .also { newCars = it }
        }
        if (cars.isEmpty()) return null
        return if (vin != null) cars[vin] else cars.values.first()
    }

    private fun carVin(car: JsonObject): String? =
        listOf("vin", "VIN", "vinNo", "vehicleVin").firstNotNullOfOrNull { (car[it] as? JsonPrimitive)?.contentOrNull?.takeIf { v -> v.isNotEmpty() } }

    /** Asks the car, then repeats with the event id until its answer is there. */
    private suspend fun newRead(path: String, params: List<Pair<String, String>>, deadlineMs: Long, unreachable: String): JsonObject? {
        var eventId = "0"
        var retried = false
        if (newToken == null) newLogin()
        val loginsBefore = loginsSent
        while (true) {
            try {
                val reply = signedIn(path, params, eventId, mayLogin = loginsSent == loginsBefore)
                if (reply.code == NewServer.CODE_CAR_NOT_REACHED && !retried) {
                    eventId = "0"
                    retried = true
                    continue
                }
                raiseForCode(reply, unreachable)
                if (reply.data != null) return reply.data as? JsonObject ?: JsonObject(emptyMap())
                eventId = reply.eventId ?: eventId
            } catch (e: UseOldServer) {
                // MG accepted the call, so a late answer means a slow car.
                if (!e.timedOut || eventId == "0") throw e
            }
            if (clockMs() + NEW_POLL_DELAY_MS > deadlineMs) throw VehicleUnreachableException(unreachable)
            sleep(NEW_POLL_DELAY_MS)
        }
    }

    /** A live reading without placeholders; a filler reply is asked again once. */
    private suspend fun newReading(car: JsonObject, path: String, budgetMs: Long, unreachable: String, extra: List<Pair<String, String>>): JsonObject {
        val deadline = clockMs() + budgetMs
        val params = listOf("vin" to hashVin(carVin(car).orEmpty())) + extra
        repeat(2) {
            val data = clean(newRead(path, params, deadline, unreachable))
            if (!isFiller(data, nowSec())) return data
        }
        throw VehicleUnreachableException(unreachable)
    }

    private suspend fun newStatusRead(car: JsonObject, includeCharge: Boolean): Status {
        val data = newReading(car, NewServer.STATUS_PATH, statusBudgetMs, "Vehicle status was not ready after polling", listOf("vehStatusReqType" to "2"))
        val status = newStatus(data)
        if (!includeCharge) return status
        val charge = try {
            newCharge(newReading(car, NewServer.CHARGE_PATH, chargeBudgetMs, "Charging status was not available after polling", emptyList()))
        } catch (e: UseOldServer) {
            throw e
        } catch (e: LoginRejectedException) {
            throw e
        } catch (e: TelematicsException) {
            null // the status is good without the optional charging read
        } catch (e: NoSuchElementException) {
            null
        } ?: return status
        // The charging reply can give another range once unplugged: use the status's own.
        val fixed = if (status.rangeKm != null) charge.copy(rangeKm = status.rangeKm) else charge
        return status.copy(charge = fixed)
    }
}
