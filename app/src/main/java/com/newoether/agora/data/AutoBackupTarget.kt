package com.newoether.agora.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** One recognized backup artifact inside the configured destination. */
internal data class BackupEntry(
    val name: String,
    val lastModified: Long?,
    val uri: Uri,
    val file: File?,
)

/**
 * Destination of automatic backups.
 *
 * The user can pick a plain path or, through the system picker, a Storage Access Framework tree.
 * A SAF tree must be written through [DocumentsContract]; treating it as a path is what silently
 * pushed every backup to Download while erasing the chosen location (issue #211).
 */
internal interface AutoBackupTarget {
    /** Existing backup artifacts, newest first. Ordering uses the timestamped file name. */
    fun entries(): List<BackupEntry>

    /** Local copy of the newest complete backup for incremental reuse, or null when unavailable. */
    fun baseline(): File?

    /** Writes [name] through [write]; false when the provider refused to create the file. */
    suspend fun write(name: String, write: suspend (Uri) -> Unit): Boolean

    /** Releases whatever [baseline] materialized once the export is over. */
    fun releaseBaseline(baseline: File?)

    fun delete(entry: BackupEntry)
}

internal const val NOIR_BACKUP_PREFIX = "NOIR_backup_"
/** Made before an update. Kept by number, so the rules for the regular backups leave them alone. */
internal const val UPDATE_BACKUP_PREFIX = "NOIR_before_update_"
private const val LEGACY_BACKUP_PREFIX = "Agora_backup_"
internal const val BACKUP_SUFFIX = ".noir"
/** What backups were called up to 0.8.7.8. They are still found, kept and deleted by the same rules. */
private const val LEGACY_BACKUP_SUFFIX = ".agora"
private const val TEMPORARY = ".tmp"

private val backupTimestamp = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

private fun generatedName(
    name: String,
    prefixes: List<String> = listOf(NOIR_BACKUP_PREFIX, LEGACY_BACKUP_PREFIX),
    more: String = "",
): Boolean {
    val suffix = listOf(BACKUP_SUFFIX, LEGACY_BACKUP_SUFFIX).map { it + more }.firstOrNull(name::endsWith) ?: return false
    val prefix = prefixes.firstOrNull(name::startsWith) ?: return false
    if (name.length != prefix.length + 19 + suffix.length) return false
    val stamp = name.substring(prefix.length, name.length - suffix.length)
    return runCatching { LocalDateTime.parse(stamp, backupTimestamp).year > 0 }.getOrDefault(false)
}

internal fun isCompleteBackupName(name: String): Boolean =
    generatedName(name)

internal fun isTemporaryBackupName(name: String): Boolean =
    generatedName(name, more = TEMPORARY)

internal fun isUpdateBackupName(name: String, more: String = ""): Boolean =
    generatedName(name, listOf(UPDATE_BACKUP_PREFIX), more)

internal fun isBackupArtifactName(name: String): Boolean =
    isCompleteBackupName(name) || isTemporaryBackupName(name) ||
        isUpdateBackupName(name) || isUpdateBackupName(name, TEMPORARY)

/** What to delete so that the last [keep] backups made before updates stay. */
internal fun surplusUpdateBackups(entries: List<BackupEntry>, keep: Int): List<BackupEntry> =
    entries.filter { isUpdateBackupName(it.name) }.sortedByDescending { it.name }.drop(keep.coerceAtLeast(1)) +
        entries.filter { isUpdateBackupName(it.name, TEMPORARY) }

internal fun newestCompleteBackup(entries: List<BackupEntry>): BackupEntry? =
    entries.filter { isCompleteBackupName(it.name) }.maxByOrNull { it.name.substringAfter("_backup_") }

/** A destination addressed by a filesystem path. */
internal class FileBackupTarget(private val directory: File) : AutoBackupTarget {
    fun prepare(): Boolean = (directory.exists() && directory.canWrite()) || directory.mkdirs()

