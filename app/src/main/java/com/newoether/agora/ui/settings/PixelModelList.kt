package com.newoether.agora.ui.settings

import android.app.ActivityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.api.local.modelChip
import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.PixelModelCatalog
import com.newoether.agora.data.RecommendedGguf
import com.newoether.agora.data.fits
import com.newoether.agora.data.isPixelChip
import com.newoether.agora.data.pixelGeneration
import com.newoether.agora.data.pixelModelCache
import com.newoether.agora.data.pixelModels
import com.newoether.agora.data.withListedModels
import com.newoether.agora.speech.formatSize
import com.newoether.agora.ui.icons.LocalModelIcon
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Composable
internal fun rememberPixelModelCatalog(chip: String?, use: ModelUse): PixelModelCatalog? {
    val context = LocalContext.current
    return remember(context, chip, use) {
        if (chip == null) return@remember null
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        PixelModelCatalog(GgufDownload.client, chip, memory.totalMem / 2, pixelModelCache(context, use), use)
    }
}

/** Shows the built-in and remembered models at once, then what is new. Empty where no `.litertlm` model runs. */
internal class PixelModelList(
    val chip: String?,
    private val catalog: PixelModelCatalog?,
    val use: ModelUse,
    /** Models that must stay in the list, such as unfinished downloads. */
    private val keep: (RecommendedGguf) -> Boolean,
) {
    enum class Status { LOADING, DONE, OFFLINE }

    private val own = chip?.let { pixelModels(it, use) }.orEmpty()
    var models by mutableStateOf(own)
        private set
    var status by mutableStateOf(if (catalog == null) Status.DONE else Status.LOADING)
        private set

    suspend fun load(busy: () -> Boolean) {
        if (catalog == null || status == Status.DONE) return
        status = Status.LOADING
        suspend fun show(listed: List<RecommendedGguf>) {
            // Rows that move would interrupt a running download.
            snapshotFlow(busy).first { !it }
            models = withListedModels(own, listed)
        }
        show(withContext(Dispatchers.IO) { catalog.cached() })
        status = try {
            show(catalog.refresh(keep))
            Status.DONE
        } catch (_: IOException) {
            Status.OFFLINE
        } catch (_: IllegalArgumentException) {
            Status.OFFLINE
        }
    }
}

/** The list for this phone, and on Pixels below it the models made for other Pixels. Both start closed. */
@Composable
internal fun PixelModelsGroup(
    list: PixelModelList,
    /** The model that is downloading in this list. A hidden row would stop it. */
    active: RecommendedGguf? = null,
    row: @Composable (RecommendedGguf) -> Unit,
) {
    if (list.models.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    var othersOpen by rememberSaveable { mutableStateOf(false) }
    val running by rememberUpdatedState(active)
    val generation = remember(list) { list.chip?.let(::pixelGeneration) }
    val pixel = remember(list) { list.chip?.let(::isPixelChip) == true }
    // Nothing is requested before the user opens the list.
    if (open) LaunchedEffect(list) { list.load { running != null } }
    SettingsGroup(
        title = if (pixel) "Pixel" else "LiteRT",
        items = buildList {
            add {
                PixelModelsHeader(
                    stringResource(if (pixel) R.string.gguf_pixel else R.string.gguf_phone),
                    when {
                        list.use == ModelUse.CHAT -> stringResource(R.string.gguf_pixel_desc)
                        generation == null && !pixel -> stringResource(R.string.gguf_phone_cpu)
                        else -> stringResource(R.string.gguf_pixel_tool_desc, if (pixel) "TPU" else "NPU")
                    },
                    open, enabled = active?.liteRt != true,
                ) { open = !open }
            }
            if (open) {
                val (fitting, others) = list.models.partition { it.fits(generation) }
                fitting.forEach { model -> add { key(model.sha256) { row(model) } } }
                if (others.isNotEmpty()) add {
                    PixelModelsHeader(
                        stringResource(R.string.gguf_pixel_other),
                        stringResource(R.string.gguf_pixel_other_desc, list.chip.orEmpty()),
                        othersOpen, enabled = active?.fits(generation) != false,
                    ) { othersOpen = !othersOpen }
                }
                if (othersOpen) others.forEach { model -> add { key(model.sha256) { row(model) } } }
                if (list.status != PixelModelList.Status.DONE) add { PixelListStatus(list.status) }
            }
        },
    )
}

/** The same list for speech, where a tap selects a model and the row below the model downloads it. */
@Composable
internal fun PixelSpeechModels(
    use: ModelUse,
    selected: RecommendedGguf?,
    source: ModelDownloadSource,
    keep: (RecommendedGguf) -> Boolean,
    onSelect: (RecommendedGguf) -> Unit,
    chip: String? = LocalContext.current.let { context -> remember(context, use) { modelChip(context, use) } },
    catalog: PixelModelCatalog? = rememberPixelModelCatalog(chip, use),
) {
    val list = remember(chip, catalog, use) { PixelModelList(chip, catalog, use, keep) }
    PixelModelsGroup(list) { model ->
        val chosen = model.sha256 == selected?.sha256
        SettingsItem(
            modifier = Modifier.clickable(role = Role.RadioButton) { onSelect(model) },
            headlineContent = { Text(model.title) },
            supportingContent = {
                Text("${model.quantization} · ${formatSize(model.size)} · ${model.license}")
                DownloadHostNote(source)
            },
            leadingContent = { Icon(LocalModelIcon, null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = if (chosen) {
                { Icon(Icons.Rounded.Check, stringResource(R.string.gguf_pixel_selected), tint = MaterialTheme.colorScheme.primary) }
            } else null,
        )
    }
}

@Composable
internal fun DownloadHostNote(source: ModelDownloadSource) {
    if (source != ModelDownloadSource.HUGGING_FACE) Text(stringResource(R.string.gguf_from, source.host))
}

@Composable
private fun PixelModelsHeader(title: String, description: String, expanded: Boolean, enabled: Boolean, onClick: () -> Unit) {
    SettingsItem(
        modifier = Modifier.clickable(
            enabled = enabled,
            onClickLabel = stringResource(if (expanded) R.string.collapse else R.string.expand),
            onClick = onClick,
        ),
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(Icons.Rounded.DeveloperBoard, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null) },
    )
}

@Composable
private fun PixelListStatus(status: PixelModelList.Status) {
    val loading = status == PixelModelList.Status.LOADING
    SettingsItem(
        headlineContent = {
            Text(stringResource(if (loading) R.string.gguf_pixel_loading else R.string.gguf_pixel_offline))
        },
        leadingContent = {
            if (loading) MotionAwareCircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            else Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    )
}
