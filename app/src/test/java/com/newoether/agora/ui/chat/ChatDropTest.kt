package com.newoether.agora.ui.chat

import android.content.ClipData
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ChatDropTest {
    private val own = "dev.k80.noir.android"
    private fun clip(vararg addresses: String) = ClipData.newRawUri("", Uri.parse(addresses.first())).apply {
        addresses.drop(1).forEach { addItem(ClipData.Item(Uri.parse(it))) }
    }

    @Test
    fun `shared content is attached once`() {
        val photo = "content://media/external/images/1"
        assertEquals(Dropped(listOf(Uri.parse(photo)), null), droppedFrom(clip(photo, photo), own))
    }

    @Test
    fun `paths and content of NOIR itself are never taken`() {
        val bad = arrayOf(
            "file:///data/data/$own/databases/chats", "content://$own.fileprovider/files/key", "content://0@$own.fileprovider/files/key", "https://example.org/a",
        )
        assertEquals(Dropped(emptyList(), null), droppedFrom(clip(*bad), own))
    }

    @Test
    fun `text is taken when there is no file`() {
        assertEquals(Dropped(emptyList(), "hello"), droppedFrom(ClipData.newPlainText("", "hello"), own))
        assertEquals(Dropped(emptyList(), null), droppedFrom(ClipData.newPlainText("", " "), own))
        assertEquals(Dropped(emptyList(), null), droppedFrom(null, own))
    }
}
