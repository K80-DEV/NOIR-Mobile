package com.newoether.agora.viewmodel

import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.repository.ConversationRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TemporaryModelTest {
    @Test
    fun theAssistantsModelIsNotKeptAsTheUsersChoice() = runTest {
        val conversations = mockk<ConversationRepository>()
        val workspaces = mockk<ConversationWorkspaceStore>(relaxed = true) {
            every { newChatModelId } returns MutableStateFlow(null)
        }
        val controller = ConversationSelectionController(
            scope = backgroundScope, conversations = conversations, registry = ConversationStateRegistry {},
            defaultModel = MutableStateFlow("usual"), validModels = MutableStateFlow(setOf("usual", "small", "other")),
            scrollRequests = ScrollRequestCoordinator(), renderStore = { ConversationRenderStore() },
            clearConversationGraph = {}, workspaces = workspaces, abortRegeneration = {},
            onTreeMutationCommitted = {}, fadeDelay = {},
        )
        controller.publishAcceptedConversation("chat", "usual")
        controller.useTemporaryModel("small")
        runCurrent()
        assertEquals("small", controller.currentActiveModel.value)

        coEvery { conversations.getConversation("chat") } returns ChatEntity("chat", "Title", modelId = "other")
        controller.releaseTemporaryModel("small")
        runCurrent()
        assertEquals("usual", controller.currentActiveModel.value)
        verify(exactly = 0) { workspaces.setModel(any(), any()) }

        // A chat that the assistant created carries the model it was created with.
        coEvery { conversations.getConversation("chat") } returns ChatEntity("chat", "Title", modelId = "small")
        controller.useTemporaryModel("small")
        controller.releaseTemporaryModel("small")
        runCurrent()
        verify(exactly = 1) { workspaces.setModel("chat", null) }
    }
}
