package com.newoether.agora.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.AgoraApplication
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import com.newoether.agora.applock.AppLock
import com.newoether.agora.applock.AppLockActivity
import com.newoether.agora.data.AgentName
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.di.AppContainer
import com.newoether.agora.service.AppForegroundTracker
import com.newoether.agora.ui.theme.MainActivityTheme
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.withAppLocale
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One use of the assistant: the window Android gives it, and the link between panel and [AssistantFlow]. */
internal class AssistantPanelSession(context: Context) :
    VoiceInteractionSession(context), AssistantFlow.Host, AssistantPanelActions {
    private val scope = MainScope()
    private val owners = WindowOwners()
    private var container: AppContainer? = null
    private var settingsRead = false
    private var state by mutableStateOf(AssistantPanelState())
    internal val shownStatus: AssistantStatus get() = state.status
    private var hint by mutableStateOf<String?>(null)
    private var hintJob: Job? = null
    private var ticking: Job? = null
    private val lock = AppLock.get(context)
    private var shown = false
    private val texts by lazy { getContext().withAppLocale(ActivityLanguage.readPersisted(getContext())) }
    private val flow = AssistantFlow(
        chat = { container?.assistantChat },
        settings = { container?.takeIf { settingsRead }?.assistantPreferences?.settings?.value },
        host = this,
        now = SystemClock::elapsedRealtime,
    )

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            val ready = (getContext().applicationContext as AgoraApplication).awaitContainer() ?: return@launch
            ready.settingsRepository.awaitInitialLoad()
            ready.assistantPreferences.settings.first { it.loaded }
            container = ready
            settingsRead = true
        }
    }

    override fun onCreateContentView(): View {
        val panelWindow = checkNotNull(window.window)
        clearBackground(panelWindow)
        owners.attach(panelWindow.decorView)
        val settings = SettingsManager(getContext().applicationContext)
        return ComposeView(texts).apply {
            owners.attach(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                MainActivityTheme(settings, panelWindow) { _, _, _ ->
                    AssistantPanel(state, hint, AgentName.current ?: PRODUCT_NAME, this@AssistantPanelSession)
                }
            }
        }
    }

    /** The app underneath stays visible and bright. */
    private fun clearBackground(window: Window) {
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val comingBack = args?.getBoolean(COMING_BACK) == true
        if (!comingBack && !lock.settings.value.assistantFree && lock.locked) {
            // The panel shows chats and can look things up, so it waits as well.
            return leaveFor(AppLockActivity.beforeAssistant(getContext()))
        }
        if (!shown) lock.shown()
        shown = true
        current = this
        owners.show()
        hint = null
        flow.shown(
            locked = getContext().getSystemService(KeyguardManager::class.java).isKeyguardLocked,
            microphoneAllowed = mayListen(),
            comingBack = comingBack,
        )
        tick()
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        flow.picture { it.set(screenshot) }
    }

    override fun onHide() {
        super.onHide()
        if (shown) lock.hidden()
        shown = false
        owners.hide()
        if (flow.hidden()) tick() else ticking?.cancel()
    }

    override fun onDestroy() {
        if (shown) lock.hidden()
        shown = false
        flow.finish()
        scope.cancel()
        owners.destroy()
        AppForegroundTracker.assistantConversation = null
        if (current === this) current = null
        super.onDestroy()
    }

    private fun tick() {
        ticking?.cancel()
        ticking = scope.launch {
            while (flow.step()) delay(if (flow.visible) TICK_MS else HIDDEN_TICK_MS)
        }
    }

    private fun mayListen() =
        getContext().checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // What the flow asks of the window.

    override fun show(state: AssistantPanelState) {
        this.state = state
    }

    override fun hint(hint: AssistantHint) = notice(
        texts.getString(
            when (hint) {
                AssistantHint.NO_VOICE -> R.string.assistant_no_voice
                AssistantHint.NOT_SENT -> R.string.assistant_not_sent
            },
        ),
    )

    override fun notice(text: String) {
        hint = text
        hintJob?.cancel()
        hintJob = scope.launch {
            delay(HINT_MS)
            hint = null
        }
    }

    override fun comeBack(): Boolean =
        NoirAssistantService.open(Bundle().apply { putBoolean(COMING_BACK, true) })

    override fun presented(conversationId: String?) {
        AppForegroundTracker.assistantConversation = conversationId
    }

    // What the user does.

    override fun onClose() = hide()

    override fun onMicrophone() {
        if (mayListen()) flow.microphone() else onSetup()
    }

    override fun onTyping(text: String) = flow.typing(text)

    override fun onSend(text: String) {
        scope.launch { flow.send(text) }
    }

    override fun onStop() = flow.stop()
    override fun onAnswer(question: AssistantQuestion, choices: List<Int>) = flow.answer(question, choices)
    override fun onScreen() = flow.toggleScreen()
    override fun onNewChat() = flow.newChat()

    override fun onOpenApp() {
        val intent = Intent(getContext(), MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        flow.conversationId?.let { intent.putExtra(MainActivity.EXTRA_CONVERSATION_ID, it) }
        leaveFor(intent)
    }

    override fun onSetup() = leaveFor(Intent(getContext(), AssistantSetupActivity::class.java))

    override fun onLink(address: String) = leaveFor(Intent(Intent.ACTION_VIEW, Uri.parse(address)))

    private fun leaveFor(intent: Intent) {
        runCatching { getContext().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { DebugLog.w("NoirAssistant", "Could not leave the panel", it) }
        hide()
    }

    internal companion object {
        private const val COMING_BACK = "noir_coming_back"
        private const val PRODUCT_NAME = "N.O.I.R."
        private const val TICK_MS = 70L
        private const val HIDDEN_TICK_MS = 250L
        private const val HINT_MS = 9_000L
        private const val AWAY_TRIES = 40
        private const val AWAY_FADE_MS = 250L

        @Volatile
        private var current: AssistantPanelSession? = null

        /** Waits until the panel has left the screen, before the chat looks at the app underneath. */
        suspend fun awaitAway() {
            if (current?.flow?.visible != true) return
            for (attempt in 0 until AWAY_TRIES) {
                delay(TICK_MS)
                if (current?.flow?.visible != true) break
            }
            // The window is still fading for a moment.
            delay(AWAY_FADE_MS)
        }

        /** Called from any thread after an app was opened for the user. */
        fun makeRoom() {
            val session = current ?: return
            session.scope.launch { session.flow.makeRoom() }
        }
    }
}

/** What Compose expects of an activity, for a window that has none. */
private class WindowOwners : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val viewModelStore = ViewModelStore()
    override val savedStateRegistry get() = savedState.savedStateRegistry

    init {
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    fun attach(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
    }

    fun show() {
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun hide() {
        registry.currentState = Lifecycle.State.CREATED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
