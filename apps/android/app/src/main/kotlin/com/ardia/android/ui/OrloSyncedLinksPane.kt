package com.ardia.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ardia.android.R
import com.ardia.android.browse.savedLinkUrl
import com.ardia.android.orloText
import com.ardia.android.sync.OrloPhoneLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun OrloSyncedLinksPane(link: OrloPhoneLink, openLink: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var view by remember(link) { mutableStateOf<JSONObject?>(null) }
    var editing by remember(link) { mutableStateOf<JSONObject?>(null) }
    var url by remember(link) { mutableStateOf("") }
    var title by remember(link) { mutableStateOf("") }
    var busy by remember(link) { mutableStateOf(false) }
    var error by remember(link) { mutableStateOf(false) }
    fun clear() {
        editing = null
        url = ""
        title = ""
    }
    suspend fun execute(action: JSONObject, reset: Boolean) {
        try {
            error = false
            view = link.syncLinks(action)
            if (reset) clear()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        } finally {
            busy = false
        }
    }
    fun run(action: JSONObject, reset: Boolean = false) {
        if (busy) return
        busy = true
        scope.launch { execute(action, reset) }
    }
    LaunchedEffect(link) {
        busy = true
        execute(JSONObject().put("action", "refresh"), false)
    }
    val statusText = when {
        busy -> R.string.orlo_links_sync_working
        error -> R.string.orlo_links_sync_error
        else -> when (view?.optString("status")) {
            "synced" -> R.string.orlo_links_sync_current
            "more" -> R.string.orlo_links_sync_more
            "offline" -> R.string.orlo_links_sync_offline
            "account_changed" -> R.string.orlo_links_sync_account
            "rejected" -> R.string.orlo_links_sync_rejected
            else -> R.string.orlo_links_sync_scope
        }
    }
    SettingsGroup(footer = orloText(statusText)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(orloText(R.string.orlo_links_sync_title))
            Text(orloText(R.string.orlo_links_sync_scope))
            Button(enabled = !busy, onClick = { run(JSONObject().put("action", "refresh")) }) {
                Text(orloText(R.string.orlo_links_sync_now))
            }
            OutlinedTextField(
                value = url, onValueChange = { url = it }, singleLine = true,
                label = { Text("URL") }, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = title, onValueChange = { title = it }, singleLine = true,
                label = { Text(orloText(R.string.orlo_links_link_title)) }, modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy && savedLinkUrl(url) != null, onClick = {
                    val address = savedLinkUrl(url) ?: return@Button
                    val entry = JSONObject().put("url", address).put("title", title.trim().take(240))
                        .put("tags", editing?.optJSONArray("tags") ?: JSONArray())
                        .put("description", editing?.optString("description").orEmpty())
                    run(JSONObject().put("action", "save").put("link", entry).apply {
                        editing?.optString("id")?.let { put("id", it) }
                    }, reset = true)
                }) { Text(orloText(R.string.orlo_links_save)) }
                TextButton(enabled = !busy, onClick = { clear() }) { Text(orloText(R.string.orlo_links_clear)) }
            }

            val rows = view?.optJSONArray("rows") ?: JSONArray()
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                val id = row.getString("id")
                val address = savedLinkUrl(row.getString("url")) ?: continue
                key(id) {
                    Text(row.optString("title").ifEmpty { address })
                    if (row.optString("title").isNotEmpty()) Text(address)
                    Row {
                        TextButton(onClick = { openLink(address) }) { Text(orloText(R.string.orlo_links_open)) }
                        TextButton(enabled = !busy, onClick = {
                            editing = row
                            url = address
                            title = row.optString("title")
                        }) { Text(orloText(R.string.orlo_links_edit)) }
                        TextButton(enabled = !busy, onClick = {
                            run(JSONObject().put("action", "remove").put("id", id), reset = editing?.optString("id") == id)
                        }) { Text(orloText(R.string.orlo_links_remove)) }
                    }
                }
            }
        }
    }
}
