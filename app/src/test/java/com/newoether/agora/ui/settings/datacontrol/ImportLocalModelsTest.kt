package com.newoether.agora.ui.settings.datacontrol

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.newoether.agora.data.BackupLocalModel
import com.newoether.agora.data.DataImporter
import com.newoether.agora.data.LocalModelOffer
import com.newoether.agora.data.LocalModelOffer.State
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.recommendedGgufs
import com.newoether.agora.viewmodel.LocalModelProgress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h1600dp-mdpi")
class ImportLocalModelsTest {
    @get:Rule val compose = createComposeRule()

    private fun offer(name: String, state: State, index: Int = 0) = LocalModelOffer(
        BackupLocalModel(ModelUse.CHAT, name), state, recommendedGgufs[index].takeIf { state == State.DOWNLOAD },
    )

    private val offers = listOf(
        offer("Small", State.DOWNLOAD), offer("Big", State.DOWNLOAD, 1),
        offer("Here", State.ON_PHONE), offer("Homemade", State.OWN_FILE), offer("Gone", State.UNAVAILABLE),
    )

    @Test fun `models are chosen already and can be left out`() {
        var imported: List<LocalModelOffer>? = null
        val manifest = DataImporter.ImportManifest(version = 6)
        compose.setContent {
            MaterialTheme {
                ImportPreviewDialog(manifest, DataImporter.ImportPreview(manifest), {}, offers) { _, models -> imported = models }
            }
        }
        compose.onNode(hasText("Small") and isToggleable()).assertIsOn()
        compose.onNode(hasText("Big") and isToggleable()).performScrollTo().assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText("Already on this phone: Here").assertExists()
        compose.onNodeWithText("Homemade", substring = true).assertExists()
        compose.onNodeWithText("Not available for this phone: Gone").assertExists()
        compose.onNodeWithText("Import").performClick()
        assertEquals(listOf("Small"), imported!!.map { it.saved.name })
    }

    @Test fun `mobile data and a full phone give a warning`() {
        compose.setContent { MaterialTheme { ImportLocalModels(offers, setOf(offers[0]), {}, metered = true, free = 1000) } }
        compose.onNodeWithText("mobile data", substring = true).assertExists()
        compose.onNodeWithText("Not enough storage", substring = true).assertExists()
    }

    @Test fun `a download can be skipped`() {
        var skipped = 0
        compose.setContent {
            MaterialTheme { NativeDataProgressDialog("Import", 0.5f, LocalModelProgress("Small", 1, 2, 50, 100)) { skipped++ } }
        }
        compose.onNodeWithText("Downloading Small (1 of 2)").assertExists()
        compose.onNodeWithText("Continue without models").performClick()
        assertEquals(1, skipped)
    }
}
