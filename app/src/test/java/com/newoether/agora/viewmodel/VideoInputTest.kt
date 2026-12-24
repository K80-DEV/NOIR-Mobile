package com.newoether.agora.viewmodel

import android.app.Application
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.anthropic.AnthropicProvider
import com.newoether.agora.api.captureProviderRequest
import com.newoether.agora.api.gemini.GeminiProvider
import com.newoether.agora.api.ollama.OllamaProvider
import com.newoether.agora.api.openai.CustomOpenAiProvider
import com.newoether.agora.api.util.ContextTokenEstimator
import com.newoether.agora.data.AttachmentModes
import com.newoether.agora.data.VideoDefault
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.AttachmentImportState
import com.newoether.agora.model.AttachmentItem
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.AttachmentStorage
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.ImageArtifact
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.model.SelectedAttachment
import com.newoether.agora.util.Constants
import com.newoether.agora.util.VideoCompactor
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

internal class VideoInputTest : ComposerControllerTestFixture() {
    private val clipBytes = ByteArray(20_000) { (it * 7).toByte() }
    private val clip by lazy { temporaryFolder.newFile("clip.mp4").apply { writeBytes(clipBytes) } }
    private val encoded = Base64.getEncoder().encodeToString(clipBytes)

    private fun frame(name: String) = ImageArtifact("/frames/$name.jpg", "image/jpeg", 10, 100, 100)

    private fun question(uri: String = "file://${clip.path}", full: Long? = 12_000L): ChatMessage {
        val frames = listOf(frame("a"), frame("b"))
        val photo = frame("photo")
        return ChatMessage(
            id = "user", text = "What happens here?", participant = Participant.USER,
            images = (frames + photo).map { it.path },
            attachmentMeta = AttachmentMeta(listOf(
                AttachmentItem(uri, "video", mimeType = "video/mp4", imageIndex = 0, pageCount = 2,
                    imageArtifacts = frames, fullVideoMs = full),
                AttachmentItem(type = "image", imageIndex = 2, imageArtifacts = listOf(photo)),
            )),
        )
    }

    private fun project(message: ChatMessage, includeVideo: Boolean = true, includeImages: Boolean = true) =
        projectGenerationInputMessages(listOf(message), includeImages, null, null, includeVideo = includeVideo).single()

    @Test fun fullVideoReplacesOnlyItsOwnSnapshots() {
        val sent = project(question())
        assertEquals(clip.path, sent.videos.single().path)
        assertEquals(12_000L, sent.videos.single().durationMs)
        assertEquals(listOf("/frames/photo.jpg"), sent.images)
    }

    @Test fun snapshotsAreSentWhenChosenOrWhenTheClipIsGoneOrTheModelRunsOnThePhone() {
        for (sent in listOf(
            project(question(full = null)), project(question(uri = "file:///gone.mp4")), project(question(), includeVideo = false),
        )) {
            assertTrue(sent.videos.isEmpty())
            assertEquals(3, sent.images.size)
        }
        project(question(), includeImages = false).let { assertTrue(it.videos.isEmpty() && it.images.isEmpty()) }
    }

    @Test fun everyServiceIsAskedExceptTheModelInsideTheApp() {
        for (name in listOf("my-own-server", Constants.PROVIDER_QWEN, Constants.PROVIDER_OLLAMA,
            Constants.PROVIDER_ANTHROPIC, Constants.PROVIDER_OPENAI)) assertTrue(name, acceptsVideo(name))
        assertFalse(acceptsVideo(Constants.PROVIDER_LOCAL))
    }

    private fun request(provider: LlmProvider, responses: Boolean = false) = captureProviderRequest(
        provider,
        // The photo has no file here, so only the clip and the text travel.
        listOf(project(question())),
        ProviderConfig(apiKey = "key", modelId = "qwen4", baseUrl = "http://192.168.1.5:11434", responsesApiEnabled = responses, thinkingEnabled = false),
    )

