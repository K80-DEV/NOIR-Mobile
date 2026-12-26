package com.newoether.agora.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FoldSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `only differences are kept`() {
        val changed = FoldSettings().with(FoldFeature.PANEL, false).with(FoldFeature.PHONE, true)
        assertEquals(mapOf("panel" to false, "phone" to true), changed.switches)
        assertEquals(FoldSettings(), changed.with(FoldFeature.PANEL, true).with(FoldFeature.PHONE, false))
    }

    @Test
    fun `settings survive and broken ones do not hurt`() = runTest {
        val data = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(folder.root, "a.preferences_pb") }
        val store = FoldSettingsStore(data)
        assertEquals(FoldSettings(), store.settings.first())
        assertEquals(20, store.settings.first().bend)
        store.change { it.with(FoldFeature.FLASH, false).copy(share = 9f, bend = 0, faceKey = FaceKind.CAT.key) }
        store.settings.first().let {
            assertFalse(it.on(FoldFeature.FLASH))
            assertTrue(it.on(FoldFeature.PANEL))
            assertEquals(0.7f, it.share)
            assertEquals(10, it.bend)
            assertEquals(FaceKind.CAT, it.face)
        }
        store.change { it.copy(faceKey = "from the future") }
        assertEquals(FaceKind.EYES, store.settings.first().face)
        data.edit { it[FOLD_SETTINGS] = "{nonsense" }
        assertEquals(FoldSettings(), store.settings.first())
    }
}
