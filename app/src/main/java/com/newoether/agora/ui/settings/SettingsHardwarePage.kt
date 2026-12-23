package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.LocalSpeed
import com.newoether.agora.api.PhoneHardware
import com.newoether.agora.api.ProcessorSupport
import com.newoether.agora.api.isPowerVr
import com.newoether.agora.api.wrongProcessors
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.api.local.liteRtOrder
import com.newoether.agora.api.local.liteRtProcessors
import com.newoether.agora.api.local.liteRtTestProcessors
import com.newoether.agora.api.local.measureLiteRtSpeed
import com.newoether.agora.api.local.npuReady
import com.newoether.agora.api.local.pixelTpuAvailable
import com.newoether.agora.api.local.reportLiteRtSpeeds
import com.newoether.agora.api.local.wantsQualcommLibrary
import com.newoether.agora.api.measureLocalSpeed
import com.newoether.agora.data.LocalChatModelConfig
import com.newoether.agora.data.isPixelTpuModelPath
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.viewmodel.ChatViewModel
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsHardwarePage(viewModel: ChatViewModel, onBack: () -> Unit) {
    var npuLibraryChanges by remember { mutableIntStateOf(0) }
    val hardware by produceState<PhoneHardware?>(null, npuLibraryChanges) {
        value = withContext(Dispatchers.IO) {
            HardwareAcceleration.processor()
            HardwareAcceleration.phone
        }
    }
    val state by HardwareAcceleration.state.collectAsState()
    val models by viewModel.settings.localChatModels.collectAsState()
    val threads by viewModel.settings.localInferenceThreads.collectAsState()
    val kvCacheType by viewModel.settings.localKvCacheType.collectAsState()
    // The smallest model gives an answer soonest, so it comes first.
    val testModels by produceState(emptyList<LocalChatModelConfig>(), models) {
        value = withContext(Dispatchers.IO) { models.sortedBy { File(it.localFilePath).length() } }
    }
    val context = LocalContext.current.applicationContext
    val showDocFab by viewModel.settings.showDocumentationFab.collectAsState()

    CollapsingSettingsScaffold(
        title = stringResource(R.string.hw_title),
        onBack = onBack,
        floatingActionButton = { if (showDocFab) DocumentationFab("local-model.md") },
    ) {
        hardware?.let { phone ->
            HardwareSettings(
                phone = phone,
                state = state,
                models = testModels,
                onChoose = HardwareAcceleration::choose,
                onMeasured = HardwareAcceleration::reportSpeeds,
                measure = { model, processor ->
                    withContext(Dispatchers.IO) {
                        measureLocalSpeed(model.localFilePath, threads, kvCacheType, processor)
                    }
                },
                onLiteRtMeasured = { model, results -> reportLiteRtSpeeds(model.localFilePath, results) },
                measureLiteRt = { model, processor ->
                    withContext(Dispatchers.IO) { measureLiteRtSpeed(context, model.localFilePath, processor) }
                },
                npuLibrary = { if (wantsQualcommLibrary()) SnapdragonNpu { npuLibraryChanges++ } },
            )
        }
        if (showDocFab) Spacer(Modifier.height(80.dp))
    }
}

