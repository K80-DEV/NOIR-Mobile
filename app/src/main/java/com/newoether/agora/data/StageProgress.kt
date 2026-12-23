package com.newoether.agora.data

/** One progress for media that is copied and chats that are unpacked at the same time, by the size of both. */
internal class StageProgress(
    private val archive: NativeBackupArchive,
    unchanged: ImportedChats.Unchanged,
    private val report: (Float) -> Unit,
) {
    private val mediaBytes = size(archive.names().filter { it.startsWith("media/") && it !in unchanged.media })
    private val chatBytes = archive.names().filter { it.startsWith(NativeBackupFormat.CONVERSATION_ENTRY_PREFIX) }
        .let { names -> size(names - unchanged.chats.mapTo(mutableSetOf(), NativeBackupFormat::conversationEntry)) }
    private var mediaDone = 0f
    private var chatsDone = 0L

    private fun size(names: List<String>): Long = names.sumOf { archive.size(it).coerceAtLeast(0) }

    @Synchronized fun media(fraction: Float) {
        mediaDone = maxOf(mediaDone, fraction)
        update()
    }

    @Synchronized fun chat(entry: String) {
        chatsDone += archive.size(entry).coerceAtLeast(0)
        update()
    }

    private fun update() {
        val all = (mediaBytes + chatBytes).coerceAtLeast(1)
        report(((mediaDone * mediaBytes + chatsDone) / all).coerceAtMost(1f))
    }
}
