package com.newoether.agora.ui.chat

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import com.newoether.agora.R
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An unknown type counts as text, which is how files without a type have always been shown. */
internal fun isTextMimeType(mimeType: String?): Boolean {
    val type = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return true
    return type.isEmpty() || type.startsWith("text/") ||
        listOf("json", "xml", "javascript", "yaml", "x-sh").any(type::endsWith)
}

/**
 * Lets another app show a file such as a PDF. That app gets read access to a copy under the original
 * name, never to private storage. Returns the message to show if it did not work.
 */
@StringRes
internal suspend fun openAttachedFile(context: Context, uri: String, fileName: String?, mimeType: String?): Int? {
    val copy = try {
        withContext(Dispatchers.IO) {
            val source = File(uri.removePrefix("file://"))
            val folder = File(context.cacheDir, "shared/opened")
            folder.deleteRecursively()
            folder.mkdirs()
            val name = fileName?.substringAfterLast('/')?.substringAfterLast('\\')?.takeLast(100)
                ?.takeUnless { it.isBlank() || it == "." || it == ".." } ?: source.name
            source.copyTo(File(folder, name))
        }
    } catch (_: IOException) {
        return R.string.markdown_link_file_unavailable
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy),
            mimeType ?: "application/octet-stream",
        )
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return if (runCatching { context.startActivity(intent) }.isSuccess) null else R.string.markdown_link_no_handler
}
