package io.windsor.telematics

import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * One deliberate live read against MG, run by hand only after the owner says yes:
 *
 *     MG_PHONE=... MG_PASSWORD=... ./gradlew :telematics:liveProbe -PliveOk=yes
 *
 * At most one login (none when a saved session still works) and one status read, which asks
 * for the status and then the charging status. The session is saved outside the repository in
 * ~/.config/windsorcharge/mg-session.json so the next run reuses it instead of logging in.
 *
 * Prints only non-identifying fields: never the phone, password, tokens, VIN or position.
 */
fun main() {
    val phone = System.getenv("MG_PHONE")
    val password = System.getenv("MG_PASSWORD")
    if (phone.isNullOrBlank() || password.isNullOrBlank()) {
        println("PROBE: set MG_PHONE and MG_PASSWORD in the environment (never in a file in the repo)")
        exitProcess(2)
    }
    val vin = System.getenv("MG_VIN")?.takeIf { it.isNotBlank() }
    val sessionFile = File(System.getProperty("user.home"), ".config/windsorcharge/mg-session.json")
    val saved = loadSession(sessionFile)
    println("PROBE: saved session ${if (saved != null) "found, reusing it" else "not found, will log in once"}")

    val client = MgClient.create(phone, password, vin, saved)
    val code = runBlocking {
        try {
            val reading = client.read(includeCharge = true)
            val s = reading.status
            val c = s.charge
            println("PROBE: ok, server=${reading.server}, logins sent=${client.loginsSent}")
            println("PROBE status: statusTime=${s.statusTime} soc%=${s.fuelLevel} rangeKm=${s.rangeKm} odometerKm=${s.odometerKm} aux12V=${s.auxBatteryVoltage}")
            if (c == null) {
                println("PROBE charge: none (MG sent no charging status for this account/server)")
            } else {
                val kw = c.chargingVoltage * c.chargingCurrent / 1000.0
                println(
                    "PROBE charge: charging=${c.isCharging} pluggedIn=${c.isPluggedIn} soc=${c.soc} rangeKm=${c.rangeKm} " +
                        "V=${c.chargingVoltage} A=${c.chargingCurrent} kW=${"%.2f".format(kw)} energyKwh=${c.batteryEnergyKwh} " +
                        "capacityKwh=${c.totalBatteryCapacityKwh} elapsedS=${c.chargeTimeElapsedS} remainingMin=${c.chargeTimeRemainingMin} " +
                        "start=${c.startTime} end=${c.endTime} kmSinceCharge=${c.distanceSinceLastChargeKm} " +
                        "kwhSinceCharge=${c.powerUsageSinceLastChargeKwh} lastChargeEndKwh=${c.lastChargeEndingPowerKwh} statusTime=${c.statusTime}"
                )
            }
            0
        } catch (e: OtpRequiredException) {
            println("PROBE: STOP. MG wants an SMS code. Ask the owner to turn off two-step login for this account.")
            3
        } catch (e: LoginRejectedException) {
            println("PROBE: STOP. Login rejected (${e.message}). Do not retry for at least 6 hours. Tell the owner.")
            4
        } catch (e: VehicleUnreachableException) {
            println("PROBE: the car did not answer in time (${e.message}). Not an error in the client.")
            5
        } catch (e: TelematicsException) {
            println("PROBE: failed: ${e::class.simpleName}: ${e.message}")
            6
        } finally {
            saveSession(sessionFile, client.sessionState())
        }
    }
    exitProcess(code)
}

private fun loadSession(file: File): MgSessionState? = try {
    if (!file.exists()) null else {
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        val oldUid = str("oldUid")
        val oldToken = str("oldToken")
        MgSessionState(
            newToken = str("newToken"),
            oldSession = if (oldUid != null && oldToken != null) TelematicsClient.Session(oldUid, oldToken) else null,
            newServerSkippedUntil = (o["newServerSkippedUntil"] as? JsonPrimitive)?.longOrNull ?: 0,
        )
    }
} catch (e: Exception) {
    null
}

private fun saveSession(file: File, state: MgSessionState) {
    file.parentFile.mkdirs()
    val o = JsonObject(
        buildMap {
            state.newToken?.let { put("newToken", JsonPrimitive(it)) }
            state.oldSession?.let { put("oldUid", JsonPrimitive(it.uid)); put("oldToken", JsonPrimitive(it.token)) }
            put("newServerSkippedUntil", JsonPrimitive(state.newServerSkippedUntil))
        }
    )
    file.writeText(o.toString())
    file.setReadable(false, false)
    file.setReadable(true, true)
}
