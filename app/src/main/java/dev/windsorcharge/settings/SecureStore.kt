package dev.windsorcharge.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.windsor.telematics.MgSessionState
import io.windsor.telematics.TelematicsClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Credentials(val phone: String, val password: String, val vin: String?)

/**
 * The MG side account's credentials and the MG session tokens, encrypted with a key held in the
 * Android Keystore. Never logged, never backed up (allowBackup is off).
 */
class SecureStore(private val context: Context) {
    private val prefs: SharedPreferences by lazy { open() }
    private val hasCredentialsState = MutableStateFlow(false)

    /** Whether credentials are saved (the values themselves are never exposed as a flow). */
    val hasCredentials: StateFlow<Boolean> = hasCredentialsState.asStateFlow()

    fun init() {
        hasCredentialsState.value = credentials() != null
    }

    private fun open(): SharedPreferences {
        fun create(): SharedPreferences {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                context,
                FILE,
                key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
        return try {
            create()
        } catch (e: Exception) {
            // The keystore key is gone (e.g. after a restore): the old file can't be read. Start over.
            context.deleteSharedPreferences(FILE)
            create()
        }
    }

    fun credentials(): Credentials? {
        val phone = prefs.getString("phone", null) ?: return null
        val password = prefs.getString("password", null) ?: return null
        return Credentials(phone, password, prefs.getString("vin", null))
    }

    /** Saves new credentials and forgets the old account's session. */
    fun saveCredentials(c: Credentials) {
        prefs.edit()
            .putString("phone", c.phone.trim())
            .putString("password", c.password)
            .putString("vin", c.vin?.trim()?.takeIf { it.isNotEmpty() })
            .remove("newToken").remove("oldUid").remove("oldToken").remove("newSkippedUntil").remove("loginTimes")
            .apply()
        hasCredentialsState.value = true
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        hasCredentialsState.value = false
    }

    fun session(): MgSessionState? {
        val newToken = prefs.getString("newToken", null)
        val uid = prefs.getString("oldUid", null)
        val token = prefs.getString("oldToken", null)
        val skipped = prefs.getLong("newSkippedUntil", 0)
        val logins = prefs.getString("loginTimes", null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
        if (newToken == null && (uid == null || token == null) && skipped == 0L && logins.isEmpty()) return null
        return MgSessionState(
            newToken = newToken,
            oldSession = if (uid != null && token != null) TelematicsClient.Session(uid, token) else null,
            newServerSkippedUntil = skipped,
            recentLogins = logins,
        )
    }

    fun saveSession(s: MgSessionState) {
        prefs.edit()
            .putString("newToken", s.newToken)
            .putString("oldUid", s.oldSession?.uid)
            .putString("oldToken", s.oldSession?.token)
            .putLong("newSkippedUntil", s.newServerSkippedUntil)
            .putString("loginTimes", s.recentLogins.joinToString(","))
            .apply()
    }

    fun clearSession() {
        prefs.edit().remove("newToken").remove("oldUid").remove("oldToken").apply()
    }

    private companion object {
        const val FILE = "mg_secure"
    }
}
