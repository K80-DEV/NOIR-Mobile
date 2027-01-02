package com.newoether.agora.di

import android.app.Application
import android.content.Context
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.local.ChatDao
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.semanticModelSnapshot
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.data.repository.TaskRepository
import com.newoether.agora.data.AutoBackupManager
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalModelRuntime
import com.newoether.agora.api.local.LocalProvider
import com.newoether.agora.automation.AutomationScheduler
import com.newoether.agora.automation.AutomationExecutionGate
import com.newoether.agora.automation.ConversationExecutionCoordinator
import com.newoether.agora.automation.LoopManager
import com.newoether.agora.automation.TaskExecutionEngine
import com.newoether.agora.automation.TaskManager
import com.newoether.agora.tool.AutomationToolProvider
import com.newoether.agora.tool.McpToolProvider
import com.newoether.agora.mcp.McpRegistry
import com.newoether.agora.sandbox.ProotSandboxManagerFactory
import com.newoether.agora.sandbox.SandboxManagerFactory
import com.newoether.agora.service.MaintenanceDebtWorker
import com.newoether.agora.service.AskUserNotifier
import com.newoether.agora.service.ShellConfirmationNotifier
import com.newoether.agora.service.TaskWorker
import com.newoether.agora.viewmodel.ChatRuntime
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.ChatViewModelFactory
import com.newoether.agora.viewmodel.ConversationStateRegistry
import com.newoether.agora.viewmodel.ProviderRegistry
import com.newoether.agora.viewmodel.ShellConfirmationController
import com.newoether.agora.data.dataStore
import com.newoether.agora.webui.WebUiController
import com.newoether.agora.webui.WebUiSettingsStore
import com.newoether.agora.util.appLanguageResources
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import com.newoether.agora.data.saveServerAgentName
import com.newoether.agora.data.shownAgentName
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Centralized dependency container (manual DI).
 *
 * Replaces the ad-hoc dependency creation previously spread across MainActivity.
 * The validated database is injected by NoirApplication's startup gate; all shared
 * dependencies are then created once and reused.
 *
 * This is a stepping stone toward a full DI framework (Hilt/Koin);
 * for a single-module project it provides sufficient decoupling and
 * testability without annotation processing overhead.
 */
