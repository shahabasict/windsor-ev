package dev.windsorcharge.core

import kotlin.math.round

/**
 * Learns the usable battery size from the car (idea from Volta's CapacityLearning, Apache-2.0).
 *
 * The Windsor doesn't send its pack size, but its charging status reports the energy in the pack
 * next to the state of charge, so one reading gives `energy / (soc / 100)`. A Windsor 38 measured
 * this way comes out near 37 kWh, which is more accurate than assuming 38.
 *
 * Readings below 20 % are skipped (a whole-percent SoC is too coarse there), and the median of
 * the last few samples is used, so one odd reading can't move it.
 */
object CapacityLearning {
    const val MIN_SOC_PERCENT = 20.0
    const val MIN_SAMPLES = 3
    const val MAX_SAMPLES = 8

    /** One reading's estimate of the usable capacity, or null when it can't support one. */
    fun sample(socPercent: Double?, energyKwh: Double?): Double? {
        if (socPercent == null || energyKwh == null) return null
        if (energyKwh < 1.0 || socPercent !in MIN_SOC_PERCENT..100.0) return null
        val kwh = energyKwh / (socPercent / 100.0)
        return kwh.takeIf { it.isFinite() && it in 10.0..150.0 }
    }

    /** [samples] with [sample] added, keeping the newest [MAX_SAMPLES]. */
    fun append(samples: List<Double>, sample: Double): List<Double> = (samples + sample).takeLast(MAX_SAMPLES)

    /** The learned capacity (median, to 0.1 kWh) once there are enough samples; null before that. */
    fun learned(samples: List<Double>): Double? {
        if (samples.size < MIN_SAMPLES) return null
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        val median = if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
        return round(median * 10) / 10.0
    }

    /** Samples stored as text in app_meta: "37.1,37.2,37.0". */
    fun parse(text: String?): List<Double> =
        text?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }.orEmpty()

    fun format(samples: List<Double>): String = samples.joinToString(",") { (round(it * 100) / 100.0).toString() }
}
