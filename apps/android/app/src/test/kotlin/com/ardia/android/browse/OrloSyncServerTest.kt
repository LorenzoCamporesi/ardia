package com.ardia.android.browse

import com.ardia.android.sync.OrloSyncServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrloSyncServerTest {
    @Test
    fun acceptsOnlyHttpsOriginsAndCanonicalizesThem() {
        assertEquals("https://sync.example.com", OrloSyncServer.normalize(" HTTPS://Sync.Example.COM:443/ "))
        assertEquals("https://sync.example.com:8443", OrloSyncServer.normalize("https://sync.example.com:8443"))
        assertEquals("https://[::1]:8443", OrloSyncServer.normalize("https://[::1]:8443/"))
        listOf(
            "http://sync.example.com", "https://", "https://sync.test:", "https://sync.test:0",
            "https://sync.test/api/v1", "https://sync.test/a/..", "https://sync.test?",
            "https://sync.test#", "https://@sync.test", "https://u:p@sync.test",
            "https://sync.test\\path", "https://sync.test%2Fevil.test",
        ).forEach { assertNull(it, OrloSyncServer.normalize(it)) }
    }

    @Test
    fun explicitOverrideAndExplicitEmptyTakePriorityOverBuildDefault() {
        val default = "https://sync.default.test/"
        assertEquals("https://sync.default.test", OrloSyncServer.effective(null, default))
        assertEquals("https://selfhost.test", OrloSyncServer.effective("https://selfhost.test", default))
        assertEquals("", OrloSyncServer.effective("", default))
        assertEquals("", OrloSyncServer.effective(null, "https://invalid.test/api/v1"))
    }
}
