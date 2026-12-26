package com.newoether.agora.data

import androidx.annotation.StringRes
import com.newoether.agora.R
import java.io.InputStream

/** Other assistants whose export is one JSON file. They only ever add to what is here. */
internal enum class ImportSource(
    val label: String,
    @param:StringRes val title: Int,
    @param:StringRes val subtitle: Int,
    @param:StringRes val invalid: Int,
    @param:StringRes val info: Int,
    @param:StringRes val done: Int,
    val parse: (InputStream) -> KaiChatImporter.KaiExport?,
) {
    KAI(
        "Kai", R.string.kai_import_title, R.string.kai_import_subtitle, R.string.kai_import_invalid, R.string.kai_import_info,
        R.string.kai_import_done, { KaiChatImporter().parse(it) },
    ),
    KATE(
        "Kate", R.string.kate_import_title, R.string.kate_import_subtitle, R.string.kate_import_invalid, R.string.kate_import_info,
        R.string.kate_import_done, { KateChatImporter().parse(it) },
    );

    val memoryFile get() = "${label.lowercase()}-memories.md"
}
