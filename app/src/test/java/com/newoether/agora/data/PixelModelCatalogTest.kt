package com.newoether.agora.data

import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PixelModelCatalogTest {
    @get:Rule val temp = TemporaryFolder()
    private val requests = CopyOnWriteArrayList<String>()
    private val revision = "a".repeat(40)
    private fun sha(letter: Char) = letter.toString().repeat(64)

    private fun entry(id: String, files: List<String>, downloads: Int = 1, gated: String = "false", more: String = "") =
        """{"id":"$id","sha":"$revision","gated":$gated,"downloads":$downloads,"tags":["litert-lm","license:apache-2.0"],
            "siblings":[${files.joinToString { """{"rfilename":"$it"}""" }}]$more}"""

    private fun tree(vararg files: Triple<String, Char, Long>) = files.joinToString(",", "[", "]") { (name, letter, size) ->
        """{"type":"file","path":"$name","size":$size,"lfs":{"oid":"${sha(letter)}","size":$size}}"""
    }

    private fun catalog(chip: String = "Tensor G6", answers: Map<String, String>) = PixelModelCatalog(
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            requests += url
            val body = answers.entries.find { it.key in url }?.value
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("")
                .code(if (body == null) 404 else 200).body((body ?: "").toResponseBody()).build()
        }.build(),
        chip, 4_000, File(temp.root, "models.json"),
    )

    private val hub = mapOf(
        "?author=litert-community" to listOf(
            entry("litert-community/Big", listOf("Big.litertlm"), 90),
            entry("litert-community/new-model-1B-it-litert-lm", listOf(
                "new-web.litertlm", "new_Qualcomm_SM8750.litertlm", "new_int8_ekv2048.litertlm", "new_Google_Tensor_G6.litertlm",
            ), 50),
            entry("litert-community/Plain", listOf("Plain.litertlm", "README.md"), 70, more = ""","pipeline_tag":"text-generation""""),
            entry("litert-community/Gated", listOf("Gated.litertlm"), gated = "\"manual\""),
            entry("litert-community/Hearing", listOf("a.litertlm"), more = ""","pipeline_tag":"automatic-speech-recognition""""),
            entry("litert-community/some-embedding", listOf("a.litertlm")),
            entry("someone/Else", listOf("a.litertlm")),
        ).joinToString(",", "[", "]"),
        "Big/tree" to tree(Triple("Big.litertlm", 'b', 9_000)),
        "new-model-1B-it-litert-lm/tree" to tree(
            Triple("new_Google_Tensor_G6.litertlm", 'c', 3_000), Triple("new_int8_ekv2048.litertlm", 'd', 2_000),
        ),
        "Plain/tree" to tree(Triple("Plain.litertlm", 'e', 1_000)),
    )

    @Test fun listsWhatFitsThisPixel() = runBlocking {
        val models = catalog(answers = hub).refresh { false }
        assertEquals(listOf("New model 1B IT" to "G6", "Plain" to null), models.map { it.title to it.tensor })
        assertEquals(listOf(sha('c'), sha('e')), models.map { it.sha256 })
        assertEquals("new-model-1b-it-litertlm", models.first().modelId)
        assertEquals("Apache-2.0", models.first().license)
        assertTrue(requests.all { it.startsWith("https://huggingface.co/api/models") })
        assertTrue(requests.any { it.endsWith("/tree/$revision") })
    }

    @Test fun otherChipsNeverGetAnotherChipsFile() = runBlocking {
        val model = catalog("Tensor G4", hub).refresh { false }.single { it.fits("G4") && it.repo.endsWith("lm") }
        assertEquals("new_int8_ekv2048.litertlm", model.file)
        assertNull(model.tensor)
        assertEquals(2048, model.context)
    }

    @Test fun filesForOtherPixelsAreMarked() = runBlocking {
        val others = catalog("Tensor G4", hub).refresh { false }.filterNot { it.fits("G4") }
        assertEquals(listOf("new_Google_Tensor_G6.litertlm" to "G6"), others.map { it.file to it.tensor })
        assertEquals("new-model-1b-it-litertlm-g6", others.single().modelId)
        // The closest chip is offered, and nothing when there is a file for this one.
        fun gemma(chip: String) = pixelModels(chip).filterNot { it.fits(pixelGeneration(chip)) }.map { it.tensor }
        assertEquals(listOf("G5"), gemma("Tensor G4"))
        assertEquals(emptyList<String>(), gemma("Tensor G5"))
        assertEquals(listOf("G5", "G3"), gemma("GS201"))
        for (chip in listOf("Tensor G4", "GS201", "Tensor G9")) {
            assertEquals(pixelModels(chip).size, pixelModels(chip).distinctBy { it.modelId }.size)
        }
    }

    @Test fun offlineKeepsTheLastListAndUnfinishedDownloads() = runBlocking {
        val first = catalog(answers = hub).refresh { false }
        val offline = catalog(answers = emptyMap())
        assertThrows(IOException::class.java) { runBlocking { offline.refresh { true } } }
        assertEquals(first, offline.cached())

        // The model left the list, but half of it is on the phone.
        val shorter = hub + ("?author=litert-community" to "[${entry("litert-community/Plain", listOf("Plain.litertlm"))}]")
        assertEquals(2, catalog(answers = shorter).refresh { it.sha256 == sha('c') }.size)
        assertEquals(1, catalog(answers = shorter).refresh { false }.size)
    }

    @Test fun everySectionListsOnlyItsOwnKindOfModel() {
        fun hub(id: String, task: String?) = HubModel(
            "litert-community/$id", revision, kotlinx.serialization.json.JsonPrimitive(false), task,
            listOf("license:cc-by-4.0", "base_model:nvidia/x"), 1, listOf(HubSibling("$id.litertlm")),
        )
        val all = listOf(
            hub("chatty-1B", "text-generation"), hub("embeddinggemma-9", "sentence-similarity"),
            hub("embeddinggemma-2-740m", "sentence-similarity"), hub("parakeet-9", "automatic-speech-recognition"),
            hub("unknown-asr", "automatic-speech-recognition"), hub("Kokoro-9", "text-to-speech"),
            hub("other-tts", "text-to-speech"),
        )
        val shown = ModelUse.entries.associateWith { use -> pickPixelFiles(all, "G5", use) }
        assertEquals(
            mapOf(
                ModelUse.CHAT to listOf("chatty-1B"), ModelUse.SEARCH to listOf("embeddinggemma-9"),
                ModelUse.LISTEN to listOf("parakeet-9"), ModelUse.SPEAK to listOf("Kokoro-9"),
            ),
            shown.mapValues { (_, models) -> models.map { it.repo.substringAfter('/') } },
        )
        shown.forEach { (use, models) ->
            assertEquals(use, models.single().use)
            assertEquals(use == ModelUse.SEARCH, models.single().embedding)
            assertEquals("CC BY 4.0, nvidia", models.single().license)
        }
    }

    @Test fun unsafeEntriesAreIgnored() {
        val good = catalog(answers = hub).let { runBlocking { it.refresh { false } } }.last()
        fun cached(model: RecommendedGguf): Int {
            File(temp.root, "models.json").writeText(kotlinx.serialization.json.Json.encodeToString(listOf(model)))
            return catalog(answers = emptyMap()).cached().size
        }
        assertEquals(1, cached(good))
        for (bad in listOf(
            good.copy(sha256 = "../../x"), good.copy(revision = "main"), good.copy(repo = "someone/else"),
            good.copy(file = "../a.litertlm"), good.copy(size = 0),
        )) assertEquals(bad.toString(), 0, cached(bad))
        File(temp.root, "models.json").writeText("{")
        assertEquals(0, catalog(answers = emptyMap()).cached().size)
    }

    @Test fun testedModelsStayFirstAndAreNotRepeated() {
        val own = pixelModels("Tensor G4")
        val gemma = own.first { it.tensor == null }
        val newTpuFile = gemma.copy(tensor = "G4", sha256 = sha('f'))
        val other = gemma.copy(repo = "litert-community/Other", sha256 = sha('a'))
        val listed = listOf(gemma.copy(sha256 = sha('b')), newTpuFile, other)
        assertEquals(own + newTpuFile + other, withListedModels(own, listed))
    }
}
