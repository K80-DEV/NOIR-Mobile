package com.newoether.agora.data

import com.newoether.agora.data.LocalModelOffer.State
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.speechId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelsBackupTest {
    private val gguf = recommendedGgufs.first { it.projector != null }
    private val pixel = recommendedPixelModels.first { it.tensor == "G5" }

    private fun chat(sha256: String, repo: String = "", vision: Boolean = false) = BackupLocalModel(
        ModelUse.CHAT, "Mine", sha256, repo, vision = vision, chat = LocalChatModelConfig(modelId = "mine", alias = "Mine"),
    )

    private fun offer(model: BackupLocalModel, listed: List<RecommendedGguf>, onPhone: Boolean = false) =
        offerLocalModels(listOf(model), listed) { onPhone }.single()

    @Test fun `the checksum is in the name of a downloaded file only`() {
        assertEquals(gguf.sha256, modelChecksum("/data/files/${gguf.prefix}1234.gguf"))
        val search = recommendedPixelTools.first { it.use == ModelUse.SEARCH }
        assertEquals(search.sha256, modelChecksum("/data/files/${search.prefix}1234.litertlm"))
        assertEquals("", modelChecksum("/data/files/chat_model_1234.gguf"))
        assertEquals("", modelChecksum(""))
    }

    @Test fun `the same file is offered, with its image part if it had one`() {
        val plain = offer(chat(gguf.sha256), recommendedGgufs)
        assertEquals(State.DOWNLOAD, plain.state)
        assertEquals(gguf, plain.model)
        assertEquals(gguf.size, plain.size)
        assertEquals(gguf.size + gguf.projector!!.size, offer(chat(gguf.sha256, vision = true), recommendedGgufs).size)
        assertEquals(State.ON_PHONE, offer(chat(gguf.sha256), recommendedGgufs, onPhone = true).state)
    }

    @Test fun `a file for another chip becomes the one for this phone`() {
        val saved = chat(pixel.sha256, pixel.repo)
        val here = pixelModels("Tensor G4").filter { it.fits("G4") }
        assertEquals(pixel.repo, offer(saved, here).model!!.repo)
        assertTrue(offer(saved, here).model!!.fits("G4"))
        val moto = pixelModels("")
        assertEquals(null, offer(saved, moto).model?.tensor)
        assertEquals(State.UNAVAILABLE, offer(saved, recommendedGgufs).state)
    }

    @Test fun `own files and unknown models are not offered`() {
        assertEquals(State.OWN_FILE, offer(chat(""), recommendedGgufs).state)
        assertEquals(State.UNAVAILABLE, offer(chat("0".repeat(64), "evil/model"), recommendedGgufs).state)
        // No checksum, but a name of a list: still not the same model.
        assertEquals(State.OWN_FILE, offer(chat("", gguf.repo), recommendedGgufs).state)
    }

    @Test fun `speech models are found by their name or their file`() {
        fun listen(preset: String, sha256: String = "", repo: String = "") = BackupLocalModel(
            ModelUse.LISTEN, "Ears", sha256, repo,
            listen = SpeechRecognitionConfig(name = "Ears", type = SpeechEngineType.LOCAL, presetId = preset),
        )
        val builtIn = LocalSpeechModels.all.first()
        assertEquals(builtIn.totalBytes, offer(listen(builtIn.id), emptyList()).size)
        val old = recommendedPixelTools.first { it.use == ModelUse.LISTEN && it.tensor == "G5" }
        val general = recommendedPixelTools.first { it.use == ModelUse.LISTEN && it.tensor == null }
        assertEquals(general.speechId(), offer(listen(old.speechId(), old.sha256, old.repo), pixelModels("", ModelUse.LISTEN)).listen!!.id)
        assertEquals(State.UNAVAILABLE, offer(listen("gone"), emptyList()).state)
    }
}
