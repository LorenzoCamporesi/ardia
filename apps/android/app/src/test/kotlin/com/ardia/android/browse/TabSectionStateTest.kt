package com.ardia.android.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabSectionStateTest {
    @Test
    fun allTabsRemainsAvailableWhileSectionsFilterOnlyTheirMembers() {
        val start = TabSectionState()
        assertTrue(start.includes("regular"))
        val work = start.create("work", " Work ").assign("regular", "work")
        assertEquals(TabSection("work", "Work"), work.selected)
        assertTrue(work.includes("regular"))
        assertFalse(work.includes("unassigned"))
        assertTrue(work.select(null).includes("unassigned"))
        assertTrue(work.select(null).includes("regular"))
        assertTrue(work.select("unknown").includes("unassigned"))
    }

    @Test
    fun movingAndRenamingASectionKeepsTabsOpenAndAssignmentsStable() {
        val work = TabSectionState().create("work", "Work").create("personal", "Personal")
            .assign("one", "work").assign("two", "work").assign("one", "personal")
            .rename("personal", "Family")
        assertEquals(TabSection("personal", "Family"), work.selected)
        assertTrue(work.includes("one"))
        assertFalse(work.includes("two"))
        assertTrue(work.select("work").includes("two"))
        val removed = work.remove("personal")
        assertNull(removed.selected)
        assertTrue(removed.includes("one"))
        assertEquals(mapOf("two" to "work"), removed.assignments)
    }

    @Test
    fun duplicateBlankAndUnknownTargetsDoNotReplaceExistingSections() {
        val work = TabSectionState().create("work", "Work").assign("one", "work")
        assertEquals(work, work.create("other", "work"))
        assertEquals(work, work.create("other", "   "))
        assertEquals(work, work.assign("one", "missing"))
        assertEquals(work, work.rename("missing", "Different"))
        assertFalse(work.assign("one", null).includes("one"))
    }

    @Test
    fun sectionLimitDoesNotChangeTheSelectedSectionOrLoseAssignments() {
        val filled = (1..TabSectionState.MAX_SECTIONS).fold(TabSectionState()) { state, n -> state.create("id-$n", "Section $n") }
            .assign("one", "id-1")
        assertEquals(filled, filled.create("overflow", "Overflow"))
        assertTrue(filled.select("id-1").includes("one"))
        assertTrue(filled.select(null).includes("unassigned"))
    }
}
