package com.newoether.agora.data

import android.content.Context
import com.newoether.agora.speech.LocalSpeechModel
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.LocalTtsModel
import com.newoether.agora.speech.LocalTtsModels
import com.newoether.agora.speech.OWN_MODEL_ID
import com.newoether.agora.speech.toSpeechModel
import com.newoether.agora.speech.toTtsModel
import com.newoether.agora.util.Constants
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

private val JSON = Json { ignoreUnknownKeys = true }
private val CHECKSUM = Regex("_v1_([a-f0-9]{64})_")

/**
 * A model on the phone, as a backup remembers it. The model's file is not in the backup.
 *
 * [sha256] and [repo] only find the model in NOIR's own lists again. A backup never says where to download from.
 */
@Serializable
data class BackupLocalModel(
    val use: ModelUse,
    val name: String,
    /** Empty for a file that was picked from the phone. */
    val sha256: String = "",
    val repo: String = "",
    /** The one in use for search, speech recognition or reading aloud. */
    val active: Boolean = false,
    val enabled: Boolean = true,
    val vision: Boolean = false,
    val chat: LocalChatModelConfig? = null,
    val search: EmbeddingModelConfig? = null,
    val listen: SpeechRecognitionConfig? = null,
    val speak: TextToSpeechConfig? = null,
) {
    /** What the phone's settings call it. */
    val configId get() = chat?.id ?: search?.id ?: listen?.id ?: speak?.id.orEmpty()
    val preset get() = listen?.presetId ?: speak?.presetId.orEmpty()
}

/** Files downloaded in NOIR carry their checksum in their name. */
internal fun modelChecksum(path: String): String =
    CHECKSUM.find(path.substringAfterLast('/'))?.groupValues?.get(1).orEmpty()

internal fun pixelModelCache(context: Context, use: ModelUse) = File(
    context.noBackupFilesDir,
    if (use == ModelUse.CHAT) "pixel-models.json" else "pixel-models-${use.name.lowercase()}.json",
)

private fun knownModels(context: Context): List<RecommendedGguf> =
    recommendedGgufs + recommendedPixelModels + recommendedPixelTools + ModelUse.entries.flatMap { use ->
        PixelModelCatalog(OkHttpClient(), "", 0, pixelModelCache(context, use), use).cached()
    }

internal suspend fun localModelsForBackup(settings: SettingsManager, known: List<RecommendedGguf>): List<BackupLocalModel> {
    fun repo(sha256: String) = known.find { it.sha256 == sha256 }?.repo.orEmpty()
    val enabled = settings.enabledModels.first()
    val chat = settings.localChatModels.first().map { model ->
        val sha256 = modelChecksum(model.localFilePath)
        BackupLocalModel(
            ModelUse.CHAT, model.alias.ifBlank { model.modelId }, sha256, repo(sha256),
            enabled = "${Constants.PROVIDER_LOCAL}:${model.modelId}" in enabled,
            vision = model.mmprojPath.isNotBlank(), chat = model.copy(localFilePath = "", mmprojPath = ""),
        )
    }
    val activeSearch = settings.activeEmbeddingModelId.first()
    val search = settings.embeddingModels.first().filter { it.type == EmbeddingModelType.LOCAL }.map { model ->
        val sha256 = modelChecksum(model.localFilePath)
        BackupLocalModel(
            ModelUse.SEARCH, model.name, sha256, repo(sha256), active = model.id == activeSearch,
            search = model.copy(localFilePath = "", remoteApiKey = ""),
        )
    }
    val speech = settings.speechRecognition.snapshot()
    val listen = speech.configs.filter { it.type == SpeechEngineType.LOCAL }.map { config ->
        val model = LocalSpeechModels.byId(config.presetId)
        BackupLocalModel(
            ModelUse.LISTEN, config.name, model?.liteRt?.sha256.orEmpty(), model?.repo.orEmpty(),
            active = config.id == speech.active?.id, listen = config.copy(apiKey = ""),
        )
    }
    val voices = settings.textToSpeech.snapshot()
    val speak = voices.configs.filter { it.type == SpeechEngineType.LOCAL }.map { config ->
        val model = LocalTtsModels.byId(config.presetId)
        BackupLocalModel(
            ModelUse.SPEAK, config.name, model?.liteRt?.sha256.orEmpty(), model?.repo.orEmpty(),
            active = config.id == voices.active?.id, speak = config.copy(apiKey = ""),
        )
    }
    return chat + search + listen + speak
}

