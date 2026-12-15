package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ardia.android.BuildConfig
import com.ardia.android.browse.SavedLink
import com.ardia.android.browse.SavedLinksStore
import com.ardia.android.browse.filterSavedLinks
import com.ardia.android.browse.savedLinkHost
import com.ardia.android.browse.savedLinkSuggestion
import com.ardia.android.browse.savedLinkUrl
import com.ardia.android.sync.OrloPhoneLink
import com.ardia.android.sync.OrloSyncServer
import com.ardia.android.sync.OrloSyncServerPreference
import com.ardia.design.ArdiaSymbols
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private data class SavedLinkDraft(
    val item: SavedLink? = null,
    val url: String = item?.url.orEmpty(),
    val title: String = item?.title.orEmpty(),
)

@Composable
internal fun SavedLinksScreen(
    store: SavedLinksStore,
    onOpen: (String) -> Unit,
    onClose: () -> Unit,
    draftUrl: String? = null,
    draftTitle: String = "",
) {
    val colors = MaterialTheme.colorScheme
    val links by store.links.collectAsState()
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val server = remember(app) {
        OrloSyncServer.effective(OrloSyncServerPreference(app).override(), BuildConfig.ORLO_SYNC_SERVER_URL)
    }
    val linkSync = remember(server) { server.takeIf(String::isNotEmpty)?.let { OrloPhoneLink(app, it) } }
    var paired by remember(linkSync) { mutableStateOf(false) }
    var copying by remember(linkSync) { mutableStateOf(false) }
    var copyStatus by remember(linkSync) { mutableStateOf<Int?>(null) }
    LaunchedEffect(linkSync) {
        try {
            paired = linkSync?.state() == "connected"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            paired = false
        }
    }
    fun copyForSync(link: SavedLink) {
        val target = linkSync ?: return
        if (!paired || copying) return
        copying = true
        copyStatus = R.string.orlo_links_sync_working
        scope.launch {
            try {
                val entry = JSONObject().put("url", link.url).put("title", link.title)
                    .put("tags", JSONArray(link.tags)).put("description", link.description)
                val result = target.syncLinks(JSONObject().put("action", "save").put("id", link.id).put("link", entry))
                copyStatus = if (result.optString("status") == "synced") R.string.orlo_links_copied
                    else R.string.orlo_links_copy_pending
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                copyStatus = R.string.orlo_links_sync_error
            } finally {
                copying = false
            }
        }
    }

    var query by rememberSaveable { mutableStateOf("") }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<SavedLinkDraft?>(null) }
    var deleting by remember { mutableStateOf<SavedLink?>(null) }
    val tags = remember(links) {
        links.flatMap { it.tags }.distinctBy { it.lowercase(Locale.ROOT) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }
    val filtered = remember(links, query, selectedTag) { filterSavedLinks(links, query, selectedTag) }
    LaunchedEffect(tags) {
        if (selectedTag != null && tags.none { it.equals(selectedTag, ignoreCase = true) }) selectedTag = null
    }
    LaunchedEffect(draftUrl, draftTitle) {
        if (draftUrl != null) editing = SavedLinkDraft(url = draftUrl, title = draftTitle)
    }
    BackHandler(enabled = editing == null && deleting == null, onBack = onClose)

    Column(
        Modifier.fillMaxSize().background(colors.surface).windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = Bar.topAppBar).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarIconButton(ArdiaSymbols.chevronLeft, orloText(R.string.orlo_close_saved_links_a4aeea), onClose, tint = colors.onSurface)
                Text(
                    orloText(R.string.orlo_saved_links_527bc6),
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                TextButton(onClick = { editing = SavedLinkDraft() }) { Text(orloText(R.string.orlo_add_link_b8c426)) }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                label = { Text(orloText(R.string.orlo_search_saved_links_9cb7fc)) },
                singleLine = true,
                trailingIcon = if (query.isNotEmpty()) {
                    { BarIconButton(ArdiaSymbols.xmark, orloText(R.string.orlo_clear_search_81c2c4), { query = "" }) }
                } else {
                    null
                },
            )
            copyStatus?.let { Text(orloText(it), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            if (tags.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(selected = selectedTag == null, onClick = { selectedTag = null }, label = { Text(orloText(R.string.orlo_all_a52ace)) })
                    }
                    items(tags, key = { it.lowercase(Locale.ROOT) }) { tag ->
                        FilterChip(
                            selected = tag.equals(selectedTag, ignoreCase = true),
                            onClick = { selectedTag = tag.takeUnless { it.equals(selectedTag, ignoreCase = true) } },
                            label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.widthIn(max = 180.dp),
                        )
                    }
                }
            }
            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (links.isEmpty()) orloText(R.string.orlo_no_saved_links_yet_33070e) else orloText(R.string.orlo_no_matching_links_c1f781), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                        if (links.isEmpty()) {
                            Text(orloText(R.string.orlo_add_a_link_now_or_save_a_page_while_browsing_1637e5), color = colors.onSurfaceVariant)
                            TextButton(onClick = { editing = SavedLinkDraft() }) { Text(orloText(R.string.orlo_add_link_b8c426)) }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filtered, key = SavedLink::id) { link ->
                        SavedLinkRow(
                            link, { onOpen(link.url) }, { editing = SavedLinkDraft(link) }, { deleting = link },
                            if (paired && !copying) ({ copyForSync(link) }) else null,
                        )
                    }
                }
            }
        }
    }

    editing?.let { draft ->
        key(draft) {
            SavedLinkEditor(draft, store, onDismiss = { editing = null }, onSaved = { editing = null })
        }
    }
    deleting?.let { link ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(orloText(R.string.orlo_delete_saved_link_4da7ed)) },
            text = { Text(link.title.ifBlank { link.url }, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = { store.remove(link.id); deleting = null }) { Text(orloText(R.string.orlo_delete_e2d0a5), color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
    }
}

@Composable
private fun SavedLinkRow(link: SavedLink, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onCopy: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainer)
            .clickable(role = Role.Button, onClickLabel = orloText(R.string.orlo_open_link_aab63f), onClick = onOpen)
            .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(link.title.ifBlank { savedLinkHost(link.url) }, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(link.url, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (link.description.isNotBlank()) {
                Text(link.description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (link.tags.isNotEmpty()) {
                Text(
                    link.tags.joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box {
            BarIconButton(ArdiaSymbols.ellipsis, orloText(R.string.orlo_saved_link_options_6687d7), { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(orloText(R.string.orlo_edit_464c4f)) }, onClick = { menu = false; onEdit() })
                if (onCopy != null) DropdownMenuItem(text = { Text(orloText(R.string.orlo_links_copy)) }, onClick = { menu = false; onCopy() })
                DropdownMenuItem(text = { Text(orloText(R.string.orlo_delete_e2d0a5), color = colors.error) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun SavedLinkEditor(draft: SavedLinkDraft, store: SavedLinksStore, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val initial = remember { savedLinkSuggestion(draft.url, draft.title) }
    var url by rememberSaveable { mutableStateOf(draft.url) }
    var title by rememberSaveable { mutableStateOf(draft.title) }
    var tags by rememberSaveable { mutableStateOf((draft.item?.tags ?: initial.tags).joinToString(", ")) }
    var description by rememberSaveable { mutableStateOf(draft.item?.description ?: initial.description) }
    var tagsEdited by rememberSaveable { mutableStateOf(draft.item != null || initial.tags.isNotEmpty()) }
    var descriptionEdited by rememberSaveable { mutableStateOf(draft.item != null || initial.description.isNotEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (draft.item == null) orloText(R.string.orlo_add_link_b8c426) else orloText(R.string.orlo_edit_saved_link_8f54fa)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(orloText(R.string.orlo_web_address_45099c)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = error != null,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(orloText(R.string.orlo_title_7e8cd2)) }, singleLine = true)
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it; tagsEdited = true },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(orloText(R.string.orlo_tags_separated_by_commas_ae5f75)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it; descriptionEdited = true },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(orloText(R.string.orlo_short_description_796aec)) },
                    maxLines = 3,
                )
                TextButton(enabled = savedLinkUrl(url) != null, onClick = {
                    val suggestion = savedLinkSuggestion(url, title)
                    if (tags.isBlank()) tags = suggestion.tags.joinToString(", ")
                    if (description.isBlank()) description = suggestion.description
                    tagsEdited = true
                    descriptionEdited = true
                }) { Text(orloText(R.string.orlo_suggest_details_df0d6e)) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (savedLinkUrl(url) == null) {
                    error = orloText(R.string.orlo_enter_a_valid_http_or_https_address_407ff9)
                } else if (store.save(
                        url = url,
                        title = title,
                        tags = if (tagsEdited) tags.split(',') else null,
                        description = if (descriptionEdited) description else null,
                        id = draft.item?.id,
                    ) == null
                ) {
                    error = orloText(R.string.orlo_this_address_is_already_saved_86e31c)
                } else {
                    onSaved()
                }
            }) { Text(orloText(R.string.orlo_save_1509f5)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(orloText(R.string.orlo_cancel_19766e)) } },
    )
}
