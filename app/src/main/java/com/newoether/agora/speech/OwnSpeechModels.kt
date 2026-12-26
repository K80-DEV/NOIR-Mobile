package com.newoether.agora.speech

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OfflineZipformerCtcModelConfig
import com.newoether.agora.data.ModelUse
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile

internal const val OWN_MODEL_ID = "own-"
internal const val OWN_REVISION = "own"
/** English words and how they sound. NOIR adds this file if a voice needs it. */
internal const val ENGLISH_WORDS = "noir-english-words.txt"
private const val DESCRIPTION = "own.json"
private val JSON = Json { ignoreUnknownKeys = true }

/** What kind of model the user brought. The first group speaks, the second one listens. */
@Serializable
internal enum class OwnKind(val use: ModelUse) {
    VITS(ModelUse.SPEAK), KOKORO(ModelUse.SPEAK), KITTEN(ModelUse.SPEAK), MATCHA(ModelUse.SPEAK), LITERT_VOICE(ModelUse.SPEAK),
    WHISPER(ModelUse.LISTEN), TRANSDUCER(ModelUse.LISTEN), NEMO_TRANSDUCER(ModelUse.LISTEN), NEMO_CTC(ModelUse.LISTEN),
    ZIPFORMER_CTC(ModelUse.LISTEN), PARAFORMER(ModelUse.LISTEN), SENSE_VOICE(ModelUse.LISTEN), MOONSHINE(ModelUse.LISTEN),
    QWEN3_ASR(ModelUse.LISTEN), LITERT_EAR(ModelUse.LISTEN),
}

/** A voice or a model for transcription from the user's own files. It lies in a directory with the name [id]. */
@Serializable
internal data class OwnSpeechModel(
    val id: String,
    val name: String,
    val kind: OwnKind,
    /** What sherpa-onnx calls a file, and where it is in the directory. */
    val parts: Map<String, String>,
    val files: Map<String, Long>,
    val voices: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
) {
    fun toSpeechModel() = LocalSpeechModel(
        id = id, displayName = name, kind = if (kind == OwnKind.LITERT_EAR) LocalSpeechModelKind.LITERT else LocalSpeechModelKind.OWN,
        repo = "", revision = OWN_REVISION, files = files.map { (path, size) -> LocalSpeechModelFile(path, size, "") },
        languages = languages, supportsVocabulary = kind == OwnKind.QWEN3_ASR, own = this,
    )

    fun toTtsModel() = LocalTtsModel(
        id = id, displayName = name, kind = if (kind == OwnKind.LITERT_VOICE) LocalTtsModelKind.LITERT else LocalTtsModelKind.OWN,
        repo = "", revision = OWN_REVISION, files = files.map { (path, size) -> LocalTtsModelFile(path, size, "") },
        voices = if (kind == OwnKind.LITERT_VOICE) KOKORO_VOICES
        else voices.ifEmpty { listOf(name) }.mapIndexed { number, label -> LocalTtsVoice(number.toString(), label) },
        defaultVoiceId = if (kind == OwnKind.LITERT_VOICE) KOKORO_VOICES.first().id else "0", own = this,
    )
}

internal class OwnModelException(val reason: Reason, detail: String = "") : java.io.IOException(detail.ifEmpty { reason.name }) {
    enum class Reason { UNKNOWN, FORMAT, STREAMING, OTHER_USE, NO_TOKENS, NO_VOCODER, NO_PRONUNCIATION, TOO_LARGE, NO_SPACE, UNSAFE, FAILED }
}

internal fun describeOwn(directory: File, model: OwnSpeechModel) = File(directory, DESCRIPTION).writeText(JSON.encodeToString(model))

internal fun readOwn(directory: File): OwnSpeechModel? =
    runCatching { JSON.decodeFromString<OwnSpeechModel>(File(directory, DESCRIPTION).readText()) }.getOrNull()
        ?.takeIf { model -> (model.files.keys + model.parts.values).none { it.startsWith("/") || ".." in it.split('/', '\\') } }

internal fun ownModels(root: File, use: ModelUse): List<OwnSpeechModel> =
    root.listFiles { file -> file.isDirectory && file.name.startsWith(OWN_MODEL_ID) }.orEmpty().sortedBy { it.lastModified() }
        .mapNotNull { directory -> readOwn(directory)?.takeIf { it.id == directory.name && it.kind.use == use } }

