package com.newoether.agora.ui.components

import androidx.compose.ui.unit.dp
import com.newoether.agora.ui.settings.settingsNavigationWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookFoldTest {
    @Test
    fun `both sides of the hinge hold a page`() {
        assertEquals(BookFold(426.dp, 426.dp), bookFold(426.dp, 426.dp, 852.dp, rtl = false))
        assertEquals(BookFold(400.dp, 430.dp), bookFold(400.dp, 430.dp, 850.dp, rtl = false))
        assertEquals("the first pane is on the right", BookFold(420.dp, 450.dp), bookFold(400.dp, 430.dp, 850.dp, rtl = true))
        assertNull("split screen", bookFold(120.dp, 120.dp, 700.dp, rtl = false))
        assertNull(bookFold(600.dp, 600.dp, 700.dp, rtl = false))
    }

    @Test
    fun `the list of settings leaves most of the width to the page`() {
        assertEquals(280.dp, settingsNavigationWidth(700.dp))
        assertEquals(340.dp, settingsNavigationWidth(850.dp))
        assertEquals(400.dp, settingsNavigationWidth(1280.dp))
    }
}
