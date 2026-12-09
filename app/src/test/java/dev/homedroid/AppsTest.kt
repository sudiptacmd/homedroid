package dev.homedroid

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AppsTest {
    @Test fun parsesRealCatalogWithValidUpdateSpecs() {
        val file = listOf(File("src/main/assets/apps.json"), File("app/src/main/assets/apps.json")).first(File::isFile)
        val catalog = Apps.parse(file.readText())
        assertEquals(23, catalog.size)

        val byId = catalog.associateBy { it.id }
        assertEquals("apk", byId.getValue("jellyfin").update.kind)
        assertEquals(listOf("jellyfin", "jellyfin-web", "jellyfin-ffmpeg", "fontconfig", "font-dejavu", "harfbuzz"), byId.getValue("jellyfin").update.packages)
        assertEquals("apk", byId.getValue("qbittorrent").update.kind)
        assertEquals("apk", byId.getValue("adguard").update.kind)

        val aria2 = byId.getValue("aria2")
        assertEquals(6800, aria2.port)
        assertFalse(aria2.openable)
        assertEquals("apk", aria2.update.kind)
        assertEquals(listOf("aria2"), aria2.update.packages)

        val mosquitto = byId.getValue("mosquitto")
        assertEquals(18830, mosquitto.port)
        assertFalse(mosquitto.openable)
        assertEquals("apk", mosquitto.update.kind)
        assertEquals(listOf("mosquitto", "mosquitto-clients"), mosquitto.update.packages)
        assertEquals("homedroid", mosquitto.connection?.username)

        val minecraft = byId.getValue("minecraft")
        assertEquals(25565, minecraft.port)
        assertFalse(minecraft.openable)
        assertEquals(setOf("arm64", "amd64"), minecraft.arches.toSet())
        assertEquals("/srv/minecraft", minecraft.storagePath)
        assertEquals("manual", minecraft.update.kind)
        assertNotNull(minecraft.noticePattern!!.find("Review https://aka.ms/MinecraftEULA and set eula=true in the Minecraft folder."))

        val syncthing = byId.getValue("syncthing")
        assertEquals("apk", syncthing.update.kind)
        assertEquals(listOf("syncthing"), syncthing.update.packages)
        assertEquals("/sync", syncthing.storagePath)
        assertNull(syncthing.storageShared)
        assertEquals("s3cret", syncthing.noticePattern!!.find("Syncthing login: admin / s3cret")!!.groupValues[1])

        val kiwix = byId.getValue("kiwix")
        assertEquals(8085, kiwix.port)
        assertTrue(kiwix.openable)
        assertEquals("apk", kiwix.update.kind)
        assertEquals(listOf("kiwix-tools"), kiwix.update.packages)
        assertEquals("/srv/kiwix", kiwix.storagePath)
        assertEquals("ZIM library", kiwix.storageLabel)
        assertEquals(listOf("/var/lib/kiwix"), kiwix.data)
        assertNotNull(kiwix.noticePattern!!.find("Homedroid kiwix: Add .zim archives to the ZIM library folder under Files (or over SFTP); Kiwix picks them up automatically."))

        val protomaps = byId.getValue("protomaps")
        assertEquals(8086, protomaps.port)
        assertTrue(protomaps.openable)
        assertEquals("stamp", protomaps.update.kind)
        assertEquals("/usr/local/share/protomaps.version", protomaps.update.file)
        assertEquals("1.31.2", protomaps.update.target)
        assertEquals(listOf("arm64", "amd64"), protomaps.arches)
        assertEquals("/srv/protomaps", protomaps.storagePath)
        assertEquals("Maps library", protomaps.storageLabel)
        assertEquals(listOf("/var/lib/protomaps"), protomaps.data)
        assertNotNull(protomaps.noticePattern!!.find("Homedroid protomaps: Add .pmtiles files to the Maps library folder under Files (or over SFTP); Protomaps picks them up automatically."))

        val kolibri = byId.getValue("kolibri")
        assertEquals(8088, kolibri.port)
        assertTrue(kolibri.openable)
        assertEquals("pypi", kolibri.update.kind)
        assertEquals("kolibri", kolibri.update.packageName)
        assertEquals("/opt/kolibri", kolibri.update.venv)
        assertEquals(listOf("arm64", "amd64"), kolibri.arches)
        assertEquals("/srv/kolibri", kolibri.storagePath)
        assertEquals("Kolibri library", kolibri.storageLabel)
        assertEquals(listOf("/var/lib/kolibri"), kolibri.data)
        assertEquals("8089", kolibri.env["KOLIBRI_ZIP_CONTENT_PORT"])

        for (id in listOf("prowlarr", "radarr", "sonarr")) {
            val u = byId.getValue(id).update
            assertEquals("homedroid", byId.getValue(id).connection?.username)
            assertEquals("stamp", u.kind)
            assertEquals("media-stack", u.source)
            assertTrue(u.file!!.startsWith("/opt/"))
        }

        val stalwart = byId.getValue("stalwart").update
        assertEquals("stamp", stalwart.kind)
        assertEquals("/usr/local/share/stalwart.version", stalwart.file)
        assertFalse(stalwart.target.isNullOrEmpty())

        val filex = byId.getValue("filex")
        assertEquals("stamp", filex.update.kind)
        assertEquals("/usr/local/share/filex.version", filex.update.file)
        assertEquals(listOf("arm64", "amd64"), filex.arches)
        assertEquals("/srv/filex", filex.storagePath)
        assertEquals(listOf("/var/lib/filex"), filex.data)
        assertEquals("/var/lib/filex", filex.env["FILEX_DATA_DIR"])
        assertEquals("/srv/filex", filex.env["FILEX_DEFAULT_STORAGE_PATH"])
        assertEquals("admin", filex.connection?.username)
        assertNull(filex.noticePattern)

        assertEquals("oci", byId.getValue("seerr").update.kind)
        val immich = byId.getValue("immich")
        assertEquals("oci", immich.update.kind)
        val valkey = immich.services.single { it.name == "valkey" }
        assertEquals(listOf("/bin/sh", "-ec"), valkey.run!!.take(2))
        val valkeyScript = valkey.run[2]
        assertTrue(valkeyScript.contains("mkdir -p /var/lib/valkey"))
        assertTrue(valkeyScript.contains("valkey-server --check-system"))
        assertTrue(valkeyScript.contains("grep -Eq '^\\[madvise-free-fork-bug\\]\\.\\.\\.(WARNING:|skipped)$'"))
        assertTrue(valkeyScript.contains("exec valkey-server --bind 127.0.0.1 --port 6379 --dir /var/lib/valkey --save '' --appendonly no --shutdown-on-sigterm save --ignore-warnings ARM64-COW-BUG"))
        assertTrue(valkeyScript.contains("exec valkey-server --bind 127.0.0.1 --port 6379 --dir /var/lib/valkey --save '60 1'"))

        val abs = byId.getValue("audiobookshelf")
        assertEquals("oci", abs.update.kind)
        assertTrue(abs.openable)
        assertEquals(listOf("arm64", "amd64"), abs.arches)
        assertEquals("/media", abs.storagePath)
        assertNull(abs.storageShared)
        assertEquals("audiobookshelf", abs.authSetup?.kind)
        assertEquals("config", abs.authSetup?.dataDir)
        assertEquals("msg", abs.noticePattern!!.find("Homedroid audiobookshelf: msg")!!.groupValues[1])
        assertEquals("$1", abs.noticeText)
        val server = abs.services.single()
        assertEquals(abs.port.toString(), server.env["PORT"])
        assertTrue(abs.images.containsKey(server.image))
        assertTrue(server.run!!.any { "audiobookshelf-bootstrap.cjs" in it })
        assertEquals(
            mapOf(
                "@data/config" to "/config",
                "@data/metadata" to "/metadata",
                "@storage" to "/media",
                "@helpers" to "/usr/local/lib/homedroid",
            ),
            server.binds.toMap(),
        )

        val ha = byId.getValue("homeassistant").update
        assertEquals("pypi", ha.kind)
        assertEquals("homeassistant", ha.packageName)
        assertEquals("/opt/homeassistant", ha.venv)

        val vw = byId.getValue("vaultwarden")
        assertEquals(8000, vw.port)
        assertFalse(vw.openable)
        assertTrue(byId.getValue("jellyfin").openable)
        assertEquals(listOf("/var/lib/vaultwarden"), vw.data)
        assertEquals("/var/lib/vaultwarden", vw.env["DATA_FOLDER"])
        assertEquals("true", vw.env["WEB_VAULT_ENABLED"])
        assertEquals("/usr/share/webapps/vaultwarden-web", vw.env["WEB_VAULT_FOLDER"])
        assertEquals("127.0.0.1", vw.env["ROCKET_ADDRESS"])
        assertEquals("8000", vw.env["ROCKET_PORT"])
        assertEquals("apk", vw.update.kind)
        assertEquals(listOf("vaultwarden", "vaultwarden-web-vault"), vw.update.packages)
        assertNotNull(vw.noticePattern!!.find("[2026-12-02][start][INFO] Rocket has launched from http://127.0.0.1:8000"))
        assertFalse(vw.run.any { ".admin-token" in it })

        val n8n = byId.getValue("n8n")
        assertEquals(5678, n8n.port)
        assertTrue(n8n.openable)
        assertEquals(listOf("arm64", "amd64"), n8n.arches)
        assertEquals("n8nio/n8n:3.4.5", n8n.images["server"])
        assertEquals("oci", n8n.update.kind)
        assertEquals("admin@homedroid.local", n8n.connection?.username)
        assertEquals("@data/n8n/.homedroid-password", n8n.connection?.passwordPath)
        assertNull(n8n.noticePattern)
        val n8nSvc = n8n.services.single { it.name == "server" }
        assertEquals("false", n8nSvc.env["N8N_DIAGNOSTICS_ENABLED"])
        assertEquals("false", n8nSvc.env["N8N_SECURE_COOKIE"])
        assertEquals("0.0.0.0", n8nSvc.env["N8N_LISTEN_ADDRESS"])
        assertEquals("{{secret}}", n8nSvc.env["N8N_ENCRYPTION_KEY"])
        assertEquals(listOf("@data/n8n" to "/home/node/.n8n"), n8nSvc.binds)

        val romm = byId.getValue("romm")
        assertEquals(8095, romm.port)
        assertTrue(romm.openable)
        assertEquals(listOf("arm64", "amd64"), romm.arches)
        assertEquals("rommapp/romm:5.5.2", romm.images["server"])
        assertEquals("mariadb:11.4.8", romm.images["db"])
        assertEquals("oci", romm.update.kind)
        assertNull(romm.connection)
        assertEquals(listOf("db", "valkey", "api", "worker", "web"), romm.services.map { it.name })
        assertEquals(listOf("romm-db", "romm-valkey", "romm-api", "romm-worker", "romm-web"), romm.serviceNames)
        assertEquals("/romm/library", romm.storagePath)
        val rommDb = romm.services.single { it.name == "db" }
        assertEquals(listOf("@data/romm-db" to "/var/lib/mysql"), rommDb.binds)
        assertTrue("MariaDB must not use native AIO under proot", rommDb.args.any { "innodb-use-native-aio=0" in it })
        val rommApi = romm.services.single { it.name == "api" }
        assertEquals("3306", rommApi.env["DB_PORT"])
        assertEquals("6380", rommApi.env["REDIS_PORT"])
        assertEquals("{{secret}}", rommApi.env["DB_PASSWD"])
        assertTrue(rommApi.binds.contains("@storage" to "/romm/library"))
        val rommWeb = romm.services.single { it.name == "web" }
        assertEquals(romm.port.toString(), rommWeb.env["ROMM_PORT"])
        val rommWorker = romm.services.single { it.name == "worker" }
        assertEquals(rommApi.env["DB_PASSWD"], rommWorker.env["DB_PASSWD"])
        assertEquals("apk add --no-cache valkey", romm.install)

        val fireshare = byId.getValue("fireshare")
        assertEquals(8010, fireshare.port)
        assertEquals(listOf("arm64", "amd64"), fireshare.arches)
        assertEquals("shaneisrael/fireshare:1.9.8-lite", fireshare.images["server"])
        assertEquals("oci", fireshare.update.kind)
        assertEquals("admin", fireshare.connection?.username)
        assertEquals("@data/fireshare/.homedroid-password", fireshare.connection?.passwordPath)
        assertEquals("/videos", fireshare.storagePath)
        assertEquals(listOf("api", "web"), fireshare.services.map { it.name })
        val fireshareApi = fireshare.services.single { it.name == "api" }
        assertEquals("8010", fireshareApi.env["FIRESHARE_PORT"])
        assertEquals("true", fireshareApi.env["FIRESHARE_LITE"])
        assertEquals("false", fireshareApi.env["ENABLE_TRANSCODING"])
        assertEquals(listOf("@data/fireshare" to "/data", "@storage" to "/videos",
            "@data/fireshare-images" to "/images", "@data/fireshare-processed" to "/processed"), fireshareApi.binds)
        assertTrue(fireshareApi.run!!.joinToString(" ").contains("flask db upgrade"))
        assertTrue("gunicorn's heartbeat file cannot live in Android's /dev/shm",
            fireshareApi.run!!.joinToString(" ").contains("--worker-tmp-dir /tmp"))
        val fireshareWeb = fireshare.services.single { it.name == "web" }
        assertEquals(fireshare.port.toString(), fireshareWeb.env["FIRESHARE_PORT"])
    }

    @Test fun omitsUpdateFallsBackToOciOrManual() {
        val json = """
            [
              {
                "id": "custom-oci", "name": "OCI App", "description": "d", "port": 8000,
                "install": "true", "run": [], "images": {"server": "ghcr.io/example/app:v1.0.0"}
              },
              {
                "id": "custom-plain", "name": "Plain App", "description": "d", "port": 8001,
                "install": "true", "run": ["/usr/bin/plain"]
              }
            ]
        """.trimIndent()
        val apps = Apps.parse(json)
        assertEquals("oci", apps[0].update.kind)
        assertEquals("manual", apps[1].update.kind)
    }
}