/** Adds the list of local models. Older versions and stock Agora ignore it. */
internal suspend fun writeLocalModels(zip: ZipArchiveOutputStream, context: Context, settings: SettingsManager) {
    val models = localModelsForBackup(settings, knownModels(context))
    if (models.isEmpty()) return
    zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.LOCAL_MODELS_ENTRY))
    zip.write(JSON.encodeToString(models).toByteArray())
    zip.closeArchiveEntry()
}

internal fun readLocalModels(archive: NativeBackupArchive): List<BackupLocalModel> =
    archive[NativeBackupFormat.LOCAL_MODELS_ENTRY]?.let { bytes ->
        runCatching { JSON.decodeFromString<List<BackupLocalModel>>(bytes.decodeToString()) }.getOrNull()
    }.orEmpty().filter { model ->
        when (model.use) {
            ModelUse.CHAT -> model.chat != null && model.chat.modelId.isNotBlank()
            ModelUse.SEARCH -> model.search?.type == EmbeddingModelType.LOCAL
            ModelUse.LISTEN -> model.listen?.type == SpeechEngineType.LOCAL
            ModelUse.SPEAK -> model.speak?.type == SpeechEngineType.LOCAL
        }
    }

/** What this phone can do about one model of a backup. */
internal data class LocalModelOffer(
    val saved: BackupLocalModel,
    val state: State,
    /** From NOIR's lists: the same file, or the one of the same model that fits this phone. */
    val model: RecommendedGguf? = null,
    val listen: LocalSpeechModel? = null,
    val speak: LocalTtsModel? = null,
) {
    enum class State {
        DOWNLOAD,
        ON_PHONE,
        /** Picked from the phone's files. Nobody but the user has it. */
        OWN_FILE,
        /** Not in the lists any more, or not made for this phone. */
        UNAVAILABLE,
    }

    val vision get() = saved.vision && model?.projector != null
    val size: Long
        get() = listen?.totalBytes ?: speak?.totalBytes
            ?: model?.let { it.size + if (vision) it.projector!!.size else 0L } ?: 0L
}

/** [listed] is what NOIR offers for this phone. [onPhone] tells whether a model needs no download. */
internal fun offerLocalModels(
    saved: List<BackupLocalModel>,
    listed: List<RecommendedGguf>,
    onPhone: (LocalModelOffer) -> Boolean,
): List<LocalModelOffer> = saved.map { model ->
    val fitting = listed.filter { it.use == model.use }
    val match = if (model.sha256.isEmpty()) null
        else fitting.find { it.sha256 == model.sha256 } ?: fitting.find { model.repo.isNotEmpty() && it.repo == model.repo }
    val found = LocalModelOffer(
        saved = model,
        state = LocalModelOffer.State.DOWNLOAD,
        model = match,
        listen = if (model.use == ModelUse.LISTEN) match?.toSpeechModel() ?: LocalSpeechModels.builtIn(model.preset) else null,
        speak = if (model.use == ModelUse.SPEAK) match?.toTtsModel() ?: LocalTtsModels.builtIn(model.preset) else null,
    )
    when {
        onPhone(found) -> found.copy(state = LocalModelOffer.State.ON_PHONE)
        found.size > 0 -> found
        model.sha256.isEmpty() && (model.use == ModelUse.CHAT || model.use == ModelUse.SEARCH || model.preset.startsWith(OWN_MODEL_ID)) ->
            found.copy(state = LocalModelOffer.State.OWN_FILE)
        else -> found.copy(state = LocalModelOffer.State.UNAVAILABLE)
    }
}
