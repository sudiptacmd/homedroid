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
        assertEquals("whoami-demo", validated.id)
        assertEquals("/config", validated.volumes.single().guestPath)
        assertEquals("/media", validated.storageGuestPath)
        assertEquals("Whoami Demo data", validated.storageLabel)
        assertEquals("/app", validated.workdir)
        assertTrue(validated.openable)

        val def = CustomAppsCore.toAppDef(validated)
        assertTrue(def.custom)
        assertEquals("whoami-demo", def.id)
        assertEquals(8088, def.port)
        assertEquals("oci-remote", def.update.kind)
        assertEquals(mapOf("server" to "traefik/whoami:v1.10.3"), def.images)
        assertEquals(listOf("whoami-demo-server"), def.serviceNames)
        val svc = def.services.single()
        assertEquals(listOf("@data/config" to "/config", "@storage" to "/media"), svc.binds)
        assertEquals("/app", svc.workdir)
        assertTrue(svc.sysvipc)
        assertTrue(svc.replaceCmdWithArgs)
    }

    @Test fun rejectsReservedIdsBadImagesUnsafeMountsAndBadPorts() {
        val base = CustomAppsCore.CustomAppConfig(id = "my-app", name = "My App", image = "nginx:alpine", port = 8088)

        // Built-in or core ID collision
        assertThrows(IllegalArgumentException::class.java) {
            CustomAppsCore.validate(base.copy(id = "jellyfin"), setOf("jellyfin"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CustomAppsCore.validate(base.copy(id = "ssh"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CustomAppsCore.validate(base.copy(id = "custom"))
        }

        // Invalid image refs
        for (bad in listOf("", "nginx:alpine; rm -rf /", "../evil:latest", "UPPER/repo:1")) {
            assertThrows("expected rejection for $bad", IllegalArgumentException::class.java) {
                CustomAppsCore.validate(base.copy(image = bad))
            }
        }

        // Low and reserved ports
        for (badPort in listOf(-1, 80, 443, 1023, 8800, 8801, 70000)) {
            assertThrows("expected rejection for port $badPort", IllegalArgumentException::class.java) {
                CustomAppsCore.validate(base.copy(port = badPort))
            }
        }

        // Unsafe container mount paths
        for (badPath in listOf("/", "/etc", "/etc/passwd", "/proc/self", "/usr/bin", "/mnt/homedroid", "/app/../etc", "relative")) {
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
                id = "echo",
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
        assertEquals("my-whoami", res.config.id)
        assertEquals("my-whoami", res.config.name)
        assertEquals("traefik/whoami:v1.10.3", res.config.image)
        assertEquals(8088, res.config.port)
        assertEquals(mapOf("WHOAMI_NAME" to "Phone Server"), res.config.env)
        assertEquals(listOf(CustomAppsCore.VolumeMount("config", "/config")), res.config.volumes)
        assertEquals("/app", res.config.workdir)
        assertEquals(listOf("--port", "8088"), res.config.args)
        assertTrue(res.warnings.any { "80" in it && "8088" in it })
        assertTrue(res.warnings.any { "app-private" in it })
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
        assertEquals("pocket-whoami", res.config.id)
        assertEquals("Pocket Whoami", res.config.name)
        assertEquals("traefik/whoami:v1.10.3", res.config.image)
        assertEquals(8089, res.config.port)
        assertEquals("8089", res.config.env["WHOAMI_PORT_NUMBER"])
        assertEquals("HomeDroid", res.config.env["WHOAMI_NAME"])
        assertEquals(listOf(CustomAppsCore.VolumeMount("whoami_data", "/data")), res.config.volumes)
        assertEquals(listOf("--port", "8089"), res.config.args)
        assertTrue(res.warnings.any { "multiple services" in it })
    }

    @Test fun envBinaryDetectsUsrBinEnvBinEnvSymlinksAndScratchImages() {
        val scratch = tmp.newFolder("scratch")
        assertNull(Alpine.envBinary(scratch))

        val busybox = tmp.newFolder("busybox")
        File(busybox, "usr/bin").mkdirs()
        // Symlink to a guest-absolute target that does not exist on the host (just like Alpine/BusyBox)
        Files.createSymbolicLink(File(busybox, "usr/bin/env").toPath(), File("/bin/busybox").toPath())
        assertEquals("/usr/bin/env", Alpine.envBinary(busybox))

        val binOnly = tmp.newFolder("binOnly")
        File(binOnly, "bin").mkdirs()
        File(binOnly, "bin/env").writeText("")
        assertEquals("/bin/env", Alpine.envBinary(binOnly))
    }

    @Test fun viewerAccessBlocksCustomContainerEndpoints() {
        assertFalse(ViewerAccessCore.allowed("GET", "/api/modules/custom", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("GET", "/api/modules/custom/whoami", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("POST", "/api/modules/custom", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("PUT", "/api/modules/custom/whoami", emptyMap()))
        assertFalse(ViewerAccessCore.allowed("DELETE", "/api/modules/custom/whoami", emptyMap()))
    }
}
