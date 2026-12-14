package com.ardia.android.ui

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ardia.android.browse.SavedLink
import com.ardia.android.browse.SavedLinksStore
import com.ardia.android.browse.filterSavedLinks
import com.ardia.android.browse.savedLinkHost
import com.ardia.android.browse.savedLinkSuggestion
import com.ardia.android.browse.savedLinkUrl
import com.ardia.design.ArdiaSymbols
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
                BarIconButton(ArdiaSymbols.chevronLeft, "Close Saved Links", onClose, tint = colors.onSurface)
                Text(
                    "Saved Links",
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                TextButton(onClick = { editing = SavedLinkDraft() }) { Text("Add Link") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                label = { Text("Search saved links") },
                singleLine = true,
                trailingIcon = if (query.isNotEmpty()) {
                    { BarIconButton(ArdiaSymbols.xmark, "Clear Search", { query = "" }) }
                } else {
                    null
                },
            )
            if (tags.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(selected = selectedTag == null, onClick = { selectedTag = null }, label = { Text("All") })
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
                        Text(if (links.isEmpty()) "No saved links yet" else "No matching links", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                        if (links.isEmpty()) {
                            Text("Add a link now or save a page while browsing.", color = colors.onSurfaceVariant)
                            TextButton(onClick = { editing = SavedLinkDraft() }) { Text("Add Link") }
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
                        SavedLinkRow(link, { onOpen(link.url) }, { editing = SavedLinkDraft(link) }, { deleting = link })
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
            title = { Text("Delete saved link?") },
            text = { Text(link.title.ifBlank { link.url }, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = { store.remove(link.id); deleting = null }) { Text("Delete", color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SavedLinkRow(link: SavedLink, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainer)
            .clickable(role = Role.Button, onClickLabel = "Open link", onClick = onOpen)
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
            BarIconButton(ArdiaSymbols.ellipsis, "Saved Link Options", { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text("Delete", color = colors.error) }, onClick = { menu = false; onDelete() })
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
        title = { Text(if (draft.item == null) "Add Link" else "Edit Saved Link") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Web address") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = error != null,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it; tagsEdited = true },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Tags, separated by commas") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it; descriptionEdited = true },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Short description") },
                    maxLines = 3,
                )
                TextButton(enabled = savedLinkUrl(url) != null, onClick = {
                    val suggestion = savedLinkSuggestion(url, title)
                    if (tags.isBlank()) tags = suggestion.tags.joinToString(", ")
                    if (description.isBlank()) description = suggestion.description
                    tagsEdited = true
                    descriptionEdited = true
                }) { Text("Suggest details") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (savedLinkUrl(url) == null) {
                    error = "Enter a valid HTTP or HTTPS address."
                } else if (store.save(
                        url = url,
                        title = title,
                        tags = if (tagsEdited) tags.split(',') else null,
                        description = if (descriptionEdited) description else null,
                        id = draft.item?.id,
                    ) == null
                ) {
                    error = "This address is already saved."
                } else {
                    onSaved()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
