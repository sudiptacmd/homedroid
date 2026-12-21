package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/** A cloud AI service the user connected: OpenAI, Google Gemini, or any OpenAI-compatible API. */
class Provider(
    val id: String,
    /** "openai", "gemini" or "compatible". */
    val type: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    /** Chat models it offers, as last listed. */
    val models: List<String>,
) {
    /** For the dashboard: never the key itself. */
    fun toPublic(): JSONObject = JSONObject().put("id", id).put("type", type).put("name", name).put("baseUrl", baseUrl)
        .put("hasKey", apiKey.isNotEmpty()).put("models", JSONArray(models))

    fun toStored(): JSONObject = toPublic().put("apiKey", apiKey).apply { remove("hasKey") }

    fun withModels(m: List<String>) = Provider(id, type, name, baseUrl, apiKey, m)

    companion object {
        fun from(o: JSONObject) = Provider(
            o.getString("id"), o.getString("type"), o.optString("name"), o.getString("baseUrl"), o.optString("apiKey"),
            o.optJSONArray("models")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty(),
        )
    }
}

/** An AOT-compiled NPU companion file for a specific SoC (e.g. `SM8850`, `Tensor_G6`, `MT6993`). */
class NpuVariant(val url: String, val bytes: Long, val sha256: String) {
    val file get() = url.substringAfterLast('/')
}

/**
 * A model the dashboard offers to download and run on the phone.
 *
 * [activeBytes] is the part of the weights each token actually runs through. It is all of them
 * for most models; Gemma 4's per-layer embeddings are only looked up, so its E models write
 * and use memory like a model a fraction of their file size.
 *
 * [npu] maps normalized SoC keys (see [LiteRtBackendsCore.socKey]) to optional AOT-compiled NPU
 * `.litertlm` files. The main [url] is always the universal GPU/CPU file so fallback works.
 */
class LocalModel(
    val id: String,
    val name: String,
    val url: String,
    val bytes: Long,
    val sha256: String,
    val note: String,
    val activeBytes: Long = bytes,
    val npu: Map<String, NpuVariant> = emptyMap(),
) {
    val file get() = url.substringAfterLast('/')

    /** Rough memory needed to run it with a 4k context: weights plus cache and runtime. */
    val ramMb get() = activeBytes / 1048576 * 13 / 10 + 400
}

/**
 * Where an AI request goes. Model ids carry their origin: "local/<name>" runs on this phone
 * (LiteRT-LM's OpenAI-compatible server on [LOCAL_PORT]), "<provider id>/<model>" goes to that
 * cloud service. Every service speaks the OpenAI chat API, Gemini through Google's compatibility
 * endpoint.
 */
object AiCore {
    const val PORT = 8090
    const val LOCAL_PORT = 8091

