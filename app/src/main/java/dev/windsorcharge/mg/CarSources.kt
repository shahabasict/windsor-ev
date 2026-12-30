package dev.windsorcharge.mg

import dev.windsorcharge.core.CarReading
import dev.windsorcharge.core.DemoScenario
import dev.windsorcharge.data.MetaKeys
import dev.windsorcharge.data.WindsorDao
import dev.windsorcharge.data.long
import dev.windsorcharge.data.int
import dev.windsorcharge.data.put
import dev.windsorcharge.settings.Credentials
import dev.windsorcharge.settings.SecureStore
import io.windsor.telematics.ChargeStatus
import io.windsor.telematics.MgClient
import io.windsor.telematics.MgReading
import io.windsor.telematics.MgServer
import io.windsor.telematics.VehicleUnreachableException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where readings come from: the real car through MG, or the scripted demo. */
interface CarSource {
    /** Reads the car once. Throws the telematics exceptions on failure. */
    suspend fun read(): CarReading
}

/** Turns what MG sent into a [CarReading]. */
object StatusMapper {
    fun powerKw(c: ChargeStatus): Double =
        if (c.isCharging && c.chargingVoltage > 0) maxOf(0.0, c.chargingVoltage * c.chargingCurrent / 1000.0) else 0.0

    fun toReading(m: MgReading, polledAt: Long): CarReading {
        val s = m.status
        val c = s.charge
        val carTime = (s.statusTime ?: c?.statusTime)?.let { it * 1000L }
        return CarReading(
            polledAt = polledAt,
            carTime = carTime,
            // The charging frame's SoC has a decimal; the status's fuelLevel is a whole percent.
            soc = c?.soc ?: s.fuelLevel?.toDouble(),
            rangeKm = s.rangeKm ?: c?.rangeKm,
            odometerKm = s.odometerKm ?: c?.odometerKm?.takeIf { it > 0 },
            auxVoltage = s.auxBatteryVoltage,
            isPluggedIn = c?.isPluggedIn,
            isCharging = c?.isCharging,
            powerKw = c?.let { powerKw(it) },
            chargeRemainingMin = c?.chargeTimeRemainingMin,
            batteryEnergyKwh = c?.batteryEnergyKwh?.takeIf { it > 0 },
            capacityKwh = c?.totalBatteryCapacityKwh,
            kmSinceLastCharge = c?.distanceSinceLastChargeKm,
            kwhSinceLastCharge = c?.powerUsageSinceLastChargeKwh,
            chargeStartAt = c?.startTime?.let { it * 1000L },
            chargeEndAt = c?.endTime?.let { it * 1000L },
            source = "mg",
            server = when (m.server) { MgServer.NEW -> "new"; MgServer.OLD -> "old" },
        )
    }
}

/**
 * The real car. One [MgClient] per process behind one [Mutex]; the session is saved after every
 * call so a restarted app reuses it instead of spending one of MG's daily logins.
 */
class MgCarSource(private val secure: SecureStore, private val dao: WindsorDao) : CarSource {
    private val mutex = Mutex()
    private var client: MgClient? = null
    private var clientFor: Credentials? = null

    override suspend fun read(): CarReading = mutex.withLock {
        val creds = secure.credentials() ?: throw IllegalStateException("No MG account saved")
        val c = client.takeIf { clientFor == creds } ?: MgClient.create(creds.phone, creds.password, creds.vin, secure.session()).also {
            client = it
            clientFor = creds
        }
        val loginsBefore = c.loginsSent
        try {
            val reading = try {
                c.read(includeCharge = true)
            } catch (e: VehicleUnreachableException) {
                // A deep-sleeping car can miss the first wait: give it a moment and ask once more
                // (mg-windsor-ha's wake retry). Same session, so no extra login.
                delay(WAKE_RETRY_DELAY_MS)
                c.read(includeCharge = true)
            }
            StatusMapper.toReading(reading, System.currentTimeMillis())
        } finally {
            secure.saveSession(c.sessionState())
            val sent = c.loginsSent - loginsBefore
            if (sent > 0) dao.put(MetaKeys.LOGINS_SENT, (dao.int(MetaKeys.LOGINS_SENT) ?: 0) + sent)
        }
    }

    companion object {
        const val WAKE_RETRY_DELAY_MS = 20_000L
    }

    /** Forgets the in-memory client (after sign-out or new credentials). */
    suspend fun reset() = mutex.withLock {
        client = null
        clientFor = null
    }
}

/** Demo mode: plays [DemoScenario] one step per read. Never touches the network. */
class FakeCarSource(private val dao: WindsorDao, private val zone: () -> ZoneId) : CarSource {
    override suspend fun read(): CarReading {
        val start = dao.long(MetaKeys.DEMO_START_AT) ?: demoStart().also { dao.put(MetaKeys.DEMO_START_AT, it) }
        val step = dao.int(MetaKeys.DEMO_STEP) ?: 0
        dao.put(MetaKeys.DEMO_STEP, step + 1)
        return DemoScenario(start).reading(step)
    }

    /** 08:00 two days ago, so a whole loop of the script lies in the past. */
    private fun demoStart(): Long =
        LocalDate.now(zone()).minusDays(2).atTime(LocalTime.of(8, 0)).atZone(zone()).toInstant().toEpochMilli()

    suspend fun reset() {
        dao.put(MetaKeys.DEMO_STEP, null)
        dao.put(MetaKeys.DEMO_START_AT, null)
    }
}
