package dev.windsorcharge.data

/** Keys of the app_meta table. Nothing secret lives there (credentials and tokens don't). */
object MetaKeys {
    const val LAST_SUCCESS_AT = "lastSuccessAt"
    const val LAST_ATTEMPT_AT = "lastAttemptAt"
    const val LAST_ERROR = "lastError"
    const val LOGIN_BLOCKED_UNTIL = "loginBlockedUntil"
    const val LOGIN_PROBLEM = "loginProblem"
    const val FAILURES = "consecutiveFailures"
    const val LOW12V_ALERT_AT = "low12vAlertAt"
    const val LOGIN_PROBLEM_SHOWN = "loginProblemShown"
    const val LAST_SERVER = "lastServer"
    const val CAR_CAPACITY = "carCapacityKwh"
    const val CAPACITY_SAMPLES = "capacitySamples"
    const val CAPACITY_LEARNED = "capacityLearnedKwh"
    const val LOGINS_SENT = "loginsSent"
    const val NEXT_POLL_AT = "nextPollAt"
    const val NEXT_POLL_REASON = "nextPollReason"
    const val DEMO_STEP = "demoStep"
    const val DEMO_START_AT = "demoStartAt"

    /** Battery-care memory ([dev.windsorcharge.core.CareState]), kept apart per dataset ("mg"/"fake"). */
    fun care(source: String, key: String) = "care.$source.$key"
}

/** What the UI shows about syncing, read from app_meta. */
data class SyncStatus(
    val lastSuccessAt: Long? = null,
    val lastAttemptAt: Long? = null,
    val lastError: String? = null,
    val loginBlockedUntil: Long? = null,
    val loginProblem: String? = null,
    val consecutiveFailures: Int = 0,
    val lastServer: String? = null,
    val carCapacityKwh: Double? = null,
    val learnedCapacityKwh: Double? = null,
    val loginsSent: Int = 0,
    val nextPollAt: Long? = null,
    val nextPollReason: String? = null,
) {
    companion object {
        fun from(rows: List<MetaEntity>): SyncStatus {
            val m = rows.associate { it.key to it.value }
            return SyncStatus(
                lastSuccessAt = m[MetaKeys.LAST_SUCCESS_AT]?.toLongOrNull(),
                lastAttemptAt = m[MetaKeys.LAST_ATTEMPT_AT]?.toLongOrNull(),
                lastError = m[MetaKeys.LAST_ERROR],
                loginBlockedUntil = m[MetaKeys.LOGIN_BLOCKED_UNTIL]?.toLongOrNull(),
                loginProblem = m[MetaKeys.LOGIN_PROBLEM],
                consecutiveFailures = m[MetaKeys.FAILURES]?.toIntOrNull() ?: 0,
                lastServer = m[MetaKeys.LAST_SERVER],
                carCapacityKwh = m[MetaKeys.CAR_CAPACITY]?.toDoubleOrNull(),
                learnedCapacityKwh = m[MetaKeys.CAPACITY_LEARNED]?.toDoubleOrNull(),
                loginsSent = m[MetaKeys.LOGINS_SENT]?.toIntOrNull() ?: 0,
                nextPollAt = m[MetaKeys.NEXT_POLL_AT]?.toLongOrNull(),
                nextPollReason = m[MetaKeys.NEXT_POLL_REASON],
            )
        }
    }
}

suspend fun WindsorDao.put(key: String, value: Any?) = putMeta(MetaEntity(key, value?.toString()))
suspend fun WindsorDao.long(key: String): Long? = meta(key)?.toLongOrNull()
suspend fun WindsorDao.int(key: String): Int? = meta(key)?.toIntOrNull()
