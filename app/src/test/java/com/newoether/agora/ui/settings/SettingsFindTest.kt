package com.newoether.agora.ui.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
class SettingsFindTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val groups = baseSettingsGroups + aboutSettingsGroup
    private fun find(query: String) = findSettings(groups, query, context::getString)

    @Test fun aSettingLeadsToItsPageAndIsNamed() {
        val found = find("reduce motion").single()
        assertEquals("appearance", found.category.key)
        assertEquals(listOf("Reduce Motion"), found.settings)
        assertEquals("datacontrol", find("kai").single().category.key)
        assertEquals("datacontrol", find("alexandria").single().category.key)
        assertEquals("sync", find("sync automatically").single().category.key)
    }

    @Test fun titlesComeFirst() {
        val found = find("SEARCH")
        assertEquals(setOf("websearch", "search"), found.take(2).map { it.category.key }.toSet())
        assertTrue(found.first().settings.isEmpty())
    }

    @Test fun everyWordMustMatch() {
        assertTrue(find("theme zebra").isEmpty())
        assertTrue(find("   ").isEmpty())
    }

    @Test fun eachIndexedPageExists() {
        assertEquals(emptySet<String>(), settingsOnPage.keys - groups.flatMap { it.items }.map { it.key }.toSet())
    }

    @Test @Config(qualifiers = "es") fun accentsAreOptional() {
        assertEquals(find("aplicación").map { it.category.key }, find("aplicacion").map { it.category.key })
        assertTrue(find("aplicacion").isNotEmpty())
    }
}
