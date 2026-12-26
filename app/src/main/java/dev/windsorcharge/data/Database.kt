package dev.windsorcharge.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import dev.windsorcharge.core.CarReading
import dev.windsorcharge.core.ChargeKind
import dev.windsorcharge.core.ChargeSession
import kotlinx.coroutines.flow.Flow

/** One row per successful poll. [source] is the dataset ("mg" or "fake"), [server] who answered. */
@Entity(tableName = "readings", indices = [Index("source", "polledAt")])
data class ReadingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val polledAt: Long,
    val carTime: Long?,
    val soc: Double?,
    val rangeKm: Double?,
    val odometerKm: Double?,
    val auxVoltage: Double?,
    val isPluggedIn: Boolean?,
    val isCharging: Boolean?,
    val powerKw: Double?,
    val chargeRemainingMin: Int?,
    val batteryEnergyKwh: Double?,
    val capacityKwh: Double?,
    val kmSinceLastCharge: Double?,
    val kwhSinceLastCharge: Double?,
    val chargeStartAt: Long?,
    val chargeEndAt: Long?,
    val source: String,
    val server: String?,
)

@Entity(tableName = "charge_sessions", indices = [Index("source", "startAt"), Index("source", "open")])
data class ChargeSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startAt: Long,
    val endAt: Long?,
    val startSoc: Double?,
    val endSoc: Double?,
    val capacityKwh: Double,
    val startOdometerKm: Double?,
    val endOdometerKm: Double?,
    val kwhAdded: Double,
    val avgPowerKw: Double?,
    val peakPowerKw: Double?,
    val powerSamples: Int,
    val fastSamples: Int,
    val kind: String,
    val kmSincePrevCharge: Double?,
    val kwhSincePrevCharge: Double?,
    val socUsedSincePrevCharge: Double?,
    val gapFlag: Boolean,
    val inferred: Boolean,
    val lastReadingAt: Long,
    val open: Boolean,
    val source: String,
)

/** Small key/value facts about syncing: last success, last error, login block, alert memory. */
@Entity(tableName = "app_meta")
data class MetaEntity(@PrimaryKey val key: String, val value: String?)

@Dao
interface WindsorDao {
    @Insert
    suspend fun insertReading(r: ReadingEntity): Long

    @Query("SELECT * FROM readings WHERE source = :source ORDER BY polledAt DESC, id DESC LIMIT 1")
    suspend fun latestReading(source: String): ReadingEntity?

    @Query("SELECT * FROM readings WHERE source = :source ORDER BY polledAt DESC, id DESC LIMIT 1")
    fun latestReadingFlow(source: String): Flow<ReadingEntity?>

    @Insert
    suspend fun insertSession(s: ChargeSessionEntity): Long

    @Update
    suspend fun updateSession(s: ChargeSessionEntity)

    @Query("SELECT * FROM charge_sessions WHERE source = :source AND open = 1 ORDER BY startAt DESC LIMIT 1")
    suspend fun openSession(source: String): ChargeSessionEntity?

    @Query("SELECT * FROM charge_sessions WHERE source = :source AND open = 0 ORDER BY endAt DESC, id DESC LIMIT 1")
    suspend fun latestClosed(source: String): ChargeSessionEntity?

    @Query("SELECT * FROM charge_sessions WHERE source = :source ORDER BY startAt DESC")
    fun sessionsFlow(source: String): Flow<List<ChargeSessionEntity>>

    @Query("SELECT * FROM charge_sessions WHERE source = :source ORDER BY startAt ASC")
    suspend fun allSessions(source: String): List<ChargeSessionEntity>

    @Query("SELECT * FROM charge_sessions WHERE id = :id")
    fun sessionFlow(id: Long): Flow<ChargeSessionEntity?>

    @Query("DELETE FROM readings WHERE source = :source")
    suspend fun deleteReadings(source: String)