class AppContainer(
    private val appContext: Context,
    val database: ChatDatabase,
) {
    private val application = appContext.applicationContext as Application

    init {
        LocalModelRuntime.initialize(application.applicationInfo.nativeLibraryDir)
        HardwareAcceleration.initialize(application)
    }

    /** App-lifetime scope that backs the shared settings StateFlows.
     *  The handler is the last line of defense: children launched directly on this scope
     *  (settings sync, scheduler, task runners) have no other parent to report to, and an
     *  uncaught exception here would otherwise kill the whole process. */
    private val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
                com.newoether.agora.util.DebugLog.e("AppContainer", "Uncaught in appScope", e)
            }
    )

    init {
        // Every Provider request reports its usage here once it ends; start the writer before
        // any generation can run. The DAO is resolved lazily so startup does not open the database.
        com.newoether.agora.data.UsageRecorder.initialize({ database.usageLedgerDao() }, appScope)
        com.newoether.agora.data.SpendingGuard.source = com.newoether.agora.data.spendingSource({ settingsManager }) { database.usageLedgerDao().since(it) }
    }

    // ── Data Layer ────────────────────────────────────────────

    val settingsManager: SettingsManager by lazy { SettingsManager(appContext) }
    val memoryManager: MemoryManager by lazy { MemoryManager(appContext) }
    val skillManager: SkillManager by lazy { SkillManager(appContext) }
    val chatDao: ChatDao by lazy { database.chatDao() }

    // ── Repositories ──────────────────────────────────────────

    val conversationRepository: ConversationRepository by lazy {
        ConversationRepository(
            chatDao = chatDao,
            database = database,
            snapshotContext = appContext,
            subagentGenerationIds = conversationExecutionCoordinator.admittedGenerationIds,
            generationErrorFormatter = { raw ->
                com.newoether.agora.viewmodel.normalizePersistedGenerationErrorText(
                    appContext, raw.ifBlank { appContext.getString(com.newoether.agora.R.string.failed_to_generate) },
                )
            },
            semanticModelSnapshotProvider = {
                settingsRepository.awaitInitialLoad()
                semanticModelSnapshot(
                    activeModelId = settingsRepository.activeEmbeddingModelId.value,
                    configuredModelIds = settingsRepository.embeddingModels.value.map { it.id },
                )
            },
        )
    }

    @Volatile
    private var processServicesStarted = false
    internal val peerSync by lazy {
        val root = java.io.File(appContext.noBackupFilesDir, "library-sync")
        val owner = com.newoether.agora.sync.LibraryNative(appContext.filesDir, root, settingsManager, memoryManager, skillManager)
        com.newoether.agora.sync.PeerSyncService(appContext, database, appScope, com.newoether.agora.sync.LibraryGrants(root, owner))
    }

    /** The signed-in NOIR server: chat sync and command approvals for the whole process. */
    internal val noir by lazy {
        com.newoether.agora.sync.noir.NoirConnection(
            sync = com.newoether.agora.sync.noir.NoirSyncCoordinator(
                appContext, conversationRepository, settingsManager, memoryManager, skillManager, conversationSettingsTransfers,
                com.newoether.agora.sync.noir.NoirSecrets(
                    com.newoether.agora.sync.noir.NoirSecretsSettings(settingsManager) { connectors },
                    com.newoether.agora.connectors.Connectors.FileStore(appContext, "noir-keys"),
                ),
            ),
            store = com.newoether.agora.sync.noir.NoirSessionStore(appContext),
            localIds = { conversationRepository.getAllConversations().first().map { it.id } },
            scope = appScope,
            foreground = com.newoether.agora.service.AppForegroundTracker.foreground,
            onAgentName = settingsManager::saveServerAgentName,
            syncTasks = { noirTasks.refresh(); profile.sync(); chatKinds.sync(); sandboxFiles.start() },
        ).also { com.newoether.agora.sync.noir.NoirApprovalNotifier.start(appScope, appContext, it) }
    }

    internal val profile: com.newoether.agora.profile.ProfileService by lazy { com.newoether.agora.profile.ProfileService(settingsManager, { noir }, appScope) }
    internal val sandboxFiles: com.newoether.agora.sync.noir.NoirSandboxFiles by lazy { com.newoether.agora.sync.noir.NoirSandboxFiles(appContext, { noir.account.value }, sandboxManagerFactory::create, appScope, { com.newoether.agora.sync.noir.NoirApprovalNotifier.deletions(appContext, it) }) }
    internal val noirTasks: com.newoether.agora.sync.noir.NoirTasks by lazy {
        val kept = com.newoether.agora.sync.noir.NoirTaskPreferences(appContext)
        com.newoether.agora.sync.noir.NoirTasks(noir, taskRepository, appScope, kept.device, kept,
            storeShared = { taskManager.storeShared(it) }, dropShared = { taskManager.dropShared(it) })
    }

    val taskModels by lazy {
        com.newoether.agora.automation.TaskModels(settingsManager.taskBackups, settingsRepository, providerRegistry)
    }

    /** Command requests through a push app. */
    internal val noirPush by lazy {
        com.newoether.agora.sync.noir.NoirPush(noir, com.newoether.agora.sync.noir.NoirSessionStore(appContext),
            com.newoether.agora.sync.noir.UnifiedPushProviders(appContext), appScope)
    }

    /** Starts necessary process work after the narrow conversation list has published. */
    @Synchronized
    fun startProcessServices() {
        if (processServicesStarted) return
        providerRegistry.ensureStarted()
        taskManager.start()
        automationScheduler.start()
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { loopManager.repairLong(); afterUpdate.goOn() }
        processServicesStarted = true
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { noirPush }
        appUpdater.watch { com.newoether.agora.update.UpdateWorker.schedule(appContext, it) }
        com.newoether.agora.viewmodel.work.startHarness(settingsManager, appScope)
        appScope.launch { settingsManager.shownAgentName.collect { com.newoether.agora.data.AgentName.current = it } }; profile.start(); chatKinds.start(appScope); helper.start()
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (peerSync.state.value.enabled) peerSync.resume()
        }
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                if (database.maintenanceDebtDao().hasDebt()) MaintenanceDebtWorker.schedule()
            } catch (error: Exception) {
                com.newoether.agora.util.DebugLog.e(
                    "AppContainer",
                    "Failed to schedule maintenance debt",
                    error,
                )
            }
        }
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            conversationSettingsTransfers.replayPending()
        }
    }
    val taskRepository: TaskRepository by lazy {
        TaskRepository(chatDao)
    }
    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(
            settingsManager,
            appScope,
            touchConversationData = { conversationId ->
                conversationRepository.touchConversationData(conversationId)
            },
        ).also {
            LocalModelRuntime.bindIdleRetention(it.localModelIdleRetentionMinutes, appScope)
        }
    }
    val conversationSettingsTransfers: ConversationSettingsTransferCoordinator by lazy {
        ConversationSettingsTransferCoordinator(conversationRepository, settingsRepository)
    }

    /** One process-wide ask_user queue, so a background run can reach the same interaction bar. */
    val askUserController: com.newoether.agora.viewmodel.AskUserController by lazy {
        com.newoether.agora.viewmodel.AskUserController().also {
            // The interaction bar only exists inside the chat screen, so a question asked from
            // anywhere else needs the notification to stay answerable.
            AskUserNotifier.start(appScope, appContext, it)
            // Answers to non-blocking questions leave through the send queue. The controller is
            // process-wide, so its answers get exactly one process-wide collector; one per chat
            // screen delivered each answer once per live screen.
            com.newoether.agora.viewmodel.DeferredAskUserAnswerDelivery(
                askUser = it,
                registry = conversationStateRegistry,
                scope = appScope,
                conversationModelId = { id -> conversationRepository.getConversation(id)?.modelId },
                fallbackModelId = { settingsRepository.selectedModel.value },
            ).start()
        }
    }

    /** One process-wide confirmation queue shared by Chat, Task, and Loop generation. */
    val shellConfirmationController: ShellConfirmationController by lazy {
        ShellConfirmationController(settingsRepository).also {
            // Observe from the moment the queue exists: a background automation run must be able
            // to offer its decision on the notification shade without any Activity having started.
            ShellConfirmationNotifier.start(appScope, appContext, it)
        }
    }

    // ── Generation singletons (process-scoped) ────────────────
    // Shared by both the foreground ChatViewModel and background task execution.
    // [localProvider] must be unique per process; LocalModelRuntime owns the one embedded model
    // lifecycle. [providerRegistry] holds the live provider map the
    // generation pipeline reads and runs the long-lived credential/model sync jobs.

    val localProvider: LocalProvider by lazy { LocalProvider(appContext, settingsRepository) }

    /** Account sign-ins backing account-based providers. */
    val chatGptAccount: com.newoether.agora.auth.ChatGptAccount by lazy {
        com.newoether.agora.auth.ChatGptAccount(appContext)
    }
    val deepSeekAccount: com.newoether.agora.auth.DeepSeekAccount by lazy {
        com.newoether.agora.auth.DeepSeekAccount(appContext)
    }

    val openCodeAccount: com.newoether.agora.auth.OpenCodeAccount by lazy {
        com.newoether.agora.auth.OpenCodeAccount(appContext)
    }

    fun oauthAccount(providerName: String): com.newoether.agora.auth.OAuthAccount? = when (providerName) {
        com.newoether.agora.util.Constants.PROVIDER_CHATGPT -> chatGptAccount
        com.newoether.agora.util.Constants.PROVIDER_DEEPSEEK_ACCOUNT -> deepSeekAccount
        com.newoether.agora.util.Constants.PROVIDER_OPENCODE_ACCOUNT -> openCodeAccount
        else -> null
    }

    /**
     * Runs a sign-in or sign-out on the app scope, so leaving the settings page while the browser
     * is open does not cancel the loopback wait, then syncs the Provider's model catalog.
     */
    fun launchAccountAction(providerName: String, signIn: Boolean) {
        val account = oauthAccount(providerName) ?: return
        accountJobs[providerName]?.cancel()
        accountJobs[providerName] = appScope.launch {
            try {
                if (signIn) account.signIn() else account.signOut()
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    providerRegistry.refreshAccountProvider(providerName)
                }
            }
        }
    }

    /** Abandons a pending browser sign-in; the account keeps its previous state. */
    fun cancelAccountAction(providerName: String) {
        accountJobs.remove(providerName)?.cancel()
    }

    private val accountJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    val providerRegistry: ProviderRegistry by lazy {
        ProviderRegistry(
            settingsRepository,
            conversationRepository,
            localProvider,
            appScope,
            off = settingsRepository.providersOff::value,
            accountProviders = mapOf(
                com.newoether.agora.util.Constants.PROVIDER_CHATGPT to
                    com.newoether.agora.api.openai.ChatGptProvider(chatGptAccount),
                com.newoether.agora.util.Constants.PROVIDER_DEEPSEEK_ACCOUNT to
                    com.newoether.agora.api.openai.DeepSeekAccountProvider(deepSeekAccount),
                com.newoether.agora.util.Constants.PROVIDER_OPENCODE_ACCOUNT to
                    com.newoether.agora.api.openai.OpenCodeAccountProvider(openCodeAccount),
            ),
        )
    }

    /** Serializes every foreground/background generation touching the same conversation. */
    val conversationExecutionCoordinator: ConversationExecutionCoordinator by lazy {
        ConversationExecutionCoordinator(
            parentConversationId = { id ->
                chatDao.observeParentConversationId(id).first()?.also {
                    settingsRepository.awaitInitialLoad()
                }
            },
            subagentMaxConcurrent = settingsRepository.subagentMaxConcurrent,
        )
    }

    /** Foreground generation slots survive Activity/ViewModel recreation within this process. */
    private val phoneLease by lazy { com.newoether.agora.phone.PhoneControlLease(
        recordRelease = { release -> com.newoether.agora.util.DebugLog.phoneRelease(
            release.reason, release.epoch, release.heldMs, release.mode) },
        now = android.os.SystemClock::elapsedRealtime,
    ) }
    /** Set while a chat controls other apps. */
    internal val phoneControlHeld get() = phoneLease.held
    internal val phoneUse by lazy {
        com.newoether.agora.phone.PhoneUseRuntime(appContext, settingsRepository, phoneLease,
            askUserController, conversationStateRegistry, conversationRepository, appScope,
            shellConfirmationController)
    }
    val conversationStateRegistry: ConversationStateRegistry by lazy {
        ConversationStateRegistry(
            onRunStateChanged = phoneLease::onRunStateChanged,
            onRunHandoffFinished = phoneLease::finishHandoff,
        ) { attachments ->
            appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                conversationRepository.deleteUnreferencedDraftAttachmentFiles(attachments)
            }
        }
    }

    val mcpRegistry: McpRegistry by lazy {
        McpRegistry(appContext, settingsRepository, appScope)
    }

    val mcpToolProvider: McpToolProvider by lazy {
        McpToolProvider(mcpRegistry)
    }

    /** Lets native import quiesce Task/Loop generation without serializing ordinary executions. */
    val automationExecutionGate: AutomationExecutionGate by lazy { AutomationExecutionGate() }

    // Chat, attachments and background tasks share one manager in both distributions.
    val sandboxManagerFactory: SandboxManagerFactory by lazy {
        ProotSandboxManagerFactory(appContext) { settingsRepository }
    }

    // ── Headless task execution (process-scoped) ──────────────
    // Drives a full generation with no ViewModel/UI, reusing the shared generation
    // singletons above. Background Task/Loop runners call its runOnce(...).

    val taskExecutionEngine: TaskExecutionEngine by lazy {
        TaskExecutionEngine(
            application = application,
            appContext = appContext,
            convRepo = conversationRepository,
            settings = settingsRepository,
            memoryManager = memoryManager,
            skillManager = skillManager,
            providerRegistry = providerRegistry,
            localProvider = localProvider,
            sandboxFactory = sandboxManagerFactory,
            appScope = appScope,
            executionCoordinator = conversationExecutionCoordinator,
            shellConfirmation = shellConfirmationController,
            automationExecutionGate = automationExecutionGate,
            mcpToolProvider = mcpToolProvider,
            askUser = askUserController,
            generationRegistry = conversationStateRegistry,
            pauseConversationLoop = { conversationId -> loopManager.pauseLoop(conversationId) },
            additionalTools = {
                listOfNotNull(
                    automationToolProvider,
                    longTaskTool,
                    subagentToolProvider,
                    phoneUse.provider,
                )
            },
            phoneReady = { phoneUse.readiness(it) },
        )
    }

    internal val subagentCompletionDelivery by lazy {
        com.newoether.agora.viewmodel.SubagentCompletionQueueDelivery(
            conversationRepository, conversationStateRegistry,
            fallbackModelId = { settingsRepository.selectedModel.value },
        )
    }

    val subagentManager: com.newoether.agora.automation.SubagentManager by lazy {
        com.newoether.agora.automation.SubagentManager(
            conversations = conversationRepository,
            settings = settingsRepository,
            transfers = conversationSettingsTransfers,
            engine = taskExecutionEngine,
            registry = conversationStateRegistry,
            coordinator = conversationExecutionCoordinator,
            gate = automationExecutionGate,
            scope = appScope,
            enqueueCompletions = { parentId ->
                // Evaluated only on a completion/open event, after AppContainer lazy creation.
                chatRuntime
                subagentCompletionDelivery.deliver(parentId)
            },
            enqueueMessage = { id, text, context -> chatRuntime.enqueueSubagentMessage(id, text, context) },
            stopLoop = { loopManager.stopLoop(it) },
            deleteIdleChild = { id, parentId -> chatRuntime.deleteIdleSubagent(id, parentId) },
        )
    }
    val subagentToolProvider by lazy { com.newoether.agora.tool.SubagentToolProvider(subagentManager) }

    internal val afterUpdate by lazy { com.newoether.agora.update.AfterUpdate.of(this) }
    val taskManager: TaskManager by lazy {
        TaskManager(
            cutOff = afterUpdate,
            openRuns = com.newoether.agora.automation.OpenRuns(appContext.getSharedPreferences("open_task_runs", 0)),
            taskRepository = taskRepository,
            conversationRepository = conversationRepository,
            engine = taskExecutionEngine,
            scope = appScope,
            cancelScheduledExecution = { taskId ->
                TaskWorker.cancel(appContext, taskId)
                automationScheduler.cancelTask(taskId)
            },
            cancelConversationLoop = { conversationId ->
                loopManager.stopLoop(conversationId)
            },
            refreshScheduling = { automationScheduler.refresh() },
            conversationExecutionCoordinator = conversationExecutionCoordinator,
            automationExecutionGate = automationExecutionGate,
            titleExecutionConversation = taskExecutionEngine::updateTaskExecutionTitle,
            server = noirTasks,
            modelOrder = taskModels::order,
            continuation = { reason -> appContext.getString(com.newoether.agora.R.string.task_continue_prompt, reason) },
        )
    }

    internal val longTasks: com.newoether.agora.automation.LongTasks by lazy {
        com.newoether.agora.automation.LongTasks(java.io.File(appContext.filesDir, "long-tasks.json")) { task, done ->
            com.newoether.agora.service.LongTaskNotifier.post(appContext, task, done)
        }.also { com.newoether.agora.automation.LongTasks.shared = it }
    }
    private val foldables by lazy { settingsManager.foldables.settings.stateIn(appScope, SharingStarted.Eagerly, com.newoether.agora.data.FoldSettings()) }
    private val longTaskTool by lazy {
        com.newoether.agora.tool.LongTaskToolProvider(longTasks, loopManager) { settingsManager.automationToolsEnabled.first() }
    }

    val loopManager: LoopManager by lazy {
        LoopManager(
            longTasks = longTasks,
            taskRepository = taskRepository,
            conversationRepository = conversationRepository,
            engine = taskExecutionEngine,
            cancelWork = { conversationId ->
                com.newoether.agora.service.LoopWorker.cancel(appContext, conversationId)
            },
            cancelAlarm = { conversationId -> automationScheduler.cancelLoop(conversationId) },
            executionCoordinator = conversationExecutionCoordinator,
            executionGate = automationExecutionGate,
        )
    }

    /** Scheduled contexts disable this provider; delegated contexts inherit the parent's switch. */
    val automationToolProvider: AutomationToolProvider by lazy {
        AutomationToolProvider(taskManager, loopManager, { settingsManager.systemPrompts.first() }) {
            settingsManager.automationToolsEnabled.first()
        }
    }

    val automationScheduler: AutomationScheduler by lazy {
        AutomationScheduler(appContext, taskRepository, settingsRepository, appScope)
    }

    // ── Auto Backup ───────────────────────────────────────────

    val autoBackupManager: AutoBackupManager by lazy {
        AutoBackupManager(appContext, settingsManager, memoryManager, skillManager) { noir }
    }

    internal val updatePreferences by lazy { com.newoether.agora.update.UpdatePreferences(appContext.dataStore, appScope) }
    internal val appUpdater by lazy {
        com.newoether.agora.update.AppUpdater(
            appContext, updatePreferences, appScope,
            backup = { autoBackupManager.backupBeforeUpdate(it) },
            busy = {
                com.newoether.agora.service.NoirForegroundService.isWorking || automationExecutionGate.busy ||
                    com.newoether.agora.service.ImportSession.get(appContext).running.value != null ||
                    com.newoether.agora.service.AppForegroundTracker.assistantConversation != null ||
                    com.newoether.agora.speech.VoiceCallService.isCallActive || com.newoether.agora.ears.EarsService.running || phoneControlHeld.value != null ||
                    com.newoether.agora.service.WorkInProgress.any || longTasks.holdsUpdates || groupWiring.answering
            },
            waiting = { longTasks.updateWaitsSince = System.currentTimeMillis() },
        )
    }

    private val groupWiring by lazy { com.newoether.agora.group.GroupWiring(this, appContext, appScope) }
    internal val groupAgent get() = groupWiring.agent
    internal val groups get() = groupWiring.chats
    internal val meetings by lazy { com.newoether.agora.meeting.meetingsOf(this, appContext, appScope) }
    internal val connectors by lazy { com.newoether.agora.connectors.Connectors(appContext, appScope) }
    internal val assistantPreferences by lazy { com.newoether.agora.assistant.AssistantPreferences(appContext.dataStore, appScope) }
    private val chatKinds: com.newoether.agora.assistant.ChatKindsService by lazy {
        com.newoether.agora.assistant.ChatKindsService(checkNotNull(conversationRepository.kinds), { assistantPreferences }, { noir }, { chatRuntime }, settingsManager.backupParts, com.newoether.agora.assistant.ChatReviews(settingsRepository, conversationRepository, appContext))
    }
    internal val helper by lazy { com.newoether.agora.helper.HelperService(this, appContext, appScope) }
    internal val ears by lazy { com.newoether.agora.ears.Ears(this, appContext, kotlinx.coroutines.MainScope()).also { com.newoether.agora.ears.EarsGate.ears = it } }
    /** Created when the assistant panel is first used. Main thread only. */
    internal val assistantChat: com.newoether.agora.assistant.AssistantChat by lazy {
        com.newoether.agora.assistant.ViewModelAssistantChat(
            appContext, this, kotlinx.coroutines.MainScope(),
        )
    }

    // Process-scoped chat runtime shared by every client (phone UI now, WebUI later).
    val chatRuntime: ChatRuntime by lazy {
        ChatRuntime(
            application = application,
            appContext = appContext,
            speechStore = settingsManager.speechRecognition,
            conversations = conversationRepository,
            settings = settingsRepository,
            memoryManager = memoryManager,
            skillManager = skillManager,
            sandboxFactory = sandboxManagerFactory,
            additionalToolProviders = run {
                // Capture the same process owners now; build the list and Ask User wrapper lazily.
                val phone = phoneUse.provider
                val automation = automationToolProvider
                val subagent = subagentToolProvider
                val mcp = mcpToolProvider
                val askUser = askUserController
                val question = com.newoether.agora.assistant.DeviceQuestion(
                    conversationRepository, askUser,
                    everyTime = { com.newoether.agora.assistant.AssistantOption.ASK in assistantPreferences.settings.value },
                ) { id, arguments ->
                    appContext.appLanguageResources(settingsRepository.appLanguage.value).getString(id, *arguments)
                }
                val contacts = com.newoether.agora.assistant.DeviceContacts(appContext)
                val deviceActions = com.newoether.agora.assistant.DeviceToolProvider(
                    appContext, com.newoether.agora.assistant.DeviceActions(appContext),
                    com.newoether.agora.assistant.DeviceMessages(
                        appContext, contacts,
                        phoneUse.sender,
                        question, com.newoether.agora.assistant.DeviceMail(connectors),
                        com.newoether.agora.assistant.DeviceReplies(
                            appContext, contacts, question, apps = { assistantPreferences.settings.value.replyApps }, signer = profile.signer,
                        ), profile.signer,
                    ),
                    enabled = { com.newoether.agora.assistant.AssistantOption.ACTIONS in assistantPreferences.settings.value }, ears = { ears }, keep = { com.newoether.agora.tool.ToolImageStore(appContext).persistBitmap(it, "look") },
                )
                return@run {
                    listOfNotNull(
                        phone,
                        automation,
                        longTaskTool,
                        com.newoether.agora.phone.SheveryModuleTool(appContext, shellConfirmationController::confirm),
                        subagent,
                        mcp,
                        com.newoether.agora.tool.AskUserToolProvider(askUser),
                        deviceActions, profile.tool(conversationRepository, askUser), com.newoether.agora.helper.HelperToolProvider(helper), com.newoether.agora.call.CallsToolProvider(appContext),
                        com.newoether.agora.connectors.ConnectorToolProvider(connectors, askUser, { id, arguments -> appContext.getString(id, *arguments) }, signer = profile.signer),
                    )
                }
            },
            phoneReady = { phoneUse.readiness(it) },
            onConversationOpened = subagentManager::conversationOpened,
            onConversationIdle = subagentManager::conversationIdle,
            onConfirmShellCommand = { server, summary, conversationId, detail, description ->
                shellConfirmationController.confirm(server, summary, conversationId, detail, description)
            },
            registry = conversationStateRegistry,
            providerRegistry = providerRegistry,
            localProvider = localProvider,
            executionCoordinator = conversationExecutionCoordinator,
            stopConversationLoop = { loopManager.stopLoop(it) },
            scope = appScope,
        ).also { runtime ->
            appScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.newoether.agora.viewmodel.FaceMarks.open(java.io.File(appContext.noBackupFilesDir, "face_marks.json")) }
            runtime.requestBuilder.profiles = profile.profiles
            runtime.requestBuilder.extraSystemPromptProviders += { com.newoether.agora.ui.fold.feelingsNote(foldables.value) }
            // Capture this completed runtime; do not re-enter the chatRuntime lazy initializer.
            com.newoether.agora.viewmodel.ForegroundAutomationBridgeController(
                isConversationOpen = runtime.clients::isConversationOpen,
                send = { conversationId, userText, modelId, requestKind ->
                    runtime.messageGeneration.sendMessageFromAutomationAwaitingCompletion(
                        conversationId,
                        userText,
                        modelId,
                        requestKind,
                    )
                },
                loadMessage = conversationRepository::getMessage,
                attach = taskExecutionEngine::attachForegroundSendBridge,
                detach = taskExecutionEngine::detachForegroundSendBridge,
            ).start()
        }
    }
    // WebUI remote control: settings, authentication and the embedded server.
    internal val webUi: WebUiController by lazy {
        val previewMedia = com.newoether.agora.ui.chat.message.ShellMarkdownMedia(
            context = appContext,
            devices = { settingsRepository.shellDevices.value },
            sandboxEnabled = { settingsRepository.sandboxEnabled.value },
            sandbox = { sandboxManagerFactory.create() },
            scope = appScope,
        )
        val loadWebUiMessage: suspend (String, String) -> com.newoether.agora.model.ChatMessage? =
            { conversationId, messageId ->
                val persisted = conversationRepository.getMessagesByIds(listOf(messageId))
                    .any { it.id == messageId && it.conversationId == conversationId }
                if (persisted) conversationStateRegistry.get(conversationId)?.generationSnapshot?.value
                    ?.streamingMessage?.takeIf { it.id == messageId }
                    ?: com.newoether.agora.viewmodel.ConversationMessagePayloadHydration(
                        conversations = conversationRepository,
                        appContext = appContext,
                    ).loadMessages(conversationId, listOf(messageId)).singleOrNull()
                else null
            }
        WebUiController(
            appContext = appContext,
            store = WebUiSettingsStore(appContext.dataStore),
            scope = appScope,
            // No-backup storage: the TLS key never leaves the device.
            certificates = com.newoether.agora.webui.WebUiCertificateStore(
                directory = java.io.File(appContext.noBackupFilesDir, "webui"),
                seal = com.newoether.agora.util.SecretCrypto::encrypt,
                unseal = com.newoether.agora.util.SecretCrypto::decrypt,
                addresses = WebUiController::interfaceAddresses,
            ),
            syncSession = { login, incoming, send -> webUiSync.serve(login, incoming, send) },
            upload = { login, id, seq, name, mime, type, size, input, uploadId ->
                webUiSync.upload(login, id, seq, name, mime, type, size, input, uploadId)
            },
            previewAttachment = { login, connection, seq, id, kind, index, consume ->
                webUiSync.previewAttachment(login, connection, seq, id, kind, index, consume)
            },
            toolImages = com.newoether.agora.webui.WebUiToolImages(
                directory = java.io.File(appContext.filesDir, "tool-media"),
                attachmentDirectory = appContext.filesDir,
                markdownImage = previewMedia::previewImage,
                loadMessage = loadWebUiMessage,
            ),
            markdownVideos = com.newoether.agora.webui.WebUiMarkdownVideos(
                context = appContext,
                devices = { settingsRepository.shellDevices.value },
                sandboxEnabled = { settingsRepository.sandboxEnabled.value },
                sandbox = { sandboxManagerFactory.create() },
                loadMessage = loadWebUiMessage,
            ),
            htmlPreviewImage = { previewMedia.previewImage(it) },
        )
    }
    // Built on the first browser connection, so app start never touches conversation data here.
    private val webUiSync: com.newoether.agora.webui.WebUiSync by lazy {
        com.newoether.agora.webui.WebUiSync(
            peerSync = { peerSync },
            conversations = conversationRepository,
            registry = conversationStateRegistry,
            executionCoordinator = conversationExecutionCoordinator,
            hydration = com.newoether.agora.viewmodel.ConversationMessagePayloadHydration(
                conversations = conversationRepository,
                appContext = appContext,
            ),
            customProviders = settingsRepository.customProviders,
            openChatSession = { scope ->
                com.newoether.agora.webui.WebUiChatSession(
                    peerDraft = com.newoether.agora.viewmodel.PeerNewChatScope(application as? com.newoether.agora.NoirApplication, scope),
                    generation = chatRuntime.messageGeneration,
                    generationStop = chatRuntime.generationStop,
                    clients = chatRuntime.clients,
                    conversations = conversationRepository,
                    registry = conversationStateRegistry,
                    executionCoordinator = conversationExecutionCoordinator,
                    settings = settingsRepository,
                    transfers = conversationSettingsTransfers,
                    attachmentProcessor = com.newoether.agora.viewmodel.AttachmentImportProcessor(application),
                    scope = scope,
                    uploadDirectory = appContext.filesDir,
                    compactFailureMessage = { com.newoether.agora.viewmodel.compactFailureMessage(appContext, it) },
                    onConversationOpened = chatRuntime.onConversationOpened,
                    attachmentPolicy = {
                        val enabled = settingsRepository.sandboxEnabled.value
                        com.newoether.agora.viewmodel.AttachmentPolicy(
                            settingsRepository.attachmentModes.value, enabled,
                            enabled && sandboxManagerFactory.create().let { !it.isInstallingRootfs.value && it.isAvailableSync() },
                        )
                    },
                    sandboxHomeDir = { sandboxManagerFactory.create().getSandboxHomeDir() },
                )
            },
            forkShare = chatRuntime.conversationForkShare,
            conversationLifecycle = chatRuntime.conversationLifecycle,
            generation = chatRuntime.messageGeneration,
            askUser = askUserController,
            shellConfirmation = shellConfirmationController,
            contextAccounting = com.newoether.agora.webui.WebUiContextAccounting(
                conversations = conversationRepository,
                appContext = appContext,
                requestBuilder = chatRuntime.requestBuilder,
                generationManager = { chatRuntime.generationManager },
                generationErrorFormatter = { raw ->
                    com.newoether.agora.viewmodel.normalizePersistedGenerationErrorText(appContext, raw)
                },
                compactThresholdPercent = settingsRepository.contextCompactThresholdPercent,
                compactEnabled = settingsRepository.contextCompactEnabled,
            ),
            search = { query ->
                // A stored semantic method may outlive its embedding model; only use it while a
                // model is actually active, otherwise the drawer falls back to keyword results.
                val semantic = settingsRepository.manualSearchMethod.value ==
                    com.newoether.agora.util.Constants.SEARCH_METHOD_RAG &&
                    chatRuntime.ragManager.activeEmbeddingModel.value != null
                if (semantic) {
                    com.newoether.agora.viewmodel.SemanticSearchService(
                        settings = settingsRepository,
                        activeEmbeddingConfig = { chatRuntime.ragManager.activeEmbeddingModel.value },
                        resolveEmbeddingApiKey = chatRuntime.ragManager::resolveEmbeddingApiKey,
                        search = chatRuntime.generationManager::semanticSearch,
                    ).search(query, 20)
                } else conversationRepository.searchMessages(query, 20).map { it to 0f }
            },
            display = kotlinx.coroutines.flow.combine(
                settingsRepository.appLanguage,
                settingsRepository.toolCallDisplayMode,
                settingsRepository.thinkingSegmentDisplayMode,
                settingsRepository.autoExpandActiveGroup,
                // combine takes at most five typed flows, so the two Markdown switches travel as a pair.
                kotlinx.coroutines.flow.combine(
                    settingsRepository.parseInlineDollarMath,
                    settingsRepository.autoWrapCodeBlocks,
                    ::Pair,
                ),
            ) { language, toolMode, thinkingMode, autoExpand, (inlineMath, autoWrap) ->
                com.newoether.agora.webui.WebDisplayContext(
                    resources = appContext.appLanguageResources(language),
                    toolCallDisplayMode = toolMode,
                    thinkingSegmentDisplayMode = thinkingMode,
                    autoExpandActiveGroup = autoExpand,
                    parseInlineDollarMath = inlineMath,
                    autoWrapCodeBlocks = autoWrap,
                )
            }.combine(
                kotlinx.coroutines.flow.combine(
                    settingsRepository.blurEffectsEnabled,
                    settingsRepository.reduceMotion,
                    ::Pair,
                ),
            ) { context, (blur, reduceMotion) ->
                context.copy(blurEffectsEnabled = blur, reduceMotion = reduceMotion)
            }.combine(
                kotlinx.coroutines.flow.combine(
                    settingsRepository.modelAliases,
                    settingsRepository.modelProviderNames,
                    ::Pair,
                ),
            ) { context, (aliases, providerNames) ->
                context.copy(modelAliases = aliases, modelProviderNames = providerNames)
            }.combine(
                settingsRepository.subagentCapsuleDisplayMode,
            ) { context, capsuleDisplayMode ->
                context.copy(subagentCapsuleDisplayMode = capsuleDisplayMode)
            }.combine(
                settingsRepository.stickToBottom,
            ) { context, stickToBottom ->
                context.copy(stickToBottom = stickToBottom)
            },
        )
    }
    // ── ViewModel Factory ─────────────────────────────────────

    fun chatViewModelFactory(): ChatViewModelFactory =
        ChatViewModelFactory(
            application, database, chatDao, settingsManager, memoryManager, skillManager, appContext, sandboxManagerFactory,
            autoBackupManager, conversationRepository, settingsRepository, conversationSettingsTransfers,
            ::startProcessServices, providerRegistry,
            taskManager, loopManager, conversationExecutionCoordinator,
            automationExecutionGate, conversationStateRegistry, shellConfirmationController,
            askUserController,
            mcpRegistry, chatRuntime,
        )
}
