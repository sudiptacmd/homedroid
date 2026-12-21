package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AiCoreTest {
    private val openai = Provider("openai", "openai", "OpenAI", AiCore.baseUrl("openai", ""), "sk-1", listOf("gpt-4o-mini"))
    private val ollama = Provider("pc", "compatible", "PC", AiCore.baseUrl("compatible", "http://192.168.1.10:11434/v1/"), "", listOf("llama3.1:8b"))
    private val providers = listOf(openai, ollama)

    @Test fun localModelCarriesTheLoopbackKeyButCloudModelsDoNot() {
        val local = AiCore.resolve("local/qwen", providers, "qwen", true, false, "", "hd-secret")
        assertEquals("hd-secret", local.key)
        assertEquals("", AiCore.resolve("local/qwen", providers, "qwen", true, false, "").key)
        assertEquals("", AiCore.resolve("pc/llama3.1:8b", providers, "qwen", true, false, "", "hd-secret").key)
    }

    @Test fun modelIdsPickTheirService() {
        val local = AiCore.resolve("local/qwen", providers, "qwen", localUp = true, hot = false, fallback = "")
        assertTrue(local.local)
        assertEquals("http://127.0.0.1:8091/v1/chat/completions", local.url)
        val cloud = AiCore.resolve("openai/gpt-4o-mini", providers, "qwen", true, false, "")
        assertEquals("https://api.openai.com/v1/chat/completions", cloud.url)
        assertEquals("gpt-4o-mini", cloud.model)
        assertEquals("sk-1", cloud.key)
        // A model name may contain slashes and colons; only the first part names the service.
        val pc = AiCore.resolve("pc/llama3.1:8b", providers, null, false, false, "")
        assertEquals("http://192.168.1.10:11434/v1/chat/completions", pc.url)
        assertEquals("llama3.1:8b", pc.model)
    }

    @Test fun unknownModelsAndEmptyNamesAreRefused() {
        for (m in listOf("nope/x", "openai/", "local/other", "", "local/")) {
            assertThrows(m, IllegalArgumentException::class.java) { AiCore.resolve(m, providers, "qwen", true, false, "") }
        }
    }

    @Test fun localModelFallsBackToTheCloudWhenDownOrHot() {
        val down = AiCore.resolve("local/qwen", providers, "qwen", localUp = false, hot = false, fallback = "openai/gpt-4o-mini")
        assertFalse(down.local)
        assertTrue(down.note!!.contains("isn't running"))
        val hot = AiCore.resolve("local/qwen", providers, "qwen", localUp = true, hot = true, fallback = "openai/gpt-4o-mini")
        assertTrue(hot.note!!.contains("too hot"))
        // Hot without a fallback: still answers locally, just slowly.
        assertTrue(AiCore.resolve("local/qwen", providers, "qwen", true, true, "").local)
        assertThrows(IllegalStateException::class.java) { AiCore.resolve("local/qwen", providers, "qwen", false, false, "") }
        // A fallback is never another local model.
        assertThrows(IllegalStateException::class.java) { AiCore.resolve("local/qwen", providers, "qwen", false, false, "local/qwen") }
    }

    @Test fun onlyChatModelsAreListed() {
        val openaiIds = listOf("gpt-4o-mini", "gpt-4o-audio-preview", "text-embedding-3-small", "o3-mini", "dall-e-3", "whisper-1", "gpt-4o-realtime-preview", "tts-1")
        assertEquals(listOf("gpt-4o-mini", "o3-mini"), AiCore.chatModels("openai", openaiIds))
        val gemini = listOf("models/gemini-2.5-flash", "models/text-embedding-004", "models/gemini-2.0-flash-live-001", "models/imagen-3.0")
        assertEquals(listOf("gemini-2.5-flash"), AiCore.chatModels("gemini", gemini))
        assertEquals(listOf("a", "b"), AiCore.chatModels("compatible", listOf("b", "a", "a")))
    }

    @Test fun addressesAndIds() {
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", AiCore.baseUrl("gemini", "ignored"))
        assertTrue(AiCore.validBaseUrl("http://192.168.1.10:11434/v1"))
        assertTrue(AiCore.validBaseUrl("https://openrouter.ai/api/v1"))
        assertFalse(AiCore.validBaseUrl("file:///etc/passwd"))
        assertFalse(AiCore.validBaseUrl("http://x/v1?y=1"))
        assertFalse(AiCore.validBaseUrl("http://a b/"))
        assertEquals("my-pc", AiCore.slug("My PC!", emptyList()))
        assertEquals("openai-2", AiCore.slug("openai", listOf("openai")))
        assertEquals("local-2", AiCore.slug("Local", emptyList()))
    }

    @Test fun answersAndErrorsAreRead() {
        assertEquals("Hi", AiCore.content(JSONObject("""{"choices":[{"message":{"role":"assistant","content":" Hi "}}]}""")))
        assertEquals("bad key", AiCore.errorMessage("""{"error":{"message":"bad key","type":"auth"}}"""))
        assertEquals("nope", AiCore.errorMessage("""{"error":"nope"}"""))
        assertEquals("<html>", AiCore.errorMessage("<html>"))
    }

    @Test fun keysStayOutOfThePublicView() {
        val o = openai.toPublic()
        assertFalse(o.toString().contains("sk-1"))
        assertTrue(o.getBoolean("hasKey"))
        assertEquals("sk-1", Provider.from(openai.toStored()).apiKey)
    }

    private fun pick(ramMb: Long, free: Long = 50L shl 30, cores: Int = 8, tg: Double? = null, benchBytes: Long? = null) =
        AiCore.advise(AiCore.CATALOG, ramMb, free, cores, tg, benchBytes).filterValues { it.recommended }.keys.singleOrNull()

    @Test fun recommendsTheBestModelThatFitsMemory() {
        // 12 GB flagship: Gemma 4 E4B fits comfortably in ~3.5 GB active RAM (< 55% of 11.5 GB).
        assertEquals("gemma4-e4b", pick(11_500))
        // ~6 GB phone: Gemma 4 E2B runs in ~2.2 GB; Gemma 4 E4B is tight.
        assertEquals("gemma4-e2b", pick(5_600))
        assertEquals("tight", AiCore.advise(AiCore.CATALOG, 5_600, 50L shl 30, 8, null, null).getValue("gemma4-e4b").fit)
        // 3 GB phone: LFM2.5 1.2B (~1.3 GB) or Qwen3/LFM3 1.7B (~1.6 GB) fit comfortably.
        assertEquals("lfm3-1.7b", pick(3_000))
        // 2.5 GB phone: LFM2.5 1.2B fits comfortably (< 55% of 2500 MB = 1375 MB).
        assertEquals("lfm2.5-1.2b", pick(2_500))
        // 1.4 GB phone: even Qwen3 0.6B (~825 MB to run) does not fit comfortably.
        assertNull(pick(1_400))
    }

    @Test fun storageAndCoresLimitTheRecommendation() {
        // Not enough free space for the bigger ones.
        assertEquals("qwen3-0.6b", pick(11_500, free = 1_200_000_000L))
        assertEquals("no-space", AiCore.advise(AiCore.CATALOG, 11_500, 1_200_000_000L, 8, null, null).getValue("gemma4-e4b").fit)
        // A 4-core phone without a benchmark: no model over 1.2 GB activeBytes.
        assertEquals("lfm3-1.7b", pick(11_500, cores = 4))
    }

    @Test fun aBenchmarkDecidesBySpeed() {
        val small = 343_490_560L // measured with Qwen3 0.6B
        // 0.6B writes 40 tokens/s: Gemma 4 E4B runs ~2.5 GB active → ~5.5 tokens/s, recommended.
        assertEquals("gemma4-e4b", pick(11_500, tg = 40.0, benchBytes = small))
        // 0.6B writes only 15 tokens/s: LFM3 1.7B (~5.2 tok/s) is the largest usable one.
        assertEquals("lfm3-1.7b", pick(11_500, tg = 15.0, benchBytes = small))
        val advice = AiCore.advise(AiCore.CATALOG, 11_500, 50L shl 30, 8, 15.0, small)
        assertTrue(advice.getValue("gemma4-e4b").reason.contains("slow"))
        assertEquals(15.0, advice.getValue("qwen3-0.6b").wordsPerSecond!!, 0.01)
        // Even a slow benchmark never leaves the user without advice for the smallest model.
        assertTrue(advice.getValue("qwen3-0.6b").reason.isNotEmpty())
    }

    @Test fun gemma4EModelsAreJudgedByTheWeightsTheyRun() {
        val e2b = AiCore.CATALOG.single { it.id == "gemma4-e2b" }
        assertTrue(e2b.activeBytes < e2b.bytes)
        assertTrue(e2b.ramMb < 2_500)
        // A 4-core phone without a benchmark only gets models that run under 1.2 GB per token.
        assertNotEquals("gemma4-e2b", pick(11_500, cores = 4))
        assertNotEquals("gemma4-e4b", pick(11_500, cores = 4))
    }

    @Test fun catalogFilesAreLitertlmWithPinnedHashes() {
        val hex64 = Regex("[0-9a-f]{64}")
        for (m in AiCore.CATALOG) {
            assertTrue(m.file.endsWith(".litertlm"))
            assertTrue(m.url.startsWith("https://huggingface.co/"))
            assertTrue(hex64.matches(m.sha256))
            for ((soc, v) in m.npu) {
                assertTrue("bad soc key $soc", soc.isNotBlank())
                assertTrue(v.file.endsWith(".litertlm"))
                assertTrue(v.url.startsWith("https://huggingface.co/"))
                assertTrue(hex64.matches(v.sha256))
                assertTrue(v.bytes > 0)
            }
        }
        assertEquals(AiCore.CATALOG.size, AiCore.CATALOG.map { it.id }.toSet().size)
        assertTrue(AiCore.CATALOG.any { it.id == "lfm2.5-1.2b" && it.npu.containsKey("SM8850") && it.npu.containsKey("Tensor_G6") })
    }
}