    private const val HF = "https://huggingface.co"
    val CATALOG = listOf(
        LocalModel(
            "qwen3-0.6b", "Qwen3 0.6B",
            "$HF/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            343490560L, "bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0",
            "Fastest; fine for short summaries",
            npu = mapOf(
                "MT6993" to NpuVariant(
                    "$HF/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.mediatek.mt6993.litertlm",
                    1202913280L, "cc87c8a3df6eb680266a385c22fc3e867824495ff676583716ebe77e6ddd6c97",
                ),
            ),
        ),
        LocalModel(
            "lfm2.5-1.2b", "LFM2.5 1.2B Instruct",
            "$HF/litert-community/LFM2.5-1.2B-Instruct/resolve/main/LFM2.5-1.2B-Instruct_int4_v0200.litertlm",
            737427456L, "44d1e3d002b84f68fe22ebd5605499d5b4dcfa721f9db0160db1ec7d2519591e",
            "Liquid AI (LFM Open License v1.0): fast hybrid model, good balance for most phones",
            npu = mapOf(
                "SM8850" to NpuVariant(
                    "$HF/litert-community/LFM2.5-1.2B-Instruct/resolve/main/LFM2.5-1.2B-Instruct_Qualcomm_SM8850.litertlm",
                    1349289216L, "86f17dbcd82ccfcf651d36a2c1712e9cef99bec740e2eea17c918142d55c8a0e",
                ),
                "Tensor_G6" to NpuVariant(
                    "$HF/litert-community/LFM2.5-1.2B-Instruct/resolve/main/LFM2.5-1.2B-Instruct_Google_Tensor_G6.litertlm",
                    2317075712L, "f405004b1d7644e7dc0551b92241762c4986def0b6d4098344ebd4b75b3f1e9e",
                ),
            ),
        ),
        LocalModel(
            "qwen3-1.7b", "Qwen3 1.7B",
            "$HF/litert-community/Qwen3-1.7B/resolve/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
            977184032L, "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8",
            "Small, multilingual",
        ),
        LocalModel(
            "lfm3-1.7b", "LFM3 1.7B",
            "$HF/litert-community/LFM3-1.7B-LiteRT/resolve/main/LFM3-1.7B_int4_gpu_ekv2048.litertlm",
            989282304L, "b78c1171786072fe6a820df196392b7823822ab6206bb8df4113051642ecf7a0",
            "Liquid AI (LFM Open License v1.0): more capable hybrid model",
            npu = mapOf(
                "SM8850" to NpuVariant(
                    "$HF/litert-community/LFM3-1.7B-LiteRT/resolve/main/LFM3-1.7B_Qualcomm_SM8850.litertlm",
                    2078032624L, "6922ffa70cbc2fdfe1f4f481a3dc1dab844aec4f36bb96bb8cd54384e61c9355",
                ),
                "Tensor_G6" to NpuVariant(
                    "$HF/litert-community/LFM3-1.7B-LiteRT/resolve/main/LFM3-1.7B_Google_Tensor_G6.litertlm",
                    1036665584L, "9af0d87f20aaa948210c9e3a6e9a68b1933a7144da184619436bac85f93ddb3c",
                ),
            ),
        ),
        LocalModel(
            "qwen3.5-2b", "Qwen3.5 2B",
            "$HF/litert-community/Qwen3.5-2B/resolve/main/Qwen3.5-2B_int8_gpu_composite_v0200.litertlm",
            2042986496L, "3310d2c2694c7a452e07100802d0e47bd19586be597ad2c3ff8af2cfcce17de7",
            "Better answers; needs 6 GB of RAM or more",
        ),
        LocalModel(
            "gemma4-e2b", "Gemma 4 E2B",
            "$HF/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it-gpu.litertlm",
            2386877044L, "3128b3d7ac7f261fce24d69fb25f1c6138be9abda54f54d6693c759564121396",
            "Newest Gemma: smart for its speed, multilingual; runs like a 2B model",
            activeBytes = 1_450_000_000L,
            npu = mapOf(
                "Tensor_G5" to NpuVariant(
                    "$HF/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it_Google_Tensor_G5.litertlm",
                    3206299658L, "72d056066f34362adcecf6b76995de67ad899f6f33dfe9079593c1acd2984191",
                ),
                "Tensor_G6" to NpuVariant(
                    "$HF/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it_Google_Tensor_G6.litertlm",
                    3453960202L, "d6cbe8d625f4965a8c32565f65ae774d19598d0d967a4c2101a7e04988daaf58",
                ),
            ),
        ),
        LocalModel(
            "qwen3.5-4b", "Qwen3.5 4B",
            "$HF/litert-community/Qwen3.5-4B/resolve/main/Qwen3.5-4B_mixed_int4_gpu_composite_v0200.litertlm",
            2698231808L, "50bdbc9196d24b427e8b36175bec357dcb5200986f331f5ecd77ded009c187ef",
            "Strong reasoning; needs 8 GB of RAM",
        ),
        LocalModel(
            "gemma4-e4b", "Gemma 4 E4B",
            "$HF/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it-gpu.litertlm",
            3357796980L, "06ae3ca30bb4d7f98b4a34444cf67d31ce822d71af91de7ad5b3f808d4508e2a",
            "Best quality here; needs 8 GB of RAM or more",
            activeBytes = 2_500_000_000L,
        ),
    )

    /** How a catalog model suits this phone; see [advise]. */
    class Advice(val fit: String, val recommended: Boolean, val wordsPerSecond: Double?, val reason: String)

    /** Below this an answer feels stuck; a model must reach it to be recommended. */
    const val USABLE_SPEED = 5.0

    /**
     * Advice for each catalog model on a phone with [ramTotalMb] of memory, [freeBytes] free
     * where models are kept and [cores] CPU cores. With a benchmark ([benchTg] tokens/s
     * writing with a model of [benchBytes]), speeds are estimated from it: writing speed is
     * bound by memory bandwidth, so it scales inversely with model size.
     *
     * The recommendation is the largest (best) model that fits comfortably in memory and
     * storage and, when speed can be estimated, still reaches [USABLE_SPEED]. Without a
     * benchmark, phones with fewer than 8 cores aren't recommended models over 1.2 GB.
     */
    fun advise(catalog: List<LocalModel>, ramTotalMb: Long, freeBytes: Long, cores: Int, benchTg: Double?, benchBytes: Long?): Map<String, Advice> {
        fun speed(m: LocalModel) = if (benchTg != null && benchTg > 0 && benchBytes != null && benchBytes > 0) benchTg * benchBytes / m.activeBytes else null
        fun fit(m: LocalModel) = when {
            m.bytes > freeBytes - (512L shl 20) -> "no-space"
            m.ramMb < ramTotalMb * 0.55 -> "fits"
            m.ramMb < ramTotalMb * 0.75 -> "tight"
            else -> "too-big"
        }
        val usable = catalog.filter { m ->
            fit(m) == "fits" && (speed(m)?.let { it >= USABLE_SPEED } ?: (cores >= 8 || m.activeBytes <= 1_200_000_000L))
        }
        val best = usable.maxByOrNull { it.bytes }
        return catalog.associate { m ->
            val s = speed(m)
            val f = fit(m)
            m.id to Advice(f, m === best, s, when {
                m === best -> if (s != null) "The best model that answers quickly here (about %.0f words/s)".format(s)
                    else "The best model that fits this phone's memory; run the benchmark to check its speed"
                f == "no-space" -> "Not enough free space where models are kept"
                f == "too-big" -> "Needs more memory than this phone has"
                f == "tight" -> "Fits, but leaves little memory for your other apps"
                s != null && s < USABLE_SPEED -> "Fits, but slow here (about %.1f words/s)".format(s)
                s != null -> "About %.0f words/s here".format(s)
                else -> ""
            })
        }
    }

