package dev.homedroid

import dev.homedroid.WidgetCore.Config
import dev.homedroid.WidgetCore.Metric
import dev.homedroid.WidgetCore.ServicesMode
import dev.homedroid.WidgetCore.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetCoreTest {
    private fun snap(
        running: Boolean = true,
        batteryPercent: Int = 84,
        charging: Boolean = false,
        tempC: Double? = 33.4,
        cpuPercent: Double? = 18.2,
        ramFreeMb: Long = 2048,
        ramTotalMb: Long = 4096,
        storageFreeMb: Long = 12_800,
        storageTotalMb: Long = 64_000,
        serverUptimeS: Long = 3_900,
        phoneUptimeS: Long = 90_000,
        attentionCount: Int = 0,
        totalRestarts: Int = 0,
    ) = Snapshot(
        running = running,
        batteryPercent = batteryPercent,
        charging = charging,
        tempC = tempC,
        cpuPercent = cpuPercent,
        ramFreeMb = ramFreeMb,
        ramTotalMb = ramTotalMb,
        storageFreeMb = storageFreeMb,
        storageTotalMb = storageTotalMb,
        serverUptimeS = serverUptimeS,
        phoneUptimeS = phoneUptimeS,
        attentionCount = attentionCount,
        totalRestarts = totalRestarts,
    )

    @Test
    fun configRoundTripsJsonAndAllowsExplicitEmptyMetrics() {
        val custom = Config(
            metrics = listOf(Metric.SERVER_UPTIME, Metric.ATTENTION, Metric.STORAGE),
            services = ServicesMode.ATTENTION,
            showActions = false,
        )
        assertEquals(custom, Config.parse(custom.toJson()))

        val empty = Config(metrics = emptyList(), services = ServicesMode.NONE, showActions = true)
        assertEquals(empty, Config.parse(empty.toJson()))
    }

    @Test
    fun configParseFallsBackOnBadInputAndSanitizesEntries() {
        assertEquals(Config.DEFAULT, Config.parse(null))
        assertEquals(Config.DEFAULT, Config.parse(""))
        assertEquals(Config.DEFAULT, Config.parse("   "))
        assertEquals(Config.DEFAULT, Config.parse("{not json"))
        assertEquals(Config.DEFAULT, Config.parse("""{"services":"none"}"""))
        assertEquals(Config.DEFAULT, Config.parse("""{"metrics":"battery"}"""))

        val messy = """{"metrics":["unknown",123,"cpu","cpu","ram","temp","storage","restarts"],"services":"bogus"}"""
        val parsed = Config.parse(messy)
        assertEquals(listOf(Metric.CPU, Metric.RAM, Metric.TEMP, Metric.STORAGE), parsed.metrics)
        assertEquals(ServicesMode.ALL, parsed.services)
        assertEquals(true, parsed.showActions)

        assertEquals(false, Config.parse("""{"metrics":["cpu"],"showActions":false}""").showActions)
    }

    @Test
    fun toggleAndMoveRespectBoundsAndMaxMetrics() {
        val full = Config.DEFAULT
        assertSame(full, full.toggle(Metric.STORAGE))

        val reduced = full.toggle(Metric.TEMP)
        assertEquals(listOf(Metric.BATTERY, Metric.CPU, Metric.RAM), reduced.metrics)

        val added = reduced.toggle(Metric.ATTENTION)
        assertEquals(listOf(Metric.BATTERY, Metric.CPU, Metric.RAM, Metric.ATTENTION), added.metrics)

        assertSame(added, added.move(Metric.BATTERY, -1))
        assertSame(added, added.move(Metric.ATTENTION, 1))
        assertSame(added, added.move(Metric.RESTARTS, -1))

        val moved = added.move(Metric.ATTENTION, -2)
        assertEquals(listOf(Metric.BATTERY, Metric.ATTENTION, Metric.CPU, Metric.RAM), moved.metrics)
    }

    @Test
    fun serverUptimeSecondsHandlesStoppedAndClockEdgeCases() {
        assertEquals(-1L, WidgetCore.serverUptimeSeconds(false, 1_000L, 5_000L))
        assertEquals(-1L, WidgetCore.serverUptimeSeconds(true, 0L, 5_000L))
        assertEquals(-1L, WidgetCore.serverUptimeSeconds(true, 10_000L, 5_000L))
        assertEquals(42L, WidgetCore.serverUptimeSeconds(true, 10_000L, 52_500L))
    }

    @Test
    fun formatUptimeCoversAllUnits() {
        assertEquals("—", WidgetCore.formatUptime(-1))
        assertEquals("<1m", WidgetCore.formatUptime(0))
        assertEquals("<1m", WidgetCore.formatUptime(59))
        assertEquals("1m", WidgetCore.formatUptime(60))
        assertEquals("45m", WidgetCore.formatUptime(45 * 60))
        assertEquals("1h 0m", WidgetCore.formatUptime(3_600))
        assertEquals("1h 5m", WidgetCore.formatUptime(65 * 60))
        assertEquals("1d 0h", WidgetCore.formatUptime(86_400))
        assertEquals("1d 1h", WidgetCore.formatUptime(90_000))
    }

    @Test
    fun formatStorageCoversMbGbAndTb() {
        assertEquals("—", WidgetCore.formatStorage(100, 0))
        assertEquals("—", WidgetCore.formatStorage(-1, 1000))
        assertEquals("0 MB", WidgetCore.formatStorage(0, 64_000))
        assertEquals("512 MB", WidgetCore.formatStorage(512, 64_000))
        assertEquals("1.0 GB", WidgetCore.formatStorage(1024, 64_000))
        assertEquals("3.5 GB", WidgetCore.formatStorage(3584, 64_000))
        assertEquals("13 GB", WidgetCore.formatStorage(12_800, 64_000))
        assertEquals("1000 GB", WidgetCore.formatStorage(1_024_000, 2_000_000))
        assertEquals("1.0 TB", WidgetCore.formatStorage(1_048_576, 2_000_000))
    }

    @Test
    fun tilesRenderAllNineMetricsForRunningStoppedAndAlertStates() {
        val healthy = snap()
        assertEquals(WidgetCore.Tile("84%", "Battery", null), WidgetCore.tile(Metric.BATTERY, healthy))
        assertEquals(WidgetCore.Tile("33°", "Temp", null), WidgetCore.tile(Metric.TEMP, healthy))
        assertEquals(WidgetCore.Tile("18%", "CPU", null), WidgetCore.tile(Metric.CPU, healthy))
        assertEquals(WidgetCore.Tile("50%", "Memory", null), WidgetCore.tile(Metric.RAM, healthy))
        assertEquals(WidgetCore.Tile("13 GB", "Free", null), WidgetCore.tile(Metric.STORAGE, healthy))
        assertEquals(WidgetCore.Tile("1h 5m", "Server up", null), WidgetCore.tile(Metric.SERVER_UPTIME, healthy))
        assertEquals(WidgetCore.Tile("1d 1h", "Phone up", null), WidgetCore.tile(Metric.PHONE_UPTIME, healthy))
        assertEquals(WidgetCore.Tile("0", "Attention", null), WidgetCore.tile(Metric.ATTENTION, healthy))
        assertEquals(WidgetCore.Tile("0", "Restarts", null), WidgetCore.tile(Metric.RESTARTS, healthy))

        val alert = snap(batteryPercent = 12, charging = false, tempC = 47.0, attentionCount = 2, totalRestarts = 5)
        assertEquals(WidgetModel.WARN, WidgetCore.tile(Metric.BATTERY, alert).color)
        assertEquals(WidgetModel.WARN, WidgetCore.tile(Metric.TEMP, alert).color)
        assertEquals(WidgetCore.Tile("2", "Attention", WidgetModel.BAD), WidgetCore.tile(Metric.ATTENTION, alert))
        assertEquals(WidgetCore.Tile("5", "Restarts", WidgetModel.WARN), WidgetCore.tile(Metric.RESTARTS, alert))

        val stopped = snap(running = false, attentionCount = 2, totalRestarts = 5)
        assertEquals("—", WidgetCore.tile(Metric.CPU, stopped).value)
        assertEquals("—", WidgetCore.tile(Metric.SERVER_UPTIME, stopped).value)
        assertEquals(WidgetCore.Tile("—", "Attention", null), WidgetCore.tile(Metric.ATTENTION, stopped))
        assertEquals(WidgetCore.Tile("—", "Restarts", null), WidgetCore.tile(Metric.RESTARTS, stopped))

        assertEquals(2, WidgetCore.tiles(healthy, listOf(Metric.BATTERY, Metric.CPU, Metric.RAM), 2).size)
    }

    @Test
    fun smallTilePreservesBatteryTempPairingAndHandlesCustomAndEmpty() {
        val charging = snap(batteryPercent = 84, charging = true, tempC = 31.2)
        assertEquals(WidgetCore.Tile("84%", "⚡ 31°", null), WidgetCore.smallTile(charging, listOf(Metric.BATTERY, Metric.TEMP)))

        val discharging = snap(batteryPercent = 10, charging = false, tempC = 31.2)
        assertEquals(WidgetCore.Tile("10%", "31°", WidgetModel.WARN), WidgetCore.smallTile(discharging, listOf(Metric.BATTERY, Metric.TEMP)))

        assertEquals(WidgetCore.Tile("84%", "Battery", null), WidgetCore.smallTile(snap(), listOf(Metric.BATTERY, Metric.CPU)))
        assertEquals(WidgetCore.Tile("33°", "Temp", null), WidgetCore.smallTile(snap(), listOf(Metric.TEMP, Metric.BATTERY)))
        assertEquals(WidgetCore.Tile("13 GB", "Free", null), WidgetCore.smallTile(snap(), listOf(Metric.STORAGE, Metric.BATTERY)))
        assertEquals(WidgetCore.Tile("1h 5m", "Server up", null), WidgetCore.smallTile(snap(), listOf(Metric.SERVER_UPTIME, Metric.BATTERY)))
        assertNull(WidgetCore.smallTile(snap(), emptyList()))
    }

    @Test
    fun serviceFilteringTitlesMessagesAndSummaries() {
        val rows = listOf(
            WidgetModel.Row("Immich", "crashing", WidgetModel.BAD),
            WidgetModel.Row("Caddy", "running · 2 restarts", WidgetModel.WARN),
            WidgetModel.Row("SSH", "running", WidgetModel.OK),
        )
        assertEquals(3, WidgetCore.filterServices(rows, ServicesMode.ALL).size)
        assertEquals(listOf("Immich", "Caddy"), WidgetCore.filterServices(rows, ServicesMode.ATTENTION).map { it.name })
        assertTrue(WidgetCore.filterServices(rows, ServicesMode.NONE).isEmpty())

        val phones = listOf(
            WidgetModel.phone("Pixel", online = true, battery = 80, tempC = 32.0, charging = false),
            WidgetModel.phone("OldPhone", online = false, battery = -1, tempC = null, charging = false),
        )
        assertEquals(listOf("OldPhone"), WidgetCore.filterServices(phones, ServicesMode.ATTENTION).map { it.name })
        assertTrue(WidgetCore.filterServices(phones, ServicesMode.NONE).isEmpty())

        assertEquals("Services", WidgetCore.largeSectionTitle(ServicesMode.ALL, false))
        assertEquals("Cluster & services", WidgetCore.largeSectionTitle(ServicesMode.ALL, true))
        assertEquals("Needs attention", WidgetCore.largeSectionTitle(ServicesMode.ATTENTION, false))
        assertEquals("Cluster & issues", WidgetCore.largeSectionTitle(ServicesMode.ATTENTION, true))

        assertNull(WidgetCore.largeEmptyMessage(true, ServicesMode.NONE, 0))
        assertEquals("The server is stopped. Start it to bring your apps online.", WidgetCore.largeEmptyMessage(false, ServicesMode.ALL, 0))
        assertEquals("Nothing is running yet. Turn on a module in the dashboard.", WidgetCore.largeEmptyMessage(true, ServicesMode.ALL, 0))
        assertEquals("All 2 services healthy.", WidgetCore.largeEmptyMessage(true, ServicesMode.ATTENTION, 2))
        assertEquals("All 1 service healthy.", WidgetCore.largeEmptyMessage(true, ServicesMode.ATTENTION, 1))
        assertNull(WidgetCore.largeEmptyMessage(true, ServicesMode.ALL, 2))

        assertNull(WidgetCore.mediumSummary(true, rows, ServicesMode.NONE))
        assertNull(WidgetCore.mediumSummary(false, rows, ServicesMode.NONE))
        assertEquals("Server stopped", WidgetCore.mediumSummary(false, rows, ServicesMode.ATTENTION))
        assertEquals("No services turned on", WidgetCore.mediumSummary(true, emptyList(), ServicesMode.ATTENTION))
        assertEquals("2 of 3 need attention", WidgetCore.mediumSummary(true, rows, ServicesMode.ATTENTION))
        assertEquals("All 1 service healthy", WidgetCore.mediumSummary(true, listOf(rows[2]), ServicesMode.ATTENTION))
        assertEquals("2 of 3 services running", WidgetCore.mediumSummary(true, rows, ServicesMode.ALL))
    }

    @Test
    fun largeRowsAdjustsWhenOptionalSectionsAreHidden() {
        val full = WidgetCore.largeRows(300, showMetrics = true, showActions = true)
        val noMetrics = WidgetCore.largeRows(300, showMetrics = false, showActions = true)
        val noActions = WidgetCore.largeRows(300, showMetrics = true, showActions = false)
        val minimal = WidgetCore.largeRows(300, showMetrics = false, showActions = false)

        assertEquals(3, full)
        assertEquals(5, noMetrics)
        assertEquals(4, noActions)
        assertEquals(7, minimal)
        assertEquals(1, WidgetCore.largeRows(100, showMetrics = true, showActions = true))
    }

    @Test
    fun planRestoreMigratesTwoDistinctWidgetsAndLeavesUnrelatedUntouched() {
        val cfgA = Config(
            metrics = listOf(Metric.BATTERY, Metric.SERVER_UPTIME),
            services = ServicesMode.ALL,
            showActions = true,
        )
        val cfgB = Config(
            metrics = listOf(Metric.CPU, Metric.STORAGE, Metric.RESTARTS),
            services = ServicesMode.ATTENTION,
            showActions = false,
        )
        val cfgUnrelated = Config(
            metrics = listOf(Metric.TEMP),
            services = ServicesMode.NONE,
            showActions = false,
        )
        val existing = mapOf(
            10 to cfgA.toJson(),
            20 to cfgB.toJson(),
            99 to cfgUnrelated.toJson(),
        )

        val plan = WidgetCore.planRestore(existing, intArrayOf(10, 20), intArrayOf(101, 102))

        assertEquals(setOf(101, 102), plan.toWrite.keys)
        assertEquals(cfgA, Config.parse(plan.toWrite[101]))
        assertEquals(cfgB, Config.parse(plan.toWrite[102]))
        assertEquals(setOf(10, 20), plan.toDelete)
        assertTrue(99 !in plan.toWrite && 99 !in plan.toDelete)
    }

    @Test
    fun planRestoreHandlesOverlappingChainAndSwapWithoutClobbering() {
        val cfgA = Config(metrics = listOf(Metric.BATTERY), services = ServicesMode.ALL, showActions = true).toJson()
        val cfgB = Config(metrics = listOf(Metric.RAM, Metric.STORAGE), services = ServicesMode.NONE, showActions = false).toJson()
        val existing = mapOf(1 to cfgA, 2 to cfgB)

        val chain = WidgetCore.planRestore(existing, intArrayOf(1, 2), intArrayOf(2, 3))
        assertEquals(mapOf(2 to cfgA, 3 to cfgB), chain.toWrite)
        assertEquals(setOf(1), chain.toDelete)

        val swap = WidgetCore.planRestore(existing, intArrayOf(1, 2), intArrayOf(2, 1))
        assertEquals(mapOf(2 to cfgA, 1 to cfgB), swap.toWrite)
        assertTrue(swap.toDelete.isEmpty())

        val partialSwap = WidgetCore.planRestore(mapOf(1 to cfgA), intArrayOf(1, 2), intArrayOf(2, 1))
        assertEquals(mapOf(2 to cfgA), partialSwap.toWrite)
        assertEquals(setOf(1), partialSwap.toDelete)
    }

    @Test
    fun planRestoreClearsStaleDestinationForUnconfiguredOldWidget() {
        val cfgB = Config(metrics = listOf(Metric.ATTENTION), services = ServicesMode.ATTENTION, showActions = false).toJson()

        val shifted = WidgetCore.planRestore(mapOf(2 to cfgB), intArrayOf(1, 2), intArrayOf(2, 3))
        assertEquals(mapOf(3 to cfgB), shifted.toWrite)
        assertEquals(setOf(2), shifted.toDelete)

        val single = WidgetCore.planRestore(mapOf(2 to cfgB), intArrayOf(1), intArrayOf(2))
        assertTrue(single.toWrite.isEmpty())
        assertEquals(setOf(2), single.toDelete)
    }

    @Test
    fun planRestoreHandlesSameIdInvalidIdsEmptyAndMismatchedLengths() {
        val cfgA = Config(metrics = listOf(Metric.CPU)).toJson()
        val cfgB = Config(metrics = listOf(Metric.STORAGE)).toJson()
        val cfgInvalid = Config(metrics = listOf(Metric.TEMP)).toJson()

        val sameId = WidgetCore.planRestore(mapOf(5 to cfgA), intArrayOf(5), intArrayOf(5))
        assertTrue(sameId.toWrite.isEmpty())
        assertTrue(sameId.toDelete.isEmpty())

        val sameIdDefault = WidgetCore.planRestore(emptyMap(), intArrayOf(6), intArrayOf(6))
        assertTrue(sameIdDefault.toWrite.isEmpty())
        assertTrue(sameIdDefault.toDelete.isEmpty())

        val invalid = WidgetCore.planRestore(
            mapOf(0 to cfgInvalid, -1 to cfgInvalid, 10 to cfgA, 100 to cfgB, 101 to cfgB),
            intArrayOf(0, -1, 10, 100),
            intArrayOf(100, 101, 102, 0),
        )
        assertEquals(mapOf(102 to cfgA), invalid.toWrite)
        assertEquals(setOf(10), invalid.toDelete)

        val emptyOld = WidgetCore.planRestore(mapOf(10 to cfgA), intArrayOf(), intArrayOf(101))
        assertTrue(emptyOld.toWrite.isEmpty())
        assertTrue(emptyOld.toDelete.isEmpty())

        val emptyNew = WidgetCore.planRestore(mapOf(10 to cfgA), intArrayOf(10), intArrayOf())
        assertTrue(emptyNew.toWrite.isEmpty())
        assertTrue(emptyNew.toDelete.isEmpty())

        val mismatched = WidgetCore.planRestore(
            mapOf(10 to cfgA, 30 to cfgB),
            intArrayOf(10, 20, 30),
            intArrayOf(101, 102),
        )
        assertEquals(mapOf(101 to cfgA), mismatched.toWrite)
        assertEquals(setOf(10), mismatched.toDelete)
    }
}
