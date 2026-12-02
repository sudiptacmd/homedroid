package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class ThermalCoreTest {
    private fun hottest(vararg zones: Pair<String, String>, battery: Int? = null) = ThermalCore.hottest(zones.toList(), battery)

    @Test fun aChargeGaugeNamedSocIsNotATemperature() {
        // The case that showed 99 °C on a cold phone: a Qualcomm "soc" zone holds the battery percentage.
        assertEquals(34.0, hottest("soc" to "99", "battery" to "21700", "cpu-0-0-usr" to "34000", "cpu-1-1-usr" to "33500", battery = 99)!!, 0.0)
        assertEquals("with no battery level known", 34.0, hottest("soc" to "99", "cpu-0-0-usr" to "34000")!!, 0.0)
        assertNull("nothing else to read", hottest("soc" to "99", "battery" to "21700", battery = 99))
    }

    @Test fun aSocZoneInThousandthsOfADegreeIsARealTemperature() {
        assertEquals(45.0, hottest("soc" to "45000", "battery" to "21000")!!, 0.0)
        assertEquals(45.0, hottest("msm_soc" to "45000")!!, 0.0)
    }

    @Test fun socZonesThatSayTheyAreThermalCount() {
        assertEquals(41.0, hottest("soc_thermal" to "41000")!!, 0.0)
        assertEquals(41.0, hottest("soc-thermal" to "41000")!!, 0.0)
        assertEquals("a Unisoc style name", 38.0, hottest("soc-thmzone" to "38")!!, 0.0)
        assertEquals("whole degrees", 52.0, hottest("soc-therm" to "52")!!, 0.0)
        assertEquals(41.0, hottest("socthermal-1" to "41000")!!, 0.0)
    }

    @Test fun otherNamesForTheSameThingAreLeftOut() {
        for (type in listOf("msm_soc", "pm8998-soc", "SoC", " soc\n")) {
            assertNull(type, hottest(type to "87"))
        }
        for (type in listOf("battery", "mtktsbattery", "bms", "fuel-gauge", "charger-temp", "cpu-capacity")) {
            assertFalse(type, ThermalCore.isCpuSensor(type))
        }
    }

    @Test fun aChargeGaugeUnderAnotherNameIsCaughtByItsValue() {
        assertNull("57 is the battery level", hottest("cpu0" to "57", battery = 57))
        assertEquals("a different value is a temperature", 57.0, hottest("cpu0" to "57", battery = 58)!!, 0.0)
        assertEquals("a thermal word keeps it even when the numbers match", 57.0, hottest("cpu-thermal" to "57", battery = 57)!!, 0.0)
        assertEquals("thousandths are never a percentage", 57.0, hottest("cpu0" to "57000", battery = 57)!!, 0.0)
    }

    @Test fun typicalQualcommPhone() {
        val zones = arrayOf("aoss0-usr" to "31000", "cpuss-0-usr" to "33200", "cpu-1-0-usr" to "35100", "gpuss-0-usr" to "36000", "battery" to "21700",
            "xo-therm" to "27000", "pa-therm0" to "29000", "soc" to "99", "quiet-therm" to "28000", "tsens_tz_sensor12" to "34400")
        assertEquals(35.1, hottest(*zones, battery = 99)!!, 0.0)
    }

    @Test fun typicalMediaTekPhone() {
        assertEquals(41.5, hottest("mtktscpu" to "41500", "mtktsbattery" to "25000", "mtktspmic" to "30000", "mtktsAP" to "38000", "mtk-thermal" to "33000")!!, 0.0)
    }

    @Test fun typicalExynosOrTensorPhone() {
        assertEquals(45.0, hottest("BIG" to "45000", "MID" to "43000", "LITTLE" to "40000", "G3D" to "41000", "battery" to "27000", "skin" to "30000")!!, 0.0)
        assertEquals(46.0, hottest("exynos-therm" to "46000", "battery" to "27000")!!, 0.0)
    }

    @Test fun kernelsThatGiveWholeDegrees() {
        assertEquals(45.0, hottest("cpu_thermal" to "45")!!, 0.0)
        assertEquals(51.0, hottest("cpu_thermal" to "51", "gpu_thermal" to "55")!!, 0.0)
    }

    @Test fun readsThousandthsAndWholeDegrees() {
        assertEquals(34.5, ThermalCore.celsius("34500\n")!!, 0.0)
        assertEquals(45.0, ThermalCore.celsius("45")!!, 0.0)
        assertEquals(5.0, ThermalCore.celsius("5")!!, 0.0)
        assertEquals(99.9, ThermalCore.celsius("99900")!!, 0.0)
    }

    @Test fun ignoresBrokenReadings() {
        for (raw in listOf("", "n/a", "-1", "0", "4", "131", "500", "150000", "-20000", "x\n")) {
            assertNull(raw, ThermalCore.celsius(raw))
        }
    }

    @Test fun picksTheHottestAndRoundsToOneDecimal() {
        assertEquals(47.9, hottest("cpu-0" to "41234", "cpu-1" to "47851", "tsens_tz_sensor9" to "39000", "battery" to "60000")!!, 0.0)
    }

    @Test fun noCpuSensorMeansNoTemperature() {
        assertNull(ThermalCore.hottest(emptyList()))
        assertNull(hottest("battery" to "21700", "usb" to "25000"))
        assertNull("only unusable readings", hottest("cpu-0" to "oops", "cpu-1" to "-5"))
    }

    @Test fun aBrokenZoneDoesNotHideTheOthers() {
        assertEquals(36.0, hottest("cpu-0" to "junk", "cpu-1" to "36000")!!, 0.0)
    }
}
