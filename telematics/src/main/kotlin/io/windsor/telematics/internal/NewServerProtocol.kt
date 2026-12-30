package io.windsor.telematics.internal

// Kotlin port of mg_ismart_india_client/newserver.py (MIT, John Lazarus), v1.6.1.
// MG India's newer server: one signed, encrypted request at a time, with replies that are
// turned into the same Status / ChargeStatus shapes the older server's frames decode to.

import io.windsor.telematics.ChargeStatus
import io.windsor.telematics.Status
import io.windsor.telematics.TelematicsException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal object NewServer {
    const val BASE_URL = "https://gateway.mgindia.co.in/api.app/v1"
    const val REGION = "in"
    const val TENANT_ID = "459771"
    const val USER_AGENT = "Europe/2.1.0 (iPad; iOS 18.5; Scale/2.00)"

    /** The app's own client id and secret, the same for every user. */
    const val LOGIN_AUTHORIZATION = "Basic c3dvcmQ6c3dvcmRfc2VjcmV0"
    const val LOGIN_PATH = "/oauth/token"
    const val LIST_PATH = "/vehicle/list"
    const val STATUS_PATH = "/vehicle/status"
    const val CHARGE_PATH = "/vehicle/charging/status"
    /**
     * Per-request timeout. mg-ismart-india-client uses 15 s; a live test (2026-12-27) saw the first
     * /vehicle/status request to a parked Windsor time out at 15 s twice, so this waits 30 s before
     * calling it a failure. A newer server that is really down is still detected, only later.
     */
    const val REQUEST_TIMEOUT_MS = 30_000L

    const val CODE_CAR_NOT_REACHED = 4
    const val CODE_UNAVAILABLE = 6
    const val CODE_NOT_REGISTERED = 1000036
    val SIGNED_OUT_CODES = setOf(401, 403, 15016)

    const val NO_VALUE = -128L

    const val FORM = "application/x-www-form-urlencoded"
    const val JSON_TYPE = "application/json"

    val MFA_TEXT = Regex("""multi[\s-]?factor|\bmfa\b|\bsms\b|\botp\b|verification code""", RegexOption.IGNORE_CASE)
    val REFUSED_TEXT = Regex("""password|credential|locked|lockout|frozen|attempt|too (many|frequent)""", RegexOption.IGNORE_CASE)
}

/**
 * The newer server cannot serve this call. Internal: callers of [io.windsor.telematics.MgClient]
 * never see it. [timedOut] is true when no answer came in time, [clientError] when it was an
 * HTTP 4xx that could not be read, and [outage] false when the server works but does not serve
 * this account or car.
 */
internal class UseOldServer(
    message: String,
    val timedOut: Boolean = false,
    val clientError: Boolean = false,
    val outage: Boolean = true,
    cause: Throwable? = null,
) : TelematicsException(message, cause)

internal data class Reply(
    val code: Int,
    val message: String? = null,
    val data: JsonElement? = null,
    val eventId: String? = null,
    val signedOut: Boolean = false,
)

/** What the newer server's transport needs: a method, no redirects, and typed I/O failures. */
internal interface NewTransport {
    /** @throws IOException on connection failures; [SocketTimeoutException] when no answer came. */
    fun send(method: String, url: String, body: String?, headers: Map<String, String>): HttpResponse
}

internal class NewServerHttp(timeoutMs: Long = NewServer.REQUEST_TIMEOUT_MS) : NewTransport {
    private val client = OkHttpClient.Builder()
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override fun send(method: String, url: String, body: String?, headers: Map<String, String>): HttpResponse {
        val contentType = headers["Content-Type"] ?: "application/json"
        val requestBody = body?.toRequestBody(contentType.toMediaType())
            ?: if (method == "POST") ByteArray(0).toRequestBody(null) else null
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .method(method, requestBody)
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val map = response.headers.toMultimap().mapKeys { it.key.lowercase() }.mapValues { it.value.last() }
            return HttpResponse(response.code, map, text)
        }
    }
}

