package com.ardia.android.ui

import com.ardia.android.browse.TabFolder
import com.ardia.mobile.Tab
import com.ardia.mobile.TabOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeckTabDragTest {
    private val regular = tab("one")
    private val other = tab("two")
    private val privateTab = tab("private").copy(isPrivate = true)
    private val group = TabFolder("team", "Team", listOf("two"))

    @Test
    fun acceptsAnotherVisibleRegularTab() {
        val pages = cards(DeckGridItem.Page(regular), DeckGridItem.Page(other))
        assertEquals(DeckTabDrop.OntoTab("one", "two"), resolveDeckTabDrop("one", "page:two", pages, emptyList()))
    }

    @Test
    fun acceptsAnExistingGroupCardAndRejectsRemovedOrAlreadyAssignedGroups() {
        val visible = cards(DeckGridItem.Page(regular), DeckGridItem.Group(group, listOf(other)))
        assertEquals(DeckTabDrop.IntoGroup("one", "team"), resolveDeckTabDrop("one", "group:team", visible, listOf(group)))
        assertNull(resolveDeckTabDrop("one", "group:team", visible, emptyList()))
        assertNull(resolveDeckTabDrop("one", "group:team", visible, listOf(group.copy(tabIds = listOf("one", "two")))))
    }

    @Test
    fun ignoresPrivateTabsSelfDropAndTargetsOutsideTheCurrentView() {
        val visible = cards(DeckGridItem.Page(regular), DeckGridItem.Page(privateTab))
        assertNull(resolveDeckTabDrop("one", null, visible, emptyList()))
        assertNull(resolveDeckTabDrop("one", "page:one", visible, emptyList()))
        assertNull(resolveDeckTabDrop("one", "page:two", visible, emptyList()))
        assertNull(resolveDeckTabDrop("one", "page:private", visible, emptyList()))
        assertNull(resolveDeckTabDrop("private", "page:one", visible, emptyList()))
        assertNull(resolveDeckTabDrop("two", "page:one", visible, emptyList()))
    }

    @Test
    fun rejectsDroppingTwoMembersOnEachOtherWithinTheirOwnGroup() {
        val visible = cards(DeckGridItem.Page(regular), DeckGridItem.Page(other))
        assertNull(resolveDeckTabDrop("one", "page:two", visible, listOf(group.copy(tabIds = listOf("one", "two")))))
    }

    @Test
    fun acceptsNamedSectionAndAllTabsWithoutTouchingTheFolder() {
        val pages = cards(DeckGridItem.Page(regular), DeckGridItem.Page(privateTab))
        val sections = mapOf(deckSectionKey(null) to null, deckSectionKey("work") to "work")
        val membership = listOf(group.copy(tabIds = listOf("one", "two")))
        assertEquals(DeckTabDrop.ToSection("one", "work"), resolveDeckTabDrop("one", deckSectionKey("work"), pages, membership, sections))
        assertEquals(DeckTabDrop.ToSection("one", null), resolveDeckTabDrop("one", deckSectionKey(null), pages, membership, sections, "work"))
        assertNull(resolveDeckTabDrop("one", deckSectionKey("work"), pages, membership, sections, "work"))
        assertNull(resolveDeckTabDrop("one", deckSectionKey(null), pages, membership, sections))
        assertNull(resolveDeckTabDrop("one", deckSectionKey("deleted"), pages, membership, sections))
        assertNull(resolveDeckTabDrop("private", deckSectionKey("work"), pages, membership, sections))
    }

    private fun cards(vararg items: DeckGridItem) = items.associateBy { it.key }

    private fun tab(id: String): Tab = Tab(
        id = id, url = "https://example.test/$id", title = id, createdMs = 0, lastActiveMs = 0,
        archivedAtMs = null, position = 0.0, spaceId = null, faviconUrl = null, themeColor = null,
        snapshotFile = null, origin = TabOrigin.TYPED, receivedKey = null, receivedFromDevice = null,
        pinnedKey = null, isPrivate = false,
    )
}