/** What an ONNX file says about itself. This is at its end, so nothing has to load the model. */
internal fun onnxNotes(file: File): Map<String, String> = RandomAccessFile(file, "r").use { input ->
    val size = minOf(input.length(), 512L * 1024).toInt()
    val end = ByteArray(size)
    input.seek(input.length() - size)
    input.readFully(end)
    onnxNotes(end)
}

internal fun onnxNotes(end: ByteArray): Map<String, String> = NOTES.mapNotNull { key ->
    val name = key.toByteArray()
    val start = byteArrayOf(0x0A, name.size.toByte()) + name + 0x12
    val at = (end.size - start.size downTo 0).firstOrNull { from -> start.indices.all { end[from + it] == start[it] } } ?: return@mapNotNull null
    var position = at + start.size
    var length = 0
    var shift = 0
    while (position < end.size && shift < 28) {
        val byte = end[position++].toInt()
        length = length or ((byte and 0x7F) shl shift)
        shift += 7
        if (byte and 0x80 == 0) break
    }
    if (position + length > end.size) null else key to end.decodeToString(position, position + length)
}.toMap()

private val NOTES = listOf("model_type", "comment", "speaker_names", "is_multilingual", "decode_chunk_len", "chunk_shift", "window_size", "has_espeak", "voice")

