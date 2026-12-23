package com.newoether.agora.viewmodel

import android.app.ActivityManager
import android.content.Context
import com.newoether.agora.api.local.modelChip
import com.newoether.agora.data.BackupLocalModel
import com.newoether.agora.data.LocalChatModelConfig
import com.newoether.agora.data.LocalModelOffer
import com.newoether.agora.data.ModelDownloadSource
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.PixelModelCatalog
import com.newoether.agora.data.RecommendedGguf
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.fits
import com.newoether.agora.data.modelChecksum
import com.newoether.agora.data.offerLocalModels
import com.newoether.agora.data.pixelGeneration
import com.newoether.agora.data.pixelModelCache
import com.newoether.agora.data.pixelModels
import com.newoether.agora.data.recommendedGgufs
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.speech.LocalTtsModelStore
import com.newoether.agora.ui.settings.DownloadedGguf
import com.newoether.agora.ui.settings.GgufDownload
import com.newoether.agora.ui.settings.GgufSpaceException
import com.newoether.agora.ui.settings.LocalChatModelImports
import com.newoether.agora.util.Constants
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal data class LocalModelProgress(
    val name: String,
    /** Which model this is, from 1. */
    val number: Int,
    val count: Int,
    val bytes: Long,
    val total: Long,
)

/** Brings back the local models of a backup: finds them in NOIR's lists, downloads them and restores their settings. */
internal class LocalModelRestore(
    private val context: Context,
    private val settings: SettingsManager,
    private val listening: LocalSpeechModelStore,
    private val speaking: LocalTtsModelStore,
    private val useForSearch: suspend (String) -> Unit,
    private val fetch: suspend (RecommendedGguf, Boolean, (Long) -> Unit) -> DownloadedGguf = { model, vision, progress ->
        fetchModel(context, model, vision, progress)
    },
) {
    suspend fun offers(saved: List<BackupLocalModel>): List<LocalModelOffer> {
        if (saved.isEmpty()) return emptyList()
        val chat = settings.localChatModels.first()
        val search = settings.embeddingModels.first()
        val listen = settings.speechRecognition.snapshot().configs
        val speak = settings.textToSpeech.snapshot().configs
        fun hasFile(path: String, id: String, offer: LocalModelOffer) = path.isNotBlank() && File(path).isFile &&
            (id == offer.saved.configId || modelChecksum(path).let { it.isNotEmpty() && (it == offer.model?.sha256 || it == offer.saved.sha256) })
        return offerLocalModels(saved, saved.map { it.use }.distinct().flatMap { listed(it, saved) }) { offer ->
            when (offer.saved.use) {
                ModelUse.CHAT -> chat.any { hasFile(it.localFilePath, it.id, offer) }
                ModelUse.SEARCH -> search.any { hasFile(it.localFilePath, it.id, offer) }
                ModelUse.LISTEN -> offer.listen?.let { model ->
                    listening.isInstalled(model) && listen.any { it.presetId == model.id }
                } == true
                ModelUse.SPEAK -> offer.speak?.let { model ->
                    speaking.isInstalled(model) && speak.any { it.presetId == model.id }
                } == true
            }
        }
    }

    /** Only asks Hugging Face for its list when the built-in one and the last one do not have a model. */
    private suspend fun listed(use: ModelUse, saved: List<BackupLocalModel>): List<RecommendedGguf> {
        val gguf = recommendedGgufs.filter { it.use == use }
        val chip = modelChip(context, use) ?: return gguf
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val catalog = PixelModelCatalog(GgufDownload.client, chip, memory.totalMem / 2, pixelModelCache(context, use), use)
        fun fitting(models: List<RecommendedGguf>) = models.filter { it.fits(pixelGeneration(chip)) }
        val known = gguf + fitting(pixelModels(chip, use)) + fitting(catalog.cached())
        val missing = saved.any { model ->
            model.use == use && model.sha256.isNotEmpty() && known.none { it.sha256 == model.sha256 || it.repo == model.repo }
        }
        if (!missing) return known
        val fresh = try {
            withTimeoutOrNull(LIST_TIMEOUT_MS) { catalog.refresh { false } }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return known + fitting(fresh.orEmpty())
    }

    /**
     * Downloads [offers] one by one. Each model is ready to use at once, so nothing is lost if the import stops later.
     * Calls [done] after each one. Returns those that could not be downloaded.
     */
    suspend fun download(
        offers: List<LocalModelOffer>,
        progress: (LocalModelProgress) -> Unit,
        done: (LocalModelOffer) -> Unit,
    ): List<LocalModelOffer> {
        val total = offers.sumOf { it.size }
        val failed = mutableListOf<LocalModelOffer>()
        var before = 0L
        offers.forEachIndexed { index, offer ->
            val report = { bytes: Long ->
                progress(LocalModelProgress(offer.saved.name, index + 1, offers.size, before + bytes.coerceIn(0, offer.size), total))
            }
            report(0)
            if (install(offer, report)) done(offer) else failed += offer
            before += offer.size
        }
        return failed
    }

    private suspend fun install(offer: LocalModelOffer, progress: (Long) -> Unit): Boolean {
        repeat(ATTEMPTS) { attempt ->
            try {
                when (offer.saved.use) {
                    ModelUse.CHAT -> addChat(offer, fetch(offer.model!!, offer.vision, progress))
                    ModelUse.SEARCH -> addSearch(offer, fetch(offer.model!!, false, progress))
                    ModelUse.LISTEN -> addListen(offer, progress)
                    ModelUse.SPEAK -> addSpeak(offer, progress)
                }
                return true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GgufSpaceException) {
                return false
            } catch (_: IOException) {
                // What was loaded stays, and the next attempt goes on from there.
                if (attempt < ATTEMPTS - 1) delay(RETRY_MS * (attempt + 1))
            }
        }
        return false
    }

    private suspend fun addChat(offer: LocalModelOffer, file: DownloadedGguf) {
        val saved = offer.saved.chat!!
        // A model without its file is of no use, so this one takes its place.
        val others = settings.localChatModels.first().filter { it.id != saved.id && File(it.localFilePath).isFile }
        val config = saved.copy(
            modelId = freeId(saved, others),
            localFilePath = file.path, mmprojPath = file.projectorPath,
            nCtx = offer.model!!.context?.let { minOf(it, saved.nCtx) } ?: saved.nCtx,
        )
        settings.saveLocalChatModels(others + config)
        if (offer.saved.enabled) {
            settings.saveEnabledModels(settings.enabledModels.first() + "${Constants.PROVIDER_LOCAL}:${config.modelId}")
        }
    }

    private fun freeId(saved: LocalChatModelConfig, others: List<LocalChatModelConfig>): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) saved.modelId else "${saved.modelId}-$it" }
            .first { id -> others.none { it.modelId == id } }

    private suspend fun addSearch(offer: LocalModelOffer, file: DownloadedGguf) {
        val saved = offer.saved.search!!
        settings.saveEmbeddingModels(settings.embeddingModels.first().filter { it.id != saved.id } + saved.copy(localFilePath = file.path))
    }

    private suspend fun addListen(offer: LocalModelOffer, progress: (Long) -> Unit) {
        val saved = offer.saved.listen!!
        val model = offer.model?.let(listening::remember) ?: offer.listen!!
        listening.install(model, ModelDownloadSource.DEFAULT, progress)
        settings.speechRecognition.upsert(saved.copy(presetId = model.id, downloadSource = ModelDownloadSource.DEFAULT.id))
    }

    private suspend fun addSpeak(offer: LocalModelOffer, progress: (Long) -> Unit) {
        val saved = offer.saved.speak!!
        val model = offer.model?.let(speaking::remember) ?: offer.speak!!
        speaking.install(model, ModelDownloadSource.DEFAULT, progress)
        settings.textToSpeech.upsert(saved.copy(presetId = model.id, downloadSource = ModelDownloadSource.DEFAULT.id))
    }

    /** Selects what was selected on the old phone. Comes last, because the settings of a backup do not name local models. */
    suspend fun select(offers: List<LocalModelOffer>) {
        offers.filter { it.saved.active }.forEach { offer ->
            val id = offer.saved.configId
            when (offer.saved.use) {
                ModelUse.CHAT -> Unit
                ModelUse.SEARCH -> if (settings.embeddingModels.first().any { it.id == id }) useForSearch(id)
                ModelUse.LISTEN -> if (settings.speechRecognition.snapshot().configs.any { it.id == id }) {
                    settings.speechRecognition.setActive(id)
                }
                ModelUse.SPEAK -> if (settings.textToSpeech.snapshot().configs.any { it.id == id }) {
                    settings.textToSpeech.setActive(id)
                }
            }
        }
    }

    private companion object {
        const val ATTEMPTS = 3
        const val RETRY_MS = 2_000L
        const val LIST_TIMEOUT_MS = 15_000L
    }
}

/** Uses the same folder as the model lists, so a stopped download can go on there. */
private suspend fun fetchModel(
    context: Context,
    model: RecommendedGguf,
    vision: Boolean,
    progress: (Long) -> Unit,
): DownloadedGguf {
    val download = GgufDownload(File(context.noBackupFilesDir, "gguf-downloads"), model)
    download.fetchSelection(vision, ModelDownloadSource.DEFAULT, progress)
    val imports = LocalChatModelImports()
    return download.claimSelection(context.filesDir, imports, vision) ?: throw IOException("Cannot save ${model.file}")
}
