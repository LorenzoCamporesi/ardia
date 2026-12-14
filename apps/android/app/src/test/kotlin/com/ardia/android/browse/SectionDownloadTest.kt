package com.ardia.android.browse

import com.ardia.browser.DownloadCookies
import com.ardia.browser.DownloadRules
import com.ardia.browser.PageDownload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SectionDownloadTest {
    private val url = "https://example.test/download"
    private val defaultCookies = DownloadCookies { _, _ -> "login=default" }

    private fun download() = PageDownload(url, "file", null, -1, null, null, null, false)

    @Test
    fun namedDownloadUsesItsOwnCookiesOnEveryHop() {
        val requested = mutableListOf<String>()
        val download = download().copy(sectionCookies = {
            requested.add(it)
            if (it == url) "login=work" else null
        })
        val cookies = DownloadRules.cookiesFor(download, defaultCookies, null)
        assertEquals("login=work", cookies(url))
        val nextHop = "https://redirect.test/file"
        assertNull(cookies(nextHop))
        assertEquals(listOf(url, nextHop), requested)
    }

    @Test
    fun defaultDownloadsStillUseTheDefaultCookieStore() {
        assertEquals("login=default", DownloadRules.cookiesFor(download(), defaultCookies, null)(url))
    }
}
