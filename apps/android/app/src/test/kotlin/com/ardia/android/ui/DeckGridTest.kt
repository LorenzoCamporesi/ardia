package com.ardia.android.ui

import com.ardia.android.browse.TabFolder
import com.ardia.mobile.Tab
import com.ardia.mobile.TabOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckGridTest {
    private val a = tab("a", "Alpha")
    private val b = tab("b", "Beta")
    private val c = tab("c", "Gamma")
    private val d = tab("d", "Delta")
    private val tabs = listOf(a, b, c, d)
    private val work = TabFolder("work", "Work", listOf("d", "missing", "b"))
    private val empty = TabFolder("empty", "Empty", emptyList())

    @Test
    fun onlyGroupCardRepresentsGroupedTabsAndFollowsFirstMember() {
        val items = deckGridItems(tabs, listOf(work, empty))
        assertEquals(listOf("a", "work", "c"), items.take(3).map(::id))
        assertEquals(setOf("d", "b"), (items[1] as DeckGridItem.Group).tabs.map { it.id }.toSet())
        assertEquals("empty", id(items.last()))
    }

    @Test
    fun filtersByGroupNameOrContentsAndNavigatesIntoFolder() {
        assertEquals(listOf("work"), deckGridItems(tabs, listOf(work, empty), query = "WORK").map(::id))
        assertEquals(listOf("work"), deckGridItems(tabs, listOf(work, empty), query = "Delta").map(::id))
        assertEquals(listOf("a"), deckGridItems(tabs, listOf(work, empty), query = "Alpha").map(::id))
        assertEquals(setOf("b", "d"), deckGridItems(tabs, listOf(work), folderId = "work").map(::id).toSet())
        assertTrue(deckGridItems(tabs, listOf(work), folderId = "work", query = "alpha").isEmpty())
        assertEquals(setOf("work", "empty"), deckGridItems(tabs, listOf(work, empty), groupsOnly = true).map(::id).toSet())
    }

    @Test
    fun privateTabNeverEntersAFolderPreview() {
        val privateTab = tab("private", "Private").copy(isPrivate = true)
        val mixed = TabFolder("mixed", "Mixed", listOf("private", "a"))
        val items = deckGridItems(listOf(privateTab, a), listOf(mixed))
        assertEquals(listOf("private", "mixed"), items.map(::id))
        assertEquals(listOf("a"), (items.last() as DeckGridItem.Group).tabs.map { it.id })
    }

    private fun id(item: DeckGridItem): String = when (item) {
        is DeckGridItem.Page -> item.tab.id
        is DeckGridItem.Group -> item.folder.id
    }

    private fun tab(id: String, title: String): Tab = Tab(
        id = id, url = "https://example.test/$id", title = title, createdMs = 0, lastActiveMs = 0,
        archivedAtMs = null, position = 0.0, spaceId = null, faviconUrl = null, themeColor = null,
        snapshotFile = null, origin = TabOrigin.TYPED, receivedKey = null, receivedFromDevice = null,
        pinnedKey = null, isPrivate = false,
    )
}
