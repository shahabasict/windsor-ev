package io.windsor.telematics

import io.windsor.telematics.internal.HttpResponse
import io.windsor.telematics.internal.Transport
import io.windsor.telematics.internal.buildLoginBody
import io.windsor.telematics.internal.encodeLoginApp
import io.windsor.telematics.internal.hexToBytes
import io.windsor.telematics.internal.md5Hex
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class LoginCountingTransport : Transport {
    var loginCalls = 0
    val statusBodies = mutableListOf<String>()
    override fun post(url: String, body: String, headers: Map<String, String>): HttpResponse = when {
        url.contains("ota.mpv21") && statusBodies.isNotEmpty() ->
            HttpResponse(200, emptyMap(), statusBodies.removeAt(0))
        url.contains("ota.mp") -> {
            loginCalls += 1
            HttpResponse(200, emptyMap(), Goldens.get("login_success_response"))
        }
        else -> HttpResponse(404, emptyMap(), "")
    }
    override fun get(url: String, params: Map<String, String>?, headers: Map<String, String>) =
        throw UnsupportedOperationException()
}

/** Answers each gateway call with the next queued JSON, encrypted the way MG's gateway sends it. */
private class GatewayTransport(private val sendDate: String) : Transport {
    var loginCalls = 0
    val gatewayReplies = mutableListOf<String>()
    val gatewayTokens = mutableListOf<String?>()
    override fun post(url: String, body: String, headers: Map<String, String>): HttpResponse {
        loginCalls += 1
        return HttpResponse(200, emptyMap(), Goldens.get("login_success_response"))
    }
    override fun get(url: String, params: Map<String, String>?, headers: Map<String, String>): HttpResponse {
        gatewayTokens.add(headers["APP-LOGIN-TOKEN"])
        return HttpResponse(200, emptyMap(), encryptGateway(gatewayReplies.removeAt(0), sendDate))
    }
}

