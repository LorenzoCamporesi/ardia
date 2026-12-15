package com.ardia.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ardia.android.R
import com.ardia.android.browse.Browser
import com.ardia.android.orloText
import com.ardia.android.sync.OrloHistorySync
import com.ardia.android.sync.OrloPhoneLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun OrloBrowserDataPane(link: OrloPhoneLink, browser: Browser) {
    val scope = rememberCoroutineScope()
    val isPrivate by browser.incognito.collectAsState()
    var preferences by remember(link) { mutableStateOf<JSONObject?>(null) }
    var historyStatus by remember(link) { mutableStateOf<String?>(null) }
    var bookmarkStatus by remember(link) { mutableStateOf<String?>(null) }
    var busy by remember(link) { mutableStateOf(false) }
    var failed by remember(link) { mutableStateOf(false) }
    fun run(action: suspend () -> Unit) {
        if (busy || browser.incognito.value) return
        busy = true
        failed = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(link, isPrivate) {
        if (!isPrivate) run { preferences = link.browserDataSettings() }
    }

    val enabled = preferences
    val hasBookmarks = enabled?.optBoolean("bookmarks") == true
    val hasHistory = enabled?.optBoolean("history") == true
    SettingsGroup(footer = orloText(if (isPrivate) R.string.orlo_browser_data_default_only else R.string.orlo_browser_data_scope)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(orloText(R.string.orlo_browser_data_title))
            if (failed) Text(orloText(R.string.orlo_browser_data_failed))
            Row {
                Text(orloText(R.string.orlo_browser_data_history), modifier = Modifier.weight(1f))
                TextButton(enabled = !busy && !isPrivate && enabled != null, onClick = {
                    run { preferences = link.browserDataSettings(categoryPreference("history", !hasHistory)); historyStatus = null }
                }) { Text(orloText(if (hasHistory) R.string.orlo_browser_data_disable else R.string.orlo_browser_data_enable)) }
            }
            historyStatus?.let { Text(orloText(browserDataStatus(it))) }
            Row {
                Text(orloText(R.string.orlo_browser_data_bookmarks), modifier = Modifier.weight(1f))
                TextButton(enabled = !busy && !isPrivate && enabled != null, onClick = {
                    run { preferences = link.browserDataSettings(categoryPreference("bookmarks", !hasBookmarks)); bookmarkStatus = null }
                }) { Text(orloText(if (hasBookmarks) R.string.orlo_browser_data_disable else R.string.orlo_browser_data_enable)) }
            }
            bookmarkStatus?.let { Text(orloText(browserDataStatus(it))) }
            Button(enabled = !busy && !isPrivate && (hasHistory || hasBookmarks), onClick = {
                run {
                    if (hasHistory && !browser.incognito.value) {
                        historyStatus = OrloHistorySync(link, browser.store.history).refresh().optString("status")
                    }
                    if (hasBookmarks && !browser.incognito.value) {
                        bookmarkStatus = link.syncBookmarks(browser.store.bookmarks, false)
                    }
                }
            }) { Text(orloText(if (busy) R.string.orlo_links_sync_working else R.string.orlo_links_sync_now)) }
        }
    }
}

private fun categoryPreference(kind: String, enabled: Boolean): JSONObject =
    JSONObject().put("action", "set").put("kind", kind).put("enabled", enabled)

private fun browserDataStatus(status: String) = when (status) {
    "synced" -> R.string.orlo_browser_data_finished
    "more" -> R.string.orlo_links_sync_more
    "offline" -> R.string.orlo_links_sync_offline
    "account_changed" -> R.string.orlo_links_sync_account
    "local" -> R.string.orlo_browser_data_scope
    else -> R.string.orlo_browser_data_failed
}
