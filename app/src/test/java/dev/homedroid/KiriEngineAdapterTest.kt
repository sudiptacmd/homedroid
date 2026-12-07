package dev.homedroid

import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.mockito.Mockito.*

/**
 * Unit tests for KiriEngineAdapter.
 * Tests API client behavior with mocked runtime.
 */
class KiriEngineAdapterTest {

    private lateinit var adapter: KiriEngineAdapter
    private lateinit var mockContext: Context
    private lateinit var mockRuntime: KiriRuntimeManager

    @Before
    fun setUp() {
        mockContext = mock(Context::class.java)
        mockRuntime = mock(KiriRuntimeManager::class.java)
        `when`(mockRuntime.isAvailable()).thenReturn(true)
        adapter = KiriEngineAdapter(mockContext).also {
            it.runtime = mockRuntime
        }
    }

    @Test
    fun `listContainers returns empty when daemon unavailable`() {
        `when`(mockRuntime.isAvailable()).thenReturn(false)
        val containers = adapter.listContainers()
        assertTrue("Should return empty list when daemon unavailable", containers.isEmpty())
    }

    @Test
    fun `listContainers returns empty list when available but no containers`() {
        `when`(mockRuntime.isAvailable()).thenReturn(true)
        val containers = adapter.listContainers()
        assertTrue("Should return empty list when no containers", containers.isEmpty())
    }

    @Test
    fun `pullImage returns false when daemon unavailable`() {
        `when`(mockRuntime.isAvailable()).thenReturn(false)
        val result = adapter.pullImage("test:image", {})
        assertFalse("Pull should fail when daemon unavailable", result)
    }

    @Test
    fun `listImages returns empty list`() {
        val images = adapter.listImages()
        assertTrue("Should return empty list", images.isEmpty())
    }

    @Test
    fun `createContainer returns error when not implemented`() {
        val spec = KiriContainerSpec(name = "test", image = "alpine:latest")
        val result = adapter.createContainer(spec)
        assertFalse("Should fail when not implemented", result.isSuccess)
    }

    @Test
    fun `startContainer returns false when daemon unavailable`() {
        `when`(mockRuntime.isAvailable()).thenReturn(false)
        val result = adapter.startContainer("test-id")
        assertFalse("Should fail when daemon unavailable", result)
    }

    @Test
    fun `stopContainer returns false when daemon unavailable`() {
        `when`(mockRuntime.isAvailable()).thenReturn(false)
        val result = adapter.stopContainer("test-id")
        assertFalse("Should fail when daemon unavailable", result)
    }

    @Test
    fun `removeContainer returns false when daemon unavailable`() {
        `when`(mockRuntime.isAvailable()).thenReturn(false)
        val result = adapter.removeContainer("test-id")
        assertFalse("Should fail when daemon unavailable", result)
    }

    @Test
    fun `execContainer returns error when not implemented`() {
        val result = adapter.execContainer("test-id", listOf("echo", "hello"))
        assertFalse("Should fail when not implemented", result.isSuccess)
    }

    @Test
    fun `getLogs returns empty list`() {
        val logs = adapter.getLogs("test-id", 10)
        assertTrue("Should return empty list", logs.isEmpty())
    }

    @Test
    fun `inspectContainer returns error when not implemented`() {
        val result = adapter.inspectContainer("test-id")
        assertFalse("Should fail when not implemented", result.isSuccess)
    }
}

/**
 * Unit tests for KiriContainerSpec data class.
 */
class KiriContainerSpecTest {

    @Test
    fun `KiriContainerSpec can be created with defaults`() {
        val spec = KiriContainerSpec(
            name = "test-container",
            image = "alpine:latest"
        )

        assertEquals("test-container", spec.name)
        assertEquals("alpine:latest", spec.image)
        assertTrue(spec.command.isEmpty())
        assertTrue(spec.args.isEmpty())
        assertTrue(spec.env.isEmpty())
        assertTrue(spec.ports.isEmpty())
        assertTrue(spec.volumes.isEmpty())
        assertTrue(spec.labels.isEmpty())
        assertEquals(KiriRuntimeManager.DEFAULT_CPU_LIMIT_MILLICORES, spec.cpuLimit)
        assertEquals(KiriRuntimeManager.DEFAULT_MEMORY_LIMIT_MB * 1024 * 1024, spec.memoryLimit)
        assertEquals("no", spec.restartPolicy)
    }

