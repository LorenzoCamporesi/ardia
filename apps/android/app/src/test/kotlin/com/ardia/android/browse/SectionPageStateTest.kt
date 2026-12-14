package com.ardia.android.browse

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SectionPageStateTest {
    @Test
    fun restoresStateOnlyInTheOriginalEnvironment() {
        val bytes = byteArrayOf(42, 17)
        val work = SectionPageState.write("work", bytes)
        assertArrayEquals(bytes, SectionPageState.read("work", work))
        assertNull(SectionPageState.read("personal", work))
        assertNull(SectionPageState.read(null, work))
    }

    @Test
    fun defaultStateNeverEntersNamedEnvironments() {
        val bytes = byteArrayOf(12, 31)
        val saved = SectionPageState.write(null, bytes)
        assertArrayEquals(bytes, SectionPageState.read(null, saved))
        assertNull(SectionPageState.read("work", saved))
        assertNull(SectionPageState.read("work", bytes))
        assertNull(SectionPageState.read(null, byteArrayOf()))
    }
}