@Composable
internal fun HardwareSettings(
    phone: PhoneHardware,
    state: HardwareAcceleration.State,
    models: List<LocalChatModelConfig>,
    onChoose: (LocalProcessor?) -> Unit,
    onMeasured: (List<LocalSpeed<LocalProcessor>>) -> Unit,
    measure: suspend (LocalChatModelConfig, LocalProcessor) -> LocalSpeed<LocalProcessor>,
    onLiteRtMeasured: (LocalChatModelConfig, List<LocalSpeed<LiteRtProcessor>>) -> Unit,
    measureLiteRt: suspend (LocalChatModelConfig, LiteRtProcessor) -> LocalSpeed<LiteRtProcessor>,
    npuLibrary: @Composable () -> Unit = {},
) {
    val (liteRtModels, ggufModels) = models.partition { it.localFilePath.isPixelTpuModelPath() }
    SettingsGroupColumn {
        SettingsGroup(
            title = stringResource(R.string.hw_phone),
            items = buildList {
                add { InfoItem(stringResource(R.string.hw_chip), phone.chip ?: stringResource(R.string.hw_unknown)) }
                add {
                    // The better of the two ways to use it.
                    InfoItem("GPU", (phone.gpuName ?: stringResource(R.string.hw_unknown)) + "\n" +
                        supportText(minOf(phone.openCl, phone.vulkan)))
                }
                if (phone.hexagonVersion != null) add {
                    InfoItem("NPU", "Hexagon v${phone.hexagonVersion}\n" + supportText(phone.npu))
                }
                if (phone.liteRtNpu != null) add {
                    InfoItem("NPU (.litertlm)", "${phone.liteRtNpu}\n" + stringResource(R.string.hw_tpu))
                }
                if (phone.pixelTpu) add { InfoItem("Pixel TPU", stringResource(R.string.hw_tpu)) }
            },
        )
        npuLibrary()
        SettingsGroup(
            title = stringResource(R.string.hw_run_on),
            items = buildList {
                val notice = state.crashed?.let { stringResource(R.string.hw_crashed, it.label) }
                    ?: state.wrong.firstOrNull()?.takeIf { state.processor == LocalProcessor.CPU }
                        ?.let { stringResource(R.string.hw_wrong, it.label) }
                    ?: state.refused?.let { stringResource(R.string.hw_refused, it.label) }
                if (notice != null) add {
                    SettingsItem(
                        headlineContent = { Text(notice) },
                        leadingContent = {
                            Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error)
                        },
                    )
                }
                (listOf(LocalProcessor.CPU, null) + (phone.processors - LocalProcessor.CPU)).forEach { processor ->
                    add {
                        SettingsItem(
                            modifier = Modifier.clickable { onChoose(processor) },
                            headlineContent = { Text(processor?.label ?: stringResource(R.string.hw_auto)) },
                            supportingContent = {
                                Text(when (processor) {
                                    null -> stringResource(R.string.hw_auto_desc)
                                    LocalProcessor.CPU -> stringResource(R.string.hw_cpu_desc)
                                    LocalProcessor.VULKAN -> stringResource(
                                        if (isPowerVr(phone.gpuName)) R.string.hw_powervr else R.string.hw_experimental,
                                    )
                                    else -> stringResource(R.string.hw_experimental)
                                })
                            },
                            leadingContent = {
                                RadioButton(
                                    if (processor == null) state.automatic
                                    else !state.automatic && state.processor == processor,
                                    onClick = null,
                                )
                            },
                            trailingContent = if (processor == null && state.automatic) {
                                { Text(state.processor.label, color = MaterialTheme.colorScheme.primary) }
                            } else {
                                null
                            },
                        )
                    }
                }
            },
        )
        SpeedTest(
            title = stringResource(R.string.hw_test),
            models = ggufModels,
            processors = phone.processors - state.unsafe,
            cpu = LocalProcessor.CPU,
            label = LocalProcessor::label,
            needed = state.automatic && !state.tested,
            onMeasured = { _, results -> onMeasured(results) },
            measure = measure,
        )
        if (liteRtModels.isNotEmpty()) SpeedTest(
            title = stringResource(R.string.hw_test) + " (.litertlm)",
            models = liteRtModels,
            processors = liteRtTestProcessors(phone.pixelTpu || phone.liteRtNpu != null, state.unsafe),
            cpu = LiteRtProcessor.CPU,
            label = { it.label(phone.pixelTpu) },
            exclusive = LiteRtProcessor.TPU,
            onMeasured = onLiteRtMeasured,
            measure = measureLiteRt,
        )
    }
}