/** Finds out from the names of the files and from what they say about themselves which kind of model this is. */
internal fun recogniseOwn(
    id: String, name: String, use: ModelUse, files: Map<String, Long>, notes: (String) -> Map<String, String>,
): OwnSpeechModel {
    fun fail(reason: OwnModelException.Reason): Nothing = throw OwnModelException(reason)
    fun short(path: String) = path.substringAfterLast('/').lowercase()
    fun ending(vararg ends: String) = files.keys.filter { path -> ends.any { short(path).endsWith(it) } }
    val models = ending(".onnx", ".ort")
    fun result(kind: OwnKind, parts: Map<String, String?>, voices: List<String> = emptyList(), languages: List<String> = emptyList()): OwnSpeechModel {
        if (kind.use != use) fail(OwnModelException.Reason.OTHER_USE)
        val used = parts.filterValues { it != null }.mapValues { it.value!! }
        // Many models come twice, large and small. Only one of them is used, so only one stays.
        val needed = files.filterKeys { (it !in models || it in used.values) && "/espeak-ng-data/" !in "/$it" }
        return OwnSpeechModel(id, name, kind, used, needed, voices, languages)
    }

    if (models.isEmpty()) {
        ending(".litertlm", ".task", ".tflite").singleOrNull()?.let { path ->
            return result(if (use == ModelUse.SPEAK) OwnKind.LITERT_VOICE else OwnKind.LITERT_EAR, mapOf("model" to path))
        }
        fail(if (ending(".gguf", ".ggml", ".bin", ".safetensors", ".pt", ".pth", ".nemo", ".fmn", ".mlx").isNotEmpty()) OwnModelException.Reason.FORMAT else OwnModelException.Reason.UNKNOWN)
    }
    /** The small one of several, then the smallest file. */
    fun best(vararg words: String, without: List<String> = emptyList()): String? =
        models.filter { path -> words.all { it in short(path) } && without.none { it in short(path) } }
            .sortedWith(compareBy({ "int8" !in short(it) }, { files.getValue(it) })).firstOrNull()

    val tokens = ending("tokens.txt").firstOrNull()
    fun tokens() = tokens ?: fail(OwnModelException.Reason.NO_TOKENS)
    val encoder = best("encode", without = listOf("text_encoder"))
    val decoder = best("decode", without = listOf("cached"))
    val joiner = best("joiner")
    val cached = best("cached_decode", without = listOf("uncached"))
    val uncached = best("uncached_decode")
    val ears = encoder != null

    if (best("conv_frontend") != null && ears && decoder != null) {
        val folder = ending("vocab.json").firstOrNull()?.substringBeforeLast('/', "") ?: fail(OwnModelException.Reason.NO_TOKENS)
        return result(OwnKind.QWEN3_ASR, mapOf("frontend" to best("conv_frontend"), "encoder" to encoder, "decoder" to decoder, "tokenizer" to folder))
    }
    if (ears && uncached != null && cached != null) {
        return result(OwnKind.MOONSHINE, mapOf("preprocessor" to best("preprocess"), "encoder" to encoder, "uncached" to uncached, "cached" to cached, "tokens" to tokens()))
    }
    if (ears && best("decoder", "merged") != null) {
        return result(OwnKind.MOONSHINE, mapOf("encoder" to encoder, "merged" to best("decoder", "merged"), "tokens" to tokens()))
    }
    if (ears && decoder != null) {
        val about = notes(encoder!!)
        val type = about["model_type"].orEmpty()
        val parts = mapOf("encoder" to encoder, "decoder" to decoder, "joiner" to joiner, "tokens" to tokens())
        return when {
            "decode_chunk_len" in about || "chunk_shift" in about -> fail(OwnModelException.Reason.STREAMING)
            joiner != null -> result(if (type.startsWith("EncDec")) OwnKind.NEMO_TRANSDUCER else OwnKind.TRANSDUCER, parts)
            type.startsWith("whisper") -> result(
                OwnKind.WHISPER, parts,
                languages = if (type.endsWith(".en") || about["is_multilingual"] == "0") emptyList() else SpeechLanguages.choices.map { it.first },
            )
            else -> fail(OwnModelException.Reason.UNKNOWN)
        }
    }

    val vocoder = best("vocos") ?: best("hifigan") ?: best("vocoder")
    val main = models.filter { it != vocoder }.sortedWith(compareBy({ "int8" !in short(it) }, { files.getValue(it) })).firstOrNull()
        ?: fail(OwnModelException.Reason.UNKNOWN)
    val about = notes(main)
    val type = about["model_type"].orEmpty().lowercase()
    val lexicon = ending(".txt").filter { "lexicon" in short(it) }.let { all ->
        // Both kinds of English in one model would only disagree.
        if (all.any { "us-en" in short(it) }) all.filterNot { "gb-en" in short(it) } else all
    }.sorted().joinToString(",").ifEmpty { null }
    val rules = ending(".fst").sorted().joinToString(",").ifEmpty { null }
    val dictionary = files.keys.firstOrNull { it.endsWith("dict/jieba.dict.utf8") }?.substringBeforeLast('/')
    val speech = mapOf("model" to main, "tokens" to tokens, "lexicon" to lexicon, "rules" to rules, "dict" to dictionary)
    /** These voices know sounds and no letters. NOIR can only turn English into sounds. */
    fun sounds(): Map<String, String> = when {
        lexicon != null -> emptyMap()
        "kitten" in type || about["voice"].orEmpty().startsWith("en") || Regex("""(^|[^a-z])en([^a-z]|$)""").containsMatchIn(name.lowercase()) -> mapOf("words" to ENGLISH_WORDS)
        else -> fail(OwnModelException.Reason.NO_PRONUNCIATION)
    }
    val names = about["speaker_names"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    return when {
        type == "sense_voice_ctc" -> result(OwnKind.SENSE_VOICE, mapOf("model" to main, "tokens" to tokens()), languages = listOf("zh", "en", "ja", "ko", "yue"))
        type == "paraformer" -> result(OwnKind.PARAFORMER, mapOf("model" to main, "tokens" to tokens()))
        type.startsWith("encdec") -> if ("chunk_shift" in about) fail(OwnModelException.Reason.STREAMING)
            else result(OwnKind.NEMO_CTC, mapOf("model" to main, "tokens" to tokens()))
        type == "zipformer2_ctc" -> if ("decode_chunk_len" in about) fail(OwnModelException.Reason.STREAMING)
            else result(OwnKind.ZIPFORMER_CTC, mapOf("model" to main, "tokens" to tokens()))
        "kokoro" in type || "kitten" in type -> {
            tokens()
            val styles = ending("voices.bin").firstOrNull() ?: fail(OwnModelException.Reason.UNKNOWN)
            result(if ("kitten" in type) OwnKind.KITTEN else OwnKind.KOKORO, speech + sounds() + ("voices" to styles), names)
        }
        "matcha" in type -> {
            tokens()
            if (vocoder == null) fail(OwnModelException.Reason.NO_VOCODER)
            result(OwnKind.MATCHA, speech + sounds() + ("vocoder" to vocoder), names)
        }
        "vits" in type -> {
            tokens()
            // Others, for example those of Meta, read letters by themselves.
            val piper = "piper" in about["comment"].orEmpty() || about["has_espeak"] == "1"
            result(OwnKind.VITS, if (piper) speech + sounds() else speech, names)
        }
        else -> fail(OwnModelException.Reason.UNKNOWN)
    }
}

private class OwnFiles(private val model: OwnSpeechModel, private val directory: File) {
    /** Several files are separated by commas. */
    operator fun get(part: String): String =
        model.parts[part]?.split(',')?.joinToString(",") { File(directory, it).path }.orEmpty()
}

internal fun ownVoiceConfig(model: OwnSpeechModel, directory: File, threads: Int): OfflineTtsConfig {
    val at = OwnFiles(model, directory)
    val config = when (model.kind) {
        OwnKind.KOKORO -> OfflineTtsModelConfig(kokoro = OfflineTtsKokoroModelConfig(
            model = at["model"], voices = at["voices"], tokens = at["tokens"], lexicon = at["lexicon"].ifEmpty { at["words"] }, dictDir = at["dict"],
        ))
        OwnKind.KITTEN -> OfflineTtsModelConfig(kitten = OfflineTtsKittenModelConfig(
            model = at["model"], voices = at["voices"], tokens = at["tokens"], lexicon = at["lexicon"],
        ))
        OwnKind.MATCHA -> OfflineTtsModelConfig(matcha = OfflineTtsMatchaModelConfig(
            acousticModel = at["model"], vocoder = at["vocoder"], lexicon = at["lexicon"], tokens = at["tokens"], dictDir = at["dict"],
        ))
        OwnKind.VITS -> OfflineTtsModelConfig(vits = OfflineTtsVitsModelConfig(
            model = at["model"], lexicon = at["lexicon"], tokens = at["tokens"], dictDir = at["dict"],
        ))
        else -> error("Not a voice for sherpa-onnx")
    }.apply {
        numThreads = threads
        provider = "cpu"
    }
    return OfflineTtsConfig(model = config, ruleFsts = at["rules"], maxNumSentences = 1)
}

/** What turns text into sounds for this voice, if it cannot do that itself. */
internal fun ownSounds(model: OwnSpeechModel, directory: File): EnglishSounds? =
    if (model.kind == OwnKind.KOKORO) null else model.parts["words"]?.let { EnglishSounds(File(directory, it), File(directory, model.parts.getValue("tokens"))) }

internal fun ownEarConfig(model: OwnSpeechModel, directory: File, language: String, hotwords: String): OfflineModelConfig {
    val at = OwnFiles(model, directory)
    return when (model.kind) {
        OwnKind.WHISPER -> OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(encoder = at["encoder"], decoder = at["decoder"], language = language, task = "transcribe"),
            modelType = "whisper",
        )
        OwnKind.TRANSDUCER, OwnKind.NEMO_TRANSDUCER -> OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(encoder = at["encoder"], decoder = at["decoder"], joiner = at["joiner"]),
            modelType = if (model.kind == OwnKind.NEMO_TRANSDUCER) "nemo_transducer" else "transducer",
        )
        OwnKind.NEMO_CTC -> OfflineModelConfig(nemo = OfflineNemoEncDecCtcModelConfig(model = at["model"]))
        OwnKind.ZIPFORMER_CTC -> OfflineModelConfig(zipformerCtc = OfflineZipformerCtcModelConfig(model = at["model"]))
        OwnKind.PARAFORMER -> OfflineModelConfig(paraformer = OfflineParaformerModelConfig(model = at["model"]), modelType = "paraformer")
        OwnKind.SENSE_VOICE -> OfflineModelConfig(
            senseVoice = OfflineSenseVoiceModelConfig(model = at["model"], language = language, useInverseTextNormalization = true),
        )
        OwnKind.MOONSHINE -> OfflineModelConfig(moonshine = OfflineMoonshineModelConfig(
            preprocessor = at["preprocessor"], encoder = at["encoder"], uncachedDecoder = at["uncached"], cachedDecoder = at["cached"], mergedDecoder = at["merged"],
        ))
        OwnKind.QWEN3_ASR -> OfflineModelConfig(qwen3Asr = OfflineQwen3AsrModelConfig(
            convFrontend = at["frontend"], encoder = at["encoder"], decoder = at["decoder"], tokenizer = at["tokenizer"],
            maxTotalLen = 1024, maxNewTokens = 384, hotwords = hotwords,
        ))
        else -> error("Not a recognizer for sherpa-onnx")
    }.apply { if (model.kind != OwnKind.QWEN3_ASR) tokens = at["tokens"] }
}
