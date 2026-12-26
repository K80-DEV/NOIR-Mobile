package com.newoether.agora.speech

import com.newoether.agora.data.ModelUse
import com.newoether.agora.speech.OwnModelException.Reason
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OwnSpeechModelsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun recognise(use: ModelUse, notes: Map<String, String>, vararg files: String): OwnSpeechModel =
        recogniseOwn("own-1", "Mine", use, files.associateWith { if ("int8" in it) 10L else 40L }) { notes }

    private fun refused(use: ModelUse, notes: Map<String, String>, vararg files: String): Reason =
        assertThrows(OwnModelException::class.java) { recognise(use, notes, *files) }.reason

    private val piper = arrayOf("amy/en_US-amy-low.onnx", "amy/tokens.txt", "amy/espeak-ng-data/phontab", "amy/MODEL_CARD")

    @Test
    fun `voices are told apart by what the file says`() {
        val amy = recognise(ModelUse.SPEAK, mapOf("model_type" to "vits", "comment" to "piper", "voice" to "en-us"), *piper)
        assertEquals(OwnKind.VITS, amy.kind)
        assertEquals(ENGLISH_WORDS, amy.parts["words"])
        assertEquals(setOf("amy/en_US-amy-low.onnx", "amy/tokens.txt", "amy/MODEL_CARD"), amy.files.keys)
        assertEquals(null, recognise(ModelUse.SPEAK, mapOf("model_type" to "vits"), "mms/model.onnx", "mms/tokens.txt").parts["words"])
        assertEquals("Mine", amy.toTtsModel().voices.single().label)
        val kokoro = recognise(
            ModelUse.SPEAK, mapOf("model_type" to "kokoro", "speaker_names" to "af_heart,am_adam"),
            "k/model.onnx", "k/voices.bin", "k/tokens.txt", "k/espeak-ng-data/phontab", "k/lexicon-us-en.txt", "k/lexicon-gb-en.txt", "k/lexicon-zh.txt", "k/date-zh.fst",
        )
        assertEquals("k/lexicon-us-en.txt,k/lexicon-zh.txt", kokoro.parts["lexicon"])
        assertEquals(listOf("af_heart", "am_adam"), kokoro.toTtsModel().voices.map { it.label })
        assertEquals(OwnKind.KITTEN, recognise(ModelUse.SPEAK, mapOf("model_type" to "kitten-tts"), "model.fp16.onnx", "voices.bin", "tokens.txt", "espeak-ng-data/phontab").kind)
        val matcha = recognise(ModelUse.SPEAK, mapOf("model_type" to "matcha-tts", "voice" to "en-us"), "m/model-steps-3.onnx", "m/tokens.txt", "vocos-22khz-univ.onnx")
        assertEquals("vocos-22khz-univ.onnx", matcha.parts["vocoder"])
    }

    @Test
    fun `only the small one of two files stays`() {
        val whisper = recognise(
            ModelUse.LISTEN, mapOf("model_type" to "whisper-tiny"),
            "tiny-encoder.onnx", "tiny-encoder.int8.onnx", "tiny-decoder.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt",
        )
        assertEquals(OwnKind.WHISPER, whisper.kind)
        assertEquals(setOf("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt"), whisper.files.keys)
        assertTrue("de" in whisper.toSpeechModel().languages)
        assertTrue(recognise(ModelUse.LISTEN, mapOf("model_type" to "whisper-tiny.en"), "a-encoder.onnx", "a-decoder.onnx", "a-tokens.txt").languages.isEmpty())
    }

    @Test
    fun `models that listen`() {
        val three = arrayOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt")
        assertEquals(OwnKind.TRANSDUCER, recognise(ModelUse.LISTEN, mapOf("model_type" to "zipformer2"), *three).kind)
        assertEquals(OwnKind.NEMO_TRANSDUCER, recognise(ModelUse.LISTEN, mapOf("model_type" to "EncDecRNNTBPEModel"), *three).kind)
        assertEquals(Reason.STREAMING, refused(ModelUse.LISTEN, mapOf("model_type" to "zipformer2", "decode_chunk_len" to "32"), *three))
        for ((type, kind) in listOf("sense_voice_ctc" to OwnKind.SENSE_VOICE, "paraformer" to OwnKind.PARAFORMER, "EncDecHybridRNNTCTCBPEModel" to OwnKind.NEMO_CTC, "zipformer2_ctc" to OwnKind.ZIPFORMER_CTC)) {
            assertEquals(kind, recognise(ModelUse.LISTEN, mapOf("model_type" to type), "model.int8.onnx", "tokens.txt").kind)
        }
        val moonshine = recognise(ModelUse.LISTEN, emptyMap(), "cached_decode.int8.onnx", "encode.int8.onnx", "preprocess.onnx", "tokens.txt", "uncached_decode.int8.onnx")
        assertEquals("cached_decode.int8.onnx", moonshine.parts["cached"])
        assertEquals("uncached_decode.int8.onnx", moonshine.parts["uncached"])
        assertEquals("decoder_model_merged.ort", recognise(ModelUse.LISTEN, emptyMap(), "decoder_model_merged.ort", "encoder_model.ort", "tokens.txt").parts["merged"])
    }

    @Test
    fun `what does not work says why`() {
        val vits = mapOf("model_type" to "vits", "comment" to "piper")
        assertEquals(Reason.OTHER_USE, refused(ModelUse.LISTEN, vits + ("voice" to "en-us"), *piper))
        assertEquals(Reason.NO_PRONUNCIATION, refused(ModelUse.SPEAK, vits + ("voice" to "de"), "a.onnx", "tokens.txt"))
        assertEquals(Reason.NO_TOKENS, refused(ModelUse.SPEAK, vits, "a.onnx"))
        assertEquals(Reason.NO_VOCODER, refused(ModelUse.SPEAK, mapOf("model_type" to "matcha-tts"), "a.onnx", "tokens.txt"))
        assertEquals(Reason.FORMAT, refused(ModelUse.SPEAK, emptyMap(), "model.q8.gguf"))
        assertEquals(Reason.UNKNOWN, refused(ModelUse.SPEAK, emptyMap(), "a.onnx", "tokens.txt"))
        assertEquals(Reason.UNKNOWN, refused(ModelUse.SPEAK, emptyMap(), "readme.md"))
        assertEquals(OwnKind.LITERT_VOICE, recognise(ModelUse.SPEAK, emptyMap(), "kokoro.litertlm").kind)
    }

    @Test
    fun `notes are read from the end of a file`() {
        fun entry(key: String, value: String): ByteArray {
            val inside = byteArrayOf(0x0A, key.length.toByte()) + key.toByteArray() + byteArrayOf(0x12, (value.length and 0x7F or if (value.length > 127) 0x80 else 0).toByte()) +
                (if (value.length > 127) byteArrayOf((value.length shr 7).toByte()) else byteArrayOf()) + value.toByteArray()
            return byteArrayOf(0x72, inside.size.toByte()) + inside
        }
        val names = List(60) { "v$it" }.joinToString(",")
        val file = folder.newFile().apply { writeBytes(ByteArray(700_000) { 7 } + entry("model_type", "kokoro") + entry("speaker_names", names)) }
        assertEquals(mapOf("model_type" to "kokoro", "speaker_names" to names), onnxNotes(file))
        assertTrue(onnxNotes(folder.newFile()).isEmpty())
    }

    private fun tarBz2(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
            entries.forEach { (name, text) ->
                tar.putArchiveEntry(TarArchiveEntry(name, true).apply { size = text.length.toLong() }); tar.write(text.toByteArray()); tar.closeArchiveEntry()
            }
            tar.putArchiveEntry(TarArchiveEntry("v/link", TarArchiveEntry.LF_SYMLINK).apply { linkName = "/etc/passwd" }); tar.closeArchiveEntry()
        }
    }.toByteArray()

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> entries.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
    }.toByteArray()

    @Test
    fun `archives and single files end up in one directory`() = runBlocking {
        val directory = folder.newFolder()
        val unpacker = OwnModelUnpacker(directory, free = { 1L shl 40 })
        unpacker.add("a.tar.bz2", tarBz2("./v/model.onnx" to "abc", "v/test_wavs/0.wav" to "x").inputStream())
        unpacker.add("b.zip", zip("v/tokens.txt" to "t").inputStream())
        unpacker.add("vocos.onnx", "plain".byteInputStream())
        val files = directory.walkTopDown().filter { it.isFile }.map { it.relativeTo(directory).path }.toSet()
        assertEquals(setOf("v/model.onnx", "v/tokens.txt", "vocos.onnx"), files)
        assertEquals("plain", File(directory, "vocos.onnx").readText())
    }

    @Test
    fun `an archive cannot write anywhere else or fill the phone`() {
        val directory = folder.newFolder("inside")
        fun reason(free: Long, bytes: ByteArray) = assertThrows(OwnModelException::class.java) {
            runBlocking { OwnModelUnpacker(directory, free = { free }).add("a.zip", bytes.inputStream()) }
        }.reason
        assertEquals(Reason.UNSAFE, reason(1L shl 40, zip("../outside.onnx" to "x")))
        assertEquals(Reason.UNSAFE, reason(1L shl 40, zip("a\\..\\..\\outside.onnx" to "x")))
        assertEquals(Reason.NO_SPACE, reason(0, zip("a.onnx" to "x")))
        assertFalse(File(directory.parentFile, "outside.onnx").exists())
    }

    @Test
    fun `a description cannot point out of its directory`() {
        val directory = folder.newFolder("own-1")
        val model = recognise(ModelUse.SPEAK, mapOf("model_type" to "vits"), "a.onnx", "tokens.txt")
        describeOwn(directory, model)
        assertEquals(model, readOwn(directory))
        assertEquals(listOf(model), ownModels(directory.parentFile!!, ModelUse.SPEAK))
        assertTrue(ownModels(directory.parentFile!!, ModelUse.LISTEN).isEmpty())
        describeOwn(directory, model.copy(parts = mapOf("model" to "../../databases/x")))
        assertEquals(null, readOwn(directory))
    }

    private val SAID = listOf(
        "Hello there. This is my own voice!", "On May 3rd, 2026 at 9:30 I paid \$12.50 for 1,250 apples.", "Vaultwarden runs on the GPU of my server, and NASA isn't involved.",
        "Version 0.8.7 is 20% faster.",
    )

    /** Runs with real models: OWN_MODELS is a directory with one directory for each. */
    @Test
    fun `real models are recognised`() {
        val root = System.getenv("OWN_MODELS")?.let(::File)
        assumeTrue(root?.isDirectory == true)
        root!!.listFiles()!!.sorted().forEach { directory ->
            val files = directory.walkTopDown().filter { it.isFile }.associate { it.relativeTo(directory).path to it.length() }
            val use = if ("sherpa" in directory.name) ModelUse.LISTEN else ModelUse.SPEAK
            val model = recogniseOwn(directory.name, directory.name, use, files) { onnxNotes(File(directory, it)) }
            describeOwn(directory, model)
            val words = File(root.parentFile, "lex-en.txt")
            if (model.parts["words"] != null) File(directory, "said.txt").writeText(
                EnglishSounds(words, File(directory, model.parts.getValue("tokens"))).run { SAID.joinToString("\n") { line -> sentences(line).joinToString("|") { String(it, 0, it.size) } } },
            )
        }
    }
}
