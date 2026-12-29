package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CustomAppsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun validatesValidConfigAndConvertsToAppDef() {
        val raw = CustomAppsCore.CustomAppConfig(
            id = "",
            name = "Whoami Demo",
            image = "traefik/whoami:v1.10.3",
            description = "Tiny HTTP echo server",
            port = 8088,
            openable = true,
            env = mapOf("WHOAMI_PORT_NUMBER" to "8088", "API_TOKEN" to "{{secret}}"),
            volumes = listOf(CustomAppsCore.VolumeMount("config", "/config/")),
            storageGuestPath = "/media/",
            entrypoint = emptyList(),
            args = listOf("--port", "8088"),
            workdir = "/app/",
            sysvipc = true,
            registryUser = "alice",
        )
        val validated = CustomAppsCore.validate(raw, CustomAppsCore.RESERVED_IDS + "jellyfin")
        assertEquals("custom-whoami-demo", validated.id)
        assertEquals("/config", validated.volumes.single().guestPath)
        assertEquals("/media", validated.storageGuestPath)
        assertEquals("Whoami Demo data", validated.storageLabel)
        assertEquals("/app", validated.workdir)
        assertTrue(validated.openable)

        val def = CustomAppsCore.toAppDef(validated)
        assertTrue(def.custom)
        assertEquals("custom-whoami-demo", def.id)
        assertEquals(8088, def.port)
        assertEquals("oci-remote", def.update.kind)
        assertEquals(mapOf("server" to "traefik/whoami:v1.10.3"), def.images)
        assertEquals(listOf("custom-whoami-demo-server"), def.serviceNames)
        assertEquals("custom-whoami-demo", def.storageFolder)
        val svc = def.services.single()
        assertEquals(listOf("@data/config" to "/config", "@storage" to "/media"), svc.binds)
        assertEquals("/app", svc.workdir)
        assertTrue(svc.sysvipc)
        assertTrue(svc.replaceCmdWithArgs)
    }

    private val catalog by lazy {
        Apps.parse(listOf(File("src/main/assets/apps.json"), File("app/src/main/assets/apps.json")).first(File::isFile).readText())
    }
    private val sharing = CustomAppsCore.CustomAppConfig(
        id = "", name = "copyparty", image = "copyparty/ac:1.20.29", port = 3923,
        volumes = listOf(CustomAppsCore.VolumeMount("cfg", "/cfg")), sharedLibrary = "Media", sharedLibraryPath = "/media/",
    )

    @Test fun mountsASharedLibraryWithoutOwningIt() {
        val c = CustomAppsCore.validate(sharing)
        val def = CustomAppsCore.toAppDef(c)
        assertEquals(listOf("@data/cfg" to "/cfg", "@library/Media" to "/media"), def.services.single().binds)
        assertEquals("Media", def.usesLibrary)
        // These decide what clear, remove and backup touch: the library must not be the container's own.
        assertNull(def.storagePath)
        assertNull(def.storageShared)
        assertEquals("custom-copyparty", def.storageKey)

        val both = CustomAppsCore.toAppDef(CustomAppsCore.validate(sharing.copy(storageGuestPath = "/w")))
        assertEquals("/w", both.storagePath)
        assertNull(both.storageShared)
        assertEquals(listOf("@data/cfg" to "/cfg", "@storage" to "/w", "@library/Media" to "/media"), both.services.single().binds)

        assertEquals(c, CustomAppsCore.parseStoredList("[${CustomAppsCore.toStoredJson(c)}]").single())
        // Definitions saved before this field existed.
        val old = CustomAppsCore.toStoredJson(c).apply { remove("sharedLibrary"); remove("sharedLibraryPath") }
        assertNull(CustomAppsCore.parseStoredList("[$old]").single().sharedLibrary)
    }

    @Test fun rejectsUnknownLibrariesAndOverlappingPaths() {
        fun fails(c: CustomAppsCore.CustomAppConfig) = assertThrows(IllegalArgumentException::class.java) {
            CustomAppsCore.validate(CustomAppsCore.requireKnownLibrary(c, catalog))
        }
        CustomAppsCore.validate(CustomAppsCore.requireKnownLibrary(sharing, catalog))
        for (key in listOf("media", "jellyfin", "../alpine", "/storage/emulated/0")) fails(sharing.copy(sharedLibrary = key))
        for (path in listOf(null, "", "media", "/etc", "/cfg", "/cfg/media", "/a:b")) fails(sharing.copy(sharedLibraryPath = path))
        fails(sharing.copy(volumes = listOf(CustomAppsCore.VolumeMount("x", "/media/x"))))
        fails(sharing.copy(storageGuestPath = "/media"))
        assertNull(CustomAppsCore.validate(sharing.copy(sharedLibrary = " ")).sharedLibraryPath)
    }

    @Test fun sharedLibrariesFollowTheirModulesStorage() {
        assertEquals(
            listOf(CustomAppsCore.SharedLibrary("Media", "Media library", listOf("Jellyfin", "qBittorrent"))),
            CustomAppsCore.sharedLibraries(catalog) { it.id in setOf("jellyfin", "qbittorrent", "immich") },
        )
        assertTrue(CustomAppsCore.sharedLibraries(catalog) { false }.isEmpty())

        val alpine = File("/data/files/alpine")
        assertEquals(File("/data/files/alpine/media"), Apps.sharedLibraryDir(catalog, "Media", null, alpine))
        assertEquals(File("/storage/AB-CD/Homedroid/Media"), Apps.sharedLibraryDir(catalog, "Media", "/storage/AB-CD/Homedroid/Media", alpine))
        assertNull(Apps.sharedLibraryDir(catalog, "Gone", null, alpine))
        // One storage setting and one Alpine path for every module sharing a library.
        for ((key, apps) in catalog.filter { it.storageShared != null }.groupBy { it.storageShared }) {
            assertEquals("$key", 1, apps.map { it.storagePath }.distinct().size)
            assertTrue("$key", apps.all { it.services.isEmpty() && it.storageKey == key })
        }
    }

    @Test fun deletingALibraryNamesTheContainersThatMountIt() {
        val jellyfin = catalog.first { it.id == "jellyfin" }
        val container = CustomAppsCore.toAppDef(CustomAppsCore.validate(sharing))
        assertTrue(Apps.sharesLibrary(jellyfin, container))
        assertTrue(Apps.sharesLibrary(jellyfin, catalog.first { it.id == "sonarr" }))
        assertFalse(Apps.sharesLibrary(container, jellyfin))
        assertFalse(Apps.sharesLibrary(jellyfin, jellyfin))
        assertFalse(Apps.sharesLibrary(catalog.first { it.id == "immich" }, container))
    }

    @Test fun rejectsReservedIdsBadImagesUnsafeMountsAndBadPorts() {
        val base = CustomAppsCore.CustomAppConfig(id = "my-app", name = "My App", image = "nginx:alpine", port = 8088)

        // A requested id can never name a built-in or core module: it always lands in the custom namespace.
        for (taken in listOf("jellyfin", "ssh", "custom", "custom-jellyfin")) {
            assertTrue(CustomAppsCore.validate(base.copy(id = taken), setOf("jellyfin", "ssh")).id.startsWith("custom-"))
        }
        assertEquals(40, CustomAppsCore.customId("a".repeat(60)).length)
        assertThrows(IllegalArgumentException::class.java) { CustomAppsCore.validate(base.copy(id = "../..")) }

        // A name without Latin letters takes its id from the image.
        assertEquals("custom-nginx", CustomAppsCore.validate(base.copy(id = "", name = "Сервер")).id)

        // Invalid image refs
        for (bad in listOf("", "nginx:alpine; rm -rf /", "../evil:latest", "UPPER/repo:1")) {
            assertThrows("expected rejection for $bad", IllegalArgumentException::class.java) {
                CustomAppsCore.validate(base.copy(image = bad))
            }
        }

        // Low and reserved ports
        for (badPort in listOf(-1, 80, 443, 1023, 8080, 8800, 8801, 70000)) {
            assertThrows("expected rejection for port $badPort", IllegalArgumentException::class.java) {
                CustomAppsCore.validate(base.copy(port = badPort))
            }
        }

        // Unsafe container mount paths
        for (badPath in listOf("/", "/etc", "/etc/passwd", "/proc/self", "/usr/bin", "/mnt/homedroid", "/app/../etc", "relative", "/data:/etc")) {
            assertThrows("expected rejection for mount $badPath", IllegalArgumentException::class.java) {
                CustomAppsCore.validate(base.copy(volumes = listOf(CustomAppsCore.VolumeMount("data", badPath))))
            }
        }

        // Reserved volume name "storage" and colon in registry username
        assertThrows(IllegalArgumentException::class.java) {
            CustomAppsCore.validate(base.copy(volumes = listOf(CustomAppsCore.VolumeMount("storage", "/data"))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CustomAppsCore.validate(base.copy(registryUser = "user:pass"))
        }
    }

    @Test fun resolvesDockerArgvSemanticsCleanly() {
        assertEquals(
            listOf("/whoami", "--port", "80"),
            CustomAppsCore.resolveArgv(listOf("/whoami"), listOf("--port", "80"), null, emptyList()),
        )
        // Custom args replace image CMD while keeping image ENTRYPOINT
        assertEquals(
            listOf("/whoami", "--port", "8088"),
            CustomAppsCore.resolveArgv(listOf("/whoami"), listOf("--port", "80"), null, listOf("--port", "8088")),
        )
        // Custom entrypoint replaces both image ENTRYPOINT and CMD
        assertEquals(
            listOf("/bin/sh", "-c", "echo hi"),
            CustomAppsCore.resolveArgv(listOf("/whoami"), listOf("--port", "80"), listOf("/bin/sh"), listOf("-c", "echo hi")),
        )
    }

    @Test fun roundTripsJsonWithoutLeakingRegistryPassword() {
        val cfg = CustomAppsCore.validate(
            CustomAppsCore.CustomAppConfig(
                id = "custom-echo",
                name = "Echo",
                image = "ghcr.io/org/echo:1.2.3",
                port = 9090,
                env = mapOf("A" to "1"),
                volumes = listOf(CustomAppsCore.VolumeMount("data", "/data")),
                entrypoint = listOf("/echo"),
                args = listOf("--listen", ":9090"),
                workdir = "/srv",
                registryUser = "bot",
                hasRegistryPassword = true,
            ),
        )
        val stored = CustomAppsCore.toStoredJson(cfg)
        assertFalse(stored.has("registryPassword"))
        assertFalse(stored.has("hasRegistryPassword"))
        val editable = CustomAppsCore.toEditableJson(cfg)
        assertTrue(editable.getBoolean("hasRegistryPassword"))
        assertFalse(editable.has("registryPassword"))

        val parsed = CustomAppsCore.parseStoredList("[${stored}]").single()
        assertEquals(cfg.copy(hasRegistryPassword = false), parsed)
    }

    @Test fun parsesDockerRunCommandsAndWarnsOnLowPortsAndHostMounts() {
        val res = CustomAppsCore.parseImport(
            """
            docker run -d --name my-whoami \
              -p 8088:80 \
              -e "WHOAMI_NAME=Phone Server" \
              -v /host/cfg:/config \
              -w /app \
              traefik/whoami:v1.10.3 --port 8088
            """.trimIndent(),
        )
        assertEquals("custom-my-whoami", res.config.id)
        assertEquals("my-whoami", res.config.name)
        assertEquals("traefik/whoami:v1.10.3", res.config.image)
        assertEquals(8088, res.config.port)
        assertEquals(mapOf("WHOAMI_NAME" to "Phone Server"), res.config.env)
        assertEquals(listOf(CustomAppsCore.VolumeMount("config", "/config")), res.config.volumes)
        assertEquals("/app", res.config.workdir)
        assertEquals(listOf("--port", "8088"), res.config.args)
        assertTrue(res.warnings.any { "80" in it.message && "8088" in it.message })
        assertTrue(res.warnings.any { "private app folder" in it.message })
    }

    @Test fun parsesDockerComposeYamlFirstService() {
        val yaml = """
            services:
              whoami:
                image: traefik/whoami:v1.10.3
                container_name: Pocket Whoami
                ports:
                  - "8089:8089"
                environment:
                  WHOAMI_PORT_NUMBER: "8089"
                  WHOAMI_NAME: HomeDroid
                volumes:
                  - whoami_data:/data
                command: ["--port", "8089"]
              second:
                image: redis:7-alpine
        """.trimIndent()
        val res = CustomAppsCore.parseImport(yaml)
        assertEquals("custom-pocket-whoami", res.config.id)
        assertEquals("Pocket Whoami", res.config.name)
        assertEquals("traefik/whoami:v1.10.3", res.config.image)
        assertEquals(8089, res.config.port)
        assertEquals("8089", res.config.env["WHOAMI_PORT_NUMBER"])
        assertEquals("HomeDroid", res.config.env["WHOAMI_NAME"])
        assertEquals(listOf(CustomAppsCore.VolumeMount("whoami_data", "/data")), res.config.volumes)
        assertEquals(listOf("--port", "8089"), res.config.args)
        assertTrue(res.warnings.any { "multiple services" in it.message })
    }

    private val base = CustomAppsCore.CustomAppConfig(id = "", name = "My App", image = "nginx:alpine", port = 8088)

    private fun warned(input: String) = CustomAppsCore.parseImport(input).warnings.map { it.message }

    @Test fun dockerRunNeverDropsAFlagSilently() {
        val dropped = listOf(
            "--privileged", "--cap-add=SYS_ADMIN", "--security-opt seccomp=unconfined", "--device /dev/ttyUSB0",
            "--user 1000:1000", "-u root", "--pid host", "--restart always", "--memory 1g", "-m1g", "--env-file .env",
            "--mount type=bind,src=/,dst=/host", "--something-new", "-P",
        )
        for (flag in dropped) {
            val res = CustomAppsCore.parseImport("docker run $flag nginx:alpine")
            assertEquals(flag, "nginx:alpine", res.config.image)
            assertTrue(flag, res.warnings.isNotEmpty())
        }
        assertTrue(warned("docker run --privileged nginx").single().contains("--privileged is not supported"))
        assertTrue(warned("docker run --network host nginx").single().contains("shares the phone"))
        assertTrue(warned("docker run -v /var/run/docker.sock:/var/run/docker.sock nginx").any { "no Docker" in it })
        assertTrue(warned("docker run -v data:/data:ro nginx").single().startsWith("Read-only"))
        assertTrue(warned("docker run -p 127.0.0.1:8088:8088 nginx").single().contains("every interface"))
        assertTrue(warned("docker run -p 5000:5000/udp nginx").single().contains("not TCP"))
        assertTrue(warned("docker run -p 3000-3005:3000-3005 nginx").single().contains("ranges"))
        assertTrue(warned("docker run -p 3000:3000 -p 3001:3001 nginx").single().contains("Only one port"))
    }

    @Test fun dockerRunReadsAttachedAndAnonymousForms() {
        val res = CustomAppsCore.parseImport("docker run -dit -p8088:8088 -eA=1 -v /data nginx:alpine serve -x")
        assertEquals(8088, res.config.port)
        assertEquals(mapOf("A" to "1"), res.config.env)
        assertEquals(listOf(CustomAppsCore.VolumeMount("data", "/data")), res.config.volumes)
        assertEquals("nginx:alpine", res.config.image)
        assertEquals(listOf("serve", "-x"), res.config.args)
        assertThrows(IllegalArgumentException::class.java) { CustomAppsCore.parseImport("docker run " + "a".repeat(70_000)) }
    }

    @Test fun composeWarnsAboutWhatItDropsAndReadsValidListStyles() {
        val res = CustomAppsCore.parseImport(
            """
            services:
              app:
                image: nginx:alpine
                privileged: true
                network_mode: host
                user: "1000"
                cap_add:
                  - SYS_ADMIN
                depends_on: [db]
                ports:
                - "8088:8088"
                environment: ["A=1"]
                volumes:
                  - type: bind
                    source: /
                    target: /host
                  - ${'$'}{DIR}/cfg:/config
            """.trimIndent(),
        )
        assertEquals(8088, res.config.port)
        assertEquals(mapOf("A" to "1"), res.config.env)
        assertEquals(listOf("/config"), res.config.volumes.map { it.guestPath })
        val text = res.warnings.joinToString("\n") { it.message }
        for (key in listOf("privileged", "host", "user", "cap_add", "depends_on", "long-form volumes", "not filled in", "not mounted")) {
            assertTrue("$key in $text", key in text)
        }
    }

    @Test fun storedDefinitionsAreValidatedAgainAndEnvOrderIsStable() {
        val stored = """[{"id":"../../x","name":"Bad","image":"a b"},{"id":"ok","name":"Ok","image":"nginx","env":{"B":"2","A":"1"}}]"""
        val only = CustomAppsCore.parseStoredList(stored).single()
        assertEquals("custom-ok", only.id)
        assertEquals(listOf("A", "B"), only.env.keys.toList())
        assertEquals(listOf("A", "B"), CustomAppsCore.validate(base.copy(env = linkedMapOf("B" to "2", "A" to "1"))).env.keys.toList())
    }

    @Test fun commandsThatProotOrEnvWouldMisreadAreNeverRun() {
        for (bad in listOf(emptyList(), listOf(""), listOf("-b", "/:/host"), listOf("A=B"))) {
            assertEquals(listOf("/homedroid-image-has-no-usable-command"), CustomAppsCore.safeArgv(bad))
        }
        assertEquals(listOf("/bin/app", "-v", "x=1"), CustomAppsCore.safeArgv(listOf("/bin/app", "-v", "x=1")))
    }

    @Test fun portsAndRegistriesAreCompared() {
        assertNull(CustomAppsCore.portConflict(0, mapOf(0 to "x")))
        assertEquals("Port 8088 is already used by Jellyfin", CustomAppsCore.portConflict(8088, mapOf(8088 to "Jellyfin")))
        assertEquals("docker.io", CustomAppsCore.registryHost("nginx:alpine"))
        assertEquals("docker.io", CustomAppsCore.registryHost("library/nginx@sha256:" + "a".repeat(64)))
        assertEquals("ghcr.io", CustomAppsCore.registryHost("ghcr.io/org/app:1"))
        assertEquals("localhost:5000", CustomAppsCore.registryHost("localhost:5000/app"))
    }

    @Test fun viewerAccessBlocksCustomContainerEndpoints() {
        assertFalse(ViewerAccessCore.allowed("GET", "/api/modules/custom", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("GET", "/api/modules/custom/whoami", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("POST", "/api/modules/custom", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("PUT", "/api/modules/custom/whoami", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("DELETE", "/api/modules/custom/whoami", emptyMap()))
    }
}
