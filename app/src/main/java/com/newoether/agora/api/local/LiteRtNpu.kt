package com.newoether.agora.api.local

import android.content.Context
import android.os.Build
import android.system.Os
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.data.ModelUse
import com.newoether.agora.util.DebugLog
import java.io.File
import java.io.IOException

/** How LiteRT reaches the NPU of a chip that is not a Google Tensor. */
internal enum class NpuMaker(
    /** The library in this app, under a name that LiteRT does not look for. */
    val library: String,
    /** The name that LiteRT looks for. */
    val dispatch: String,
    /** The maker's own library, if the phone does not bring it. See [QualcommLibrary]. */
    val runtime: String? = null,
) {
    MEDIATEK("libnoir_litert_mediatek.so", "libLiteRtDispatch_MediaTek.so"),
    QUALCOMM("libnoir_litert_qualcomm.so", "libLiteRtDispatch_Qualcomm.so", runtime = "libQnnHtp.so"),
}

/** From the lists in LiteRT 2.5.0: litert/vendors/mediatek and litert/vendors/qualcomm, supported_soc.csv. */
private val MEDIATEK_CHIPS = setOf("MT6895", "MT6897", "MT6899", "MT6983", "MT6985", "MT6989", "MT6991", "MT6993")
private val QUALCOMM_CHIPS = setOf(
    "SM8350", "SM7350", "SM7325", "SM7315", "SM8450", "SM8475", "SM7425", "SM7450", "SM7475",
    "SM6450", "SM7435", "SM7550", "SM7675", "SM8550", "SM8635", "SM8650", "SM8750", "SM8845", "SM8850",
)

/** "MT6991Z/CZA" becomes "MT6991". Null for chips that do not have such a number, such as Exynos and Tensor. */
internal fun chipNumber(chip: String?): String? =
    Regex("^(SM|MT)\\d{4}").find(chip.orEmpty().trim().uppercase())?.value

internal fun npuMaker(chip: String?): NpuMaker? = when (chipNumber(chip)) {
    in MEDIATEK_CHIPS -> NpuMaker.MEDIATEK
    in QUALCOMM_CHIPS -> NpuMaker.QUALCOMM
    else -> null
}

/** The maker of this phone's NPU, if everything it needs is there. [imported] is the folder of [QualcommLibrary]. */
internal fun usableNpuMaker(chip: String?, nativeLibraryDir: File, imported: File): NpuMaker? =
    npuMaker(chip)?.takeIf { maker ->
        File(nativeLibraryDir, maker.library).isFile &&
            (maker.runtime == null || QualcommLibrary.state(imported) != QualcommLibrary.State.NONE)
    }

/** True on phones where [QualcommLibrary] makes a difference. */
internal fun wantsQualcommLibrary(): Boolean = liteRtAvailable() && npuMaker(socModel()) == NpuMaker.QUALCOMM

internal fun socModel(): String? = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it != Build.UNKNOWN } else null

/** The NPU outside of Pixels, such as "MT6991", if NOIR can hand models to it. */
internal fun otherNpu(context: Context): String? {
    if (!liteRtAvailable() || pixelTpuAvailable()) return null
    val chip = socModel()
    val libraries = File(context.applicationInfo.nativeLibraryDir)
    return chipNumber(chip).takeIf { usableNpuMaker(chip, libraries, QualcommLibrary.folder(context)) != null }
}

/**
 * For which chip the model lists should offer files. Empty on phones that only get files for the GPU and CPU.
 * Null where no `.litertlm` model runs. The speech library reaches no other NPU than the Pixel's.
 */
internal fun modelChip(context: Context, use: ModelUse): String? = when {
    !liteRtAvailable() -> null
    pixelTpuAvailable() -> pixelChip()
    use == ModelUse.LISTEN || use == ModelUse.SPEAK -> ""
    else -> otherNpu(context).orEmpty()
}

/** True when this phone and build can run the model in [path] on a TPU or NPU, and it did not crash there before. */
internal fun npuReady(context: Context, path: String): Boolean =
    (tpuReady(context) || otherNpu(context) != null) && !HardwareAcceleration.npuCrashed(path)

/**
 * Where LiteRT finds the library for this phone's NPU. It loads the first one it sees, so the libraries for other
 * chips must not be in the same folder. Pixels use the app's own folder, which only has the one for Tensor.
 */
internal fun npuLibraryDir(context: Context): String {
    val libraries = File(context.applicationInfo.nativeLibraryDir)
    val imported = QualcommLibrary.folder(context)
    val maker = if (pixelTpuAvailable()) null else usableNpuMaker(socModel(), libraries, imported)
    if (maker == null) return libraries.path
    return try {
        linkNpuLibraries(maker, libraries, imported, File(context.noBackupFilesDir, "litert-npu")).path
    } catch (error: Exception) {
        DebugLog.e("LiteRtNpu", "Could not prepare the NPU library", error)
        throw IllegalStateException("Could not prepare the NPU library", error)
    }
}

/** Links only. The libraries stay where Android installed them or [QualcommLibrary] put them. */
@Synchronized
internal fun linkNpuLibraries(
    maker: NpuMaker,
    libraries: File,
    imported: File,
    folder: File,
    link: (String, String) -> Unit = Os::symlink,
): File {
    val wanted = buildMap {
        put(maker.dispatch, File(libraries, maker.library))
        if (maker.runtime != null) {
            imported.listFiles { file -> file.name.startsWith("libQnn") }.orEmpty().forEach { put(it.name, it) }
        }
    }
    folder.mkdirs()
    // An update of the app moves its libraries.
    folder.listFiles().orEmpty().forEach { old ->
        if (wanted[old.name]?.canonicalPath != old.canonicalPath && !old.delete()) throw IOException("Could not delete ${old.name}")
    }
    // A link to a library that is gone does not show up as an existing file, but deleting it works.
    wanted.forEach { (name, library) ->
        val target = File(folder, name)
        if (!target.exists()) {
            target.delete()
            link(library.path, target.path)
        }
    }
    return folder
}
