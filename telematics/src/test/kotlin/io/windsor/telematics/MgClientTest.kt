package io.windsor.telematics

// Kotlin versions of mg-ismart-india-client's tests/test_newserver.py (MIT, John Lazarus),
// using its recorded replies (newserver_replies.json). Only the read paths are ported: this
// project sends no commands.

import io.windsor.telematics.internal.HttpResponse
import io.windsor.telematics.internal.NewTransport
import io.windsor.telematics.internal.Transport
import io.windsor.telematics.internal.encryptGatewayBody
import io.windsor.telematics.internal.gatewaySignature
import io.windsor.telematics.internal.md5Hex
import io.windsor.telematics.internal.newCharge
import io.windsor.telematics.internal.sha1Hex
import io.windsor.telematics.internal.sha256Hex
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

private const val COMET = "MZ7TEST0000000001"
private const val PHONE = "9876543210"
private const val PASSWORD = "secret-Pass"
private const val TOKEN = "synthetic-bearer"
private const val START = 1798202300L

private const val LOGIN = "/oauth/token"
private const val LIST = "/vehicle/list"
private const val STATUS = "/vehicle/status"
private const val CHARGE = "/vehicle/charging/status"

private val REPLIES: JsonObject = Json.parseToJsonElement(
    MgClientTest::class.java.getResource("/newserver_replies.json")!!.readText()
).jsonObject

/** A recorded reply, with [changes] merged into its main block (null removes a field). */
private fun recorded(name: String, changes: Map<String, Long?> = emptyMap(), statusTime: Long? = null): JsonObject {
    val data = REPLIES[name]!!.jsonObject.toMutableMap()
    for (key in listOf("basicVehicleStatus", "chargingStatus")) {
        val block = data[key] as? JsonObject ?: continue
        val merged = block.toMutableMap()
        changes.forEach { (k, v) -> if (v == null) merged.remove(k) else merged[k] = JsonPrimitive(v) }
        data[key] = JsonObject(merged)
    }
    if (statusTime != null) data["statusTime"] = JsonPrimitive(statusTime)
    return JsonObject(data)
}

private sealed interface Scripted {
    data class Data(val data: JsonElement) : Scripted
    data object Pending : Scripted
    data class Code(val code: Int, val message: String?) : Scripted
    data class Http(val status: Int, val text: String = "") : Scripted
    data object Timeout : Scripted
    data object NoConnection : Scripted
}

/** Both MG servers, scripted, on a fake clock. No network. */
private class FakeMg {
    var nowMs = START * 1000
    val new = mutableMapOf<String, MutableList<Scripted>>(
        LOGIN to MutableList(9) { Scripted.Data(buildJsonObject { put("access_token", TOKEN); put("expires_in", 1) }) },
        LIST to MutableList(9) { Scripted.Data(REPLIES["vehicle_list"]!!) },
    )
    /** (path, event id, decrypted body or query) per newer-server request. */
    val calls = mutableListOf<Triple<String, String?, String>>()
    val oldCalls = mutableListOf<String>()

    fun count(path: String) = calls.count { it.first == path }

    private fun encrypted(payload: JsonObject, eventId: String? = null): HttpResponse {
        val stamp = "1798202300000"
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(hexBytes(md5Hex(stamp + "1application/json")), "AES"),
            IvParameterSpec(hexBytes(md5Hex(stamp))),
        )
        val hex = cipher.doFinal(payload.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val headers = mutableMapOf("app-send-date" to stamp, "original-content-type" to "application/json")
        if (eventId != null) headers["event-id"] = eventId
        return HttpResponse(200, headers, hex)
    }

