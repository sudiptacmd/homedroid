package dev.homedroid

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AppsTest {
    @Test fun parsesRealCatalogWithValidUpdateSpecs() {
        val file = listOf(File("src/main/assets/apps.json"), File("app/src/main/assets/apps.json")).first(File::isFile)
        val catalog = Apps.parse(file.readText())
        assertEquals(28, catalog.size)

        val byId = catalog.associateBy { it.id }
        val music = byId.getValue("navidrome")
        assertEquals(4533, music.port)
        assertTrue(music.setupNotice)
        assertEquals("apk", music.update.kind)
        assertEquals(listOf("navidrome"), music.update.packages)
        val musicServer = music.services.single()
        assertEquals(listOf("/usr/bin/navidrome"), musicServer.run)
        assertEquals(music.port.toString(), musicServer.env["ND_PORT"])
        assertEquals("false", musicServer.env["ND_ENABLEINSIGHTSCOLLECTOR"])
        assertEquals(music.storagePath, musicServer.env["ND_MUSICFOLDER"])
        assertEquals(mapOf("@storage" to "/music", "@data/navidrome" to "/var/lib/navidrome"), musicServer.binds.toMap())
        assertEquals("/var/lib/navidrome", musicServer.env["ND_DATAFOLDER"])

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

        assertEquals(listOf("mosquitto"), byId.getValue("homeassistant").after)
        assertEquals(emptyList<String>(), byId.getValue("mosquitto").after)

        val postgresql = byId.getValue("postgresql")
        assertEquals(5432, postgresql.port)
        assertFalse(postgresql.openable)
        assertEquals("apk", postgresql.update.kind)
        assertEquals(listOf("postgresql18", "postgresql18-client", "su-exec"), postgresql.update.packages)
        assertEquals("postgres", postgresql.connection?.username)
        assertEquals("@data/.secret", postgresql.connection?.passwordPath)
        // Alpine's postgresql18 builds cover every CPU Homedroid runs on.
        assertEquals(emptyList<String>(), postgresql.arches)
        assertEquals(emptyList<String>(), postgresql.data)
        assertTrue(postgresql.run.isEmpty())
        val pgServer = postgresql.services.single()
        assertEquals("server", pgServer.name)
        assertTrue(pgServer.sysvipc)
        assertEquals(listOf("@data/pgdata" to "/var/lib/homedroid-postgresql"), pgServer.binds)
        assertEquals("{{secret}}", pgServer.env["POSTGRES_PASSWORD"])
        val pgScript = pgServer.run!!.last()
        assertTrue(pgScript.contains("--auth-host=scram-sha-256"))
        assertTrue(pgScript.contains("dynamic_shared_memory_type=mmap"))
        assertTrue(pgScript.contains("listen_addresses='*'"))
        assertTrue(pgScript.contains("--pwfile="))
        val hba = pgScript.substringAfter("cat > \"\$PGDATA/pg_hba.conf\"").substringBefore("\nHBA")
        assertTrue("the script writes its own pg_hba.conf", hba.isNotEmpty())
        assertFalse("host lines must never trust", Regex("(?m)^host(ssl|nossl)?.*\\btrust\\b").containsMatchIn(hba))
        assertFalse("host lines must never trust", Regex("(?m)^host.*\\btrust\\b").containsMatchIn(hba))
        // `peer` compares the kernel UID, which under unrooted proot is this phone's Android app UID
        // and never the fake `postgres` one, so a `peer` line only locks Homedroid out.
        assertFalse("no local peer line", Regex("(?m)^local.*\\bpeer\\b").containsMatchIn(hba))
        assertTrue(Regex("(?m)^local\\s+all\\s+all\\s+scram-sha-256$").containsMatchIn(hba))
        assertTrue(Regex("(?m)^host\\s+all\\s+all\\s+0\\.0\\.0\\.0/0\\s+scram-sha-256$").containsMatchIn(hba))
        assertTrue(Regex("(?m)^host\\s+all\\s+all\\s+::1/128\\s+scram-sha-256$").containsMatchIn(hba))
        // The bootstrap server trusts the local socket through its own short-lived HBA file, so the
        // permanent one never has to, and the password reaches psql through a 0600 file, not argv.
        assertTrue(pgScript.contains("hba=\$(mktemp /tmp/homedroid-pghba.XXXXXX)"))
        assertTrue(pgScript.contains("printf 'local all postgres trust\\n' > \"\$hba\""))
        assertTrue(pgScript.contains("-c hba_file=\$hba"))
        // Both temporary files are removed on every path: after the bootstrap stop and in cleanup().
        assertTrue(pgScript.contains("[ -z \"\$hba\" ] || rm -f \"\$hba\""))
        assertTrue(pgScript.contains("  rm -f \"\$hba\"\n  hba=\n"))
        assertTrue(pgScript.contains("[ -z \"\$sqlf\" ] || rm -f \"\$sqlf\""))
        assertTrue(pgScript.contains("sqlf=\$(mktemp /tmp/homedroid-pgsql.XXXXXX)"))
        assertTrue(pgScript.contains("psql -h \"\$SOCK\" -U postgres -d postgres -v ON_ERROR_STOP=1 -f \"\$sqlf\""))
        assertTrue(pgScript.contains("pw_sql=\$(printf '%s' \"\$POSTGRES_PASSWORD\" | sed \"s/'/''/g\")"))
        assertFalse("the password never goes through psql variables", pgScript.contains("-v pw="))
        // The pre-exec hardening of an older data folder covers host, hostssl and hostnossl (including indented rules).
        assertTrue(
            pgScript.contains(
                "grep -Eq '^[[:space:]]*host(ssl|nossl)?[[:space:]].*[[:space:]]trust([[:space:]]|$)' \"\$PGDATA/pg_hba.conf\"",
            ),
        )
        assertTrue(pgScript.contains("'s/^([[:space:]]*host(ssl|nossl)?[[:space:]].*[[:space:]])trust([[:space:]]|$)/\\1scram-sha-256\\3/'"))
        // BrightBean Studio installs its own Alpine `postgresql`, so removing this module leaves the
        // packages installed instead of breaking a running app.
        assertEquals("true", postgresql.uninstall)
        val ids = catalog.map { it.id }.toSet()
        val edges = catalog.associate { it.id to it.after }
        assertTrue(edges.values.flatten().all { it in ids })
        assertNull(StartOrderCore.findCycle(edges))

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
        assertNull(syncthing.noticePattern)
        assertEquals("/var/lib/syncthing/.initial-password", syncthing.noticeFields.single().path)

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
        val holyarrs = byId.getValue("holyarrs")
        assertEquals("stamp", holyarrs.update.kind)
        assertEquals("/usr/local/share/holyarrs.version", holyarrs.update.file)
        assertEquals("1.4.14", holyarrs.update.target)
        assertTrue(holyarrs.setupNotice)
        assertEquals("off", holyarrs.env["HOLYARRS_UPDATES"])
        assertEquals("off", holyarrs.env["HOLYARRS_UPDATE_CHECK"])
        assertEquals(6262, holyarrs.port)
        assertTrue(holyarrs.openable)
        assertEquals(listOf("arm64", "arm", "amd64"), holyarrs.arches)
        assertEquals("/media", holyarrs.storagePath)
        assertEquals("Media", holyarrs.storageShared)
        assertEquals(listOf("/var/lib/holyarrs"), holyarrs.data)
        assertEquals("0", holyarrs.env["PUID"])
        assertEquals("0", holyarrs.env["PGID"])
        assertEquals("6262", holyarrs.env["HOLYARRS_PORT"])
        assertTrue(holyarrs.services.isEmpty())
        val immich = byId.getValue("immich")
        assertEquals("oci", immich.update.kind)
        val valkey = immich.services.single { it.name == "valkey" }
        assertEquals(listOf("/bin/sh", "-ec"), valkey.run!!.take(2))
        val valkeyScript = valkey.run[2]
        assertTrue(valkeyScript.contains("mkdir -p /var/lib/valkey"))
        assertTrue(valkeyScript.contains("valkey-server --check-system"))
        assertTrue(valkeyScript.contains("grep -Eq '^\\[madvise-free-fork-bug\\]\\.\\.\\.(WARNING:|skipped)$'"))
        assertTrue(valkeyScript.contains("requirepass %s"))
        assertEquals("{{secret}}", valkey.env["VALKEY_PASSWORD"])
        assertEquals("apk add --no-cache valkey && case \"$(valkey-server --version)\" in *v=[0-8].*) ;; *) apk add --no-cache valkey-lua ;; esac", immich.install)
        assertTrue(valkeyScript.contains("printf 'loadmodule %s\\n' \"\$m\" >> /var/lib/valkey/valkey.conf"))
        assertTrue(valkeyScript.contains("exec valkey-server /var/lib/valkey/valkey.conf --bind 127.0.0.1 --port 6379 --dir /var/lib/valkey --save '' --appendonly no --shutdown-on-sigterm save --ignore-warnings ARM64-COW-BUG"))
        assertTrue(valkeyScript.contains("exec valkey-server /var/lib/valkey/valkey.conf --bind 127.0.0.1 --port 6379 --dir /var/lib/valkey --save '60 1'"))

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

        // No armv7 wheels for Alpine's Python 3.14 on HA's wheel index: every dependency would build from source (#177).
        assertEquals(listOf("arm64", "amd64"), byId.getValue("homeassistant").arches)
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
        assertTrue(n8n.images.getValue("server").startsWith("n8nio/n8n:3.4.5@sha256:"))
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

        val nodeRed = byId.getValue("node-red")
        assertEquals(1880, nodeRed.port)
        assertTrue(nodeRed.openable)
        assertEquals(listOf("arm64", "amd64"), nodeRed.arches)
        assertTrue(nodeRed.images.getValue("server").startsWith("nodered/node-red:5.0.10-minimal@sha256:"))
        assertEquals("oci", nodeRed.update.kind)
        assertEquals("admin", nodeRed.connection?.username)
        assertEquals("@data/node-red/.homedroid-password", nodeRed.connection?.passwordPath)
        val nodeRedSvc = nodeRed.services.single { it.name == "server" }
        assertEquals("{{secret}}", nodeRedSvc.env["NODE_RED_CREDENTIAL_SECRET"])
        assertEquals(listOf("@data/node-red" to "/data"), nodeRedSvc.binds)
        val nodeRedRun = nodeRedSvc.run!!.last()
        // The admin login exists before Node-RED opens its port, and telemetry stays off.
        assertTrue(nodeRedRun.indexOf("adminAuth") in 0 until nodeRedRun.indexOf("exec /usr/local/bin/node"))
        assertTrue("telemetry: { enabled: false, updateNotification: false }" in nodeRedRun)
        assertTrue("[ ! -f /data/settings.js ]" in nodeRedRun)

        val romm = byId.getValue("romm")
        assertEquals(8095, romm.port)
        assertTrue(romm.openable)
        assertEquals(listOf("arm64", "amd64"), romm.arches)
        assertTrue(romm.images.getValue("server").startsWith("rommapp/romm:5.5.2@sha256:"))
        assertTrue(romm.images.getValue("db").startsWith("mariadb:11.4.8@sha256:"))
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
        assertEquals("apk add --no-cache valkey && case \"$(valkey-server --version)\" in *v=[0-8].*) ;; *) apk add --no-cache valkey-lua ;; esac", romm.install)

        val fireshare = byId.getValue("fireshare")
        assertEquals(8010, fireshare.port)
        assertEquals(listOf("arm64", "amd64"), fireshare.arches)
        assertTrue(fireshare.images.getValue("server").startsWith("shaneisrael/fireshare:1.9.8-lite@sha256:"))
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

        val sync = byId.getValue("opentubex-sync")
        assertFalse(sync.openable)
        assertEquals(listOf("arm64", "amd64"), sync.arches)
        assertTrue(sync.images.getValue("server").startsWith("ghcr.io/opentubex/sync-server@sha256:"))
        assertEquals("oci", sync.update.kind)
        assertEquals(listOf("opentubex-sync-server"), sync.serviceNames)
        val syncSvc = sync.services.single()
        assertTrue("Caddy always owns 8080, the server's default port", sync.port != 8080)
        assertEquals(sync.port.toString(), syncSvc.env["PORT"])
        assertEquals(listOf("@data/db" to "/app/data"), syncSvc.binds)
        assertTrue("the database must live in the bound data folder", syncSvc.env.getValue("DATABASE_URL").startsWith("/app/data/"))

        val ytptube = byId.getValue("ytptube")
        assertTrue("YTPTube's own default port 8081 is qBittorrent's", ytptube.port != 8081)
        assertTrue(ytptube.setupNotice)
        assertEquals(listOf("arm64", "amd64"), ytptube.arches)
        assertTrue(ytptube.images.getValue("server").startsWith("ghcr.io/arabcoders/ytptube@sha256:"))
        assertEquals("oci", ytptube.update.kind)
        assertEquals("/downloads", ytptube.storagePath)
        val ytSvc = ytptube.services.single()
        assertEquals(ytptube.port.toString(), ytSvc.env["YTP_PORT"])
        assertEquals(listOf("@data/config" to "/config", "@storage" to "/downloads"), ytSvc.binds)

        val opencode = byId.getValue("opencode")
        assertFalse("the web interface has no Homedroid proxy, so no Open button to a LAN address", opencode.openable)
        assertEquals(listOf("arm64", "amd64"), opencode.arches)
        assertEquals("stamp", opencode.update.kind)
        assertEquals("/usr/local/share/opencode.version", opencode.update.file)
        assertEquals("2.5.1", opencode.update.target)
        assertEquals("opencode", opencode.connection?.username)
        assertEquals("/var/lib/opencode/.homedroid-password", opencode.connection?.passwordPath)
        assertEquals("/srv/opencode", opencode.storagePath)
        val ocRun = opencode.run.joinToString(" ")
        assertTrue("opencode must listen on loopback only", ocRun.contains("--hostname 127.0.0.1"))
        assertEquals("1", opencode.env["OPENCODE_DISABLE_AUTOUPDATE"])
        assertEquals("1", opencode.env["OPENCODE_DISABLE_FREE_MODELS"])
        assertTrue("the password stays out of the Spec env", !opencode.env.keys.any { it.contains("PASSWORD") })

        val brightbean = byId.getValue("brightbean")
        assertEquals(8020, brightbean.port)
        assertTrue(brightbean.openable)
        assertEquals(listOf("arm64", "amd64"), brightbean.arches)
        assertEquals("stamp", brightbean.update.kind)
        assertEquals("/opt/brightbean-studio/.homedroid-build", brightbean.update.file)
        assertEquals("admin@homedroid.local", brightbean.connection?.username)
        assertEquals("@data/brightbean/.homedroid-password", brightbean.connection?.passwordPath)
        assertEquals("/var/lib/brightbean-studio/media", brightbean.storagePath)
        assertEquals(listOf("db", "server", "worker"), brightbean.services.map { it.name })
        assertEquals(listOf("brightbean-db", "brightbean-server", "brightbean-worker"), brightbean.serviceNames)
        val bbDb = brightbean.services.single { it.name == "db" }
        assertTrue(bbDb.sysvipc)
        assertEquals("{{secret}}", bbDb.env["POSTGRES_PASSWORD"])
        assertTrue(bbDb.run!!.joinToString(" ").contains("--auth-host=scram-sha-256"))
        assertTrue(bbDb.run!!.joinToString(" ").contains("port=5433"))
        val bbDbScript = bbDb.run!!.joinToString(" ")
        assertTrue("local socket connections need the password too", bbDbScript.contains("--auth-local=scram-sha-256"))
        assertTrue("no trust auth anywhere", !bbDbScript.contains("trust"))
        assertTrue("the socket lives in a private directory", bbDbScript.contains("SOCK=/run/brightbean-postgres"))
        assertTrue(bbDbScript.contains("chmod 700 \"\$PGDATA\" \"\$SOCK\""))
        assertTrue("the shared /tmp and /run/postgresql are not used for the socket",
            !bbDbScript.contains("unix_socket_directories=/tmp") && !bbDbScript.contains("/run/postgresql"))
        assertTrue(bbDbScript.contains("PGPASSWORD=\"\$POSTGRES_PASSWORD\" su-exec postgres createdb -h \"\$SOCK\""))
        assertTrue(brightbean.description.contains("first install takes a while"))
        assertTrue("the venv is built at a .new path, so only venv/bin/python is invoked",
            brightbean.install.contains("Only ever invoke it as venv/bin/python"))
        assertTrue(!Regex("""venv/bin/(?!python)\w""").containsMatchIn(
            brightbean.services.joinToString(" ") { it.run!!.joinToString(" ") }))
        val bbServer = brightbean.services.single { it.name == "server" }
        assertEquals("8020", bbServer.env["PORT"])
        assertEquals("{{secret}}", bbServer.env["POSTGRES_PASSWORD"])
        assertTrue(bbServer.binds.contains("@storage" to "/var/lib/brightbean-studio/media"))
        assertTrue(bbServer.run!!.joinToString(" ").contains("SIGNUP_MODE=invite"))
        assertTrue(bbServer.run!!.joinToString(" ").contains("manage.py migrate --noinput"))
        assertTrue("gunicorn's heartbeat file cannot live in Android's /dev/shm",
            bbServer.run!!.joinToString(" ").contains("--worker-tmp-dir /tmp"))
        val bbWorker = brightbean.services.single { it.name == "worker" }
        assertEquals("{{secret}}", bbWorker.env["POSTGRES_PASSWORD"])
        assertTrue(bbWorker.run!!.joinToString(" ").contains("run_studio_worker"))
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
