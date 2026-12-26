package com.newoether.agora.viewmodel

import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.ServerPlan
import com.newoether.agora.data.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf

/** The notebook is off, so nothing looks for what was compacted. No server is treated differently. */
internal fun SettingsRepository.withNotebook(): SettingsRepository = also {
    every { it.settingsManager.notebook } returns mockk {
        every { settings } returns flowOf(NotebookSettings(on = false))
        coEvery { of(any()) } returns NotebookSettings(on = false)
    }
    every { it.settingsManager.servers } returns mockk { coEvery { plan(any(), any()) } returns ServerPlan() }
}
