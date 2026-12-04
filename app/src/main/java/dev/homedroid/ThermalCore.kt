package dev.homedroid

import kotlin.math.roundToLong

/**
 * Reading the CPU temperature from /sys/class/thermal zones. Pure, so the odd zones real phones have
 * are covered by unit tests ([ThermalCoreTest]); [Metrics] only reads the files.
 *
 * Phones name their zones freely, and some zones that look like a chip sensor are not temperatures at
 * all: a Qualcomm zone named exactly "soc" reports the battery's state of charge in percent, which read as
 * degrees showed a full battery as 99 °C on a cold phone. So a zone is judged by its name and by its value.
 */
object ThermalCore {
    /** Parts of a zone's name that mean it measures the chip. */
    private val CPU_SENSOR = listOf("cpu", "tsens", "soc", "big", "little", "mtktscpu", "exynos")

    /** Parts of a name that mean the zone measures something else, even with a chip word in it. */
    private val NOT_THE_CHIP = listOf("batt", "bms", "charg", "fuel", "gauge", "capacity")

    private val SPLIT = Regex("[^a-z0-9]+")

    private fun words(type: String) = type.trim().lowercase().split(SPLIT).filter { it.isNotEmpty() }

    /** A word that says the zone is a thermal one: "thermal", "therm", "temp", "thmzone", "tz", "usr", "sensor". */
    private fun hasThermalWord(words: List<String>) =
        words.any { "therm" in it || "temp" in it || "thm" in it || "sensor" in it || it == "tz" || it == "usr" }

    /** Whether the zone's name says it measures the chip, before its value is looked at. */
    fun isCpuSensor(type: String): Boolean {
        val t = type.trim().lowercase()
        return CPU_SENSOR.any { it in t } && NOT_THE_CHIP.none { it in t }
    }

    /**
     * A name with the word "soc" and nothing that says it is a thermal zone ("soc", "msm_soc", "pm8998-soc"):
     * on some phones the state of charge, on others the chip's temperature. "soc_thermal" is not ambiguous.
     */
    private fun isAmbiguousSoc(type: String): Boolean {
        val w = words(type)
        return "soc" in w && !hasThermalWord(w)
    }

    /**
     * A zone's temp file as degrees Celsius. Most kernels give thousandths of a degree, some whole degrees;
     * anything outside 5 to 130 °C is a broken reading. Null when it can't be used.
     */
    fun celsius(raw: String): Double? = raw.trim().toDoubleOrNull()?.let(::celsius)

    private fun celsius(raw: Double): Double? =
        (if (raw > 1000) raw / 1000 else raw).takeIf { it in 5.0..130.0 }

    /**
     * The hottest CPU sensor among (zone type, temp file text) pairs, to one decimal; null if there is none.
     * Ambiguous "soc" zones must report in millidegrees to distinguish them from charge gauges.
     */
    fun hottest(zones: List<Pair<String, String>>): Double? =
        zones.mapNotNull { (type, raw) ->
            if (!isCpuSensor(type)) return@mapNotNull null
            val value = raw.trim().toDoubleOrNull() ?: return@mapNotNull null
            if (value <= 1000 && isAmbiguousSoc(type)) return@mapNotNull null
            celsius(value)
        }.maxOrNull()?.let { (it * 10).roundToLong() / 10.0 }
}
