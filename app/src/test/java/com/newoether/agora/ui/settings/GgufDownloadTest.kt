package com.newoether.agora.ui.settings

import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.data.embeddingInput
import com.newoether.agora.data.fits
import com.newoether.agora.data.pixelGeneration
import com.newoether.agora.data.pixelModels
import com.newoether.agora.data.recommendedGgufs
import com.newoether.agora.data.recommendedPixelModels
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GgufDownloadTest {
    @Test fun projectorsUseTheMatchingRepositoryAndRevision() {
        val supported = recommendedGgufs.filter { it.projector != null }
        assertEquals(setOf("qwen3.5-0.8b", "qwen3.5-2b", "qwen3.5-4b", "gemma-4-e2b-it", "gemma-4-e4b-it"),
            supported.map { it.modelId }.toSet())
        for (item in supported) {
            val extra = requireNotNull(item.projectorFile())
            for (source in ModelDownloadSource.entries) {
                assertEquals(item.url(source).substringBeforeLast('/') + "/mmproj-F16.gguf", extra.url(source))
            }
            assertTrue(extra.size > 0 && extra.prefix.startsWith("mmproj_"))
            assertTrue(extra.sha256.matches(Regex("[a-f0-9]{64}")))
        }
    }

    @Test fun optionalPairVerifiesBothAndTransfersTogether() = runBlocking {
        val vision = "GGUF-vision".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(vision).joinToString("") { "%02x".format(it) }
        val pair = model.copy(projector = model.projector!!.copy(size = vision.size.toLong(), sha256 = hash))
        for (include in listOf(false, true)) {
            val dir = temp.newFolder()
            val imports = LocalChatModelImports()
            val download = GgufDownload(dir, pair)
            val main = File(dir, pair.sha256 + ".part").apply { writeBytes(bytes) }
            if (include) {
                val extra = File(dir, "$hash.part").apply { writeText("GGUF-broken") }
                assertTrue(runCatching { download.fetchSelection(true) {} }.exceptionOrNull() is GgufIntegrityException)
                assertFalse(extra.exists())
                assertNull(download.claimSelection(dir, imports, true))
                assertTrue(main.exists())
                extra.writeBytes(vision)
            }
            var progress = 0L
            download.fetchSelection(include) { progress = it }
            assertEquals(pair.size + if (include) vision.size else 0, progress)
            val files = requireNotNull(download.claimSelection(dir, imports, include))
            assertArrayEquals(bytes, File(files.path).readBytes())
            if (include) {
                assertArrayEquals(vision, File(files.projectorPath).readBytes())
                imports.transfer(files.path, files.projectorPath)
            } else assertEquals("", files.projectorPath)
            imports.close()
            assertEquals(include, File(files.path).exists())
            if (include) assertTrue(File(files.projectorPath).exists())
        }
    }

    @Test fun chatCatalogPinsDistinctTextModelsAcrossSizes() {
        val chat = recommendedGgufs.filterNot { it.embedding }
        val ids = chat.map { it.modelId }
        assertTrue(ids.containsAll(listOf(
            "qwen3.5-0.8b", "qwen3.5-2b", "qwen3.5-4b", "gemma-4-e2b-it", "gemma-4-e4b-it",
            "minicpm5-1b", "minicpm5-2b",
        )))
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(recommendedGgufs.size, recommendedGgufs.distinctBy { it.prefix }.size)
        for (item in chat) {
            assertTrue(item.size > 0L)
            assertTrue(item.file.endsWith(".gguf") && !item.file.contains("mmproj"))
            assertTrue(item.url(ModelDownloadSource.HUGGING_FACE).contains("/resolve/${item.revision}/"))
        }
    }

    @Test fun onlyTheLastVerifierCanClaimASharedDownload() = runBlocking {
        val dir = temp.newFolder()
        File(dir, model.sha256 + ".part").writeBytes(bytes)
        val first = GgufDownload(dir, model)
        val second = GgufDownload(dir, model)
        first.fetch { }
        second.fetch { }
        val imports = LocalChatModelImports()
        assertNull(first.claim(dir, imports))
        assertNotNull(second.claim(dir, imports))
        imports.close()
    }

    @get:Rule val temp = TemporaryFolder()
    private val bytes = "GGUF-example".toByteArray()
    private val model = recommendedGgufs.first().copy(
        size = bytes.size.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
    )

    @Test fun resumeOrRestartThenTransferOnlyVerifiedFiles() = runBlocking {
        for (range in listOf(true, false)) {
            val dir = temp.newFolder()
            val part = File(dir, model.sha256 + ".part")
            part.writeBytes(bytes.take(4).toByteArray())
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                assertEquals("bytes=4-", chain.request().header("Range"))
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(if (range) 206 else 200).message("OK")
                    .header("Content-Range", "bytes 4-11/12")
                    .body((if (range) bytes.drop(4).toByteArray() else bytes).toResponseBody()).build()
            }.build()
            val download = GgufDownload(dir, model, client)
            val imports = LocalChatModelImports()
            assertNull(download.claim(dir, imports))
            download.fetch { }
            val file = requireNotNull(download.claim(dir, imports))
            assertArrayEquals(bytes, file.readBytes())
            assertFalse(part.exists())
            imports.close()
            assertFalse(file.exists())
        }
    }

    @Test fun mirrorResumesExistingBytesAndFetchesVisionAtTheSameRevision() = runBlocking {
        val vision = "GGUF-vision".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(vision).joinToString("") { "%02x".format(it) }
        val pair = model.copy(projector = model.projector!!.copy(size = vision.size.toLong(), sha256 = hash))
        for (source in ModelDownloadSource.entries) {
            val dir = temp.newFolder()
            File(dir, pair.sha256 + ".part").writeText("GGUF")
            val requests = mutableListOf<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests.add(request.url.toString())
                val main = requests.size == 1
                assertEquals(if (main) "bytes=4-" else null, request.header("Range"))
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(if (main) 206 else 200).message("OK")
                    .apply { if (main) header("Content-Range", "bytes 4-11/12") }
                    .body((if (main) bytes.drop(4).toByteArray() else vision).toResponseBody()).build()
            }.build()
            GgufDownload(dir, pair, client).fetchSelection(true, source) {}
            val base = "https://${source.host}/${pair.repo}/resolve/${pair.revision}/"
            assertEquals(listOf(base + pair.file, base + pair.projector!!.file), requests)
        }
    }

    @Test fun pixelsGetTheFileBuiltForTheirChip() {
        fun files(chip: String) = pixelModels(chip).filter { it.fits(pixelGeneration(chip)) }.map { it.modelId to it.tensor }
        for (chip in listOf("G3", "G4")) assertEquals(
            listOf("gemma-4-e2b-it-pixel" to null, "qwen3-0.6b-pixel" to null, "gemma-3-1b-it-tpu" to chip),
            files("Tensor $chip"),
        )
        for (chip in listOf("G5", "G6")) assertEquals(
            listOf("gemma-4-e2b-it-pixel" to chip, "qwen3-0.6b-pixel" to null, "gemma-3-1b-it-tpu" to chip),
            files("Tensor $chip"),
        )
        // Older or unknown chips never get a file for another chip's TPU.
        for (chip in listOf("Tensor", "Tensor G2", "Tensor G30", "GS201", "unknown")) {
            assertTrue(files(chip).isNotEmpty() && files(chip).all { it.second == null })
        }
        val all = recommendedPixelModels + recommendedGgufs
        assertEquals(all.size, all.distinctBy { it.sha256 }.size)
        for (item in recommendedPixelModels) {
            assertTrue(item.file.endsWith(".litertlm") && item.tensor.orEmpty() in item.file)
            assertTrue(item.sha256.matches(Regex("[a-f0-9]{64}")) && item.revision.matches(Regex("[a-f0-9]{40}")))
            val draft = LocalChatModelDraft(modelId = item.modelId, modelPath = item.file).fitting(item)
            assertNull(draft.validate { false })
            assertEquals((item.context ?: 8192).toString(), draft.nCtx)
        }
    }

    @Test fun liteRtDownloadKeepsItsFormat() = runBlocking {
        val content = "LITERTLM-example".toByteArray()
        fun item(data: ByteArray) = recommendedPixelModels.first().copy(
            size = data.size.toLong(),
            sha256 = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) },
        )
        val dir = temp.newFolder()
        val imports = LocalChatModelImports()
        val good = item(content)
        File(dir, good.sha256 + ".part").writeBytes(content)
        val download = GgufDownload(dir, good)
        download.fetch { }
        assertTrue(requireNotNull(download.claim(dir, imports)).name.endsWith(".litertlm"))
        val wrong = item(bytes)
        File(dir, wrong.sha256 + ".part").writeBytes(bytes)
        assertTrue(runCatching { GgufDownload(dir, wrong).fetch { } }.exceptionOrNull() is GgufIntegrityException)
        imports.close()
    }

    @Test fun corruptPartNeverBecomesAModel() = runBlocking {
        val dir = temp.newFolder()
        val file = File(dir, model.sha256 + ".part")
        file.writeText("GGUF-damaged")
        val download = GgufDownload(dir, model)
        assertTrue(runCatching { download.fetch { } }.exceptionOrNull() is GgufIntegrityException)
        assertFalse(file.exists())
        assertNull(download.claim(dir, LocalChatModelImports()))
    }

    @Test fun recipesDoNotReinterpretManualImports() {
        val catalog = recommendedGgufs.filter { it.embedding }.associateBy { it.modelId }
        for (id in listOf("embeddinggemma-300m", "embeddinggemma-2")) {
            val gemma = catalog.getValue(id)
            assertEquals("task: search result | query: hi", embeddingInput(gemma.prefix, "hi", true))
            assertEquals("title: none | text: hi", embeddingInput(gemma.prefix, "hi", false))
        }
        assertEquals("embeddinggemma-2-Q8_0.gguf", catalog.getValue("embeddinggemma-2").file)
        val qwen = catalog.getValue("qwen3-embedding-0.6b")
        assertTrue(embeddingInput(qwen.prefix, "hi", true).endsWith("Query:hi"))
        assertEquals("hi", embeddingInput(qwen.prefix, "hi", false))
        assertEquals("hi", embeddingInput("manual.gguf", "hi", true))
        for (item in recommendedGgufs) {
            for (source in ModelDownloadSource.entries) {
                assertEquals("https://${source.host}/${item.repo}/resolve/${item.revision}/${item.file}", item.url(source))
            }
            assertTrue(item.sha256.matches(Regex("[a-f0-9]{64}")))
            assertTrue(item.revision.matches(Regex("[a-f0-9]{40}")))
        }
    }
}
