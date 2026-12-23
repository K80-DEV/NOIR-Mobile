package com.newoether.agora.viewmodel

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.*
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.speech.LocalTtsModels
import com.newoether.agora.speech.LocalTtsModelStore
import com.newoether.agora.ui.settings.DownloadedGguf
import com.newoether.agora.ui.settings.GgufSpaceException
import com.newoether.agora.util.SecretCrypto
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalModelRestoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsManager(context)
    private val listening = mockk<LocalSpeechModelStore>(relaxed = true)
    private val speaking = mockk<LocalTtsModelStore>(relaxed = true)
    private val searches = mutableListOf<String>()
    private val fetched = mutableListOf<String>()
    private var problem: (RecommendedGguf) -> Exception? = { null }

    private val restore = LocalModelRestore(context, settings, listening, speaking, { searches += it }) { model, vision, progress ->
        fetched += model.title
        problem(model)?.let { throw it }
        progress(model.size)
        DownloadedGguf(file(model.prefix), if (vision) file(model.projectorFile()!!.prefix) else "")
    }

    private val chatModel = recommendedGgufs.first { it.projector != null }
    private val searchModel = recommendedGgufs.first { it.embedding }

    private fun file(prefix: String) = File(context.filesDir, prefix + java.util.UUID.randomUUID() + ".gguf")
        .apply { writeText("GGUF") }.absolutePath

    @Before fun setUp() = runTest {
        mockkObject(SecretCrypto)
        every { SecretCrypto.encrypt(any()) } answers { firstArg() }
        every { SecretCrypto.decrypt(any()) } answers { firstArg() }
        clear()
    }

    @After fun tearDown() = unmockkObject(SecretCrypto)

    private suspend fun clear() {
        settings.saveLocalChatModels(emptyList())
        settings.saveEmbeddingModels(emptyList())
        settings.saveEnabledModels(emptySet())
        settings.setActiveEmbeddingModelId("")
        settings.speechRecognition.replaceAll(emptyList(), "")
        settings.textToSpeech.replaceAll(emptyList(), "")
    }

    /** What the old phone writes into its backup, read again. */
    private suspend fun oldPhone(): List<BackupLocalModel> {
        settings.saveLocalChatModels(listOf(
            LocalChatModelConfig("a", "qwen", "My Qwen", file(chatModel.prefix), file("mmproj_v1_x_"), 8192, 0.3f, 0.5f, 999),
            LocalChatModelConfig("b", "own", "From a file", file("chat_model_")),
        ))
        settings.saveEnabledModels(setOf("Local:qwen", "OpenAI:x"))
        settings.saveEmbeddingModels(listOf(
            EmbeddingModelConfig("s", "Finder", EmbeddingModelType.LOCAL, localFilePath = file(searchModel.prefix), batchSize = 3),
            EmbeddingModelConfig("r", "Remote", EmbeddingModelType.REMOTE, remoteApiKey = "secret-key"),
        ))
        settings.setActiveEmbeddingModelId("s")
        settings.speechRecognition.upsert(SpeechRecognitionConfig("l", "Ears", SpeechEngineType.LOCAL, presetId = LocalSpeechModels.all.first().id, apiKey = "secret-key", language = "de"))
        settings.textToSpeech.upsert(TextToSpeechConfig("t", "Mouth", SpeechEngineType.LOCAL, presetId = LocalTtsModels.all.first().id, voice = "7", speed = 1.5f))
        val text = Json.encodeToString(localModelsForBackup(settings, recommendedGgufs))
        assertFalse(text, "secret-key" in text)
        assertFalse(text, context.filesDir.path in text)
        clear()
        context.filesDir.listFiles().orEmpty().filter { it.extension == "gguf" }.forEach { it.delete() }
        return Json.decodeFromString(text)
    }

    private suspend fun restoreAll(offers: List<LocalModelOffer>): List<LocalModelOffer> {
        val done = mutableListOf<LocalModelOffer>()
        restore.download(offers.filter { it.state == LocalModelOffer.State.DOWNLOAD }, {}, { done += it })
        restore.select(done)
        return done
    }

    @Test fun `every model comes back with its settings`() = runTest {
        val offers = restore.offers(oldPhone())
        assertEquals(
            listOf("My Qwen" to "DOWNLOAD", "From a file" to "OWN_FILE", "Finder" to "DOWNLOAD", "Ears" to "DOWNLOAD", "Mouth" to "DOWNLOAD"),
            offers.map { it.saved.name to it.state.name },
        )
        restoreAll(offers)

        val chat = settings.localChatModels.first().single()
        assertTrue(File(chat.localFilePath).isFile && File(chat.mmprojPath).isFile)
        assertEquals(
            LocalChatModelConfig("a", "qwen", "My Qwen", "", "", 8192, 0.3f, 0.5f, 999),
            chat.copy(localFilePath = "", mmprojPath = ""),
        )
        assertEquals(setOf("Local:qwen"), settings.enabledModels.first())
        val search = settings.embeddingModels.first().single()
        assertEquals("s" to 3, search.id to search.batchSize)
        assertEquals(listOf("s"), searches)
        val ears = settings.speechRecognition.snapshot()
        assertEquals("l" to "de", ears.activeId to ears.configs.single().language)
        val mouth = settings.textToSpeech.snapshot()
        assertEquals("7" to 1.5f, mouth.configs.single().let { it.voice to it.speed })
        coVerify { listening.install(LocalSpeechModels.all.first(), any(), any()) }
        coVerify { speaking.install(LocalTtsModels.all.first(), any(), any()) }

        every { listening.isInstalled(any()) } returns true
        every { speaking.isInstalled(any()) } returns true
        val again = restore.offers(offers.map { it.saved })
        assertEquals(1, again.count { it.state != LocalModelOffer.State.ON_PHONE })
    }

    @Test fun `a failed download leaves the others alone and can be tried again`() = runTest {
        val offers = restore.offers(oldPhone()).filter { it.model != null }
        problem = { if (it == chatModel) IOException("offline") else null }
        val done = mutableListOf<LocalModelOffer>()
        val failed = restore.download(offers, {}, { done += it })
        assertEquals(listOf("My Qwen"), failed.map { it.saved.name })
        assertEquals(listOf("Finder"), done.map { it.saved.name })
        assertEquals(3, fetched.count { it == chatModel.title })
        assertTrue(settings.localChatModels.first().isEmpty())

        problem = { null }
        assertTrue(restore.download(failed, {}, {}).isEmpty())
        assertEquals("qwen", settings.localChatModels.first().single().modelId)
    }

    @Test fun `a full phone is not asked again and a stop is a stop`() = runTest {
        val offers = restore.offers(oldPhone()).filter { it.model != null }
        problem = { GgufSpaceException() }
        assertEquals(2, restore.download(offers, {}, {}).size)
        assertEquals(2, fetched.size)
        problem = { CancellationException("skip") }
        assertTrue(runCatching { restore.download(offers, {}, {}) }.exceptionOrNull() is CancellationException)
        assertEquals(3, fetched.size)
    }

    @Test fun `models already on the phone keep their place`() = runTest {
        val saved = oldPhone()
        settings.saveLocalChatModels(listOf(LocalChatModelConfig("z", "qwen", "Other", file("chat_model_"))))
        restoreAll(restore.offers(saved).filter { it.saved.use == ModelUse.CHAT })
        assertEquals(listOf("qwen", "qwen-2"), settings.localChatModels.first().map { it.modelId })
        assertEquals(setOf("Local:qwen-2"), settings.enabledModels.first())
    }

    @Test fun `progress counts all models together`() = runTest {
        val offers = restore.offers(oldPhone()).filter { it.model != null }
        val seen = mutableListOf<LocalModelProgress>()
        restore.download(offers, { seen += it }, {})
        assertEquals(offers.sumOf { it.size }, seen.last().total)
        assertEquals(listOf(1, 2), seen.map { it.number }.distinct())
        assertTrue(seen.zipWithNext().all { (a, b) -> a.bytes <= b.bytes } && seen.all { it.bytes <= it.total })
    }
}