    override fun entries(): List<BackupEntry> =
        directory.listFiles { candidate ->
            isBackupArtifactName(candidate.name) && Files.isRegularFile(candidate.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
            .orEmpty()
            .map { file ->
                BackupEntry(file.name, file.lastModified().takeIf { it > 0 }, Uri.fromFile(file), file)
            }
            .sortedByDescending { it.name }

    override fun baseline(): File? = newestCompleteBackup(entries())?.file

    override suspend fun write(name: String, write: suspend (Uri) -> Unit): Boolean {
        val temporary = File(directory, "$name.tmp")
        try {
            write(Uri.fromFile(temporary))
            if (!temporary.renameTo(File(directory, name))) {
                temporary.delete()
                return false
            }
            return true
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    override fun releaseBaseline(baseline: File?) = Unit

    override fun delete(entry: BackupEntry) {
        entry.file?.delete()
    }
}

/** A destination addressed by a Storage Access Framework tree permission. */
internal class SafBackupTarget(
    private val context: Context,
    treeUri: Uri,
) : AutoBackupTarget {
    private val resolver get() = context.contentResolver
    private val treeDocument: Uri = DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri),
    )

    override fun entries(): List<BackupEntry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeDocument,
            DocumentsContract.getDocumentId(treeDocument),
        )
        val entries = mutableListOf<BackupEntry>()
        resolver.query(children, PROJECTION, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.stringOrNull(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    ?: continue
                if (!isBackupArtifactName(name)) continue
                val mime = cursor.stringOrNull(DocumentsContract.Document.COLUMN_MIME_TYPE)
                if (mime.isNullOrBlank() || mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val documentId = cursor.stringOrNull(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    ?: continue
                val lastModified = cursor.longOrNull(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                entries += BackupEntry(
                    name = name,
                    lastModified = lastModified?.takeIf { it > 0 },
                    uri = DocumentsContract.buildDocumentUriUsingTree(treeDocument, documentId),
                    file = null,
                )
            }
        }
        return entries.sortedByDescending { it.name }
    }

    /**
     * The incremental baseline needs random access to the previous archive, which the provider may
     * not offer, so the newest backup is copied into the cache for the duration of the export.
     */
    override fun baseline(): File? {
        val newest = newestCompleteBackup(entries()) ?: return null
        val cached = File(context.cacheDir, BASELINE_CACHE_NAME)
        cached.delete()
        return runCatching {
            resolver.openInputStream(newest.uri).use { input ->
                requireNotNull(input) { "Backup directory is not readable" }
                cached.outputStream().use { output -> input.copyTo(output) }
            }
            cached
        }.getOrElse {
            cached.delete()
            null
        }
    }

    override suspend fun write(name: String, write: suspend (Uri) -> Unit): Boolean {
        val created = DocumentsContract.createDocument(resolver, treeDocument, BACKUP_MIME_TYPE, name)
            ?: return false
        try {
            write(created)
            return true
        } catch (error: Throwable) {
            // A provider cannot rename, so the partial document is removed instead of replaced.
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw error
        }
    }

    override fun releaseBaseline(baseline: File?) {
        if (baseline?.name == BASELINE_CACHE_NAME) baseline.delete()
    }

    override fun delete(entry: BackupEntry) {
        runCatching { DocumentsContract.deleteDocument(resolver, entry.uri) }
    }

    private companion object {
        const val BASELINE_CACHE_NAME = "auto_backup_baseline.noir"
        const val BACKUP_MIME_TYPE = "application/octet-stream"
        val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
    }
}

private fun android.database.Cursor.stringOrNull(column: String): String? {
    val index = getColumnIndex(column).takeIf { it >= 0 } ?: return null
    return if (isNull(index)) null else getString(index)
}

private fun android.database.Cursor.longOrNull(column: String): Long? {
    val index = getColumnIndex(column).takeIf { it >= 0 } ?: return null
    return if (isNull(index)) null else getLong(index)
}