    @Test fun ownServerReceivesTheExactClipAsVideoUrl() {
        val content = request(CustomOpenAiProvider("home", "http://192.168.1.5:8000/v1"))
            .getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonArray
        assertEquals(listOf("text", "video_url"), content.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        assertEquals("data:video/mp4;base64,$encoded",
            content.last().jsonObject.getValue("video_url").jsonObject.getValue("url").jsonPrimitive.content)
    }

    @Test fun responsesRequestUsesInputVideo() {
        val part = request(CustomOpenAiProvider("home", "https://example.invalid/v1"), responses = true)
            .getValue("input").jsonArray.last().jsonObject.getValue("content").jsonArray.last().jsonObject
        assertEquals("input_video", part.getValue("type").jsonPrimitive.content)
        assertEquals("data:video/mp4;base64,$encoded", part.getValue("video_url").jsonPrimitive.content)
    }

    @Test fun geminiAnthropicAndOllamaCarryTheClipInTheirOwnShape() {
        val gemini = request(GeminiProvider()).getValue("contents").jsonArray.last().jsonObject
            .getValue("parts").jsonArray.last().jsonObject.getValue("inlineData").jsonObject
        assertEquals("video/mp4", gemini.getValue("mimeType").jsonPrimitive.content)
        assertEquals(encoded, gemini.getValue("data").jsonPrimitive.content)
        val claude = request(AnthropicProvider()).getValue("messages").jsonArray.last().jsonObject
            .getValue("content").jsonArray.map { it.jsonObject }.single { it["type"]?.jsonPrimitive?.content == "video" }
        assertEquals(encoded, claude.getValue("source").jsonObject.getValue("data").jsonPrimitive.content)
        val ollama = request(OllamaProvider()).getValue("messages").jsonArray.last().jsonObject
        assertEquals(listOf(encoded), ollama.getValue("images").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun aVideoCostsTokensByLength() {
        val estimator = ContextTokenEstimator.forModel("Qwen:qwen4")
        val message = ChatMessage(id = "user", text = "hi", participant = Participant.USER)
        val withClip = message.copy(videos = project(question()).videos)
        assertEquals(3_600L, estimator.videoTokens(12_000L))
        assertTrue(estimator.estimate(listOf(withClip)) - estimator.estimate(listOf(message)) >= 3_600)
    }

    @Test fun compactionAimsForSevenMegabytesAndStopsAtAUsefulBitrate() {
        for (seconds in listOf(5L, 30L, 60L, 120L)) {
            val plan = VideoCompactor.plan(seconds * 1_000)
            assertTrue((plan.bitrate + 130_000L) * seconds / 8 <= VideoCompactor.TARGET_BYTES)
        }
        assertEquals(720, VideoCompactor.plan(20_000L).shortSide)
        assertEquals(480, VideoCompactor.plan(120_000L).shortSide)
        assertEquals(250_000, VideoCompactor.plan(3_600_000L).bitrate)
        assertEquals(2_000_000, VideoCompactor.plan(0L).bitrate)
    }

    @Test fun theUserChoosesPerClipAndCanChangeIt() = runTest {
        val app = mockk<Application>()
        every { app.filesDir } returns temporaryFolder.root
        val persistence = MemoryDraftPersistence(emptyMap())
        val compact = mutableListOf<String>()
        var policy = AttachmentPolicy(AttachmentModes(video = false), enabled = false, available = false, video = true)
        val controller = ConversationComposerController(
            scope = backgroundScope,
            drafts = ComposerDraftController(persistence = persistence, conversations = repository()),
            processor = AttachmentImportProcessor(
                app = app, readVideoDurationMs = { 12_000L },
                extractVideoFrames = { _, config, _ -> List(config.frameCount) { temporaryFolder.newFile().path } },
                measureArtifact = { ImageArtifact(it, "image/jpeg", 10, 100, 100) },
                compactVideo = { source, duration, _ ->
                    assertEquals(12_000L, duration)
                    File(source).resolveSibling("small.mp4").apply { writeText("small") }.path.also(compact::add)
                },
            ),
            policy = { policy },
        )
        controller.load("owner")
        try {
            assertTrue(controller.importAttachment("owner", SelectedAttachment(
                localId = "movie", type = "video", uri = clip.path, fileName = "clip.mov", mimeType = "video/quicktime",
            )))
            assertTrue(controller.configureVideo("owner", "movie", 5, 2_400L, fullVideo = true))
            controller.awaitProcessing("owner")
            val full = persistence.attachment("owner")
            assertEquals(AttachmentImportState.READY, full.importState)
            assertEquals(compact.single(), full.localPath)
            assertEquals("video/mp4", full.mimeType)
            assertEquals(5L, full.fileSize)
            assertTrue(File(full.draftOriginal!!).isFile)
            val payload = MessagePayloadBuilder().buildComposerPayload(listOf(full))
            assertEquals(12_000L, payload.attachmentMeta!!.items.single().fullVideoMs)
            assertEquals(5, payload.allImages.size)
            assertFalse(policy.conflict(full))
            policy = policy.copy(video = false)
            assertTrue(policy.conflict(full))
            assertFalse(controller.changeDelivery("owner", "movie", false, null, 5, 2_400L, fullVideo = true))
            assertTrue(controller.changeDelivery("owner", "movie", false, null, 3, 4_000L))
            controller.awaitProcessing("owner")
            val snapshots = persistence.attachment("owner")
            assertFalse(snapshots.fullVideo)
            assertFalse(policy.conflict(snapshots))
            assertEquals("video/quicktime", snapshots.mimeType)
            assertNull(MessagePayloadBuilder().buildComposerPayload(listOf(snapshots)).attachmentMeta!!.items.single().fullVideoMs)
            assertEquals(1, compact.size)
            // With a fixed choice in Settings nobody is asked; a model on the phone gets snapshots.
            for ((supported, choice) in listOf(true to VideoDefault.FULL, false to VideoDefault.FULL, true to VideoDefault.SNAPSHOTS)) {
                policy = policy.copy(modes = AttachmentModes(video = false, videoDefault = choice), video = supported)
                assertTrue(controller.remove("owner", "movie"))
                assertTrue(controller.importAttachment("owner", SelectedAttachment(
                    localId = "movie", type = "video", uri = clip.path, fileName = "clip.mov", mimeType = "video/quicktime",
                )))
                controller.awaitProcessing("owner")
                val preset = persistence.attachment("owner")
                assertEquals(AttachmentImportState.READY, preset.importState)
                assertEquals(5, preset.frameCount)
                assertEquals(supported && choice == VideoDefault.FULL, preset.fullVideo)
            }
        } finally {
            controller.release("owner")
        }
    }

    @Test fun onlyTheLastFailedAnswerOffersSnapshotsAndTheTapKeepsEverythingElse() = runTest {
        val failed = ChatMessage(id = "bad", text = "", participant = Participant.MODEL, status = MessageStatus.ERROR)
        val user = question()
        assertTrue(canSendSnapshotsInstead(listOf(user, failed), "bad"))
        assertFalse(canSendSnapshotsInstead(listOf(user, failed.copy(status = MessageStatus.SUCCESS)), "bad"))
        assertFalse(canSendSnapshotsInstead(listOf(question(full = null), failed), "bad"))
        assertFalse(canSendSnapshotsInstead(listOf(user, failed, user.copy(id = "next")), "bad"))
        val row = MessageEntity(id = "user", conversationId = "chat", runId = "run", parentId = null, text = user.text,
            participant = Participant.USER, timestamp = 1L, images = user.images,
            attachmentMeta = Json.encodeToString(user.attachmentMeta!!))
        val saved = mutableListOf<MessageEntity>()
        val conversations = mockk<ConversationRepository> {
            coEvery { getMessagesByIds(listOf("user")) } returns listOf(row)
            coEvery { upsertMessage(capture(saved)) } returns Unit
        }
        chooseSnapshots(conversations, listOf("user"))
        val meta = Json.decodeFromString<AttachmentMeta>(saved.single().attachmentMeta!!)
        assertEquals(user.attachmentMeta!!.items.map { it.copy(fullVideoMs = null) }, meta.items)
        assertEquals(row.images, saved.single().images)
    }

    @Test fun aSandboxLinkIsNeverAFullVideo() {
        val linked = SelectedAttachment(uri = clip.path, type = "video", localPath = clip.path, fullVideo = true,
            storage = AttachmentStorage.LOCAL_SANDBOX_PENDING, videoDurationMs = 1L)
        assertNull(MessagePayloadBuilder().buildComposerPayload(listOf(linked)).attachmentMeta?.items?.single()?.fullVideoMs)
    }
}
