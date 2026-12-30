package dev.homedroid

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RootDisksCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root = "/data/user/0/dev.homedroid/files/disks"

    // Real output of scanScript on the test phone (Galaxy S9+, Android 15, Magisk, no USB disk attached): five internal UFS
    // disks sda..sde and their partitions. Only the internal UUIDs are replaced by made-up ones.
    private val internalScan = """
B sda /sys/devices/platform/11120000.ufs/host0/target0:0:0/0:0:0:0/block/sda
P sda1 8192 8:1
P sda10 112640 8:10
P sda11 133104 8:11
P sda12 102400 8:12
P sda13 2048 8:13
P sda14 1024 8:14
P sda15 2048 8:15
P sda16 8192 259:0
P sda17 32768 259:1
P sda18 12288000 259:2
P sda19 1740800 259:3
P sda2 16384 8:2
P sda20 1484800 259:4
P sda21 1048576 259:5
P sda22 20480 259:6
P sda23 102400 259:7
P sda24 10240 259:8
P sda25 232643544 259:9
P sda3 40960 8:3
P sda4 16384 8:4
P sda5 16384 8:5
P sda6 16 8:6
P sda7 16384 8:7
P sda8 16384 8:8
P sda9 16384 8:9
S sda 249888768 8:0
B sdb /sys/devices/platform/11120000.ufs/host0/target0:0:0/0:0:0:1/block/sdb
S sdb 8192 8:16
B sdc /sys/devices/platform/11120000.ufs/host0/target0:0:0/0:0:0:2/block/sdc
S sdc 8192 8:32
B sdd /sys/devices/platform/11120000.ufs/host0/target0:0:0/0:0:0:3/block/sdd
P sdd1 12288 8:49
S sdd 16384 8:48
B sde /sys/devices/platform/11120000.ufs/host0/target0:0:0/0:0:0:4/block/sde
S sde 16384 8:64
NS mnt:[4026534003] mnt:[4026534003]
@@BLKID
/dev/block/zram0: UUID="aaaaaaaa-0000-0000-0000-000000000001" TYPE="swap" 
/dev/block/sda3: UUID="aaaaaaaa-0000-0000-0000-000000000002" TYPE="ext4" 
/dev/block/sda17: LABEL="dqmdbg" UUID="aaaaaaaa-0000-0000-0000-000000000003" TYPE="ext4" 
/dev/block/sda18: UUID="aaaaaaaa-0000-0000-0000-000000000004" TYPE="ext4" 
/dev/block/sda19: UUID="aaaaaaaa-0000-0000-0000-000000000005" TYPE="ext4" 
/dev/block/sda20: UUID="aaaaaaaa-0000-0000-0000-000000000006" TYPE="ext4" 
/dev/block/sda21: UUID="aaaaaaaa-0000-0000-0000-000000000007" TYPE="ext4" 
/dev/block/sda22: UUID="aaaaaaaa-0000-0000-0000-000000000008" TYPE="ext4" 
/dev/block/sda25: LABEL="data" UUID="aaaaaaaa-0000-0000-0000-000000000002" TYPE="ext4" 
/dev/block/sdd1: UUID="aaaaaaaa-0000-0000-0000-000000000002" TYPE="ext4" 
@@MOUNTS
/dev/block/platform/11120000.ufs/by-name/SYSTEM / ext4 ro,seclabel,relatime 0 0
/dev/block/platform/11120000.ufs/by-name/ODM /odm ext4 ro,seclabel,relatime,data=ordered 0 0
/dev/block/platform/11120000.ufs/by-name/VENDOR /vendor ext4 ro,seclabel,relatime,data=ordered 0 0
/dev/block/sda21 /cache ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,errors=panic,data=ordered 0 0
/dev/block/sda25 /data ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda3 /mnt/vendor/efs ext4 rw,seclabel,nosuid,nodev,noatime,journal_checksum,noauto_da_alloc 0 0
/dev/block/sda3 /efs ext4 rw,seclabel,nosuid,nodev,noatime,journal_checksum,noauto_da_alloc 0 0
tmpfs /storage tmpfs rw,seclabel,nosuid,nodev,noexec,relatime,mode=755,gid=1000 0 0
/dev/block/sda25 /data_mirror/data_ce/null ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data_mirror/data_de/null ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data_mirror/misc_ce/null ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data_mirror/misc_de/null ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data_mirror/storage_area ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data_mirror/cur_profiles ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data_mirror/ref_profiles ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data_mirror/data_ce/null/0 ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
/dev/block/sda25 /data/user/0 ext4 rw,seclabel,nosuid,nodev,noatime,discard,journal_checksum,noauto_da_alloc,resgid=5678,errors=panic,data=ordered 0 0
@@APPMOUNTS
""".trim()

    private val usbScan = """
B sda /sys/devices/platform/11120000.ufs/host0/target0:0:0/0:0:0:0/block/sda
P sda25 100000000 8:25
S sda 125000000 8:0
B sdf /sys/devices/platform/soc/11110000.xhci/usb1/1-1/1-1:1.0/host2/target2:0:0/2:0:0:0/block/sdf
P sdf1 1953125 8:81
P sdf2 3906250000 8:82
P sdf3 1024 8:83
S sdf 3908210000 8:80
B sdg /sys/devices/platform/soc/11110000.xhci/usb1/1-2/1-2:1.0/host3/target3:0:0/3:0:0:0/block/sdg
S sdg 62500000 8:96
NS mnt:[4026531840] mnt:[4026534003]
@@BLKID
/dev/block/sda25: LABEL="data" UUID="aaaaaaaa-0000-0000-0000-000000000005" TYPE="ext4"
/dev/block/sdf1: LABEL="EFI" UUID="1A2B-3C4D" TYPE="vfat"
/dev/block/sdf2: LABEL="Media "Vault" 4" UUID="3f9c2a51-8d44-4a0b-9f1e-0c5d7a1b2e60" TYPE="ext4"
/dev/block/sdg: LABEL="STICK" UUID="0123456789ABCDEF" TYPE="ntfs"
@@MOUNTS
/dev/block/sda25 /data ext4 rw,seclabel 0 0
/dev/block/vold/public:8,81 /mnt/media_rw/1A2B-3C4D vfat rw,dirsync,nosuid 0 0
@@APPMOUNTS
/dev/block/sdg /data/user/0/dev.homedroid/files/disks/0123456789ABCDEF fuseblk rw,nosuid 0 0
""".trim()

    // --- scanning ------------------------------------------------------------------------------------

    @Test fun internalStorageIsNeverListed() {
        val scan = RootDisksCore.parseScan(internalScan, root, 123)
        assertTrue(scan.parts.isEmpty())
        assertEquals(RootDisksCore.Ns.SAME, scan.ns)
    }

    @Test fun onlyUsbBlockDevicesAreListed() {
        val parts = RootDisksCore.parseScan(usbScan, root, 123).parts
        assertEquals(listOf("sdf1", "sdf2", "sdg"), parts.map { it.name })
        assertEquals(RootDisksCore.Ns.NSENTER, RootDisksCore.parseScan(usbScan, root, 123).ns)
    }

    @Test fun readsSizeTypeLabelAndUuid() {
        val parts = RootDisksCore.parseScan(usbScan, root, 123).parts.associateBy { it.name }
        val vault = parts.getValue("sdf2")
        assertEquals(3906250000L * 512, vault.sizeBytes)
        assertEquals("ext4", vault.type)
        assertEquals("Media \"Vault\" 4", vault.label)
        assertEquals("3f9c2a51-8d44-4a0b-9f1e-0c5d7a1b2e60", vault.uuid)
        assertTrue(vault.mountable)
        assertEquals("/dev/block/sdf2", vault.device)
    }

    @Test fun unlabelledPartitionsWithoutFilesystemAndTinyPartitionsAreHidden() {
        val parts = RootDisksCore.parseScan(usbScan, root, 123).parts
        assertFalse(parts.any { it.name == "sdf3" })
    }

    @Test fun unknownFilesystemIsListedButNotMountable() {
        val out = "B sdf /sys/devices/x/usb2/2-1/block/sdf\nP sdf1 2000000 8:81\nS sdf 2000100 8:80\n@@BLKID\n@@MOUNTS\n@@APPMOUNTS\n"
        val p = RootDisksCore.parseScan(out, root, 1).parts.single()
        assertEquals("", p.type)
        assertFalse(p.mountable)
    }

    @Test fun wholeDiskWithoutPartitionTableIsOnePartition() {
        val p = RootDisksCore.parseScan(usbScan, root, 123).parts.first { it.name == "sdg" }
        assertEquals("ntfs", p.type)
        assertEquals(62500000L * 512, p.sizeBytes)
    }

    @Test fun mountOwnerIsDetected() {
        val parts = RootDisksCore.parseScan(usbScan, root, 123).parts.associateBy { it.name }
        assertEquals(RootDisksCore.State.ANDROID, parts.getValue("sdf1").state)
        assertEquals(RootDisksCore.State.FREE, parts.getValue("sdf2").state)
        val ours = parts.getValue("sdg")
        assertEquals(RootDisksCore.State.OURS, ours.state)
        assertEquals("$root/0123456789ABCDEF", ours.mountPoint)
        assertTrue(parts.getValue("sdf1").json().getBoolean("mountable"))
        assertFalse(parts.getValue("sdf1").json().getBoolean("mounted"))
        assertTrue(ours.json().getBoolean("mounted"))
    }

    @Test fun otherMountsAreReportedNotOurs() {
        val out = "B sdf /sys/devices/x/usb1/block/sdf\nP sdf1 2000000 8:81\n@@BLKID\n/dev/block/sdf1: UUID=\"1A2B-3C4D\" TYPE=\"vfat\"\n@@MOUNTS\n/dev/block/sdf1 /mnt/elsewhere vfat ro 0 0\n@@APPMOUNTS\n"
        val p = RootDisksCore.parseScan(out, root, 1).parts.single()
        assertEquals(RootDisksCore.State.OTHER, p.state)
        assertTrue(p.readOnly)
        assertEquals("/mnt/elsewhere", p.mountPoint)
        assertFalse(p.json().getBoolean("mounted"))
    }

    @Test fun androidMountFoundByUuidPathToo() {
        val out = "B sdf /sys/devices/x/usb1/block/sdf\nP sdf1 2000000 8:81\n@@BLKID\n/dev/block/sdf1: UUID=\"1A2B-3C4D\" TYPE=\"vfat\"\n@@MOUNTS\n/data/media/0 /storage/1a2b-3c4d sdcardfs rw 0 0\n@@APPMOUNTS\n"
        assertEquals(RootDisksCore.State.ANDROID, RootDisksCore.parseScan(out, root, 1).parts.single().state)
    }

    @Test fun nonScsiNamesAreNeverCandidates() {
        for (n in listOf("mmcblk0", "mmcblk1", "loop0", "dm-0", "zram0", "ram0", "nvme0n1", "sda1", "sdz9", "")) assertFalse(n, RootDisksCore.isCandidateName(n))
        for (n in listOf("sda", "sdb", "sdaa")) assertTrue(n, RootDisksCore.isCandidateName(n))
    }

    @Test fun usbPathNeedsAUsbComponent() {
        assertTrue(RootDisksCore.isUsbPath("/sys/devices/platform/soc/11110000.xhci/usb1/1-1/1-1:1.0/host2/block/sdf"))
        assertTrue(RootDisksCore.isUsbPath("/sys/devices/pci0000:00/0000:00:14.0/usb2/2-1/block/sdb"))
        assertTrue(RootDisksCore.isUsbPath("/sys/devices/platform/usb/x/block/sdb"))
        assertFalse(RootDisksCore.isUsbPath("/sys/devices/platform/11120000.ufs/host0/target0:0:0/0:0:0:0/block/sda"))
        assertFalse(RootDisksCore.isUsbPath("/sys/devices/platform/musb-hdrc/block/sda"))
        assertFalse(RootDisksCore.isUsbPath("/sys/devices/virtual/block/loop0"))
        assertFalse(RootDisksCore.isUsbPath("/sys/devices/platform/usbhost-ufs/block/sda"))
    }

    // --- parsing -------------------------------------------------------------------------------------

    @Test fun blkidHandlesOddLabels() {
        val out = """
/dev/block/sdb1: LABEL="My Passport" UUID="5AE2-1F00" TYPE="vfat"
/dev/block/sdb2: LABEL="a"b" UUID="7d1522e1-9dfa-5edb-a43e-98e3a4d20250" TYPE="ext4" PARTUUID="x"
/dev/block/sdb3: LABEL="" UUID="0123456789ABCDEF" TYPE="NTFS"
/dev/block/sdb4: LABEL="x UUID="y" z" UUID="U-1-2-3" TYPE="f2fs"
/dev/block/sdb5: TYPE="swap"
not a device line
""".trim()
        val e = RootDisksCore.parseBlkid(out)
        assertEquals(5, e.size)
        assertEquals(Triple("My Passport", "5AE2-1F00", "vfat"), Triple(e[0].label, e[0].uuid, e[0].type))
        assertEquals("a\"b", e[1].label)
        assertEquals("ext4", e[1].type)
        assertEquals("", e[2].label)
        assertEquals("ntfs", e[2].type)
        assertEquals("U-1-2-3", e[3].uuid)
        assertEquals("", e[4].uuid)
        assertEquals("/dev/block/sdb5", e[4].device)
    }

    @Test fun mountsDecodeEscapedSpaces() {
        val m = RootDisksCore.parseMounts("/dev/block/sdb1 /mnt/My\\040Disk vfat rw,ro_x 0 0\nbad\n")
        assertEquals(1, m.size)
        assertEquals("/mnt/My Disk", m[0].point)
        assertFalse(m[0].readOnly)
        assertTrue(RootDisksCore.parseMounts("a /b ext4 ro,seclabel 0 0")[0].readOnly)
    }

    @Test fun lsZContext() {
        assertEquals("u:object_r:app_data_file:s0:c37,c257,c512,c768",
            RootDisksCore.parseLsZ("u:object_r:app_data_file:s0:c37,c257,c512,c768 /data/user/0/dev.homedroid/files"))
        assertEquals("u:object_r:app_data_file:s0", RootDisksCore.parseLsZ("u:object_r:app_data_file:s0 /x"))
        assertNull(RootDisksCore.parseLsZ("ls: /x: No such file or directory"))
        assertNull(RootDisksCore.parseLsZ("?  /x"))
    }

    @Test fun namespaceDecision() {
        assertEquals(RootDisksCore.Ns.SAME, RootDisksCore.nsMode("mnt:[1]", "mnt:[1]"))
        assertEquals(RootDisksCore.Ns.NSENTER, RootDisksCore.nsMode("mnt:[1]", "mnt:[2]"))
        assertEquals(RootDisksCore.Ns.UNKNOWN, RootDisksCore.nsMode("mnt:[1]", ""))
        assertEquals(RootDisksCore.Ns.UNKNOWN, RootDisksCore.nsMode("", "mnt:[1]"))
    }

    @Test fun partitionsBelongToTheirOwnDiskOnly() {
        val out = "B sda /sys/devices/x/usb1/block/sda\nP sdaa1 2000000 8:161\nP sda1 2000000 8:1\nS sda 2000100 8:0\n@@BLKID\n" +
            "/dev/block/sda1: UUID=\"AAAA-0001\" TYPE=\"vfat\"\n/dev/block/sdaa1: UUID=\"AAAA-0002\" TYPE=\"vfat\"\n@@MOUNTS\n@@APPMOUNTS\n"
        assertEquals(listOf("sda1"), RootDisksCore.parseScan(out, root, 1).parts.map { it.name })
    }

    @Test fun modulesOnAMountedDiskAreFound() {
        val mp = "$root/1A2B-3C4D"
        assertTrue(RootDisksCore.isUnder("$mp/Homedroid/Media", mp))
        assertTrue(RootDisksCore.isUnder(mp, mp))
        assertFalse(RootDisksCore.isUnder("$mp-other/x", mp))
        assertFalse(RootDisksCore.isUnder("/storage/emulated/0/Homedroid", mp))
        assertFalse(RootDisksCore.isUnder(null, mp))
    }

    // --- settings ------------------------------------------------------------------------------------

    private fun posted(vararg uuids: String) = JSONObject().put("disks", JSONArray().apply {
        for (u in uuids) put(JSONObject().put("uuid", u).put("mount", true).put("writable", false).put("junk", 1))
    })

    private fun code(block: () -> Unit): String = try { block(); "" } catch (e: RootCore.Invalid) { e.code }

    @Test fun settingsKeepOnlyKnownKeys() {
        val s = RootDisksCore.settings(posted("1A2B-3C4D"), JSONObject())
        val d = s.getJSONArray("disks").getJSONObject(0)
        assertEquals(setOf("uuid", "mount", "writable"), d.keys().asSequence().toSet())
        val e = RootDisksCore.entries(s).single()
        assertTrue(e.mount); assertFalse(e.writable)
    }

    @Test fun settingsRejectBadUuidsDuplicatesAndTooMany() {
        for (bad in listOf("", "ab", "../x", "a/b", "a b", "-ab", "x".repeat(41), "a;rm", "é1234")) assertEquals(bad, "invalid_uuid", code { RootDisksCore.settings(posted(bad), JSONObject()) })
        assertEquals("duplicate", code { RootDisksCore.settings(posted("1A2B-3C4D", "1a2b-3c4d"), JSONObject()) })
        assertEquals("", code { RootDisksCore.settings(posted(*Array(16) { "disk-$it-uuid" }), JSONObject()) })
        assertEquals("too_many", code { RootDisksCore.settings(posted(*Array(17) { "disk-$it-uuid" }), JSONObject()) })
        assertEquals("invalid", code { RootDisksCore.settings(JSONObject().put("disks", "x"), JSONObject()) })
    }

    @Test fun settingsWithoutDisksKeepCurrent() {
        val cur = RootDisksCore.settings(posted("1A2B-3C4D"), JSONObject())
        assertEquals(cur.toString(), RootDisksCore.settings(JSONObject(), cur).toString())
    }

    // --- commands ------------------------------------------------------------------------------------

    private val ctx = "u:object_r:app_data_file:s0:c37,c257,c512,c768"

    @Test fun vfatAndExfatGetOwnerOptions() {
        val v = RootDisksCore.attempts("vfat", true, 10293, 10293, ctx).single()
        assertEquals("vfat", v.fsType)
        assertTrue(v.options.startsWith("rw,"))
        assertTrue("uid=10293,gid=10293,umask=007" in v.options)
        assertTrue("context=\"$ctx\"" in v.options)
        assertEquals(listOf("exfat", "sdfat"), RootDisksCore.attempts("exfat", false, 1, 1, ctx).map { it.fsType })
        assertTrue(RootDisksCore.attempts("exfat", false, 1, 1, ctx)[0].options.startsWith("ro,"))
    }

    @Test fun unixFilesystemsGetNoOwnerOptionsAndNtfsFallsBack() {
        val e = RootDisksCore.attempts("ext4", true, 1, 1, ctx).single()
        assertFalse("uid=" in e.options)
        assertTrue("context=" in e.options)
        assertEquals(listOf("f2fs"), RootDisksCore.attempts("f2fs", false, 1, 1, ctx).map { it.fsType })
        assertEquals(listOf("ntfs3", "ntfs", "ntfs"), RootDisksCore.attempts("ntfs", true, 1, 1, ctx).map { it.fsType })
        assertTrue(RootDisksCore.attempts("ntfs", true, 1, 1, ctx).last().options.startsWith("ro,"))
        assertEquals(2, RootDisksCore.attempts("ntfs", false, 1, 1, ctx).size)
        assertTrue(RootDisksCore.attempts("swap", true, 1, 1, ctx).isEmpty())
        for (t in listOf("ext4", "vfat", "exfat", "ntfs")) assertTrue(RootDisksCore.attempts(t, false, 1, 1, ctx).all { it.options.contains("noexec") && it.options.contains("nosuid") })
    }

    @Test fun mountCommandIsQuotedAndUsesNsenterWhenNeeded() {
        val a = RootDisksCore.attempts("ntfs", false, 1, 1, ctx)
        val plain = RootDisksCore.mountScript(RootDisksCore.Ns.SAME, 99, "/dev/block/sdb1", "$root/UUID", a)
        assertTrue(plain.startsWith(RootDisksCore.realDirCheck("$root/UUID") + " && { mount -t ntfs3 -o 'ro,"))
        assertTrue(" || mount -t ntfs " in plain)
        assertFalse("nsenter" in plain)
        val ns = RootDisksCore.mountScript(RootDisksCore.Ns.NSENTER, 99, "/dev/block/sdb1", "$root/UUID", a)
        assertTrue(" && { nsenter -t 99 -m -- mount -t ntfs3" in ns)
        assertEquals(2, Regex("nsenter -t 99 -m -- mount").findAll(ns).count())
        assertTrue("'/dev/block/sdb1' '$root/UUID'" in ns)
    }

    @Test fun unmountSyncsFirstAndFallsBackToLazy() {
        val s = RootDisksCore.unmountScript(RootDisksCore.Ns.NSENTER, 7, "$root/X-1")
        assertTrue(s.startsWith("sync; nsenter -t 7 -m -- umount '"))
        assertTrue(s.contains(" || nsenter -t 7 -m -- umount -l '"))
    }

    @Test fun ownTouchesOnlyTheHomedroidFolder() {
        val s = RootDisksCore.ownScript(RootDisksCore.Ns.SAME, 7, "$root/X-1", 10293, 10293, "ext4")
        assertTrue("mkdir -p -m 770 '$root/X-1/Homedroid'" in s)
        // chmod follows links, so the mode is set when the folder is made and never changed afterwards.
        assertFalse("chmod" in s)
        assertTrue("chown -h 10293:10293 '$root/X-1/Homedroid'" in s)
        // Never follows a "Homedroid" symlink planted on a crafted disk.
        assertTrue("[ ! -L '$root/X-1/Homedroid' ]" in s)
        assertTrue(s.indexOf("[ ! -L") < s.indexOf("chown"))
        assertFalse(Regex("chown [^']*'$root/X-1'").containsMatchIn(s))
        assertFalse("-R" in s)
        assertFalse("chown" in RootDisksCore.ownScript(RootDisksCore.Ns.SAME, 7, "$root/X-1", 1, 1, "vfat"))
        assertTrue(RootDisksCore.ownedBy("10293\n", 10293))
        assertFalse(RootDisksCore.ownedBy("0", 10293))
        assertFalse(RootDisksCore.ownedBy("", 10293))
    }

    @Test fun remountSwitchesMode() {
        assertEquals("mount -o remount,ro '$root/X-1'", RootDisksCore.remountScript(RootDisksCore.Ns.SAME, 1, "$root/X-1", false))
        assertTrue(RootDisksCore.remountScript(RootDisksCore.Ns.NSENTER, 5, "$root/X-1", true).startsWith("nsenter -t 5 -m -- mount -o remount,rw"))
    }

    @Test fun scriptsAreValidShell() {
        val sh = File("/bin/sh")
        if (!sh.exists()) return
        val scripts = listOf(
            RootDisksCore.scanScript(1234),
            RootDisksCore.mountScript(RootDisksCore.Ns.NSENTER, 1, "/dev/block/sdb1", "$root/U", RootDisksCore.attempts("ntfs", true, 1, 1, ctx)),
            RootDisksCore.unmountScript(RootDisksCore.Ns.SAME, 1, "$root/U"),
            RootDisksCore.ownScript(RootDisksCore.Ns.SAME, 1, "$root/U", 1, 1, "ext4"),
        )
        for (script in scripts) {
            val f = tmp.newFile().apply { writeText(script) }
            val p = ProcessBuilder("/bin/sh", "-n", f.path).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (p.waitFor() != 0) fail("sh -n failed: $out\n$script")
        }
    }

    // --- mount points and storage volumes ------------------------------------------------------------

    @Test fun onlyDirectChildrenOfTheDisksFolderAreOurs() {
        assertTrue(RootDisksCore.isOurMountPoint("$root/1A2B-3C4D", root))
        assertFalse(RootDisksCore.isOurMountPoint(root, root))
        assertFalse(RootDisksCore.isOurMountPoint("$root/a/b", root))
        assertFalse(RootDisksCore.isOurMountPoint("$root/..", root))
        assertFalse(RootDisksCore.isOurMountPoint("$root-evil/1A2B-3C4D", root))
        assertFalse(RootDisksCore.isOurMountPoint("/storage/1A2B-3C4D", root))
        assertFalse(RootDisksCore.isOurMountPoint("/data", root))
    }

    @Test fun mountedVolumesComeFromTheMountTable() {
        val table = """
/dev/block/sda25 /data ext4 rw 0 0
/dev/block/sdf2 $root/3f9c2a51-8d44-4a0b-9f1e-0c5d7a1b2e60 ext4 rw,seclabel 0 0
/dev/block/sdg $root/0123456789ABCDEF fuseblk ro,nosuid 0 0
/dev/block/sdg $root/0123456789ABCDEF fuseblk ro,nosuid 0 0
/dev/block/sdh /storage/AAAA-BBBB vfat rw 0 0
""".trim()
        val v = RootDisksCore.mountedVolumes(table, root)
        assertEquals(listOf("0123456789ABCDEF", "3f9c2a51-8d44-4a0b-9f1e-0c5d7a1b2e60"), v.map { it.uuid })
        assertTrue(v[0].readOnly)
        assertEquals("fuseblk", v[0].type)
        assertTrue(RootDisksCore.mountedVolumes("", root).isEmpty())
    }

    @Test fun volumeLabelsAreClear() {
        assertEquals("Media", RootDisksCore.volumeLabel("Media", "X"))
        assertEquals("Media", RootDisksCore.volumeLabel("  Media ", "X"))
        assertEquals("1A2B-3C4D", RootDisksCore.volumeLabel("", "1A2B-3C4D"))
        assertEquals("1A2B-3C4D", RootDisksCore.volumeLabel(null, "1A2B-3C4D"))
    }

    @Test fun hintsAskForOwnershipOnlyWhereItMatters() {
        assertEquals("own", RootDisksCore.hint("ext4", true, false, false))
        assertEquals("", RootDisksCore.hint("ext4", true, false, true))
        assertEquals("", RootDisksCore.hint("ext4", true, true, false))
        assertEquals("", RootDisksCore.hint("ext4", false, false, false))
        assertEquals("", RootDisksCore.hint("vfat", true, false, false))
    }

    @Test fun mountsOnlyOnARealFolder() {
        val a = RootDisksCore.attempts("ext4", true, 1, 1, "u:object_r:app_data_file:s0")
        assertTrue(RootDisksCore.mountScript(RootDisksCore.Ns.SAME, 9, "/dev/block/sdb1", "$root/U", a).startsWith(RootDisksCore.realDirCheck("$root/U")))
        val base = kotlin.io.path.createTempDirectory("disks").toFile().canonicalFile
        try {
            val real = File(base, "real").apply { mkdirs() }
            val elsewhere = File(base, "elsewhere").apply { mkdirs() }
            val link = File(base, "link")
            java.nio.file.Files.createSymbolicLink(link.toPath(), elsewhere.toPath())
            val viaLinkedParent = File(link, "x").apply { mkdirs() }
            fun check(dir: String) = ProcessBuilder("/bin/sh", "-c", RootDisksCore.realDirCheck(dir)).start().waitFor()
            assertEquals(0, check(real.path))
            assertEquals(1, check(link.path))
            assertEquals(1, check(viaLinkedParent.path))
            assertEquals(1, check(File(base, "missing").path))
            assertEquals(1, check("$base/real/../real"))
        } finally { base.deleteRecursively() }
    }
}