    @Test
    fun `KiriContainerSpec can be created with custom values`() {
        val spec = KiriContainerSpec(
            name = "custom",
            image = "nginx:latest",
            command = listOf("nginx"),
            args = listOf("-g", "daemon off;"),
            env = mapOf("ENV1" to "value1"),
            ports = mapOf(80 to 8080),
            volumes = mapOf("/host/path" to "/container/path"),
            labels = mapOf("label1" to "value1"),
            cpuLimit = 100000,
            memoryLimit = 512 * 1024 * 1024,
            restartPolicy = "unless-stopped"
        )

        assertEquals("custom", spec.name)
        assertEquals("nginx:latest", spec.image)
        assertEquals(listOf("nginx"), spec.command)
        assertEquals(listOf("-g", "daemon off;"), spec.args)
        assertEquals(mapOf("ENV1" to "value1"), spec.env)
        assertEquals(mapOf(80 to 8080), spec.ports)
        assertEquals(mapOf("/host/path" to "/container/path"), spec.volumes)
        assertEquals(mapOf("label1" to "value1"), spec.labels)
        assertEquals(100000, spec.cpuLimit)
        assertEquals(512 * 1024 * 1024, spec.memoryLimit)
        assertEquals("unless-stopped", spec.restartPolicy)
    }
}

/**
 * Unit tests for KiriContainer data class.
 */
class KiriContainerTest {

    @Test
    fun `KiriContainer can be created with all fields`() {
        val container = KiriContainer(
            id = "abc123",
            name = "test-container",
            image = "alpine:latest",
            status = KiriContainer.Status.RUNNING,
            ports = listOf(KiriPort(80, 8080)),
            created = 1234567890,
            labels = mapOf("com.example.label" to "value"),
            state = mapOf("running" to "true")
        )

        assertEquals("abc123", container.id)
        assertEquals("test-container", container.name)
        assertEquals("alpine:latest", container.image)
        assertEquals(KiriContainer.Status.RUNNING, container.status)
        assertEquals(1, container.ports.size)
        assertEquals(80, container.ports[0].privatePort)
        assertEquals(8080, container.ports[0].publicPort)
        assertEquals("tcp", container.ports[0].protocol)
        assertEquals(1234567890, container.created)
        assertEquals(mapOf("com.example.label" to "value"), container.labels)
        assertEquals(mapOf("running" to "true"), container.state)
    }

    @Test
    fun `KiriContainer toJson works`() {
        val container = KiriContainer(
            id = "abc123",
            name = "test",
            image = "alpine:latest",
            status = KiriContainer.Status.RUNNING,
            ports = listOf(KiriPort(80, 8080)),
            created = 1234567890,
            labels = mapOf("label" to "value"),
            state = mapOf("state" to "running")
        )

        val json = container.toJson()
        assertEquals("abc123", json.getString("id"))
        assertEquals("test", json.getString("name"))
        assertEquals("alpine:latest", json.getString("image"))
        assertEquals("RUNNING", json.getString("status"))
        assertEquals(1, json.getJSONArray("ports").length())
        assertEquals(1234567890, json.getLong("created"))
    }
}

/**
 * Unit tests for KiriImage data class.
 */
class KiriImageTest {

    @Test
    fun `KiriImage can be created with all fields`() {
        val image = KiriImage(
            name = "alpine:latest",
            id = "sha256:abc123",
            repo = "alpine",
            tag = "latest",
            architecture = "arm64",
            size = 5_000_000,
            created = 1234567890,
            status = KiriImage.Status.PULLED
        )

        assertEquals("alpine:latest", image.name)
        assertEquals("sha256:abc123", image.id)
        assertEquals("alpine", image.repo)
        assertEquals("latest", image.tag)
        assertEquals("arm64", image.architecture)
        assertEquals(5_000_000, image.size)
        assertEquals(1234567890, image.created)
        assertEquals(KiriImage.Status.PULLED, image.status)
    }

