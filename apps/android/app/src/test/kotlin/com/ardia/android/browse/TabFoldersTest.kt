package com.ardia.android.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabFoldersTest {
    @Test
    fun movesBetweenFoldersWithoutDuplicatingOrLosingMembership() {
        val state = fixture()
        val work = state.create(" Work ", "a")
        val trips = state.create("Trips", "b")
        state.move("a", "missing")
        assertEquals(listOf("a"), state.folders.value.first().tabIds)
        state.move("a", trips)
        assertEquals(listOf(TabFolder(work!!, "Work", emptyList()), TabFolder(trips!!, "Trips", listOf("b", "a"))), state.folders.value)
        state.move("a", trips)
        assertEquals(listOf("b", "a"), state.folders.value.last().tabIds)
        state.move("a", null)
        assertEquals(listOf("b"), state.folders.value.last().tabIds)
    }

    @Test
    fun forbidsIncognitoOrUnknownIdsAndRejectsBlankNames() {
        val state = fixture()
        assertNull(state.create("Private", "private"))
        assertNull(state.create("Unknown", "archived"))
        assertNull(state.create("   "))
        val folder = state.create("Work")
        state.move("private", folder)
        state.move("archived", folder)
        state.rename(folder!!, " ")
        assertEquals(listOf(TabFolder(folder, "Work", emptyList())), state.folders.value)
    }

    @Test
    fun persistsNamesAndStableIdsAndKeepsNamedFoldersAfterClosingTabs() {
        var serialized = ""
        val state = fixture { serialized = encodeTabFolders(it) }
        val a = state.create("Inbox", "a")!!
        state.move("b", a)
        state.rename(a, "Lavoro 📁")
        assertEquals(state.folders.value, readTabFolders(serialized))
        state.removeClosedTabs(listOf("a", "b"))
        assertEquals(listOf(TabFolder(a, "Lavoro 📁", emptyList())), readTabFolders(serialized))
        state.unfolder(a)
        assertTrue(readTabFolders(serialized).isEmpty())
    }

    @Test
    fun corruptedSettingsDoNotBreakTheTabSwitcher() {
        assertTrue(readTabFolders("invalid json").isEmpty())
        val folders = readTabFolders("""[
            {"id":"a","name":"First","tabs":["tab", "tab", 2]},
            {"id":"a","name":"Duplicated folder","tabs":["tab-2"]},
            {"id":"b","name":"Second","tabs":["tab","tab-2",null]},
            {"id":"","name":"No id"}
        ]""")
        assertEquals(listOf(TabFolder("a", "First", listOf("tab")), TabFolder("b", "Second", listOf("tab-2"))), folders)
    }

    @Test
    fun draggingOneTabOntoAnotherCreatesOnePersistedFolder() {
        val writes = mutableListOf<List<TabFolder>>()
        val state = fixture { writes.add(it) }
        val id = state.combine("b", "a")
        assertEquals("group-1", id)
        assertEquals(listOf(TabFolder("group-1", "New group", listOf("a", "b"))), state.folders.value)
        assertEquals(listOf(state.folders.value), writes)
    }

    @Test
    fun droppingOntoExistingMemberMovesOneTabWithoutCreatingDuplicates() {
        val writes = mutableListOf<List<TabFolder>>()
        val state = fixture { writes.add(it) }
        val id = state.create("Work", "a")
        assertEquals(id, state.combine("b", "a"))
        assertEquals(id, state.combine("b", "a"))
        assertEquals(listOf("a", "b"), state.folders.value.single().tabIds)
        assertEquals(2, writes.size)
    }

    @Test
    fun invalidDropDoesNotWriteOrReassignAnyTab() {
        val writes = mutableListOf<List<TabFolder>>()
        val state = fixture { writes.add(it) }
        assertNull(state.combine("a", "a"))
        assertNull(state.combine("private", "a"))
        assertNull(state.combine("a", "missing"))
        assertTrue(writes.isEmpty())
    }

    private fun fixture(save: (List<TabFolder>) -> Unit = {}): TabFolders {
        var id = 0
        return TabFolders(emptyList(), { it == "a" || it == "b" }, save) { "group-${++id}" }
    }
}
