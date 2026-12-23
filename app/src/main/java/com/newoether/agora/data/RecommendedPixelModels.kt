package com.newoether.agora.data

import com.newoether.agora.api.local.chipNumber

private fun gemma3(chip: String, size: Long, sha256: String) = RecommendedGguf(
    "gemma-3-1b-it-tpu", "Gemma 3 1B IT", "litert-community/Gemma3-1B-IT-Tensor-NPU",
    "6d0f86caa8926289c95d399c628589be9e37b9be", "Gemma3-1B-IT_w4a16_int8kv_aot_ekv4096_$chip.litertlm",
    size, sha256, license = "Gemma Terms of Use", tensor = chip, context = 4096,
)

private fun gemma4(chip: String?, size: Long, sha256: String) = RecommendedGguf(
    "gemma-4-e2b-it-pixel", "Gemma 4 E2B IT", "litert-community/gemma-4-E2B-it-litert-lm",
    "c6a1202a829ddd234650c1adaebfa7215c935c8b",
    if (chip == null) "gemma-4-E2B-it.litertlm" else "gemma-4-E2B-it_Google_Tensor_$chip.litertlm",
    size, sha256, tensor = chip, context = if (chip == null) null else 4096,
)

/** Chat models in LiteRT format, the most capable first. Files for a chip come before the general file of the same model. */
internal val recommendedPixelModels = listOf(
    gemma4("G5", 3_206_299_658L, "72d056066f34362adcecf6b76995de67ad899f6f33dfe9079593c1acd2984191"),
    gemma4("G6", 3_453_960_202L, "d6cbe8d625f4965a8c32565f65ae774d19598d0d967a4c2101a7e04988daaf58"),
    gemma4(null, 2_481_831_936L, "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"),
    RecommendedGguf(
        "qwen3-0.6b-pixel", "Qwen3 0.6B", "litert-community/Qwen3-0.6B",
        "8d42ab5f1db14cad987fac57aeb17d070f9e180d", "Qwen3-0.6B.litertlm",
        613_722_264L, "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108", context = 4096,
    ),
    gemma3("G3", 755_596_688L, "c585ec1a4ce82b467f9cbdd1efe96c73114e5f6c5da36bbb2781d895b48c5823"),
    gemma3("G4", 755_596_688L, "4d2c9205685913e0be804c9e6147016af89f1e4414f21c65d457df66f4c02658"),
    gemma3("G5", 1_036_926_352L, "543d82d9eaf6ccc6f7c532aa18ec70c8ac125aff5036eb277098d54f6d357155"),
    gemma3("G6", 1_062_256_016L, "ef918ccc7995fca7c51850c5cf8bfac6202fd75416f53b2834a51c9e08169389"),
)

private fun search(chip: String?, size: Long, sha256: String) = RecommendedGguf(
    "embeddinggemma-2-pixel", "EmbeddingGemma 2", "litert-community/embeddinggemma-2-text-270m-litert-lm",
    "9be6e8b90982095dc05c2bd162e4b954ee4dbac7", forChip("embeddinggemma-2-text-270m", chip),
    size, sha256, embedding = true, tensor = chip,
)

private fun parakeet(chip: String?, size: Long, sha256: String) = RecommendedGguf(
    "parakeet-tdt-0.6b-v3-pixel", "Parakeet TDT 0.6B v3", "litert-community/parakeet-tdt-0.6b-v3",
    "d4eae169c98e8e74706426bf2f81c5402fdf2ae6", forChip("parakeet_tdt_0.6b_v3_5s_i8_stateful", chip),
    size, sha256, license = "CC BY 4.0, nvidia", tensor = chip, use = ModelUse.LISTEN,
)

private fun kokoro(file: String, chip: String?, size: Long, sha256: String) = RecommendedGguf(
    "kokoro-82m-pixel", "Kokoro 82M", "litert-community/Kokoro-82M",
    "bdb0c6b9f81ad6622711236de0d1f1188b296fca", forChip(file, chip), size, sha256, tensor = chip, use = ModelUse.SPEAK,
)

private fun forChip(name: String, chip: String?) = if (chip == null) "$name.litertlm" else "${name}_Google_Tensor_$chip.litertlm"

/** For Semantic Search, speech recognition and reading aloud. */
internal val recommendedPixelTools = listOf(
    search("G5", 166_007_264L, "f066663433a31a8228b46f3271d2714a3b72a341ed4563cbc6d90f2e3dd0162d"),
    search("G6", 199_532_256L, "4cd282395a7b611ec8dec95160cd31a1f471a7b1cde1fc71717aa539c2a29883"),
    search(null, 164_626_432L, "2d079ee2f6f066b1f368e8d7c819f55214eaef1d0513b312321901f30ab286fb"),
    parakeet("G5", 722_972_848L, "67af330fd9b012d45f0a5f8af853a66be54310f2381f9a7a6eef21488540e2be"),
    parakeet("G6", 761_676_464L, "eb2b1287c98b817c8dbe836a4148fea08b727887489edb753a693ba0e83d205f"),
    parakeet(null, 614_588_752L, "66c5a74cf6c2c1d2b990901f6cece5bb53e3214dbceafa0989900a6f0eeb3504"),
    kokoro("kokoro_fp16", "G5", 364_972_354L, "779361373e117bcd3fc6a4c6971f1a0529a6f22c4ea3ff33df81e1b9baa62538"),
    kokoro("kokoro_fp16", "G6", 359_680_322L, "758ecfafa7fb735821576c92dcf19dc070914086f1da13161a68a5dfc534dcde"),
    kokoro("kokoro_int8_fp16", null, 294_783_298L, "e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1"),
)

/**
 * For a phone with this [chip], such as "Tensor G4", "MT6991" or "" for GPU and CPU only: one file per model, the TPU's own if there is one.
 * On a Pixel, then come files for another Pixel's TPU, for models that have none for this one.
 */
internal fun pixelModels(chip: String, use: ModelUse = ModelUse.CHAT): List<RecommendedGguf> {
    val generation = pixelGeneration(chip)
    val models = (recommendedPixelModels + recommendedPixelTools).filter { it.use == use }
    val fitting = models.filter { it.fits(generation) }.distinctBy { it.repo }
    if (!isPixelChip(chip)) return fitting
    val others = models.filter { !it.fits(generation) && fitting.none { own -> own.repo == it.repo && own.tensor != null } }
        .groupBy { it.repo }.values
        .map { files -> files.minBy { generationDistance(it.tensor!!, generation) }.forOtherPixel() }
    return fitting + others
}

/** "Tensor G4" becomes "G4". Older Pixels have no such name, and other phones a number such as "SM8750". */
internal fun pixelGeneration(chip: String): String? = Regex("\\bG\\d+$").find(chip.trim())?.value ?: chipNumber(chip)

/** "Tensor G4", or "GS201" before that. */
internal fun isPixelChip(chip: String): Boolean = chip.startsWith("Tensor") || chip.startsWith("GS")

/** Runs on this phone. A file for another chip's TPU might, but nobody promises that. */
internal fun RecommendedGguf.fits(generation: String?) = tensor == null || tensor == generation

/** Its own id, because the general file of the same model may be there too. */
internal fun RecommendedGguf.forOtherPixel() = copy(modelId = "$modelId-${tensor!!.lowercase()}")

/** The closest chip has the best chance. */
internal fun generationDistance(made: String, generation: String?): Int =
    kotlin.math.abs(made.drop(1).toInt() - (generation?.drop(1)?.toInt() ?: 0))
