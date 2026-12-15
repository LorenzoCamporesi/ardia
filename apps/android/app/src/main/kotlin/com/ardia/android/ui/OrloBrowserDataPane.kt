package com.ardia.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ardia.android.R
import com.ardia.android.browse.Browser
import com.ardia.android.orloText
import com.ardia.android.sync.OrloPhoneLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun OrloBrowserDataPane(link: OrloPhoneLink, browser: Browser) {
    val scope = rememberCoroutineScope()
    val isPrivate by browser.incognito.collectAsState()
    val context = LocalContext.current
    val sections by browser.tabSections.state.collectAsState()
    var profile by remember(link) { mutableStateOf(browser.sectionForNewTab()) }
    val selected = sections.sections.firstOrNull { it.id == profile }
    val profileId = selected?.id
    var choose by remember { mutableStateOf(false) }
    var channel by remember(link, profileId, isPrivate) { mutableStateOf<String?>(null) }
    var input by remember(link, profileId, isPrivate) { mutableStateOf("") }
    var invalidCode by remember(link, profileId, isPrivate) { mutableStateOf(false) }
    var preferences by remember(link) { mutableStateOf<JSONObject?>(null) }
    var historyStatus by remember(link, profileId) { mutableStateOf<String?>(null) }
    var bookmarkStatus by remember(link, profileId) { mutableStateOf<String?>(null) }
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

    LaunchedEffect(link, profileId, isPrivate) {
        if (profileId == null || isPrivate) return@LaunchedEffect
        val loaded = try {
            link.profileLink(profileId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (loaded != null) channel = loaded
    }

    val enabled = preferences
    val hasBookmarks = enabled?.optBoolean("bookmarks") == true
    val hasHistory = enabled?.optBoolean("history") == true
    val hasOpenTabs = enabled?.optBoolean("open_tabs") == true
    SettingsGroup(footer = orloText(if (isPrivate) R.string.orlo_browser_data_incognito else R.string.orlo_browser_data_profiles)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(orloText(R.string.orlo_browser_data_title))
            if (failed) Text(orloText(R.string.orlo_browser_data_failed))
            if (!isPrivate) {
                Box {
                    TextButton(enabled = !busy, onClick = { choose = true }) {
                        Text(orloText(R.string.orlo_browser_data_selected, selected?.name
                            ?: orloText(R.string.orlo_browser_data_primary)))
                    }
                    DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                        DropdownMenuItem(text = { Text(orloText(R.string.orlo_browser_data_primary)) },
                            onClick = { choose = false; profile = null })
                        sections.sections.forEach { section ->
                            DropdownMenuItem(text = { Text(section.name) },
                                onClick = { choose = false; profile = section.id })
                        }
                    }
                }
                if (profileId != null) {
                    Text(orloText(R.string.orlo_browser_data_code_warning))
                    val code = channel
                    if (code != null) {
                        SelectionContainer { Text(code) }
                        TextButton(enabled = !busy, onClick = {
                            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Volta", code))
                        }) { Text(orloText(R.string.orlo_browser_data_code_copy)) }
                    } else {
                        TextButton(enabled = !busy, onClick = {
                            run { channel = link.profileLink(profileId, "create"); browser.orloBrowserData.configurationChanged() }
                        }) { Text(orloText(R.string.orlo_browser_data_code_create)) }
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it.take(80); invalidCode = false },
                            label = { Text(orloText(R.string.orlo_browser_data_code)) },
                            singleLine = true,
                            enabled = !busy,
                            isError = invalidCode,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(enabled = !busy && Regex("p_[0-9a-f]{32}").matches(input.trim()), onClick = {
                            run {
                                invalidCode = false
                                try {
                                    channel = link.profileLink(profileId, "bind", input.trim())
                                    input = ""
                                    browser.orloBrowserData.configurationChanged()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    invalidCode = true
                                }
                            }
                        }) { Text(orloText(R.string.orlo_browser_data_code_link)) }
                        if (invalidCode) Text(orloText(R.string.orlo_browser_data_code_invalid))
                    }
                }
            }
            Row {
                Text(orloText(R.string.orlo_browser_data_history), modifier = Modifier.weight(1f))
                TextButton(enabled = !busy && !isPrivate && enabled != null, onClick = {
                    run { preferences = link.browserDataSettings(categoryPreference("history", !hasHistory)); historyStatus = null; browser.orloBrowserData.configurationChanged() }
                }) { Text(orloText(if (hasHistory) R.string.orlo_browser_data_disable else R.string.orlo_browser_data_enable)) }
            }
            historyStatus?.let { Text(orloText(browserDataStatus(it))) }
            Row {
                Text(orloText(R.string.orlo_browser_data_bookmarks), modifier = Modifier.weight(1f))
                TextButton(enabled = !busy && !isPrivate && enabled != null, onClick = {
                    run { preferences = link.browserDataSettings(categoryPreference("bookmarks", !hasBookmarks)); bookmarkStatus = null; browser.orloBrowserData.configurationChanged() }
                }) { Text(orloText(if (hasBookmarks) R.string.orlo_browser_data_disable else R.string.orlo_browser_data_enable)) }
            }
            bookmarkStatus?.let { Text(orloText(browserDataStatus(it))) }
            if (!isPrivate) {
                Row {
                    Text(orloText(R.string.orlo_open_tabs_title), modifier = Modifier.weight(1f))
                    TextButton(enabled = !busy && enabled != null, onClick = {
                        run {
                            preferences = link.browserDataSettings(categoryPreference("open_tabs", !hasOpenTabs))
                            browser.orloBrowserData.configurationChanged()
                        }
                    }) { Text(orloText(if (hasOpenTabs) R.string.orlo_browser_data_disable else R.string.orlo_browser_data_enable)) }
                }
                Text(orloText(R.string.orlo_open_tabs_description))
                if (hasOpenTabs && (profileId == null || channel != null)) {
                    key(link, profileId, channel) { OrloOpenTabsList(link, browser, profileId) }
                }
            }
            Button(enabled = !busy && !isPrivate && (profileId == null || channel != null) &&
                (hasHistory || hasBookmarks || hasOpenTabs), onClick = {
                run {
                    val result = browser.orloBrowserData.refreshProfile(link, profileId)
                    historyStatus = result.history
                    bookmarkStatus = result.bookmarks
                }
            }) { Text(orloText(if (busy) R.string.orlo_links_sync_working else R.string.orlo_links_sync_now)) }
        }
    }
}

