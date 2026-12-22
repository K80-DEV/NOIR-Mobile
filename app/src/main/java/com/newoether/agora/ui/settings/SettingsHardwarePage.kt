package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeveloperBoard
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.LocalSpeed
import com.newoether.agora.api.PhoneHardware
import com.newoether.agora.api.ProcessorSupport
import com.newoether.agora.api.local.liteRtOrder
import com.newoether.agora.api.local.liteRtProcessors
import com.newoether.agora.api.local.pixelTpuAvailable
import com.newoether.agora.api.measureLocalSpeed
import com.newoether.agora.data.LocalChatModelConfig
import com.newoether.agora.data.isPixelTpuModelPath
import com.newoether.agora.viewmodel.ChatViewModel
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsHardwarePage(viewModel: ChatViewModel, onBack: () -> Unit) {
    val hardware by produceState<PhoneHardware?>(null) {
        value = withContext(Dispatchers.IO) {
            HardwareAcceleration.processor()
            HardwareAcceleration.phone
        }
    }
    val state by HardwareAcceleration.state.collectAsState()
    val models by viewModel.settings.localChatModels.collectAsState()
    val threads by viewModel.settings.localInferenceThreads.collectAsState()
    val kvCacheType by viewModel.settings.localKvCacheType.collectAsState()
    // The smallest model gives an answer soonest.
    val testModel by produceState<LocalChatModelConfig?>(null, models) {
        value = withContext(Dispatchers.IO) {
            models.filterNot { it.localFilePath.isPixelTpuModelPath() }
                .minByOrNull { File(it.localFilePath).length() }
        }
    }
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
                testModelName = testModel?.alias,
                onChoose = HardwareAcceleration::choose,
                onMeasured = HardwareAcceleration::reportSpeeds,
                measure = { processor ->
                    val path = testModel?.localFilePath.orEmpty()
                    withContext(Dispatchers.IO) { measureLocalSpeed(path, threads, kvCacheType, processor) }
                },
            )
        }
        if (showDocFab) Spacer(Modifier.height(80.dp))
    }
}

@Composable
internal fun HardwareSettings(
    phone: PhoneHardware,
    state: HardwareAcceleration.State,
    testModelName: String?,
    onChoose: (LocalProcessor?) -> Unit,
    onMeasured: (List<LocalSpeed>) -> Unit,
    measure: suspend (LocalProcessor) -> LocalSpeed,
) {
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
                if (phone.pixelTpu) add { InfoItem("Pixel TPU", stringResource(R.string.hw_tpu)) }
            },
        )
        SettingsGroup(
            title = stringResource(R.string.hw_run_on),
            items = buildList {
                val notice = state.crashed?.let { stringResource(R.string.hw_crashed, it.label) }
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
            processors = phone.processors - state.unsafe,
            modelName = testModelName,
            needed = state.automatic && !state.tested,
            onMeasured = onMeasured,
            measure = measure,
        )
    }
}

@Composable
private fun SpeedTest(
    processors: List<LocalProcessor>,
    modelName: String?,
    needed: Boolean,
    onMeasured: (List<LocalSpeed>) -> Unit,
    measure: suspend (LocalProcessor) -> LocalSpeed,
) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf<LocalProcessor?>(null) }
    var results by remember(modelName) { mutableStateOf(emptyList<LocalSpeed>()) }
    suspend fun run() {
        if (running != null) return
        results = emptyList()
        try {
            processors.forEach { running = it; results += measure(it) }
            onMeasured(results)
        } finally {
            running = null
        }
    }
    // Automatic cannot decide without a test. Choosing something else stops it.
    LaunchedEffect(needed, modelName) { if (needed && modelName != null) run() }
    SettingsGroup(
        title = stringResource(R.string.hw_test),
        items = buildList {
            add {
                SettingsItem(
                    modifier = Modifier.clickable(enabled = modelName != null && running == null) {
                        scope.launch { run() }
                    },
                    headlineContent = {
                        Text(running?.let { stringResource(R.string.hw_testing, it.label) }
                            ?: stringResource(R.string.hw_test_start))
                    },
                    supportingContent = {
                        Text(modelName?.let { stringResource(R.string.hw_test_desc, it) }
                            ?: stringResource(R.string.hw_test_no_model))
                    },
                    leadingContent = {
                        if (running != null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Rounded.Speed, null, tint = MaterialTheme.colorScheme.primary)
                    },
                )
            }
            results.forEach { result ->
                add { InfoItem(result.processor.label, resultText(result)) }
            }
        },
    )
}

@Composable
private fun resultText(result: LocalSpeed): String {
    val speed = result.tokensPerSecond ?: return stringResource(R.string.hw_test_failed)
    fun number(value: Double) = String.format(Locale.getDefault(), "%.1f", value)
    return stringResource(R.string.hw_test_result, number(speed), number(result.firstTokenSeconds)) +
        "\n" + result.reply.take(120)
}

@Composable
private fun supportText(support: ProcessorSupport): String = stringResource(when (support) {
    ProcessorSupport.READY -> R.string.hw_ready
    ProcessorSupport.UNTESTED -> R.string.hw_untested
    ProcessorSupport.NOT_IN_BUILD -> R.string.hw_not_in_build
    ProcessorSupport.UNSUPPORTED -> R.string.hw_unsupported
})

@Composable
private fun InfoItem(title: String, text: String) {
    SettingsItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(text) },
        leadingContent = {
            Icon(Icons.Rounded.DeveloperBoard, null, tint = MaterialTheme.colorScheme.primary)
        },
    )
}

/** Shows on a local model what it runs on. */
@Composable
internal fun ProcessorBadge(model: LocalChatModelConfig) {
    val state by HardwareAcceleration.state.collectAsState()
    val used by liteRtProcessors.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { HardwareAcceleration.processor() } }
    val path = model.localFilePath
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            if (path.isPixelTpuModelPath()) (used[path] ?: liteRtOrder(pixelTpuAvailable(), state).first()).name
            else state.processor.label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