    /** The API root for a provider [type]; only "compatible" uses the address the user gave. */
    fun baseUrl(type: String, given: String): String = when (type) {
        "openai" -> "https://api.openai.com/v1"
        "gemini" -> "https://generativelanguage.googleapis.com/v1beta/openai"
        else -> given.trim().trimEnd('/')
    }

    fun validBaseUrl(s: String) = Regex("""https?://[A-Za-z0-9.\-\[\]:]+(:\d{1,5})?(/[A-Za-z0-9._~\-/]*)?""").matches(s)

    /** A short id for a provider from its name, unique among [taken]. */
    fun slug(name: String, taken: Collection<String>): String {
        val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).ifEmpty { "ai" }
        if (base != "local" && base !in taken) return base
        return generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in taken }
    }

    /** Chat models from a provider's /models list; OpenAI also lists speech, image and embedding models. */
    fun chatModels(type: String, ids: List<String>): List<String> {
        val clean = ids.map { it.removePrefix("models/") }.distinct()
        return when (type) {
            "openai" -> clean.filter { Regex("^(gpt-|o\\d|chatgpt-)").containsMatchIn(it) &&
                !Regex("audio|realtime|tts|transcribe|image|embedding|search|instruct|moderation").containsMatchIn(it) }
            "gemini" -> clean.filter { it.startsWith("gemini") && !Regex("embedding|image|tts|live|aqa").containsMatchIn(it) }
            else -> clean
        }.sorted()
    }

    class Target(
        /** The chat completions URL. */
        val url: String,
        val key: String,
        /** The model name the service knows. */
        val model: String,
        val local: Boolean,
        /** "On this phone" or the service's name, for labels and logs. */
        val label: String,
        /** Why a fallback was used, if it was. */
        val note: String? = null,
        /** The full id that was used. */
        val id: String = "",
    )

    /**
     * Picks where [model] runs. A local model that isn't running, or a phone that is too [hot],
     * uses [fallback] when one is set. Throws IllegalArgumentException for an unknown model and
     * IllegalStateException when nothing can answer.
     */
    fun resolve(model: String, providers: List<Provider>, localAlias: String?, localUp: Boolean, hot: Boolean, fallback: String, localKey: String = ""): Target {
        fun pick(m: String): Target? {
            if (m.startsWith("local/")) {
                if (localAlias == null || m != "local/$localAlias") return null
                return Target("http://127.0.0.1:$LOCAL_PORT/v1/chat/completions", localKey, localAlias, true, "On this phone", id = m)
            }
            val p = providers.firstOrNull { m.startsWith(it.id + "/") && m.length > it.id.length + 1 } ?: return null
            return Target("${p.baseUrl}/chat/completions", p.apiKey, m.removePrefix(p.id + "/"), false, p.name, id = m)
        }
        val t = pick(model) ?: throw IllegalArgumentException("Unknown model $model")
        if (!t.local || localUp && !hot) return t
        val fb = fallback.takeIf { it.isNotEmpty() && it != model }?.let(::pick)?.takeIf { !it.local }
        if (fb != null) {
            val why = if (!localUp) "the on-phone model isn't running" else "the phone is too hot"
            return Target(fb.url, fb.key, fb.model, false, fb.label, "Used ${fb.label} because $why", fb.id)
        }
        if (!localUp) throw IllegalStateException("The on-phone model isn't running yet. Pick a model in AI → On this phone, or choose a cloud model.")
        return t
    }

    /** The text of a non-streaming chat completion. */
    fun content(response: JSONObject): String =
        response.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")?.trim().orEmpty()

    /** A provider's error message from its JSON body, in either common shape. */
    fun errorMessage(body: String): String = try {
        val o = JSONObject(body)
        o.optJSONObject("error")?.optString("message")?.takeIf { it.isNotEmpty() } ?: o.optString("error").ifEmpty { body.take(300) }
    } catch (_: Exception) { body.take(300) }
}