@Composable
private fun OrloOpenTabsList(link: OrloPhoneLink, browser: Browser, profileId: String?) {
    val revision by browser.orloBrowserData.revision.collectAsState()
    var view by remember(revision) { mutableStateOf<JSONObject?>(null) }
    var unavailable by remember(revision) { mutableStateOf(false) }
    LaunchedEffect(revision) {
        try {
            val result = browser.orloBrowserData.openTabsView(link, profileId)
            view = result
            unavailable = result == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            view = null
            unavailable = true
        }
    }
    val snapshot = view
    if (snapshot == null) {
        if (unavailable) Text(orloText(R.string.orlo_browser_data_failed))
        return
    }
    val status = snapshot.optString("tabs_status")
    if (status in setOf("offline", "account_changed", "rejected", "more")) {
        Text(orloText(browserDataStatus(status)))
    }
    if (status == "account_changed" || status == "rejected") return
    val devices = snapshot.optJSONArray("remote_tabs") ?: return
    if (devices.length() == 0 && status != "offline") Text(orloText(R.string.orlo_open_tabs_empty))
    for (deviceIndex in 0 until devices.length()) {
        val device = devices.optJSONObject(deviceIndex) ?: continue
        val tabs = device.optJSONArray("tabs") ?: continue
        if (devices.length() > 1) Text(orloText(R.string.orlo_open_tabs_device, deviceIndex + 1))
        for (tabIndex in 0 until tabs.length()) {
            val tab = tabs.optJSONObject(tabIndex) ?: continue
            val host = android.net.Uri.parse(tab.optString("url")).host?.takeIf { it.isNotBlank() } ?: continue
            val title = tab.optString("title").ifBlank { host }
            Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (title != host) Text(host, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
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
    "local" -> R.string.orlo_browser_data_profiles
    else -> R.string.orlo_browser_data_failed
}
