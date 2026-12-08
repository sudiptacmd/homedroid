package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TailscaleServeCoreTest {
    // The scenario from issue #120: Vaultwarden stays private on the tailnet while a project
    // website is published with Funnel, and both must survive Homedroid re-applying settings.
    private val saved = listOf(
        TailscaleServeCore.Route("vaultwarden", "tailnet", 8222, 8222),
        TailscaleServeCore.Route("filex", "funnel", 8080, 8443),
    )

    @Test
    fun savedAppRoutesAreReappliedWithTheDashboardRoute() {
        for (route in saved) {
            val plan = TailscaleServeCore.applyPlan("tailnet", 8800, saved)
            assertTrue(
                "applyPlan must re-apply ${route.app} (${route.mode}, port ${route.port}): $plan",
                plan.any { it.first() == route.mode && it.contains(route.port.toString()) },
            )
        }
    }

    @Test
    fun savedRoutesSurviveEvenWhenTheDashboardServeIsOff() {
        val plan = TailscaleServeCore.applyPlan("off", 8800, saved)
        for (route in saved) {
            assertTrue(
                "turning the dashboard's Serve off must not drop ${route.app}: $plan",
                plan.any { it.first() == route.mode && it.contains(route.port.toString()) },
            )
        }
    }

    @Test
    fun routesAreRebuiltAfterTheCleanSlateReset() {
        val plan = TailscaleServeCore.applyPlan("funnel", 8800, saved)
        val reset = plan.indexOfFirst { it.getOrNull(1) == "reset" }
        assertTrue("the plan needs a reset before rebuilding routes: $plan", reset >= 0)
        val after = plan.drop(reset + 1)
        assertTrue("no reset may run after routes are rebuilt: $plan", after.none { it.getOrNull(1) == "reset" })
        assertTrue("routes must be rebuilt after the reset: $plan", after.any { it.contains("8222") })
    }

    @Test
    fun nothingDesiredMeansASingleReset() {
        assertEquals(listOf(listOf("serve", "reset")), TailscaleServeCore.applyPlan("off", 8800, emptyList()))
    }

    @Test
    fun dashboardRouteKeepsItsTailnetAndFunnelModes() {
        assertTrue(
            TailscaleServeCore.applyPlan("tailnet", 8800, emptyList()).any { it.first() == "serve" && it.contains("8800") },
        )
        assertTrue(
            TailscaleServeCore.applyPlan("funnel", 8800, emptyList()).any { it.first() == "funnel" && it.contains("8800") },
        )
        assertNull(TailscaleServeCore.dashboardRoute("off", 8800))
        assertEquals(TailscaleServeCore.Route("dashboard", "funnel", 8800, 443), TailscaleServeCore.dashboardRoute("funnel", 8800))
    }

    @Test
    fun savedRoutesRoundTripThroughSettingsJson() {
        // parseRoutes sorts by app id (JSON key order differs between Android and the JVM org.json).
        assertEquals(saved.sortedBy { it.app }, TailscaleServeCore.parseRoutes(TailscaleServeCore.routesJson(saved)))
        assertEquals(emptyList<TailscaleServeCore.Route>(), TailscaleServeCore.parseRoutes(""))
    }

    @Test
    fun malformedRouteEntriesAreDropped() {
        val routes = TailscaleServeCore.parseRoutes(
            """{"vaultwarden":{"mode":"tailnet","port":8222},"bad":{"mode":"nope","port":1000},""" +
                """"worse":{"mode":"funnel","port":0},"empty":{},"broken":"string"}""",
        )
        assertEquals(listOf(TailscaleServeCore.Route("vaultwarden", "tailnet", 8222, 8222)), routes)
    }
}
