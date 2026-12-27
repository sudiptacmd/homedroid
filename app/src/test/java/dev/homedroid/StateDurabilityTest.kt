package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Saved state that is damaged must survive the next save, and the firewall must close rather than open. */
class StateDurabilityTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ip(s: String) = FirewallCore.parseIp(s)!!
    private fun file(name: String, text: String) = File(tmp.root, name).apply { writeText(text) }
    private fun allow(cidr: String) = FirewallCore.Rule("allow", FirewallCore.parseCidr(cidr)!!, "all", "")

    @Test fun missingFirewallFileAllows() {
        val loaded = FirewallCore.load(File(tmp.root, "firewall.json"))
        assertFalse(loaded.damaged)
        assertTrue(loaded.allows("dashboard", ip("8.8.8.8")))
        assertTrue(loaded.allows("web", null))
    }

    @Test fun savedFirewallRulesLoadAgain() {
        val f = File(tmp.root, "firewall.json")
        assertNull(FirewallCore.save(f, FirewallCore.load(f), listOf(allow("10.0.0.0/8")), panel = false))
        val loaded = FirewallCore.load(f)
        assertFalse(loaded.damaged)
        assertEquals("10.0.0.0/8", loaded.rules.single().cidr.toString())
        assertFalse(File(tmp.root, "firewall.json.tmp").exists())
    }

    @Test fun damagedFirewallFileClosesEverythingButThePanel() {
        for (text in listOf("", "{", "[]", "{}", """{"rules":"x"}""", """{"rules":[{"action":"deny","cidr":"nope"}]}""")) {
            val loaded = FirewallCore.load(file("firewall.json", text))
            assertTrue(text, loaded.damaged)
            for (address in listOf("8.8.8.8", "192.168.1.2", "2001:db8::1", "127.0.0.1")) {
                assertFalse("$text $address", loaded.allows("dashboard", ip(address)))
            }
            assertFalse(loaded.allows("dashboard", null))
            assertFalse(loaded.allows("dashboard", ip("192.168.1.2"), trustedLocal = true))
            assertTrue(loaded.allows("dashboard", ip("127.0.0.1"), trustedLocal = true))
            // Caddy and port forwards only see the rules.
            assertFalse(FirewallCore.allows(loaded.rules, "web", ip("8.8.8.8")))
            assertTrue(FirewallCore.caddyRules(loaded.rules)!!.contains("0.0.0.0/0 ::/0"))
        }
        // A directory where the file should be can't be read either.
        assertTrue(FirewallCore.load(tmp.newFolder("dir")).damaged)
    }

    @Test fun damagedFirewallFileIsOnlyReplacedOnPurpose() {
        val f = file("firewall.json", "{broken")
        val loaded = FirewallCore.load(f)
        val next = listOf(allow("10.0.0.0/8"))
        assertNotNull(FirewallCore.save(f, loaded, next, panel = false))
        assertNotNull(FirewallCore.save(f, loaded, loaded.rules + next, panel = true))
        assertNotNull(FirewallCore.save(f, loaded, loaded.rules.take(1), panel = true))
        assertEquals("{broken", f.readText())

        assertNull(FirewallCore.save(f, loaded, next, panel = true))
        assertFalse(FirewallCore.load(f).damaged)
        assertEquals("{broken", File(tmp.root, "firewall.json.damaged").readText())
    }

    @Test fun damagedStacksFileIsNotOverwritten() {
        for (text in listOf("[", "{}", "[1]", """[{"name":"no id"}]""")) {
            val f = file("compose-stacks.json", text)
            assertThrows(IllegalArgumentException::class.java) { ComposeStacks.readStacks(f) }
            assertThrows(IllegalArgumentException::class.java) { ComposeStacks.writeStacks(f, emptyList()) }
            assertEquals(text, f.readText())
        }
    }

    @Test fun stacksAreSavedWhole() {
        val f = File(tmp.root, "new/compose-stacks.json")
        assertTrue(ComposeStacks.readStacks(f).isEmpty())
        val stack = ComposeCore.StackDef(id = "web", name = "Web", yaml = "services: {}", enabled = true, services = emptyList(), createdAt = 1)
        ComposeStacks.writeStacks(f, listOf(stack))
        ComposeStacks.writeStacks(f, listOf(stack))
        assertEquals(listOf(stack), ComposeStacks.readStacks(f))
        assertFalse(File(f.path + ".tmp").exists())
        f.writeText("")
        ComposeStacks.writeStacks(f, listOf(stack))
        assertEquals(listOf(stack), ComposeStacks.readStacks(f))
    }

    @Test fun damagedRoutinesFileIsNotOverwritten() {
        for (text in listOf("[", "{}", "[1]")) {
            val f = file("routines.json", text)
            assertThrows(IllegalArgumentException::class.java) { Routines.writeList(f, emptyList()) }
            assertEquals(text, f.readText())
        }
        val f = File(tmp.root, "fresh.json")
        Routines.writeList(f, listOf(JSONObject().put("id", "a")))
        assertEquals("a", Routines.readList(f).single().getString("id"))
        assertFalse(File(f.path + ".tmp").exists())
    }

    @Test fun damagedBackupSettingsAreNotOverwritten() {
        val defaults = BackupsCore.State(BackupsCore.DEFAULT, 7, emptyMap())
        for (text in listOf("{", "[]", "{}", """{"settings":{"keep":-1}}""")) {
            val f = file("backups.json", text)
            assertTrue(text, BackupsCore.damaged(f))
            assertThrows(IOException::class.java) { BackupsCore.saveState(f, defaults) }
            assertEquals(text, f.readText())
        }
        val f = File(tmp.root, "fresh.json")
        assertFalse(BackupsCore.damaged(f))
        BackupsCore.saveState(f, defaults)
        BackupsCore.saveState(f, defaults)
        assertFalse(BackupsCore.damaged(f))
        assertEquals(7L, BackupsCore.parseState(f.readText()).lastSlot)
        assertFalse(File(f.path + ".tmp").exists())
    }

    @Test fun secretIsMadeOnceAndAnEmptyOneAgain() {
        val f = File(tmp.root, ".secret")
        val first = Apps.readOrCreateSecret(f)
        assertEquals(24, first.length)
        assertEquals(first, Apps.readOrCreateSecret(f))
        assertFalse(File(f.path + ".tmp").exists())
        f.writeText("")
        val second = Apps.readOrCreateSecret(f)
        assertEquals(24, second.length)
        assertEquals(second, f.readText())
    }
}
