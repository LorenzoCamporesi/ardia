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

class AndroidAppearanceTest {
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