// --- signing and encryption ------------------------------------------------------------------

private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 0x0F])
    }
}

private fun hmacSha256Hex(key: String, data: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    return hex(mac.doFinal(data.toByteArray(Charsets.UTF_8)))
}

/** APP-VERIFICATION-STRING with the (encrypted) body included, as the newer server signs it. */
internal fun gatewaySignature(path: String, timestamp: String, contentType: String, body: String): String {
    val part1 = md5Hex(path)
    val part2 = md5Hex(part1 + timestamp + "1" + contentType)
    val key = md5Hex(part2 + timestamp)
    return hmacSha256Hex(key, path + timestamp + "1" + contentType + body)
}

/** Encrypts a request body; [signedPath] is the same string that gets signed. */
internal fun encryptGatewayBody(body: String, signedPath: String, timestamp: String, contentType: String): String {
    val key = md5Hex(md5Hex(signedPath) + timestamp + "1" + contentType)
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.hexToBytes(), "AES"), IvParameterSpec(md5Hex(timestamp).hexToBytes()))
    return hex(cipher.doFinal(body.toByteArray(Charsets.UTF_8)))
}

/** Python's urlencode for str values (quote_plus). */
internal fun urlEncode(params: List<Pair<String, String>>): String =
    params.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }

internal fun sha1Hex(value: String): String =
    hex(MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8)))

internal fun hashVin(vin: String): String = sha256Hex(vin)

internal fun loginForm(phone: String, password: String, nowSec: Long): List<Pair<String, String>> = listOf(
    "grant_type" to "password",
    "username" to phone,
    "password" to sha1Hex(password),
    "scope" to "all",
    "deviceId" to "simulator${"*".repeat(45)}$nowSec###com.saicmotor.europecar",
    "deviceType" to "0",
    "language" to "EN",
    "loginType" to "1",
    "countryCode" to "91",
)

// --- one request -----------------------------------------------------------------------------

private val json = Json { ignoreUnknownKeys = true }

/**
 * Sends one request. Throws [UseOldServer] when the server itself fails.
 *
 * @param form a login form (sent with the app's Basic authorization), else a signed-in GET.
 */