    @Query("DELETE FROM charge_sessions WHERE source = :source")
    suspend fun deleteSessions(source: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMeta(m: MetaEntity)

    @Query("SELECT value FROM app_meta WHERE `key` = :key")
    suspend fun meta(key: String): String?

    @Query("SELECT * FROM app_meta")
    fun metaFlow(): Flow<List<MetaEntity>>
}

@Database(
    entities = [ReadingEntity::class, ChargeSessionEntity::class, MetaEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class WindsorDatabase : RoomDatabase() {
    abstract fun dao(): WindsorDao

    companion object {
        fun create(context: Context): WindsorDatabase =
            Room.databaseBuilder(context, WindsorDatabase::class.java, "windsorcharge.db").build()
    }
}

// --- mapping to and from :core ---------------------------------------------------------------

fun ReadingEntity.toCore() = CarReading(
    polledAt = polledAt, carTime = carTime, soc = soc, rangeKm = rangeKm, odometerKm = odometerKm,
    auxVoltage = auxVoltage, isPluggedIn = isPluggedIn, isCharging = isCharging, powerKw = powerKw,
    chargeRemainingMin = chargeRemainingMin, batteryEnergyKwh = batteryEnergyKwh, capacityKwh = capacityKwh,
    kmSinceLastCharge = kmSinceLastCharge, kwhSinceLastCharge = kwhSinceLastCharge,
    chargeStartAt = chargeStartAt, chargeEndAt = chargeEndAt, source = source, server = server,
)

fun CarReading.toEntity() = ReadingEntity(
    polledAt = polledAt, carTime = carTime, soc = soc, rangeKm = rangeKm, odometerKm = odometerKm,
    auxVoltage = auxVoltage, isPluggedIn = isPluggedIn, isCharging = isCharging, powerKw = powerKw,
    chargeRemainingMin = chargeRemainingMin, batteryEnergyKwh = batteryEnergyKwh, capacityKwh = capacityKwh,
    kmSinceLastCharge = kmSinceLastCharge, kwhSinceLastCharge = kwhSinceLastCharge,
    chargeStartAt = chargeStartAt, chargeEndAt = chargeEndAt, source = source, server = server,
)

fun ChargeSessionEntity.toCore() = ChargeSession(
    id = id, startAt = startAt, endAt = endAt, startSoc = startSoc, endSoc = endSoc, capacityKwh = capacityKwh,
    startOdometerKm = startOdometerKm, endOdometerKm = endOdometerKm, kwhAdded = kwhAdded,
    avgPowerKw = avgPowerKw, peakPowerKw = peakPowerKw, powerSamples = powerSamples, fastSamples = fastSamples,
    kind = runCatching { ChargeKind.valueOf(kind) }.getOrDefault(ChargeKind.UNKNOWN),
    kmSincePrevCharge = kmSincePrevCharge, kwhSincePrevCharge = kwhSincePrevCharge,
    socUsedSincePrevCharge = socUsedSincePrevCharge, gapFlag = gapFlag, inferred = inferred,
    lastReadingAt = lastReadingAt, open = open, source = source,
)

fun ChargeSession.toEntity() = ChargeSessionEntity(
    id = id, startAt = startAt, endAt = endAt, startSoc = startSoc, endSoc = endSoc, capacityKwh = capacityKwh,
    startOdometerKm = startOdometerKm, endOdometerKm = endOdometerKm, kwhAdded = kwhAdded,
    avgPowerKw = avgPowerKw, peakPowerKw = peakPowerKw, powerSamples = powerSamples, fastSamples = fastSamples,
    kind = kind.name, kmSincePrevCharge = kmSincePrevCharge, kwhSincePrevCharge = kwhSincePrevCharge,
    socUsedSincePrevCharge = socUsedSincePrevCharge, gapFlag = gapFlag, inferred = inferred,
    lastReadingAt = lastReadingAt, open = open, source = source,
)
