package com.ardia.android.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedLinksTest {
    @Test
    fun deduplicatesQuickSaveAndKeepsManualEditsAndStableIdOnReload() {
        var serialized = ""
        val store = store { serialized = encodeSavedLinks(it) }
        val original = store.save("HTTPS://GitHub.com:443/orlo", "Project")!!
        val edited = store.save(original.url, "Manual title", listOf("Work", "work"), "My own note", original.id)!!
        assertEquals(edited, store.save("https://github.com/orlo", "New page title"))
        assertEquals(original.id, edited.id)
        assertEquals(listOf("Work"), edited.tags)
        assertEquals(listOf(edited), readSavedLinks(serialized))
    }

    @Test
    fun acceptsOrdinaryWebLinksAndRejectsBrowserInternalAndCredentialUrls() {
        assertEquals("https://example.test/", savedLinkUrl(" Example.test "))
        assertEquals("https://example.test/api?q=hello%20world#x", savedLinkUrl("https://example.test/api?q=hello%20world#x"))
        assertEquals("http://[::1]:8080/", savedLinkUrl("http://[::1]:8080"))
        listOf("", "word", "about:blank", "data:text/html,test", "javascript:alert(1)", "file:///test",
            "https://login:password@example.test/", "//example.test/", "http://example.test:99999/",
            "https://example.test/has a space").forEach { assertNull(it, savedLinkUrl(it)) }
    }

    @Test
    fun suggestsLocalMetadataButPreservesExplicitEmptyFields() {
        val store = store()
        val link = store.save("https://github.com/example/docs", "Setup manual")!!
        assertEquals(listOf("github.com", "code", "documentation"), link.tags)
        assertEquals("Setup manual · github.com", link.description)
        val edited = store.save(link.url, link.title, emptyList(), "", link.id)!!
        assertTrue(edited.tags.isEmpty())
        assertTrue(edited.description.isEmpty())
        assertFalse(savedLinkSuggestion("https://example.test/?token=hidden", "").tags.any { "hidden" in it })
    }

    @Test
    fun filtersByTagAndSearchAndCanDeleteWithoutResurrectingStaleDrafts() {
        val store = store()
        val first = store.save("https://example.test/manual", "Engine notes", listOf("Work"), "Setup")!!
        val second = store.save("https://example.test/recipes", "Soup", listOf("Personal"), "Weekend")!!
        assertEquals(listOf(first), filterSavedLinks(store.links.value, "engine setup", "work"))
        assertEquals(listOf(second), filterSavedLinks(store.links.value, "weekend", "Personal"))
        assertNull(store.save(second.url, "duplicate edit", id = first.id))
        store.remove(first.id)
        assertNull(store.save(first.url, "stale", id = first.id))
        assertEquals(listOf(second), store.links.value)
    }

    @Test
    fun malformedSavedStateAndInvalidEntriesAreSafelyIgnored() {
        assertTrue(readSavedLinks("malformed").isEmpty())
        val validOnly = readSavedLinks("""[
            {"id":"local","url":"https://example.test","title":"Keep"},
            {"id":"other","url":"https://example.test/"},
            {"id":"bad","url":"javascript:alert(1)"},
            {"url":"https://other.test"}
        ]""")
        assertEquals(1, validOnly.size)
        assertNotNull(validOnly.single().id)
        assertEquals("Keep", validOnly.single().title)
    }

    private fun store(save: (List<SavedLink>) -> Unit = {}): SavedLinksStore {
        var sequence = 0
        return SavedLinksStore(emptyList(), save) { "saved-${++sequence}" }
    }
}
