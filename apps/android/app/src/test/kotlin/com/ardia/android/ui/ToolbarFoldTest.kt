package com.ardia.android.ui

import com.ardia.android.browse.AddressBarPosition
import com.ardia.browser.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarFoldTest {
    @Test
    fun toolbarShrinksTowardTheScreenEdgeItIsAnchoredTo() {
        assertEquals(0f, toolbarFoldOriginY(AddressBarPosition.Top), 0.01f)
        assertEquals(1f, toolbarFoldOriginY(AddressBarPosition.Bottom), 0.01f)
    }

    @Test
    fun scrollingDownCollapsesAndTappingKeepsTheToolbarOpenUntilNextScroll() {
        assertTrue(shouldFoldToolbar(true, false, ScrollDirection.Down, false, 10, null))
        assertFalse(shouldFoldToolbar(true, false, ScrollDirection.Down, false, 10, 10))
        assertTrue(shouldFoldToolbar(true, false, ScrollDirection.Down, false, 11, 10))
        assertFalse(shouldFoldToolbar(true, false, ScrollDirection.Up, false, 12, 10))
    }

    @Test
    fun topOfPageFindModeOrDisabledSettingKeepsToolbarExpanded() {
        assertFalse(shouldFoldToolbar(true, false, ScrollDirection.Down, true, 10, null))
        assertFalse(shouldFoldToolbar(true, true, ScrollDirection.Down, false, 10, null))
        assertFalse(shouldFoldToolbar(false, false, ScrollDirection.Down, false, 10, null))
    }
}
