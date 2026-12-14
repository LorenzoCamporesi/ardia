package com.ardia.android.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadableTabTintTest {
    @Test
    fun nearBlackWebsiteToneDoesNotMakeLightUiTextDisappear() {
        val surface = Color(0xFFF4EFF3)
        val title = Color(0xFF211F22)
        val detail = Color(0xFF4F4850)
        val tinted = readableTabTint(Color.Black, surface, title, detail)
        assertNotEquals(Color.Black, tinted)
        assertTrue(textContrast(title, tinted) >= 4.5f)
        assertTrue(textContrast(detail, tinted) >= 4.5f)
    }

    @Test
    fun nearWhiteWebsiteToneDoesNotWashOutDarkUiText() {
        val surface = Color(0xFF282429)
        val title = Color(0xFFF5EFF5)
        val detail = Color(0xFFCCC2CC)
        val tinted = readableTabTint(Color.White, surface, title, detail)
        assertNotEquals(Color.White, tinted)
        assertTrue(textContrast(title, tinted) >= 4.5f)
        assertTrue(textContrast(detail, tinted) >= 4.5f)
    }

    @Test
    fun fallsBackWhenDetailWouldLoseContrast() {
        val surface = Color.White
        val title = Color.Black
        val detail = Color(0xFF767676)
        assertTrue(textContrast(detail, surface) >= 4.5f)
        assertEquals(surface, readableTabTint(Color.Black, surface, title, detail))
    }
}
