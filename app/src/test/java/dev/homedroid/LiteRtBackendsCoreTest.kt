package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LiteRtBackendsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun socKeyNormalizesSupportedChipsets() {
        assertEquals("SM8850", LiteRtBackendsCore.socKey("Qualcomm", "SM8850"))
        assertEquals("SM8750", LiteRtBackendsCore.socKey("QTI", "sm8750"))
        assertEquals("QCS8275", LiteRtBackendsCore.socKey("Qualcomm", "QCS8275"))
        assertEquals("MT6993", LiteRtBackendsCore.socKey("Mediatek", "MT6993"))
        assertEquals("Tensor_G6", LiteRtBackendsCore.socKey("Google", "Tensor G6"))
        assertEquals("Tensor_G5", LiteRtBackendsCore.socKey("Google", "Google Tensor G5"))
        assertNull(LiteRtBackendsCore.socKey("Samsung", "Exynos 2400"))
        assertNull(LiteRtBackendsCore.socKey(null, null))
        assertNull(LiteRtBackendsCore.socKey("", "  "))
    }

    @Test fun vendorAndDispatchLibMatchSoc() {
        assertEquals("qualcomm", LiteRtBackendsCore.npuVendor("SM8850"))
        assertEquals("qualcomm", LiteRtBackendsCore.npuVendor("QCS8275"))
        assertEquals("mediatek", LiteRtBackendsCore.npuVendor("MT6993"))
        assertEquals("google_tensor", LiteRtBackendsCore.npuVendor("Tensor_G6"))
        assertNull(LiteRtBackendsCore.npuVendor("Exynos"))
        assertNull(LiteRtBackendsCore.npuVendor(null))

        assertEquals("libLiteRtDispatch_Qualcomm.so", LiteRtBackendsCore.dispatchLib("qualcomm"))
        assertEquals("libLiteRtDispatch_MediaTek.so", LiteRtBackendsCore.dispatchLib("mediatek"))
        assertEquals("libLiteRtDispatch_GoogleTensor.so", LiteRtBackendsCore.dispatchLib("google_tensor"))
        assertNull(LiteRtBackendsCore.dispatchLib("other"))
        assertNull(LiteRtBackendsCore.dispatchLib(null))
    }

    @Test fun orderFollowsFixedNpuGpuCpuFallback() {
        assertEquals(listOf("npu", "gpu", "cpu"), LiteRtBackendsCore.order("auto", npuReady = true, gpuReady = true, failed = emptySet()))
        assertEquals(listOf("gpu", "cpu"), LiteRtBackendsCore.order("auto", npuReady = false, gpuReady = true, failed = emptySet()))
        assertEquals(listOf("gpu", "cpu"), LiteRtBackendsCore.order("auto", npuReady = true, gpuReady = true, failed = setOf("npu")))
        assertEquals(listOf("npu", "cpu"), LiteRtBackendsCore.order("auto", npuReady = true, gpuReady = false, failed = emptySet()))
        assertEquals(listOf("cpu"), LiteRtBackendsCore.order("auto", npuReady = true, gpuReady = true, failed = setOf("npu", "gpu")))

        assertEquals(listOf("npu", "cpu"), LiteRtBackendsCore.order("npu", npuReady = true, gpuReady = true, failed = emptySet()))
        assertEquals(listOf("cpu"), LiteRtBackendsCore.order("npu", npuReady = false, gpuReady = true, failed = emptySet()))
        assertEquals(listOf("cpu"), LiteRtBackendsCore.order("npu", npuReady = true, gpuReady = true, failed = setOf("npu")))

        assertEquals(listOf("gpu", "cpu"), LiteRtBackendsCore.order("gpu", npuReady = true, gpuReady = true, failed = emptySet()))
        assertEquals(listOf("cpu"), LiteRtBackendsCore.order("gpu", npuReady = true, gpuReady = false, failed = emptySet()))
        assertEquals(listOf("cpu"), LiteRtBackendsCore.order("gpu", npuReady = true, gpuReady = true, failed = setOf("gpu")))

        assertEquals(listOf("cpu"), LiteRtBackendsCore.order("cpu", npuReady = true, gpuReady = true, failed = emptySet()))
        // Even if "cpu" appears in failed, cpu stays the final fallback.
        assertEquals(listOf("cpu"), LiteRtBackendsCore.order("auto", npuReady = false, gpuReady = false, failed = setOf("cpu")))
    }

    @Test fun parseProbeHandlesNoiseAndMalformedOutput() {
        val ok = LiteRtBackendsCore.parseProbe("INFO: init\n{\"npu\":true,\"npuReason\":\"ok\",\"gpu\":false,\"gpuReason\":\"missing\"}\n")
        assertEquals(LiteRtBackendsCore.ProbeResult(true, "ok", false, "missing"), ok)
        assertNull(LiteRtBackendsCore.parseProbe("not json"))
        assertNull(LiteRtBackendsCore.parseProbe("{\"only\":1}"))
        assertNull(LiteRtBackendsCore.parseProbe("{broken"))
    }

    @Test fun parseHealthReadsValidBackendsOnly() {
        assertEquals("npu", LiteRtBackendsCore.parseHealth("{\"status\":\"ok\",\"backend\":\"npu\"}"))
        assertEquals("gpu", LiteRtBackendsCore.parseHealth("{\"status\":\"ok\",\"backend\":\"gpu\",\"idle\":true}"))
        assertEquals("cpu", LiteRtBackendsCore.parseHealth("{\"status\":\"ok\",\"backend\":\"cpu\"}"))
        assertNull(LiteRtBackendsCore.parseHealth("{\"status\":\"loading\"}"))
        assertNull(LiteRtBackendsCore.parseHealth("{\"status\":\"ok\",\"backend\":\"tpu\"}"))
        assertNull(LiteRtBackendsCore.parseHealth("invalid"))
    }

    @Test fun parseBenchReadsPrefillAndDecodeSpeeds() {
        val res = LiteRtBackendsCore.parseBench("log line\n{\"backend\":\"cpu\",\"pp\":142.5,\"tg\":21.3}\n")
        assertEquals(142.5, res!!.first, 0.001)
        assertEquals(21.3, res.second, 0.001)
        assertNull(LiteRtBackendsCore.parseBench("{\"pp\":-1,\"tg\":5}"))
        assertNull(LiteRtBackendsCore.parseBench("{\"backend\":\"cpu\"}"))
        assertNull(LiteRtBackendsCore.parseBench(""))
    }

    @Test fun failedMarkersAreReadAndCleared() {
        val state = tmp.newFolder("state")
        assertEquals(emptySet<String>(), LiteRtBackendsCore.readFailed(File(state, LiteRtBackendsCore.FAILED_FILE)))

        File(state, LiteRtBackendsCore.FAILED_FILE).writeText("npu\ninvalid\n gpu \n")
        File(state, LiteRtBackendsCore.ATTEMPT_FILE).writeText("gpu\n")
        assertEquals(setOf("npu", "gpu"), LiteRtBackendsCore.readFailed(File(state, LiteRtBackendsCore.FAILED_FILE)))

        LiteRtBackendsCore.clearFailed(state)
        assertFalse(File(state, LiteRtBackendsCore.FAILED_FILE).exists())
        assertFalse(File(state, LiteRtBackendsCore.ATTEMPT_FILE).exists())
        assertTrue(LiteRtBackendsCore.readFailed(File(state, LiteRtBackendsCore.FAILED_FILE)).isEmpty())
    }
}