    val newTransport = object : NewTransport {
        override fun send(method: String, url: String, body: String?, headers: Map<String, String>): HttpResponse {
            nowMs += 1000
            val target = url.removePrefix("https://gateway.mgindia.co.in/api.app/v1")
            val path = target.substringBefore("?")
            val kind = headers.getValue("ORIGINAL-CONTENT-TYPE")
            val stamp = headers.getValue("APP-SEND-DATE")
            val signed = "$target" + "459771" + (headers["blade-auth"] ?: "") + "app"
            assertEquals(gatewaySignature(signed, stamp, kind, body ?: ""), headers["APP-VERIFICATION-STRING"])
            assertEquals(path == LOGIN, headers.containsKey("Authorization"))
            assertEquals(path == LOGIN, !headers.containsKey("blade-auth"))
            assertEquals(if (path == LOGIN) "POST" else "GET", method)
            val shown = if (body != null) {
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(hexBytes(md5Hex(md5Hex(signed) + stamp + "1" + kind)), "AES"),
                    IvParameterSpec(hexBytes(md5Hex(stamp))),
                )
                String(cipher.doFinal(hexBytes(body)))
            } else target.substringAfter("?", "")
            calls += Triple(path, headers["event-id"], shown)
            val script = new[path]
            check(!script.isNullOrEmpty()) { "no reply left for $path" }
            return when (val reply = script.removeAt(0)) {
                Scripted.Timeout -> throw SocketTimeoutException("timeout")
                Scripted.NoConnection -> throw ConnectException("refused")
                is Scripted.Http -> HttpResponse(reply.status, emptyMap(), reply.text)
                Scripted.Pending -> encrypted(buildJsonObject { put("code", 0); put("message", "success") }, "ev${calls.size}")
                is Scripted.Code -> encrypted(buildJsonObject { put("code", reply.code); put("message", reply.message) })
                is Scripted.Data -> encrypted(JsonObject(mapOf("code" to JsonPrimitive(0), "message" to JsonPrimitive("success"), "data" to reply.data)))
            }
        }
    }

    /** The older server: always down here, so a test can see whether it was asked. */
    val oldTransport = object : Transport {
        override fun post(url: String, body: String, headers: Map<String, String>): HttpResponse {
            oldCalls += if (url.endsWith("ota.mp")) "login" else "status"
            throw java.io.IOException("fake older server is down")
        }
        override fun get(url: String, params: Map<String, String>?, headers: Map<String, String>): HttpResponse {
            oldCalls += url
            throw java.io.IOException("fake older server is down")
        }
    }

    fun client(vin: String? = null, saved: MgSessionState? = null) = MgClient.forTesting(
        phone = PHONE,
        password = PASSWORD,
        vin = vin,
        saved = saved,
        newTransport = newTransport,
        oldFactory = { TelematicsClient.forTesting(PHONE, PASSWORD, vin, clock = { nowMs / 1000 }, transport = oldTransport) },
        clockMs = { nowMs },
        sleep = { nowMs += it },
    )
}

