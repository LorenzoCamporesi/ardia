package com.ardia.android.ui

import com.ardia.android.browse.AddressBarPosition
import com.ardia.android.theme.SeededSchemes
import com.ardia.android.theme.ThemeChoice
import com.ardia.android.theme.isDark
import com.ardia.android.theme.usesWallpaper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckGeometryTest {
    @Test
    fun focusedCardIsCenteredAndLeavesAnEqualPeekOnBothSides() {
        val phone = DeckGeometry.of(width = 360f, height = 600f)
        assertEquals(360f, phone.sideInset * 2 + phone.cardWidth, 0.01f)
        assertTrue(phone.sideInset > 12f)
        assertTrue(phone.cardWidth > 200f)
        assertTrue(phone.cardHeight + 48f <= 600f)
    }

    @Test
    fun carouselFitsLandscapeAndShortMultitaskingWindows() {
        val landscape = DeckGeometry.of(width = 960f, height = 220f)
        assertEquals(400f, landscape.cardWidth, 0.01f)
        assertEquals(280f, landscape.sideInset, 0.01f)
        assertTrue(landscape.cardHeight + 48f <= 220f)
        assertEquals(0f, DeckGeometry.of(width = 250f, height = 60f).cardHeight, 0.01f)
    }

    @Test
    fun carouselStartsOnTheActiveTabOrTheLastTabInTheCurrentGroup() {
        assertEquals(1, deckStartPage(listOf("a", "active", "c"), "active"))
        assertEquals(2, deckStartPage(listOf("a", "b", "c"), "private"))
        assertEquals(0, deckStartPage(listOf("private"), "regular"))
        assertEquals(0, deckStartPage(emptyList(), null))
    }

    @Test
    fun unknownOrAbsentAddressBarPositionPreservesTheExistingBottomLayout() {
        assertEquals(AddressBarPosition.Bottom, AddressBarPosition.read(null))
        assertEquals(AddressBarPosition.Bottom, AddressBarPosition.read("unknown"))
        for (position in AddressBarPosition.entries) assertEquals(position, AddressBarPosition.read(position.value))
    }

    @Test
    fun seededSchemesCarryEveryPresetAndTheFallback() {
        val names = listOf("ardia", "plum", "blue", "purple", "pink", "red", "orange", "yellow", "green", "neutral")
        assertEquals(names, SeededSchemes.all.keys.toList())
        SeededSchemes.all.values.forEach { scheme ->
            assertTrue(scheme.light.size >= 30)
            assertEquals(scheme.light.keys, scheme.dark.keys)
            assertTrue(scheme.light.getValue("surface") != scheme.dark.getValue("surface"))
        }
    }

    @Test
    fun wallpaperColorsFollowThePhonesRule() {
        assertTrue(ThemeChoice(color = null, wallpaperColors = null, scheme = "matchMac").usesWallpaper())
        assertFalse(ThemeChoice(color = "blue", wallpaperColors = null, scheme = "system").usesWallpaper())
        assertTrue(ThemeChoice(color = "blue", wallpaperColors = true, scheme = "system").usesWallpaper())
        assertFalse(ThemeChoice(color = null, wallpaperColors = false, scheme = "system").usesWallpaper())
        assertTrue(ThemeChoice(null, null, "dark").isDark(system = false))
        assertFalse(ThemeChoice(null, null, "light").isDark(system = true))
        assertTrue(ThemeChoice(null, null, "matchMac").isDark(system = true))
    }
}