internal fun newServerCall(
    transport: NewTransport,
    method: String,
    path: String,
    token: String?,
    nowMs: Long,
    params: List<Pair<String, String>>? = null,
    form: List<Pair<String, String>>? = null,
    eventId: String? = null,
): Reply {
    val target = if (!params.isNullOrEmpty()) "$path?${urlEncode(params)}" else path
    val contentType = if (form != null) NewServer.FORM else NewServer.JSON_TYPE
    var content = if (form != null) urlEncode(form) else ""
    val timestamp = nowMs.toString()
    val signed = "$target${NewServer.TENANT_ID}${token.orEmpty()}app"
    if (content.isNotEmpty()) content = encryptGatewayBody(content, signed, timestamp, contentType)
    val headers = linkedMapOf(
        "User-Agent" to NewServer.USER_AGENT,
        "Content-Type" to "$contentType;charset=utf-8",
        "Accept" to "application/json",
        "REGION" to NewServer.REGION,
        "tenant-id" to NewServer.TENANT_ID,
        "User-Type" to "app",
        "APP-SEND-DATE" to timestamp,
        "APP-CONTENT-ENCRYPTED" to "1",
        "APP-LANGUAGE-TYPE" to "en",
        "APP-VERIFICATION-STRING" to gatewaySignature(signed, timestamp, contentType, content),
        "ORIGINAL-CONTENT-TYPE" to contentType,
    )
    if (token != null) headers["blade-auth"] = token
    if (form != null) headers["Authorization"] = NewServer.LOGIN_AUTHORIZATION
    if (eventId != null) headers["event-id"] = eventId

    val response = try {
        transport.send(method, NewServer.BASE_URL + target, content.ifEmpty { null }, headers)
    } catch (e: SocketTimeoutException) {
        throw UseOldServer("No answer from MG's newer server", timedOut = true, cause = e)
    } catch (e: java.io.InterruptedIOException) {
        throw UseOldServer("No answer from MG's newer server", timedOut = true, cause = e)
    } catch (e: ConnectException) {
        throw UseOldServer("No connection to MG's newer server", cause = e)
    } catch (e: UnknownHostException) {
        throw UseOldServer("No connection to MG's newer server", cause = e)
    } catch (e: NoRouteToHostException) {
        throw UseOldServer("No connection to MG's newer server", cause = e)
    } catch (e: IOException) {
        throw UseOldServer("No answer from MG's newer server", cause = e)
    }
    val status = response.status
    if (status == 404 || status >= 500) throw UseOldServer("MG's newer server answered HTTP $status")
    val signedOut = status in setOf(401, 403) && form == null // a login has no session to lose
    val unreadable = { UseOldServer("The answer of MG's newer server could not be read", clientError = status >= 400) }
    val text = response.body.trim()
    val payload: JsonElement = try {
        val plain = if (text.startsWith("{")) text else decryptGatewayBody(
            text,
            response.header("app-send-date").orEmpty(),
            response.header("original-content-type") ?: NewServer.JSON_TYPE,
        )
        json.parseToJsonElement(plain)
    } catch (e: Exception) {
        if (signedOut) return Reply(status, signedOut = true)
        throw unreadable()
    }
    val obj = payload as? JsonObject
    val code = (obj?.get("code") as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    if (obj == null || code == null) {
        if (signedOut) return Reply(status, signedOut = true)
        throw unreadable()
    }
    val data = obj["data"]?.takeUnless { it is JsonNull }
    val reply = Reply(
        code = code,
        message = (obj["message"] as? JsonPrimitive)?.contentOrNull,
        data = data,
        eventId = response.header("event-id"),
        signedOut = signedOut || code in NewServer.SIGNED_OUT_CODES,
    )
    if (code == 0 && data == null && reply.eventId.isNullOrEmpty() && (eventId == null || eventId == "0")) {
        throw unreadable() // neither an answer nor a way to ask for it
    }
    return reply
}

// --- replies -> models -----------------------------------------------------------------------

/** The reply's data without the fields that hold no value (null or -128). */
internal fun clean(value: JsonElement?): JsonObject {
    if (value !is JsonObject) return JsonObject(emptyMap())
    return JsonObject(
        value.entries
            .filter { (_, item) -> item !is JsonNull && !(item is JsonPrimitive && !item.isString && item.longOrNull == NewServer.NO_VALUE) }
            .associate { (key, item) -> key to (if (item is JsonObject) clean(item) else item) }
    )
}

private fun JsonObject.block(name: String): JsonObject = this[name] as? JsonObject ?: JsonObject(emptyMap())

private fun JsonObject.num(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }

private fun JsonObject.flag(key: String): Boolean? {
    val p = this[key] as? JsonPrimitive ?: return null
    p.booleanOrNull?.let { if (!p.isString) return it }
    return when (p.longOrNull) { 0L -> false; 1L -> true; else -> null }
}

private fun truthy(v: Long?): Boolean = v != null && v != 0L

/**
 * True for a reply that carries placeholders instead of a reading. [nowSec] is null for a saved
 * reading, whose time is not reliable.
 */
internal fun isFiller(data: JsonObject, nowSec: Long?): Boolean {
    val fields = data.block("basicVehicleStatus").ifEmpty { data.block("chargingStatus") }
    if (listOf("fuelRange", "fuelRangeElec", "mileage").none { truthy(fields.num(it)) }) return true
    if (fields.num("interiorTemperature") == -40L || fields.num("exteriorTemperature") == -40L) return true
    val measured = data.num("statusTime")
    return nowSec != null && !(measured != null && measured in (nowSec - 24 * 3600)..(nowSec + 5 * 60))
}

private fun JsonObject.ifEmpty(other: () -> JsonObject): JsonObject = if (isEmpty()) other() else this

private fun intIn(v: Long?, min: Long, max: Long): Int? = v?.takeIf { it in min..max }?.toInt()

/**
 * A cleaned status reply as a [Status], mapped like the older server's status frame
 * (newserver.old_status + client.parse_status). GPS is left out on purpose: this app never
 * needs the car's position, so it never decodes it.
 */
internal fun newStatus(data: JsonObject): Status {
    val b = data.block("basicVehicleStatus")
    val locked = b.flag("lockStatus")
    val doors = listOf("driverDoor", "passengerDoor", "rearLeftDoor", "rearRightDoor", "bootStatus", "bonnetStatus").map { b.flag(it) }
    val passengerWindow = b.flag("passengerWindow")
    val rearLeftWindow = b.flag("rearLeftWindow")
    val rearRightWindow = b.flag("rearRightWindow")
    var driverWindow = b.flag("driverWindow")
    // The known false "driver window open" of a closed, locked car (see parse_status).
    if (driverWindow == true && locked == true &&
        (doors + listOf(passengerWindow, rearLeftWindow, rearRightWindow)).none { it == true }
    ) driverWindow = false
    val climate = b.num("remoteClimateStatus")
    return Status(
        statusTime = data.num("statusTime")?.toInt(),
        locked = locked,
        driverDoorOpen = doors[0],
        passengerDoorOpen = doors[1],
        rearLeftDoorOpen = doors[2],
        rearRightDoorOpen = doors[3],
        bootOpen = doors[4],
        bonnetOpen = doors[5],
        driverWindowOpen = driverWindow,
        passengerWindowOpen = passengerWindow,
        rearLeftWindowOpen = rearLeftWindow,
        rearRightWindowOpen = rearRightWindow,
        sunroofOpen = b.flag("sunroofStatus"),
        climateRunning = climate?.let { it == 2L || it == 3L },
        interiorTemperature = intIn(b.num("interiorTemperature"), -60, 90),
        exteriorTemperature = intIn(b.num("exteriorTemperature"), -60, 90),
        fuelLevel = intIn(b.num("fuelLevelPrc"), 0, 100),
        rangeKm = b.num("fuelRange")?.let { it / 10.0 },
        odometerKm = b.num("mileage")?.let { it / 10.0 },
        auxBatteryVoltage = b.num("batteryVoltage")?.let { it / 10.0 },
        tyreMonitorStatus = intIn(b.num("wheelTyreMonitorStatus"), 0, 255),
        engineStatusRaw = intIn(b.num("engineStatus"), 0, 255),
        powerModeRaw = intIn(b.num("powerMode"), 0, 255),
        currentJourneyId = intIn(b.num("currentJourneyId") ?: b.num("currentJourneyID"), 0, Int.MAX_VALUE.toLong()),
        currentJourneyDistanceRaw = intIn(b.num("currentJourneyDistance"), 0, 65535),
        canBusActive = b.flag("canBusActive"),
        lastCanActivity = b.num("timeOfLastCANBUSActivity")?.toInt(),
        handbrake = b.flag("handBrake"),
        gps = null,
        charge = null,
    )
}

private const val TIME_LEVEL_NA = 0xFFFFL
private const val WORKING_VOLTAGE_FACTOR = 0.25

private fun amps(raw: Long?): Double? = raw?.let { 1000.0 - it * 0.05 }

/**
 * The charging status of a cleaned charging reply (newserver.old_charge + tap.charge_from_fields).
 *
 * @throws NoSuchElementException if the reply does not say whether the car is charging.
 */
internal fun newCharge(data: JsonObject): ChargeStatus {
    val f = data.block("chargingStatus")
    fun need(key: String): Long = f.num(key) ?: throw NoSuchElementException(key)
    val charging = need("chargingState") != 0L
    val pluggedIn = need("chargingGunState") != 0L
    val statusTime = data.num("statusTime") ?: throw NoSuchElementException("statusTime")
    val voltage = f.num("chargingVoltage") ?: 0L
    // An idle car sends a made-up current; without a voltage the current is 0 A (raw 20000).
    val current = if (voltage == 0L) 20000L else f.num("chargingCurrent") ?: 20000L
    // This server keeps counting the duration after the charge has ended. While charging,
    // endTime is still that of the charge before.
    val start = f.num("startTime")
    val end = f.num("endTime")
    var duration = f.num("chargingDuration")
    if (!charging && duration != null && truthy(start) && truthy(end) && end!! > start!!) {
        duration = minOf(duration, end - start)
    }
    val soc = f.num("powerLevelPrc")
    val timeLevel = f.num("chargingTimeLevelPrc")
    return ChargeStatus(
        isCharging = charging,
        isPluggedIn = pluggedIn,
        chargingType = (f.num("chargingType") ?: 0L).toInt(),
        chargingElectricityPhase = f.num("chargingElectricityPhase")?.toInt(),
        soc = soc?.takeIf { it in 0..1000 }?.let { it * 0.1 },
        rangeKm = (f.num("fuelRangeElec") ?: f.num("fuelRange") ?: 0L) * 0.1,
        chargingVoltage = voltage * 0.25,
        chargingCurrent = amps(current)!!,
        batteryEnergyKwh = (f.num("realtimePower") ?: 0L) * 0.1,
        workingVoltage = f.num("workingVoltage")?.let { it * WORKING_VOLTAGE_FACTOR },
        workingCurrent = amps(f.num("workingCurrent")),
        chargeTimeElapsedS = duration?.toInt(),
        startTime = start?.takeIf { it != 0L }?.toInt(),
        endTime = end?.takeIf { it != 0L }?.toInt(),
        chargeTimeRemainingMin = if (timeLevel == null || timeLevel == TIME_LEVEL_NA || !charging) null else timeLevel.toInt(),
        chargingPileId = (f["chargingPileID"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() },
        chargingPileSupplier = (f["chargingPileSupplier"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() },
        odometerKm = (f.num("mileage") ?: 0L) * 0.1,
        distanceSinceLastChargeKm = f.num("mileageSinceLastCharge")?.let { it * 0.1 },
        powerUsageSinceLastChargeKwh = f.num("powerUsageSinceLastCharge")?.let { it * 0.1 },
        mileageOfDayRaw = f.num("mileageOfDay")?.toInt(),
        powerUsageOfDayRaw = f.num("powerUsageOfDay")?.toInt(),
        staticEnergyConsumptionRaw = f.num("staticEnergyConsumption")?.toInt(),
        totalBatteryCapacityKwh = f.num("totalBatteryCapacity")?.let { it * 0.1 },
        lastChargeEndingPowerKwh = f.num("lastChargeEndingPower")?.let { it * 0.1 },
        fotaLowestVoltageRaw = f.num("fotaLowestVoltage")?.toInt(),
        statusTime = statusTime.toInt(),
        extendedData1 = f.num("extendedData1")?.toInt(),
        extendedData2 = f.num("extendedData2")?.toInt(),
        extendedData3 = (f["extendedData3"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() },
        extendedData4 = (f["extendedData4"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() },
        gps = null,
    )
}

/** The vehicles of a /vehicle/list reply (data may be a list or {"vinList": [...]}). */
internal fun vehicleList(data: JsonElement?): List<JsonObject> {
    fun walk(el: JsonElement?): List<JsonElement> = when (el) {
        is JsonArray -> el.toList()
        is JsonObject -> listOf("list", "vehicleList", "vehicles", "vinList", "result")
            .firstNotNullOfOrNull { el[it] as? JsonArray }?.toList()
            ?: (el["data"]?.let { walk(it) } ?: emptyList())
        else -> emptyList()
    }
    return walk(data).filterIsInstance<JsonObject>()
}