/** A model built for the [exclusive] processor runs nowhere else, and any other model does not run there. */
@Composable
private fun <P> SpeedTest(
    title: String,
    models: List<LocalChatModelConfig>,
    processors: List<P>,
    cpu: P,
    label: (P) -> String,
    needed: Boolean = false,
    exclusive: P? = null,
    onMeasured: (LocalChatModelConfig, List<LocalSpeed<P>>) -> Unit,
    measure: suspend (LocalChatModelConfig, P) -> LocalSpeed<P>,
) {
    val scope = rememberCoroutineScope()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val model = models.find { it.id == chosen } ?: models.firstOrNull()
    var running by remember { mutableStateOf<P?>(null) }
    var results by remember(model?.id) { mutableStateOf(emptyList<LocalSpeed<P>>()) }
    suspend fun run(model: LocalChatModelConfig) {
        if (running != null) return
        results = emptyList()
        try {
            for (processor in processors) {
                running = processor
                val result = measure(model, processor)
                results += result
                if (processor == exclusive && result.tokensPerSecond != null) break
            }
            onMeasured(model, results)
        } finally {
            running = null
        }
    }
    // Automatic cannot decide without a test. Choosing something else stops it.
    LaunchedEffect(needed, model?.id) { if (needed && model != null) run(model) }
    SettingsGroup(
        title = title,
        items = buildList {
            if (model != null) add {
                TestModelPicker(models, model, enabled = running == null) { chosen = it.id }
            }
            add {
                SettingsItem(
                    modifier = Modifier.clickable(enabled = model != null && running == null) {
                        model?.let { scope.launch { run(it) } }
                    },
                    headlineContent = {
                        Text(running?.let { stringResource(R.string.hw_testing, label(it)) }
                            ?: stringResource(R.string.hw_test_start))
                    },
                    supportingContent = {
                        Text(model?.let { stringResource(R.string.hw_test_desc, it.alias) }
                            ?: stringResource(R.string.hw_test_no_model))
                    },
                    leadingContent = {
                        if (running != null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.Speed, null, tint = MaterialTheme.colorScheme.primary)
                    },
                )
            }
            val wrong = wrongProcessors(results, cpu)
            results.forEach { result ->
                add {
                    val isWrong = result.processor in wrong
                    val text = if (result.processor == exclusive && result.tokensPerSecond == null) {
                        stringResource(R.string.hw_test_not_tpu, label(result.processor))
                    } else resultText(result, isWrong)
                    InfoItem(label(result.processor), text, isWrong)
                }
            }
        },
    )
}

@Composable
private fun TestModelPicker(
    models: List<LocalChatModelConfig>,
    selected: LocalChatModelConfig,
    enabled: Boolean,
    onSelect: (LocalChatModelConfig) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsItem(
            modifier = Modifier.clickable(enabled = enabled) { expanded = true },
            headlineContent = { Text(stringResource(R.string.hw_test_model)) },
            supportingContent = { Text(selected.alias) },
            leadingContent = { Icon(Icons.Rounded.Memory, null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = { Icon(Icons.Rounded.ArrowDropDown, null) },
        )
        AgoraDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            models.forEach { model ->
                AgoraDropdownMenuItem(
                    text = { Text(model.alias) },
                    onClick = { expanded = false; onSelect(model) },
                    leadingIcon = {
                        if (model.id == selected.id) {
                            Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun resultText(result: LocalSpeed<*>, wrong: Boolean): String {
    val speed = result.tokensPerSecond ?: return stringResource(R.string.hw_test_failed)
    if (wrong) return stringResource(R.string.hw_test_wrong) + "\n" + result.reply.take(60)
    fun number(value: Double) = String.format(Locale.getDefault(), "%.1f", value)
    return stringResource(R.string.hw_test_result, number(speed), number(result.firstTokenSeconds)) +
        "\n" + result.reply.take(200)
}

@Composable
private fun supportText(support: ProcessorSupport): String = stringResource(when (support) {
    ProcessorSupport.READY -> R.string.hw_ready
    ProcessorSupport.UNTESTED -> R.string.hw_untested
    ProcessorSupport.NOT_IN_BUILD -> R.string.hw_not_in_build
    ProcessorSupport.UNSUPPORTED -> R.string.hw_unsupported
})

@Composable
private fun InfoItem(title: String, text: String, warning: Boolean = false) {
    SettingsItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(text) },
        leadingContent = {
            if (warning) Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error)
            else Icon(Icons.Rounded.DeveloperBoard, null, tint = MaterialTheme.colorScheme.primary)
        },
    )
}

/** Shows on a local model what it runs on. */
@Composable
internal fun ProcessorBadge(model: LocalChatModelConfig) {
    val context = LocalContext.current
    val state by HardwareAcceleration.state.collectAsState()
    val used by liteRtProcessors.collectAsState()
    val path = model.localFilePath
    val processor by produceState(state.processor, state, path) {
        value = withContext(Dispatchers.IO) { HardwareAcceleration.processor(path) }
    }
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            if (path.isPixelTpuModelPath()) {
                val order = liteRtOrder(npuReady(context, path), state)
                ((used[path] ?: HardwareAcceleration.rememberedLiteRt(path))?.takeIf { it in order } ?: order.first())
                    .label(pixelTpuAvailable())
            }
            else processor.label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