private fun encryptGateway(json: String, sendDate: String, contentType: String = "application/json"): String {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(
        Cipher.ENCRYPT_MODE,
        SecretKeySpec(md5Hex(sendDate + "1" + contentType).hexToBytes(), "AES"),
        IvParameterSpec(md5Hex(sendDate).hexToBytes()),
    )
    return cipher.doFinal(json.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** What the gateway said on 14 Oct 2026, once the iSMART phone app had signed the same account in. */
private const val SIGNED_IN_ELSEWHERE = """{"code":15016,"message":"Your account is login on other device."}"""

/**
 * Signing in rarely, and telling a code challenge apart from a wrong password.
 *
 * The box restarts on every drive, and a fresh sign-in on every drive is exactly what a
 * verification-code challenge is built to trip. Reusing a saved session is the defence; these pin
 * that a seeded session is used without a network call, and that the code path is carried.
 */
class SessionAndOtpTest {

    private fun client(t: Transport, session: TelematicsClient.Session? = null) =
        TelematicsClient.forTesting(
            phone = "9876543210", password = "secret123", vin = "TESTVIN00000000001",
            clock = { 1750000000L }, transport = t,
        ).also { session?.let(it::restoreSession) }

    @Test
    fun seededSession_skipsLogin() = runTest {
        val net = LoginCountingTransport().apply { statusBodies.add(Goldens.get("status_resp_frame")) }
        val c = client(net, TelematicsClient.Session("uid-from-last-time", "token-from-last-time"))

        c.status()

        assertEquals(0, net.loginCalls, "a seeded session must not sign in again")
    }

    @Test
    fun noSession_signsInOnce_thenExposesIt() = runTest {
        val net = LoginCountingTransport().apply { statusBodies.add(Goldens.get("status_resp_frame")) }
        val c = client(net)
        assertNull(c.currentSession(), "nothing signed in yet")

        c.status()

        assertEquals(1, net.loginCalls)
        val s = assertNotNull(c.currentSession(), "a completed sign-in is exposed to be saved")
        assertTrue(s.token.isNotBlank())
    }

    @Test
    fun clearSession_forcesAFreshLogin() = runTest {
        val net = LoginCountingTransport().apply {
            statusBodies.add(Goldens.get("status_resp_frame"))
            statusBodies.add(Goldens.get("status_resp_frame"))
        }
        val c = client(net, TelematicsClient.Session("u", "t"))
        c.status()
        assertEquals(0, net.loginCalls)

        c.clearSession()
        c.status()

        assertEquals(1, net.loginCalls, "after clearing, the next call signs in")
    }

    /**
     * MG keeps one session per account, so signing in on the phone ends the box's. The gateway says
     * so with code 15016; treated as a passing error, the box retried the dead token on every poll
     * and, because the token is saved, on every boot after — no battery data from then on.
     */
    @Test
    fun signedInElsewhere_endsTheSession_ratherThanRetryingTheDeadToken() = runTest {
        val net = GatewayTransport("1750000000000").apply { gatewayReplies.add(SIGNED_IN_ELSEWHERE) }
        val c = client(net, TelematicsClient.Session("uid-from-last-time", "token-signed-out"))

        val e = assertFailsWith<SessionExpiredException> { c.vehicles() }

        assertEquals(15016, e.code)
        assertNull(c.currentSession(), "the dead token is dropped, so a caller cannot save it again")
        assertEquals(0, net.loginCalls, "signing in again is left to the caller, which persists the result")
    }

    @Test
    fun signedInElsewhere_theNextCallSignsInAfresh() = runTest {
        val net = GatewayTransport("1750000000000").apply {
            gatewayReplies.add(SIGNED_IN_ELSEWHERE)
            gatewayReplies.add("""{"code":0,"data":[{"vin":"TESTVIN00000000001","series":"Windsor"}]}""")
        }
        val c = client(net, TelematicsClient.Session("uid-from-last-time", "token-signed-out"))
        assertFailsWith<SessionExpiredException> { c.vehicles() }

        val vehicles = c.vehicles()

        assertEquals(1, net.loginCalls)
        assertEquals("TESTVIN00000000001", vehicles.single().vin)
        assertNotEquals("token-signed-out", net.gatewayTokens.last(), "the retry carries the new token")
        assertNotNull(c.currentSession(), "the fresh sign-in is exposed to be saved")
    }

    /**
     * An expired token (code 7) is renewed in place. The renewal must be visible, or a caller that
     * saved the old session seeds the dead one on every start and signs in afresh each time —
     * which is what the box did on 15 Oct 2026, once per drive.
     */
    @Test
    fun expiredToken_isRenewedOnce_andTheRenewalIsExposed() = runTest {
        val net = GatewayTransport("1750000000000").apply {
            gatewayReplies.add("""{"code":7,"message":"token expired"}""")
            gatewayReplies.add("""{"code":0,"data":[{"vin":"TESTVIN00000000001","series":"Windsor"}]}""")
        }
        val c = client(net, TelematicsClient.Session("uid-from-last-time", "token-expired"))

        c.vehicles()

        assertEquals(1, net.loginCalls)
        assertNotEquals("token-expired", assertNotNull(c.currentSession()).token)
    }

    /**
     * A server that refuses even a token it has just issued must not be signed into in a loop:
     * that is a burst of logins with no end, the fastest way to an OTP challenge or a lock.
     */
    @Test
    fun expiredEvenAfterRenewal_givesUpRatherThanLooping() = runTest {
        val net = GatewayTransport("1750000000000").apply {
            repeat(5) { gatewayReplies.add("""{"code":7,"message":"token expired"}""") }
        }
        val c = client(net, TelematicsClient.Session("uid-from-last-time", "token-expired"))

        assertFailsWith<TelematicsException> { c.vehicles() }

        assertEquals(1, net.loginCalls, "one renewal, then give up")
        assertEquals(2, net.gatewayTokens.size, "the original call and one retry")
    }

    @Test
    fun otpIsCarriedInTheLoginBody() {
        val without = encodeLoginApp("secret123", "device-abc")
        val with = encodeLoginApp("secret123", "device-abc", otp = "123456")

        assertTrue(with.size > without.size, "the code adds bytes to the login application block")

        val bodyOtp = buildLoginBody("9876543210", "secret123", "device-abc", 1750000000L, "123456")
        val bodyPlain = buildLoginBody("9876543210", "secret123", "device-abc", 1750000000L)
        assertTrue(bodyOtp != bodyPlain, "a login carrying a code is a different frame")
    }

    @Test
    fun otpRequired_isARejection_butDistinct() {
        val e = OtpRequiredException("MG wants a verification code", resultCode = 42)
        assertTrue(e is LoginRejectedException, "existing catch-clauses still treat it as a rejection")
        assertEquals(42, e.resultCode)
    }
}
