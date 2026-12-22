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
            // A tailnet route is published with `serve`, a public one with `funnel`.
            val sub = if (route.mode == "funnel") "funnel" else "serve"
            val plan = TailscaleServeCore.applyPlan("tailnet", 8800, saved)
            assertTrue(
                "applyPlan must re-apply ${route.app} (${route.mode}, port ${route.port}): $plan",
                plan.any { it.first() == sub && it.contains(route.port.toString()) },
            )
        }
    }

    @Test
    fun savedRoutesSurviveEvenWhenTheDashboardServeIsOff() {
        val plan = TailscaleServeCore.applyPlan("off", 8800, saved)
        for (route in saved) {
            val sub = if (route.mode == "funnel") "funnel" else "serve"
            assertTrue(
                "turning the dashboard's Serve off must not drop ${route.app}: $plan",
                plan.any { it.first() == sub && it.contains(route.port.toString()) },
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

    @Test
    fun everyRouteIsCommandedAfterTheResetInOrder() {
        val plan = TailscaleServeCore.applyPlan("tailnet", 8800, saved)
        assertEquals(listOf("serve", "reset"), plan.first())
        // The dashboard comes first (it keeps 443), then the saved apps by id.
        assertEquals(
            listOf(
                listOf("serve", "reset"),
                listOf("serve", "--bg", "--yes", "--https", "443", "8800"),
                listOf("funnel", "--bg", "--yes", "--https", "8443", "8080"),
                listOf("serve", "--bg", "--yes", "--https", "8222", "8222"),
            ),
            plan,
        )
    }

    @Test
    fun onlyASavedAppRouteMeansNoDashboardReset() {
        val plan = TailscaleServeCore.applyPlan("off", 8800, saved)
        assertEquals(listOf("serve", "reset"), plan.first())
        assertEquals(3, plan.size)
    }

    @Test
    fun funnelPortsAreAllocatedInOrderUntilExhausted() {
        assertEquals(8443, TailscaleServeCore.allocateFunnelPort(emptyList()))
        assertEquals(8443, TailscaleServeCore.allocateFunnelPort(listOf(443, 8222)))
        assertEquals(10000, TailscaleServeCore.allocateFunnelPort(listOf(443, 8443)))
        assertNull(TailscaleServeCore.allocateFunnelPort(listOf(8443, 10000)))
    }

    @Test
    fun portConflictsAreReportedAndUniquePortsAreNot() {
        assertEquals(emptyList<String>(), TailscaleServeCore.conflicts(saved))
        val shared = saved + TailscaleServeCore.Route("zigbee", "funnel", 8081, 8443)
        assertEquals(listOf("filex, zigbee both use port 8443"), TailscaleServeCore.conflicts(shared))
    }

    @Test
    fun savedAppRoutesAreBuiltFromTheDashboardBody() {
        val body = org.json.JSONObject()
            .put("vaultwarden", "tailnet")
            .put("filex", "funnel")
            .put("immich", "off")
            .put("nosuchapp", "tailnet")
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            body,
            mapOf("vaultwarden" to 8222, "filex" to 8080, "immich" to 2283),
            emptyList(),
        )
        assertNull(error)
        assertEquals(
            listOf(
                TailscaleServeCore.Route("filex", "funnel", 8080, 8443),
                TailscaleServeCore.Route("vaultwarden", "tailnet", 8222, 8222),
            ),
            routes,
        )
    }

    @Test
    fun aSavedFunnelRouteKeepsItsListenPortAndTheNextOneTakesTheFreePort() {
        val current = listOf(TailscaleServeCore.Route("filex", "funnel", 8080, 10000))
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("filex", "funnel").put("immich", "funnel"),
            mapOf("filex" to 8080, "immich" to 2283),
            current,
        )
        assertNull(error)
        assertEquals(
            listOf(
                TailscaleServeCore.Route("filex", "funnel", 8080, 10000),
                TailscaleServeCore.Route("immich", "funnel", 2283, 8443),
            ),
            routes,
        )
    }

    @Test
    fun malformedModesAreTreatedAsOff() {
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("vaultwarden", "bogus").put("filex", 42),
            mapOf("vaultwarden" to 8222, "filex" to 8080),
            saved,
        )
        assertNull(error)
        assertEquals(emptyList<TailscaleServeCore.Route>(), routes)
    }

    @Test
    fun aThirdPublicRouteReportsTheExhaustedPorts() {
        val current = listOf(
            TailscaleServeCore.Route("filex", "funnel", 8080, 8443),
            TailscaleServeCore.Route("immich", "funnel", 2283, 10000),
        )
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("filex", "funnel").put("immich", "funnel").put("zigbee", "funnel"),
            mapOf("filex" to 8080, "immich" to 2283, "zigbee" to 8081),
            current,
        )
        assertEquals(emptyList<TailscaleServeCore.Route>(), routes)
        assertEquals("Only two public app routes fit (ports 8443 and 10000)", error)
    }

    @Test
    fun funnelRoutesOnlyListenOnPublicFunnelPorts() {
        val json = """{"ok":{"mode":"funnel","port":8080,"listen":10000},
            "wrong":{"mode":"funnel","port":8081,"listen":9999},
            "dashboard":{"mode":"funnel","port":8082,"listen":443},
            "bare":{"mode":"funnel","port":8443},
            "tail":{"mode":"tailnet","port":8083,"listen":9999}}"""
        assertEquals(
            listOf(
                TailscaleServeCore.Route("bare", "funnel", 8443, 8443),
                TailscaleServeCore.Route("ok", "funnel", 8080, 10000),
                TailscaleServeCore.Route("tail", "tailnet", 8083, 9999),
            ),
            TailscaleServeCore.parseRoutes(json),
        )
    }

    @Test
    fun appsMissingFromTheInstalledPortMapAreNotSaved() {
        // Dashboard passes only installed apps' ports, so an uninstalled app cannot be pre-saved as public.
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("filex", "funnel").put("immich", "funnel"),
            mapOf("filex" to 8080),
            emptyList(),
        )
        assertNull(error)
        assertEquals(listOf(TailscaleServeCore.Route("filex", "funnel", 8080, 8443)), routes)
    }

    @Test
    fun anAppWhoseFirstRunLoginIsMissingCannotBePublished() {
        for (mode in listOf("tailnet", "funnel", "service")) {
            val (routes, error) = TailscaleServeCore.validateAppRoutes(
                org.json.JSONObject().put("audiobookshelf", mode).put("filex", "tailnet"),
                mapOf("audiobookshelf" to 13378, "filex" to 8080),
                emptyList(),
                mapOf("audiobookshelf" to "Audiobookshelf"),
            )
            assertEquals(emptyList<TailscaleServeCore.Route>(), routes)
            assertEquals(TailscaleServeCore.pendingLoginError("Audiobookshelf"), error)
        }
    }

    @Test
    fun aPendingLoginOnlyBlocksAppsThatAreActuallyRouted() {
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("audiobookshelf", "off").put("filex", "funnel"),
            mapOf("audiobookshelf" to 13378, "filex" to 8080),
            emptyList(),
            mapOf("audiobookshelf" to "Audiobookshelf"),
        )
        assertNull(error)
        assertEquals(listOf(TailscaleServeCore.Route("filex", "funnel", 8080, 8443)), routes)
    }

    @Test
    fun serviceRoutesGetTheirOwnNamesAndCommands() {
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("jellyfin", "service").put("filex", "service"),
            mapOf("jellyfin" to 8096, "filex" to 8080),
            emptyList(),
            takenNames = listOf("svc:jellyfin", "filex.tail1.ts.net"),
        )
        assertNull(error)
        // A taken Service name and a device hostname both force the next suffix.
        assertEquals(
            listOf(
                TailscaleServeCore.Route("filex", "service", 8080, 443, "svc:filex-2"),
                TailscaleServeCore.Route("jellyfin", "service", 8096, 443, "svc:jellyfin-2"),
            ),
            routes,
        )
        // The allocated name survives the Settings JSON round-trip.
        assertEquals(routes, TailscaleServeCore.parseRoutes(TailscaleServeCore.routesJson(routes)))
        // Each Service configures its own host endpoint and advertises it; 443 never conflicts.
        assertEquals(
            listOf(
                listOf("serve", "--bg", "--yes", "--service=svc:filex-2", "--https=443", "127.0.0.1:8080"),
                listOf("serve", "advertise", "svc:filex-2"),
                listOf("serve", "--bg", "--yes", "--service=svc:jellyfin-2", "--https=443", "127.0.0.1:8096"),
                listOf("serve", "advertise", "svc:jellyfin-2"),
            ),
            TailscaleServeCore.applyPlan("off", 8800, routes).drop(1),
        )
        assertEquals(emptyList<String>(), TailscaleServeCore.conflicts(routes))
    }

    @Test
    fun twoAppsNeverAllocateTheSameServiceName() {
        // "jellyfin" takes the -2 suffix, so app id "jellyfin-2" must move past it.
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("jellyfin", "service").put("jellyfin-2", "service"),
            mapOf("jellyfin" to 8096, "jellyfin-2" to 8097),
            emptyList(),
            takenNames = listOf("svc:jellyfin"),
        )
        assertNull(error)
        assertEquals(listOf("svc:jellyfin-2", "svc:jellyfin-2-2"), routes.map { it.service })
    }

    @Test
    fun aServiceTheAppAlreadyOwnsKeepsItsName() {
        val current = listOf(TailscaleServeCore.Route("jellyfin", "service", 8096, 443, "svc:jellyfin-2"))
        val (routes, error) = TailscaleServeCore.validateAppRoutes(
            org.json.JSONObject().put("jellyfin", "service"),
            mapOf("jellyfin" to 8096),
            current,
            takenNames = listOf("svc:jellyfin", "svc:jellyfin-2"),
        )
        assertNull(error)
        assertEquals(listOf("svc:jellyfin-2"), routes.map { it.service })
    }
}
