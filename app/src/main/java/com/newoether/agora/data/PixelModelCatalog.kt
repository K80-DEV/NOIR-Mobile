package com.newoether.agora.data

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The `.litertlm` models for one [use] that Google's LiteRT community currently offers on Hugging Face, for one chip.
 *
 * Checksums always come from Hugging Face itself. A download mirror then cannot replace a file.
 */
internal class PixelModelCatalog(
    private val http: OkHttpClient,
    private val chip: String,
    /** Larger files would not leave the phone enough memory. */
    private val maxBytes: Long,
    private val cache: File,
    private val use: ModelUse = ModelUse.CHAT,
) {
    /** The list from the last time, so that it also opens without a connection. */
    fun cached(): List<RecommendedGguf> =
        runCatching { JSON.decodeFromString<List<RecommendedGguf>>(cache.readText()) }.getOrDefault(emptyList())
            .filter { it.isSafe() && it.use == use }

    /** Throws [IOException] without a connection. [keep] holds models that must stay, such as unfinished downloads. */
    suspend fun refresh(keep: (RecommendedGguf) -> Boolean): List<RecommendedGguf> = coroutineScope {
        val candidates = pickPixelFiles(JSON.decodeFromString(get(LIST)), pixelGeneration(chip), use, isPixelChip(chip))
        val slots = Semaphore(6)
        val found = candidates.map { candidate ->
            async {
                slots.withPermit {
                    try {
                        val url = "$API/${candidate.repo}/tree/${candidate.revision}"
                        val file = JSON.decodeFromString<List<HubFile>>(get(url)).find { it.path == candidate.file }
                        file?.lfs?.let { candidate.copy(size = it.size, sha256 = it.oid) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: IOException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull().filter { it.isSafe() && it.size <= maxBytes }
        if (found.isEmpty()) throw IOException("No models found")
        val models = (cached().filter(keep) + found).distinctBy { it.sha256 }
        runInterruptible(Dispatchers.IO) { runCatching { cache.writeText(JSON.encodeToString(models)) } }
        models
    }

    private suspend fun get(url: String): String = runInterruptible(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val source = response.body.source()
            if (source.request(MAX_RESPONSE + 1)) throw IOException("The list is too long")
            source.readUtf8()
        }
    }

    private companion object {
        const val API = "https://huggingface.co/api/models"
        const val LIST = "$API?author=$OWNER&filter=litert-lm&limit=1000&expand[]=siblings&expand[]=gated" +
            "&expand[]=tags&expand[]=pipeline_tag&expand[]=sha&expand[]=downloads"
        const val MAX_RESPONSE = 4L * 1024 * 1024
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

private const val OWNER = "litert-community"
private const val MAX_MODELS = 24
private const val MAX_OTHERS = 12

@Serializable
internal data class HubModel(
    val id: String,
    val sha: String,
    /** `false`, or how to ask for access. NOIR does not sign in, so it cannot download those. */
    val gated: JsonElement? = null,
    @SerialName("pipeline_tag") val task: String? = null,
    val tags: List<String> = emptyList(),
    val downloads: Long = 0,
    val siblings: List<HubSibling> = emptyList(),
)

@Serializable
internal data class HubSibling(@SerialName("rfilename") val name: String)

@Serializable
private data class HubFile(val path: String, val lfs: HubLfs? = null)

@Serializable
private data class HubLfs(val oid: String, val size: Long)

private val LICENSES = mapOf("cc-by-4.0" to "CC BY 4.0", "apache-2.0" to "Apache-2.0", "mit" to "MIT", "gemma" to "Gemma Terms of Use")
private val CHAT_TASKS = setOf(null, "text-generation", "image-text-to-text")
private val NOT_FOR_CHAT = Regex(
    "embed|asr|whisper|moonshine|parakeet|transcri|speech|audio|tts|voice|functiongemma|lora|image|flux|demo|" +
        "mobile-actions|proofread|extract|weight-space|-base\\b",
    RegexOption.IGNORE_CASE,
)
/** The speech library only opens these kinds of models. */
private val LISTENS = Regex("(parakeet|moonshine|whisper|qwen3-asr)\\b.*", RegexOption.IGNORE_CASE)
private val SPEAKS = Regex("kokoro\\b.*", RegexOption.IGNORE_CASE)
private val SEARCH_TASKS = setOf(null, "feature-extraction", "sentence-similarity")
/** The larger EmbeddingGemma files add images and sound to the same text part. The NPU one has a format of its own. */
private val NOT_FOR_SEARCH = Regex("gemma-2-(740m|text-vision)|Tensor-G\\d+-NPU|lora|demo", RegexOption.IGNORE_CASE)

private fun HubModel.isFor(use: ModelUse): Boolean {
    val name = id.substringAfter('/')
    return when (use) {
        ModelUse.CHAT -> task in CHAT_TASKS && !NOT_FOR_CHAT.containsMatchIn(id)
        ModelUse.SEARCH -> task in SEARCH_TASKS && name.contains("embed", ignoreCase = true) && !NOT_FOR_SEARCH.containsMatchIn(name)
        ModelUse.LISTEN -> task == "automatic-speech-recognition" && LISTENS.matches(name)
        ModelUse.SPEAK -> task == "text-to-speech" && SPEAKS.matches(name)
    }
}

/** Files for other chips, for browsers, or without the compression a phone needs. */
private val NOT_FOR_PIXELS = Regex(
    "web|gpu|npu|coreai|intel|qualcomm|mediatek|google|tensor|samsung|exynos|uncompiled|qcs\\d|sm\\d{4}|mt\\d{4}|" +
        "f32\\.|_f32|f16|[_-]G\\d+[_.]",
    RegexOption.IGNORE_CASE,
)

/**
 * One file per model: the one built for this TPU or NPU if there is one. Those come first, then the most downloaded.
 * Last come files for other Pixels, for models that have none for this one.
 */
internal fun pickPixelFiles(
    models: List<HubModel>,
    generation: String?,
    use: ModelUse = ModelUse.CHAT,
    /** Whether to add the files for other Pixels. */
    pixel: Boolean = true,
): List<RecommendedGguf> = models
    .filter { model ->
        model.id.startsWith("$OWNER/") && model.gated == JsonPrimitive(false) && model.isFor(use)
    }
    .sortedByDescending { it.downloads }
    .flatMap { model ->
        val files = model.siblings.map { it.name }.filter { it.isPixelTpuModelPath() && '/' !in it }
            .sortedWith(compareBy({ it.length }, { it }))
        val own = generation?.let { chip -> files.find { Regex("[._-]$chip[._]", RegexOption.IGNORE_CASE).containsMatchIn(it) } }
        val fitting = own ?: files.find { !NOT_FOR_PIXELS.containsMatchIn(it) }
        val other = if (own != null || !pixel) null else files.mapNotNull { file ->
            Regex("[_-](G\\d+)[_.]").find(file)?.let { it.groupValues[1] to file }
        }.minByOrNull { (made, _) -> generationDistance(made, generation) }
        val name = model.id.substringAfter('/')
            .replace(Regex("[-_]litert(-?lm)?$", RegexOption.IGNORE_CASE), "")
        val license = model.tags.find { it.startsWith("license:") }?.substringAfter(':')
        // This licence wants the author named.
        val author = model.tags.find { license == "cc-by-4.0" && it.startsWith("base_model:") }
            ?.substringAfterLast(':')?.substringBefore('/')
        fun entry(file: String, tensor: String?) = RecommendedGguf(
            modelId = name.lowercase().replace(Regex("[^a-z0-9._-]"), "-") + "-litertlm",
            title = name.replace(Regex("[-_]"), " ").replace(Regex("\\bit$"), "IT").replaceFirstChar(Char::uppercase),
            repo = model.id, revision = model.sha, file = file, size = 0, sha256 = "",
            // Terms of their own are only on the model's page.
            license = LICENSES[license]?.plus(author?.let { ", $it" }.orEmpty()) ?: license?.takeIf { it != "other" } ?: "huggingface.co/${model.id}",
            tensor = tensor,
            context = Regex("ekv(\\d{3,6})").find(file)?.groupValues?.get(1)?.toInt() ?: 4096,
            embedding = use == ModelUse.SEARCH, use = use,
        )
        listOfNotNull(
            fitting?.let { entry(it, generation.takeIf { own != null }) },
            other?.let { (made, file) -> entry(file, made).forOtherPixel() },
        )
    }
    .partition { it.fits(generation) }
    .let { (fitting, others) -> fitting.sortedBy { it.tensor == null }.take(MAX_MODELS) + others.take(MAX_OTHERS) }

private fun RecommendedGguf.isSafe() = size > 0 && sha256.matches(Regex("[a-f0-9]{64}")) &&
    revision.matches(Regex("[a-f0-9]{40}")) && repo.matches(Regex("$OWNER/[A-Za-z0-9._-]+")) &&
    file.matches(Regex("[A-Za-z0-9._-]+\\.litertlm")) && (context ?: 0) in 256..1_000_000

/** NOIR's own picks were tried out. They stay first, and [listed] only adds what they do not cover. */
internal fun withListedModels(own: List<RecommendedGguf>, listed: List<RecommendedGguf>): List<RecommendedGguf> =
    own + listed.filter { model ->
        own.none { it.sha256 == model.sha256 || it.repo == model.repo && it.tensor == model.tensor }
    }
