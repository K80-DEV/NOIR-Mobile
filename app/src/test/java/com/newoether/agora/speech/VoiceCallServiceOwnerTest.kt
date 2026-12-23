package com.newoether.agora.speech

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceCallServiceOwnerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val calls = mutableListOf<String>()

    private fun caller(name: String): MutableStateFlow<VoiceChatUiState> {
        val state = MutableStateFlow(VoiceChatUiState())
        VoiceCallService.bind(
            ApplicationProvider.getApplicationContext(), scope, state,
            onHangUp = { calls += name; state.value = VoiceChatUiState() }, onToggleMute = {},
        )
        return state
    }

    @After fun tearDown() = scope.cancel()

    @Test
    fun aNewCallEndsTheOther() {
        val app = caller("app")
        val assistant = caller("assistant")
        assertFalse(VoiceCallService.isCallActive)

        app.value = VoiceChatUiState(VoiceChatPhase.LISTENING)
        assertTrue(VoiceCallService.isCallActive)
        assistant.value = VoiceChatUiState(VoiceChatPhase.LISTENING)
        assertEquals(listOf("app"), calls)
        assertTrue(VoiceCallService.isCallActive)

        VoiceCallService.hangUpOpenCall()
        assertEquals(listOf("app", "assistant"), calls)
        assertFalse(VoiceCallService.isCallActive)
        VoiceCallService.hangUpOpenCall()
        assertEquals(2, calls.size)
    }
}