    @Test
    fun `KiriImage toJson works`() {
        val image = KiriImage(
            name = "alpine:latest",
            id = "sha256:abc123",
            repo = "alpine",
            tag = "latest",
            architecture = "arm64",
            size = 5_000_000,
            created = 1234567890,
            status = KiriImage.Status.PULLED
        )

        val json = image.toJson()
        assertEquals("alpine:latest", json.getString("name"))
        assertEquals("sha256:abc123", json.getString("id"))
        assertEquals("alpine", json.getString("repo"))
        assertEquals("latest", json.getString("tag"))
        assertEquals("arm64", json.getString("architecture"))
        assertEquals(5_000_000, json.getLong("size"))
        assertEquals(1234567890, json.getLong("created"))
        assertEquals("PULLED", json.getString("status"))
    }
}

/**
 * Unit tests for ExecResult data class.
 */
class ExecResultTest {

    @Test
    fun `ExecResult can be created with success`() {
        val result = ExecResult(
            exitCode = 0,
            output = "Hello World",
            error = null
        )

        assertEquals(0, result.exitCode)
        assertEquals("Hello World", result.output)
        assertNull(result.error)
    }

    @Test
    fun `ExecResult can be created with error`() {
        val result = ExecResult(
            exitCode = 1,
            output = "",
            error = "Command not found"
        )

        assertEquals(1, result.exitCode)
        assertEquals("", result.output)
        assertEquals("Command not found", result.error)
    }

    @Test
    fun `ExecResult toJson works`() {
        val result = ExecResult(
            exitCode = 0,
            output = "output",
            error = null
        )

        val json = result.toJson()
        assertEquals(0, json.getInt("exitCode"))
        assertEquals("output", json.getString("output"))
        assertTrue(json.isNull("error"))
    }
}

/**
 * Unit tests for KiriPort data class.
 */
class KiriPortTest {

    @Test
    fun `KiriPort defaults protocol to tcp`() {
        val port = KiriPort(privatePort = 80)
        assertEquals(80, port.privatePort)
        assertNull(port.publicPort)
        assertEquals("tcp", port.protocol)
    }

    @Test
    fun `KiriPort accepts all fields`() {
        val port = KiriPort(privatePort = 443, publicPort = 8443, protocol = "tcp")
        assertEquals(443, port.privatePort)
        assertEquals(8443, port.publicPort)
        assertEquals("tcp", port.protocol)
    }
}

/**
 * Unit tests for KiriContainerSpecToJson converter.
 */
class KiriContainerSpecToJsonTest {

    @Test
    fun `converter creates valid JSON structure`() {
        val spec = KiriContainerSpec(
            name = "test",
            image = "alpine:latest",
            command = listOf("sh"),
            args = listOf("-c", "echo hello"),
            env = mapOf("ENV" to "value"),
            ports = mapOf(80 to 8080),
            volumes = mapOf("/host" to "/container"),
            labels = mapOf("label" to "value"),
            cpuLimit = 50000,
            memoryLimit = 256 * 1024 * 1024,
            restartPolicy = "no"
        )

        val json = KiriContainerSpecToJson(spec)

        assertEquals("alpine:latest", json.getString("Image"))
        assertEquals(listOf("sh", "-c", "echo hello"), json.getJSONArray("Cmd").toList())
        assertTrue(json.getJSONArray("Env").toList().contains("ENV=value"))
        assertEquals("value", json.getJSONObject("Labels").getString("label"))
        assertEquals(50000, json.getJSONObject("HostConfig").getLong("CpuQuota"))
        assertEquals(256 * 1024 * 1024, json.getJSONObject("HostConfig").getLong("Memory"))
        assertEquals("no", json.getJSONObject("HostConfig").getJSONObject("RestartPolicy").getString("Name"))
    }
}