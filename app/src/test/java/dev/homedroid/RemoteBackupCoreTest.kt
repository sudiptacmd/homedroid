package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class RemoteBackupCoreTest {
    @Test fun webdavUrlValidationAndNormalization() {
        assertEquals("https://nas.local:5006/backups", RemoteBackupCore.validateWebdavUrl("https://nas.local:5006/backups/", true).getOrThrow())
        assertEquals("http://192.168.1.20/webdav", RemoteBackupCore.validateWebdavUrl("  http://192.168.1.20/webdav/// ", true).getOrThrow())
        assertEquals("", RemoteBackupCore.validateWebdavUrl("", false).getOrThrow())
        for (bad in listOf(
            "",
            "ftp://nas.local/backups",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://user:pass@nas.local/dav",
            "https://nas.local/dav?token=1",
            "https://nas.local/dav#frag",
            "https://nas.local/../etc",
            "https://nas.local/%2e%2e/etc",
            "https://nas.local/dav/%2E%2E/etc",
            "https://nas.local/dav/./sub",
            "https://nas.local/dav/%2e/sub",
            "https://nas.local/dav/%0d%0aEvil",
            "https://nas.local/dav%5cetc",
            "https://nas.local/dav\r\nEvil: 1",
            "not a url",
        )) {
            assertTrue(bad, RemoteBackupCore.validateWebdavUrl(bad, true).isFailure)
        }
    }

    @Test fun sftpValidationRejectsTraversalFlagsAndControlChars() {
        assertEquals("nas.local", RemoteBackupCore.validateSftpHost("nas.local", true).getOrThrow())
        assertEquals("192.168.1.5", RemoteBackupCore.validateSftpHost("192.168.1.5", true).getOrThrow())
        assertEquals("::1", RemoteBackupCore.validateSftpHost("[::1]", true).getOrThrow())
        for (bad in listOf("", "-oProxyCommand=id", "host name", "user@host", "host/path", "a..b", "bad\nhost")) {
            assertTrue(bad, RemoteBackupCore.validateSftpHost(bad, true).isFailure)
        }

        assertEquals("backup_user-1", RemoteBackupCore.validateSftpUser("backup_user-1", true).getOrThrow())
        for (bad in listOf("", "-root", "user@host", "user:pass", "a b", "bad\u0000")) {
            assertTrue(bad, RemoteBackupCore.validateSftpUser(bad, true).isFailure)
        }

        assertEquals("/srv/homedroid", RemoteBackupCore.validateRemotePath("/srv//homedroid/", "SFTP folder").getOrThrow())
        assertEquals("sub/folder", RemoteBackupCore.validateRemotePath("sub/folder/", "WebDAV folder").getOrThrow())
        for (bad in listOf("../escape", "/a/../b", "/a/./b", "-flag", "/a/-flag", "a\\b", "a\nb")) {
            assertTrue(bad, RemoteBackupCore.validateRemotePath(bad).isFailure)
        }
    }

    @Test fun webdavUserAndFingerprintValidation() {
        assertEquals("alice", RemoteBackupCore.validateWebdavUser("alice").getOrThrow())
        assertTrue(RemoteBackupCore.validateWebdavUser("alice:bob").isFailure)
        assertTrue(RemoteBackupCore.validateWebdavUser("alice\r\n").isFailure)

        val fakeFp = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(ByteArray(32) { it.toByte() })
        assertEquals(fakeFp, RemoteBackupCore.validateFingerprint(fakeFp).getOrThrow())
        assertEquals("", RemoteBackupCore.validateFingerprint("").getOrThrow())
        assertTrue(RemoteBackupCore.validateFingerprint("MD5:aa:bb").isFailure)
        assertTrue(RemoteBackupCore.validateFingerprint("SHA256:short").isFailure)
    }

    @Test fun configRoundTripContainsNoSecrets() {
        val cfg = RemoteBackupCore.RemoteConfig(
            kind = RemoteBackupCore.RemoteKind.SFTP,
            sftpHost = "backup.example.org",
            sftpPort = 2222,
            sftpUser = "homedroid",
            sftpPath = "/mnt/backups",
            sftpAuthMode = RemoteBackupCore.SftpAuthMode.KEY,
            sftpHostKeyFingerprint = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(ByteArray(32) { 7 }),
            encrypt = true,
            keepLocal = false,
            wifiOnly = true,
            chargingOnly = true,
        )
        val json = cfg.toJson()
        for (forbidden in listOf("password", "webdavPassword", "sftpPassword", "sftpPrivateKey", "privateKey", "passphrase")) {
            assertFalse("must not serialize $forbidden", json.has(forbidden))
        }
        val back = RemoteBackupCore.parseConfig(JSONObject(json.toString())).getOrThrow()
        assertEquals(cfg, back)

        // Turning off local copies with no remote destination must be rejected.
        val badLocalOnly = JSONObject().put("kind", "none").put("keepLocal", false)
        assertTrue(RemoteBackupCore.parseConfig(badLocalOnly).isFailure)
        assertTrue(RemoteBackupCore.parseConfig(JSONObject().put("kind", "ftp")).isFailure)
        assertTrue(RemoteBackupCore.parseConfig(JSONObject().put("kind", "sftp").put("sftpHost", "a").put("sftpUser", "b").put("sftpPort", 70000)).isFailure)
    }

    @Test fun propfindParsesFilesAndSkipsRequestDir() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/Homedroid%20backups/jellyfin/</d:href>
                <d:propstat><d:prop>
                  <d:resourcetype><d:collection/></d:resourcetype>
                  <d:getlastmodified>Wed, 16 Dec 2026 03:30:00 GMT</d:getlastmodified>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/Homedroid%20backups/jellyfin/jellyfin-20261216T033000Z.hdmove.enc</d:href>
                <d:propstat><d:prop>
                  <d:resourcetype/>
                  <d:getcontentlength>4096</d:getcontentlength>
                  <d:getlastmodified>Wed, 16 Dec 2026 03:30:05 GMT</d:getlastmodified>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>https://nas.local/dav/Homedroid%20backups/jellyfin/notes.txt</d:href>
                <d:propstat><d:prop>
                  <d:resourcetype/>
                  <d:getcontentlength>12</d:getcontentlength>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val files = RemoteBackupCore.parsePropfind(xml, "/dav/Homedroid%20backups/jellyfin")
        assertEquals(2, files.size)
        assertEquals("jellyfin-20261216T033000Z.hdmove.enc", files[0].name)
        assertEquals(4096L, files[0].bytes)
        assertFalse(files[0].isDir)
        assertTrue(files[0].modifiedMs > 0L)
        assertEquals("notes.txt", files[1].name)
    }

    @Test fun propfindRejectsXxe() {
        val xxe = """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>&xxe;</d:href></d:response>
            </d:multistatus>
        """.trimIndent()
        try {
            RemoteBackupCore.parsePropfind(xxe)
            fail("Expected XXE payload to be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("DTD") || e.message!!.contains("entity"))
        }
    }

    @Test fun remoteRetentionOnlyDeletesOwnArchivesAndPartials() {
        val files = listOf(
            RemoteBackupCore.RemoteFile("jf-20260101T000000Z.hdmove", "/p/1", 10, 0, false),
            RemoteBackupCore.RemoteFile("jf-20260102T000000Z.hdmove.enc", "/p/2", 10, 0, false),
            RemoteBackupCore.RemoteFile("jf-20260103T000000Z.hdmove.enc", "/p/3", 10, 0, false),
            RemoteBackupCore.RemoteFile("jf-20260104T000000Z.hdmove.enc.partial", "/p/4", 10, 0, false),
            RemoteBackupCore.RemoteFile("jf-20251231T000000Z.pre-restore.hdmove", "/p/5", 10, 0, false),
            RemoteBackupCore.RemoteFile("jf-20251231T000000Z.pre-restore.hdmove.enc", "/p/6", 10, 0, false),
            RemoteBackupCore.RemoteFile("other-20260101T000000Z.hdmove", "/p/7", 10, 0, false),
            RemoteBackupCore.RemoteFile("notes.txt", "/p/8", 10, 0, false),
            RemoteBackupCore.RemoteFile("jf-20250101T000000Z.hdmove", "/p/dir", 0, 0, true),
        )
        val del = RemoteBackupCore.remoteDeletable(files, "jf", 1).map { it.name }.toSet()
        assertEquals(
            setOf("jf-20260104T000000Z.hdmove.enc.partial", "jf-20260102T000000Z.hdmove.enc", "jf-20260101T000000Z.hdmove"),
            del,
        )
        val listed = RemoteBackupCore.listRemoteModuleBackups(files, "jf")
        assertEquals(
            listOf(
                "jf-20260103T000000Z.hdmove.enc",
                "jf-20260102T000000Z.hdmove.enc",
                "jf-20260101T000000Z.hdmove",
                "jf-20251231T000000Z.pre-restore.hdmove.enc",
                "jf-20251231T000000Z.pre-restore.hdmove",
            ),
            listed.map { it.name },
        )
        assertTrue(listed[0].encrypted)
        assertFalse(listed[2].encrypted)
        assertTrue(listed[3].preRestore && listed[3].encrypted)
    }

    @Test fun sftpQuotingLsParsingAndKeyscanFingerprint() {
        assertEquals("\"/Homedroid backups/a\\\"b\\\\c\\*\\?\\[\\]\"", RemoteBackupCore.sftpQuote("/Homedroid backups/a\"b\\c*?[]"))

        val lsOut = """
            sftp> ls -l "/backups/Homedroid backups/jellyfin"
            drwxr-xr-x    2 user     group        4096 Dec 16 03:30 .
            drwxr-xr-x    3 user     group        4096 Dec 16 03:30 ..
            -rw-r--r--    1 1000     1000     25165824 Dec 16 03:30 jellyfin-20261216T033000Z.hdmove.enc
            drwxr-xr-x    2 user     group        4096 Dec 15  2025 subdir
        """.trimIndent()
        val entries = RemoteBackupCore.parseSftpLs(lsOut, "/backups/Homedroid backups/jellyfin")
        assertEquals(2, entries.size)
        assertEquals("jellyfin-20261216T033000Z.hdmove.enc", entries[0].name)
        assertEquals(25165824L, entries[0].bytes)
        assertFalse(entries[0].isDir)
        assertEquals("subdir", entries[1].name)
        assertTrue(entries[1].isDir)

        val keyBlob = "ssh-ed25519-fake-blob-bytes".toByteArray()
        val keyB64 = Base64.getEncoder().encodeToString(keyBlob)
        val expectedFp = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(keyBlob))
        val scan = "# comment\n[nas.local]:2222 ssh-ed25519 $keyB64\n"
        val parsed = RemoteBackupCore.parseKeyscanLines(scan)
        assertEquals(1, parsed.size)
        assertEquals(expectedFp, parsed[0].second)
    }

    @Test fun encodePathSegmentsAndConstraints() {
        assertEquals("Homedroid%20backups/my%20dir/a~1.hdmove.enc", RemoteBackupCore.encodePathSegments("/Homedroid backups/my dir/a~1.hdmove.enc"))
        assertNull(RemoteBackupCore.constraintReason(false, false, false, false))
        assertNull(RemoteBackupCore.constraintReason(true, true, true, true))
        assertEquals("Waiting for Wi-Fi", RemoteBackupCore.constraintReason(true, true, false, true))
        assertEquals("Waiting for charger", RemoteBackupCore.constraintReason(true, true, true, false))
        assertEquals("https://nas.local:443", RemoteBackupCore.webdavOrigin("https://nas.local/webdav/a"))
        assertEquals("http://nas.local:8080", RemoteBackupCore.webdavOrigin("http://nas.local:8080/dav"))
    }
}
