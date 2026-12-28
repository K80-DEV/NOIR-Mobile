package com.newoether.agora.ui.settings.datacontrol

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.cloud.CloudBackup
import com.newoether.agora.data.cloud.CloudProblem
import com.newoether.agora.data.cloud.CloudState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp")
class CloudBackupItemTest {
    @get:Rule val compose = createComposeRule()
    private val stored = CloudBackup.preferences(ApplicationProvider.getApplicationContext())
    private val planned = mutableListOf<Boolean>()
    private var left = 0

    private fun show(encrypted: Boolean): CloudBackup {
        val cloud = CloudBackup(stored, CoroutineScope(Dispatchers.Default), { null }, { error("not opened") }, { planned += it })
        compose.setContent { MaterialTheme { Surface { Column { CloudBackupItem(cloud, encrypted) { left++ } } } } }
        compose.onNodeWithText("Copy in Nextcloud").performClick()
        return cloud
    }

    @Test fun withoutEncryptionThereIsNothingToFillIn() {
        stored.edit().clear().commit()
        show(encrypted = false)
        compose.onNodeWithText("Only encrypted backups are sent", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Address of your Nextcloud").assertDoesNotExist()
    }

    @Test fun aBackupFromBeforeEncryptionIsNoReasonToAskForIt() {
        val state = CloudState(problem = CloudProblem.NOT_ENCRYPTED)
        assertEquals(null, state.whenEncrypted(true).problem)
        assertEquals(CloudProblem.NOT_ENCRYPTED, state.whenEncrypted(false).problem)
        assertEquals(CloudProblem.LOGIN, CloudState(problem = CloudProblem.LOGIN).whenEncrypted(true).problem)
    }

    @Test fun aConnectedOneCanBeChangedAndLeft() {
        stored.edit().clear().putString("address", "https://cloud.example.org/").putString("login", "noir")
            .putString("folder", "NOIR/Pixel 10 Pro 00ff").putLong("last_at", System.currentTimeMillis() - 7_200_000).commit()
        val cloud = show(encrypted = true)
        compose.onNodeWithText("NOIR/Pixel 10 Pro 00ff", substring = true).assertIsDisplayed()
        compose.onNodeWithText("14").performClick()
        compose.waitForIdle()
        assertEquals(14, cloud.state.value.keep)
        assertEquals("the same after a restart", 14, stored.getInt("keep", 0))
        assertFalse(planned.isEmpty())
        compose.onNodeWithText("Disconnect").performClick()
        assertEquals("asks first", 0, left)
        compose.onNodeWithText("The backups that are there stay", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Disconnect").performClick()
        compose.waitForIdle()
        assertEquals(1, left)
    }
}
