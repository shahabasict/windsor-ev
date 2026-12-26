package io.windsor.telematics

/** Base error for the MG India telematics client. */
open class TelematicsException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The MG India server rejected the credentials or the account is unauthorized. */
open class LoginRejectedException(message: String) : TelematicsException(message)

/**
 * The server wants a one-time verification code before it will complete the login.
 *
 * A subtype of [LoginRejectedException] so existing catch-clauses still treat it as a rejection,
 * but distinct so a caller can tell "wrong password" from "needs the code texted to the phone" and
 * prompt for the code instead of giving up. [resultCode] is the raw TAP result the server sent, so
 * the exact code can be pinned down once a real challenge is observed.
 */
class OtpRequiredException(message: String, val resultCode: Int? = null) : LoginRejectedException(message)

/**
 * The server no longer honours this session, most often because the same account signed in on
 * another device — MG keeps one session per account, so opening the iSMART phone app ends the
 * box's. The client has already forgotten the token, so the next call signs in afresh; a caller
 * that saved the session should drop its copy too. [code] is the gateway's result code.
 */
class SessionExpiredException(message: String, val code: Int? = null) : TelematicsException(message)

/** The charge poll budget expired without a charging frame (or it's not available for the account). */
class ChargingStatusUnavailableException(message: String) : TelematicsException(message)