private fun hexBytes(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

class MgClientTest {

    // --- requests ---------------------------------------------------------------------------

    @Test
    fun `signing and encryption match a working client`() {
        val stamp = "1798202199000"
        val signed = "/vehicle/status?vin=ab&vehStatusReqType=2459771tokapp"
        assertEquals(
            "23868b1243b88d21cdca873c30c7624f05eec63b896547fa157a0b37da4010b4",
            gatewaySignature(signed, stamp, "application/json", ""),
        )
        val form = "application/x-www-form-urlencoded"
        val body = encryptGatewayBody("a=1&b=%2A", "/oauth/token459771app", stamp, form)
        assertEquals("fdb4177bd6d7bc5e6ea10643b5b45810", body)
        assertEquals(
            "f6ab5477e845bc94fa739cbf62ded719aa7a9280e1d5d7bd87832b8e856dc7e7",
            gatewaySignature("/oauth/token459771app", stamp, form, body),
        )
    }

    @Test
    fun `login request`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Data(recorded("comet_live_status")))
        val client = MgClient.forTesting(
            PHONE, "0123456789ABCDEF-longer-than-the-app-allows", null, null,
            mg.newTransport, { error("old server must not be used") }, { mg.nowMs }, { mg.nowMs += it },
        )
        client.read(includeCharge = false)
        val (path, eventId, form) = mg.calls.first()
        assertEquals(LOGIN to null, path to eventId)
        val fields = form.split("&").associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
        assertEquals("simulator" + "*".repeat(45) + "1798202300###com.saicmotor.europecar", fields["deviceId"])
        assertEquals(
            mapOf(
                "grant_type" to "password", "username" to PHONE, "password" to sha1Hex("0123456789ABCDEF"),
                "scope" to "all", "deviceType" to "0", "language" to "EN", "loginType" to "1", "countryCode" to "91",
            ),
            fields - "deviceId",
        )
        assertEquals(1, client.loginsSent)
    }

    @Test
    fun `live reading polls with the event id`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Pending, Scripted.Pending, Scripted.Data(recorded("comet_live_status")))
        val reading = mg.client().read(includeCharge = false)
        assertEquals(100, reading.status.fuelLevel)
        assertEquals(MgServer.NEW, reading.server)
        val polls = mg.calls.filter { it.first == STATUS }
        assertEquals(listOf("0", "ev3", "ev4"), polls.map { it.second })
        assertEquals("vin=${sha256Hex(COMET)}&vehStatusReqType=2", polls[0].third)
        assertEquals((START + 5 + 2 * 3) * 1000, mg.nowMs) // five requests, two waits
        assertTrue(mg.oldCalls.isEmpty())
    }

    // --- readings ---------------------------------------------------------------------------

    @Test
    fun `comet status and charging`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Data(recorded("comet_live_status")))
        mg.new[CHARGE] = mutableListOf(Scripted.Pending, Scripted.Data(recorded("comet_charging_status")))
        val status = mg.client().read(includeCharge = true).status
        assertEquals(1798202199, status.statusTime)
        assertEquals(true, status.locked)
        assertEquals(false, status.driverWindowOpen) // the known false alarm of a closed, locked car
        assertEquals(100, status.fuelLevel)
        assertEquals(200.0, status.rangeKm)
        assertEquals(5043.9, status.odometerKm)
        assertEquals(12.3, status.auxBatteryVoltage)
        assertEquals(19, status.exteriorTemperature)
        assertEquals(1, status.currentJourneyId)
        assertNull(status.gps) // never decoded by this port

        val c = status.charge!!
        assertFalse(c.isCharging)
        assertFalse(c.isPluggedIn)
        assertEquals(100.0, c.soc)
        assertEquals(200.0, c.rangeKm) // the status range, not the 85 km of the charging reply
        assertEquals(0.0, c.chargingVoltage)
        assertEquals(0.0, c.chargingCurrent) // sent as 400 A, with 0 V
        assertEquals(20.6, c.batteryEnergyKwh, 1e-9) // the Comet's fixed-number correction isn't ported (Windsor measures)
        assertEquals(122.5, c.workingVoltage!!, 1e-9)
        assertEquals(0.0, c.workingCurrent!!, 1e-9)
        assertEquals(11462, c.chargeTimeElapsedS)
        assertEquals(1798187948, c.startTime)
        assertEquals(1798199410, c.endTime)
        assertNull(c.chargeTimeRemainingMin) // 2047 while not charging
        assertEquals(5043.9, c.odometerKm, 1e-9)
        assertEquals(0.0, c.distanceSinceLastChargeKm)
        assertEquals(0.0, c.powerUsageSinceLastChargeKwh)
        assertNull(c.totalBatteryCapacityKwh)
        assertEquals(20.6, c.lastChargeEndingPowerKwh!!, 1e-9)
        assertEquals(1798202203, c.statusTime)
        assertTrue(mg.oldCalls.isEmpty())
    }

    @Test
    fun `no value never reaches a field`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Data(recorded("comet_live_status", mapOf("batteryVoltage" to -128L, "fuelLevelPrc" to -128L))))
        val status = mg.client().read(includeCharge = false).status
        assertNull(status.auxBatteryVoltage)
        assertNull(status.fuelLevel)
    }

    @Test
    fun `countdown only while charging`() {
        val charging = recorded("comet_charging_status", mapOf("chargingState" to 1, "chargingGunState" to 1, "chargingTimeLevelPrc" to 95, "chargingVoltage" to 1600, "chargingCurrent" to 19700))
        val c = newCharge(io.windsor.telematics.internal.clean(charging))
        assertEquals(95, c.chargeTimeRemainingMin)
        assertEquals(400.0, c.chargingVoltage)
        assertEquals(15.0, c.chargingCurrent, 1e-9)
        val idle = newCharge(io.windsor.telematics.internal.clean(recorded("comet_charging_status", mapOf("chargingTimeLevelPrc" to 95))))
        assertNull(idle.chargeTimeRemainingMin)
    }

    @Test
    fun `current without a voltage is zero, with a voltage is kept`() {
        for (voltage in listOf(0L, -128L, null)) {
            val c = newCharge(io.windsor.telematics.internal.clean(recorded("comet_charging_status", mapOf("chargingVoltage" to voltage, "chargingCurrent" to 12000))))
            assertEquals(0.0 to 0.0, c.chargingCurrent to c.chargingVoltage)
        }
        val c = newCharge(io.windsor.telematics.internal.clean(recorded("comet_charging_status", mapOf("chargingVoltage" to 480, "chargingCurrent" to 19800))))
        assertEquals(10.0, c.chargingCurrent, 1e-9)
    }

    @Test
    fun `charge duration stops when the charge ends`() {
        data class Case(val state: Long, val start: Long?, val end: Long?, val duration: Long?, val expected: Int?)
        val cases = listOf(
            Case(1, 1798187948, 1798186951, 10508, 10508), // charging: end of the one before
            Case(1, 1798187948, 1798199410, 14255, 14255),
            Case(0, 1798187948, 1798199410, 11924, 11462), // ended, plugged in
            Case(0, 1798187948, 1798199410, 14255, 11462), // unplugged
            Case(0, 1798187948, 1798199410, 19975, 11462),
            Case(0, 1798187948, 1798199410, 0, 0),
            Case(0, 1798187948, 1798199410, null, null),
            Case(0, null, 1798199410, 14255, 14255),
            Case(0, 1798187948, null, 14255, 14255),
            Case(0, 0, 1798199410, 1798200000, 1798200000),
            Case(0, 1798187948, 0, 14255, 14255),
            Case(0, 1798187948, 1798186951, 14255, 14255),
        )
        for (case in cases) {
            val data = recorded(
                "comet_charging_status",
                mapOf("chargingState" to case.state, "startTime" to case.start, "endTime" to case.end, "chargingDuration" to case.duration),
            )
            assertEquals(case.expected, newCharge(io.windsor.telematics.internal.clean(data)).chargeTimeElapsedS, "$case")
        }
    }

    @Test
    fun `failed charging read keeps the status`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Data(recorded("comet_live_status")))
        mg.new[CHARGE] = MutableList(20) { Scripted.Pending }
        val status = mg.client().read(includeCharge = true).status
        assertEquals(100, status.fuelLevel)
        assertNull(status.charge)
    }

    @Test
    fun `filler is asked again once`() = runBlocking {
        val mg = FakeMg()
        val client = mg.client()
        val filler = recorded("comet_live_status", mapOf("fuelRange" to 0, "mileage" to 0))
        mg.new[STATUS] = mutableListOf(Scripted.Data(filler), Scripted.Data(recorded("comet_live_status")))
        assertEquals(200.0, client.read(false).status.rangeKm)
        mg.new[STATUS] = mutableListOf(Scripted.Data(filler), Scripted.Data(filler))
        assertFailsWith<VehicleUnreachableException> { client.read(false) }
        assertEquals(4, mg.count(STATUS))
        assertTrue(mg.oldCalls.isEmpty())
    }

    // --- which server -----------------------------------------------------------------------

    @Test
    fun `an outage switches to the old server for five minutes`() = runBlocking {
        val outages = listOf(
            listOf(Scripted.Code(6, "Service unavailable")),
            listOf(Scripted.NoConnection, Scripted.NoConnection),
            listOf(Scripted.Http(503), Scripted.Http(503)),
            listOf(Scripted.Http(404, "<html>"), Scripted.Http(404, "<html>")),
            listOf(Scripted.Http(200, "<html>"), Scripted.Http(200, "{}")),
            listOf(Scripted.Timeout, Scripted.Timeout),
        )
        for (path in listOf(LOGIN, LIST, STATUS)) for (failures in outages) {
            val mg = FakeMg()
            mg.new[STATUS] = mutableListOf()
            mg.new[path] = (failures + mg.new[path]!!).toMutableList()
            val client = mg.client()
            assertFailsWith<TelematicsException> { client.read(false) } // the fake older server is down
            assertEquals(failures.size, mg.count(path), "$path $failures")
            assertTrue(mg.oldCalls.isNotEmpty())
            val skippedUntil = client.sessionState().newServerSkippedUntil
            assertTrue(skippedUntil - mg.nowMs / 1000 in 290..300, "$path $failures: $skippedUntil")
            val asked = mg.calls.size
            mg.nowMs += 280_000
            assertFailsWith<TelematicsException> { client.read(false) }
            assertEquals(asked, mg.calls.size) // still on the older server
            mg.nowMs += 30_000
            mg.new[STATUS] = mutableListOf(Scripted.Data(recorded("comet_live_status", statusTime = mg.nowMs / 1000 + 3)))
            assertEquals(MgServer.NEW, client.read(false).server)
        }
    }

    @Test
    fun `an account or car it does not have switches for an hour`() = runBlocking {
        val cases = listOf(
            LOGIN to Scripted.Code(1000036, "The account is not registered."),
            LOGIN to Scripted.Code(500, "Something new"),
            LIST to Scripted.Code(1000036, "The account is not registered."),
        )
        for ((path, reply) in cases) {
            val mg = FakeMg()
            mg.new[path] = (listOf(reply) + mg.new[path]!!).toMutableList()
            val client = mg.client()
            assertFailsWith<TelematicsException> { client.read(false) }
            assertTrue(client.sessionState().newServerSkippedUntil - mg.nowMs / 1000 in 3590..3600, "$path $reply")
        }
        // The configured car is not on the newer server's list.
        val mg = FakeMg()
        val client = mg.client(vin = "NOTTHISCAR0000000")
        assertFailsWith<TelematicsException> { client.read(false) }
        assertEquals(0, mg.count(STATUS))
        assertTrue(client.sessionState().newServerSkippedUntil - mg.nowMs / 1000 in 3590..3600)
    }

    @Test
    fun `one failure is not a switch`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Http(503), Scripted.Pending, Scripted.NoConnection, Scripted.Data(recorded("comet_live_status")))
        assertEquals(100, mg.client().read(false).status.fuelLevel)
        assertTrue(mg.oldCalls.isEmpty())
    }

    @Test
    fun `sleeping car never switches`() = runBlocking {
        val mg = FakeMg()
        val client = mg.client()
        mg.new[STATUS] = mutableListOf(Scripted.Code(4, "try later"), Scripted.Data(recorded("comet_live_status")))
        assertEquals(100, client.read(false).status.fuelLevel)
        mg.new[STATUS] = mutableListOf(Scripted.Pending, Scripted.Code(4, "x"), Scripted.Pending, Scripted.Code(4, "x"))
        assertFailsWith<VehicleUnreachableException> { client.read(false) }
        mg.new[STATUS] = (listOf(Scripted.Pending) + List(40) { Scripted.Timeout }).toMutableList()
        val started = mg.nowMs
        assertFailsWith<VehicleUnreachableException> { client.read(false) }
        assertTrue((mg.nowMs - started) / 1000 in 40..55)
        assertTrue(mg.oldCalls.isEmpty())
    }

    @Test
    fun `other codes surface without a switch`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Code(8, "Too many"))
        val err = assertFailsWith<TelematicsException> { mg.client().read(false) }
        assertEquals("MG error code 8", err.message)
        assertTrue(mg.oldCalls.isEmpty())
    }

    // --- login ------------------------------------------------------------------------------

    @Test
    fun `definite login refusal is final and never tried on the old server`() = runBlocking {
        val cases = listOf(
            "Incorrect password. You may have another 2 attempts of the day" to LoginRejectedException::class,
            "The account is locked" to LoginRejectedException::class,
            "Too many attempts" to LoginRejectedException::class,
            "Please enter the SMS code" to OtpRequiredException::class,
            "Multi-factor authentication required" to OtpRequiredException::class,
        )
        for ((message, kind) in cases) {
            val mg = FakeMg()
            mg.new[LOGIN] = mutableListOf(Scripted.Code(500, message))
            val err = assertFailsWith<LoginRejectedException> { mg.client().read(false) }
            assertEquals(kind, err::class, message)
            assertFalse(err.message!!.contains(PASSWORD))
            assertEquals(1, mg.count(LOGIN))
            assertTrue(mg.oldCalls.isEmpty())
        }
    }

    @Test
    fun `signed out logs in and repeats once`() = runBlocking {
        for (signedOut in listOf(Scripted.Http(401), Scripted.Http(403, """{"code": 9}"""), Scripted.Code(401, "x"), Scripted.Code(15016, "x"))) {
            val mg = FakeMg()
            val client = mg.client()
            mg.new[STATUS] = mutableListOf(signedOut, Scripted.Pending, Scripted.Data(recorded("comet_live_status")))
            assertEquals(100, client.read(false).status.fuelLevel)
            assertEquals(2 to 3, mg.count(LOGIN) to mg.count(STATUS))
            mg.new[STATUS] = mutableListOf(signedOut, signedOut)
            assertFailsWith<SessionExpiredException> { client.read(false) }
            assertEquals(3 to 5, mg.count(LOGIN) to mg.count(STATUS))
            assertTrue(mg.oldCalls.isEmpty())
        }
    }

    @Test
    fun `three logins in an hour stop the next one before anything is sent`() = runBlocking {
        val mg = FakeMg()
        val now = mg.nowMs
        val saved = MgSessionState(recentLogins = listOf(now - 50 * 60_000, now - 20 * 60_000, now - 5 * 60_000))
        val err = assertFailsWith<LoginThrottledException> { mg.client(saved = saved).read(false) }
        assertEquals(now + 10 * 60_000, err.retryAtMs) // when the oldest is an hour old
        assertTrue(mg.calls.isEmpty())
        assertTrue(mg.oldCalls.isEmpty())
    }

    @Test
    fun `logins older than an hour don't count, and each answered login is recorded`() = runBlocking {
        val mg = FakeMg()
        val now = mg.nowMs
        mg.new[STATUS] = mutableListOf(Scripted.Data(recorded("comet_live_status")))
        val saved = MgSessionState(recentLogins = listOf(now - 70 * 60_000, now - 65 * 60_000, now - 20 * 60_000))
        val client = mg.client(saved = saved)
        assertEquals(100, client.read(false).status.fuelLevel)
        val logins = client.sessionState().recentLogins
        assertEquals(2, logins.size) // the 20-minute-old one and this one
        assertTrue(logins.last() >= now)
    }

    @Test
    fun `a login that never reached MG is not counted`() = runBlocking {
        val mg = FakeMg()
        mg.new[LOGIN] = mutableListOf(Scripted.NoConnection, Scripted.NoConnection)
        val client = mg.client()
        assertFailsWith<TelematicsException> { client.read(false) } // falls back to the (fake, down) older server
        assertTrue(client.sessionState().recentLogins.isEmpty())
    }

    @Test
    fun `a saved token is reused without logging in`() = runBlocking {
        val mg = FakeMg()
        mg.new[STATUS] = mutableListOf(Scripted.Data(recorded("comet_live_status")))
        val client = mg.client(saved = MgSessionState(newToken = TOKEN))
        assertEquals(100, client.read(false).status.fuelLevel)
        assertEquals(0, mg.count(LOGIN))
        assertEquals(0, client.loginsSent)
        assertEquals(TOKEN, client.sessionState().newToken)
    }
}
