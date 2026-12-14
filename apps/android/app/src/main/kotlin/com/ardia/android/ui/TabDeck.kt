package com.ardia.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ardia.android.browse.Browser
import com.ardia.android.browse.LibrarySection
import com.ardia.android.browse.TabFolder
import com.ardia.android.browse.TabSection
import com.ardia.android.browse.TabSectionState
import com.ardia.android.browse.parseTone
import com.ardia.android.theme.MaterialType
import com.ardia.android.theme.readableTabTint
import com.ardia.design.ArdiaSymbols
import com.ardia.mobile.Tab
import kotlin.math.roundToInt

internal sealed interface DeckGridItem {
    val key: String

    data class Page(val tab: Tab) : DeckGridItem {
        override val key = "page:${tab.id}"
    }

    data class Group(val folder: TabFolder, val tabs: List<Tab>) : DeckGridItem {
        override val key = "group:${folder.id}"
    }
}

internal fun deckGridItems(
    tabs: List<Tab>,
    folders: List<TabFolder>,
    folderId: String? = null,
    groupsOnly: Boolean = false,
    query: String = "",
): List<DeckGridItem> {
    val needle = query.trim()
    fun Tab.matches() = title.contains(needle, ignoreCase = true) || url.contains(needle, ignoreCase = true)
    val regular = tabs.filterNot { it.isPrivate }.associateBy { it.id }
    val groups = folders.map { folder -> DeckGridItem.Group(folder, folder.tabIds.mapNotNull(regular::get)) }
    if (folderId != null) {
        return groups.firstOrNull { it.folder.id == folderId }?.tabs.orEmpty().filter { it.matches() }.map { DeckGridItem.Page(it) }
    }
    fun DeckGridItem.Group.matches() = folder.name.contains(needle, ignoreCase = true) || this.tabs.any { it.matches() }
    if (groupsOnly) return groups.filter { it.matches() }
    val groupsByTab = groups.flatMap { group -> group.tabs.map { it.id to group } }.toMap()
    val seen = mutableSetOf<String>()
    return buildList {
        for (tab in tabs) {
            val group = groupsByTab[tab.id]
            if (group == null) {
                if (tab.matches()) add(DeckGridItem.Page(tab))
            } else if (seen.add(group.folder.id) && group.matches()) {
                add(group)
            }
        }
        for (group in groups) {
            if (seen.add(group.folder.id) && group.matches()) add(group)
        }
    }
}

private sealed interface GroupPrompt {
    data class New(val tabId: String?) : GroupPrompt
    data class Rename(val group: TabFolder) : GroupPrompt
    data class Dissolve(val group: TabFolder) : GroupPrompt
}

private sealed interface SectionPrompt {
    data object New : SectionPrompt
    data class Rename(val section: TabSection) : SectionPrompt
    data class Remove(val section: TabSection) : SectionPrompt
    data class Assign(val tab: Tab) : SectionPrompt
}

@Composable
fun TabDeck(browser: Browser) {
    val scheme = MaterialTheme.colorScheme
    val incognito by browser.incognito.collectAsState()
    val snapshot by browser.snapshot.collectAsState()
    val pictureRevision by browser.pictures.revision.collectAsState()
    val storedFolders by browser.tabFolders.folders.collectAsState()
    val search by browser.search.collectAsState()
    val settingsOpen by browser.settingsOpen.collectAsState()
    val library by browser.library.collectAsState()
    val archive by browser.archiveOpen.collectAsState()
    val savedLinks by browser.savedLinksRoute.collectAsState()
    val sections by browser.tabSections.state.collectAsState()
    var groupsOnly by rememberSaveable { mutableStateOf(false) }
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf<GroupPrompt?>(null) }
    var sectionPrompt by remember { mutableStateOf<SectionPrompt?>(null) }
    val folders = if (incognito) emptyList() else storedFolders
    val folder = folders.firstOrNull { it.id == folderId }
    val restrictedToGroups = groupsOnly && !incognito
    var query by remember(incognito, folder?.id, restrictedToGroups, sections.selectedId) { mutableStateOf("") }
    val allTabs = remember(snapshot, incognito) {
        if (incognito) snapshot.privates else (browser.visibleTabs(false) + snapshot.open).distinctBy { it.id }.filterNot { it.isPrivate }
    }
    val tabs = remember(allTabs, incognito, sections) {
        if (incognito) allTabs else allTabs.filter { sections.includes(it.id) }
    }
    val displayedFolders = remember(tabs, folders, folder?.id, sections.selectedId) {
        if (sections.selectedId == null) folders else {
            val visibleIds = tabs.mapTo(mutableSetOf()) { it.id }
            folders.filter { it.id == folder?.id || it.tabIds.any { id -> id in visibleIds } }
        }
    }
    val entries = remember(tabs, displayedFolders, folder?.id, restrictedToGroups, query) {
        deckGridItems(tabs, displayedFolders, folder?.id, restrictedToGroups, query)
    }
    val regularSelected = snapshot.open.firstOrNull { it.id == snapshot.selectedId && !it.isPrivate }
    val dragState = remember(incognito, restrictedToGroups, folder?.id, sections.selectedId, query) { DeckDragState() }
    val visible = remember(entries) { entries.associateBy { it.key } }
    val sectionTargets: Map<String, String?> = remember(incognito, sections.sections) {
        if (incognito) emptyMap() else buildMap {
            put(deckSectionKey(null), null)
            sections.sections.forEach { put(deckSectionKey(it.id), it.id) }
        }
    }
    val onDrop: (DeckTabDrop) -> Unit = {
        when (it) {
            is DeckTabDrop.OntoTab -> browser.tabFolders.combine(it.sourceId, it.tabId)
            is DeckTabDrop.IntoGroup -> browser.tabFolders.move(it.sourceId, it.folderId)
            is DeckTabDrop.ToSection -> browser.moveTabToSection(it.sourceId, it.sectionId)
        }
    }
    val openFolder: (String) -> Unit = { folderId = it }
    val newFolder: (String?) -> Unit = { prompt = GroupPrompt.New(it) }
    val renameFolder: (TabFolder) -> Unit = { prompt = GroupPrompt.Rename(it) }
    val dissolveFolder: (TabFolder) -> Unit = { prompt = GroupPrompt.Dissolve(it) }
    val regularMode = {
        folderId = null
        groupsOnly = false
        browser.setIncognito(false)
    }
    val groupsMode = {
        folderId = null
        groupsOnly = true
        browser.setIncognito(false)
    }
    val privateMode = {
        folderId = null
        groupsOnly = false
        browser.setIncognito(true)
    }
    val add = {
        when {
            folder != null -> browser.newTabInFolder(folder.id)
            restrictedToGroups -> newFolder(null)
            else -> browser.newTab()
        }
    }
    BackHandler(enabled = folder != null && search == null && prompt == null && sectionPrompt == null && !settingsOpen && library == null && !archive && savedLinks == null) {
        folderId = null
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(scheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().weight(1f)
                .clipToBounds()
                .onGloballyPositioned { dragState.viewport = it },
        ) {
            Column(Modifier.fillMaxSize()) {
                DeckToolbar(
                    browser = browser,
                    incognito = incognito,
                    groupsOnly = restrictedToGroups,
                    folder = folder,
                    count = tabs.size,
                    privateCount = snapshot.privates.size,
                    canReopen = snapshot.canReopen,
                    canCloseAllRegular = sections.selectedId == null && !restrictedToGroups,
                    onRegular = regularMode,
                    onGroups = groupsMode,
                    onPrivate = privateMode,
                    onAdd = add,
                    onBack = { folderId = null },
                    onNewFolder = { newFolder(null) },
                    onRename = renameFolder,
                    onDissolve = dissolveFolder,
                )
                DeckSearch(query, { query = it }, if (restrictedToGroups && folder == null) "Search Tab Groups" else "Search Tabs")
                if (!incognito) {
                    DeckSectionPicker(
                        state = sections,
                        dragState = dragState,
                        canAssign = regularSelected != null,
                        onSelect = { next -> folderId = null; browser.tabSections.select(next) },
                        onCreate = { sectionPrompt = SectionPrompt.New },
                        onRename = { sectionPrompt = SectionPrompt.Rename(it) },
                        onRemove = { sectionPrompt = SectionPrompt.Remove(it) },
                        onAssign = { regularSelected?.let { sectionPrompt = SectionPrompt.Assign(it) } },
                    )
                }
                HorizontalDivider()
                if (entries.isEmpty()) {
                    DeckEmpty(
                        searching = query.isNotBlank(),
                        incognito = incognito,
                        groupsOnly = restrictedToGroups,
                        inFolder = folder != null,
                        inSection = !incognito && sections.selectedId != null,
                        onArchive = browser::openArchive,
                        onAdd = add,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    )
                } else {
                    val selected = snapshot.selectedId
                    val initial = entries.indexOfFirst { item ->
                        when (item) {
                            is DeckGridItem.Page -> item.tab.id == selected
                            is DeckGridItem.Group -> item.tabs.any { it.id == selected }
                        }
                    }.coerceAtLeast(0)
                    key(incognito, restrictedToGroups, folder?.id, sections.selectedId) {
                        val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initial / 2 * 2)
                        LaunchedEffect(query) {
                            if (query.isNotBlank()) gridState.scrollToItem(0)
                        }
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            state = gridState,
                            contentPadding = PaddingValues(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        ) {
                            items(entries, key = DeckGridItem::key) { item ->
                                when (item) {
                                    is DeckGridItem.Page -> DeckTabCard(
                                        browser = browser,
                                        tab = item.tab,
                                        active = item.tab.id == selected,
                                        pictureRevision = pictureRevision,
                                        folders = folders,
                                        canAssignSection = sections.sections.isNotEmpty(),
                                        onAssignSection = { sectionPrompt = SectionPrompt.Assign(item.tab) },
                                        onNewFolder = { newFolder(item.tab.id) },
                                        dragState = dragState,
                                        visible = visible,
                                        sectionTargets = sectionTargets,
                                        assignedSectionId = sections.assignments[item.tab.id],
                                        onDrop = onDrop,
                                    )
                                    is DeckGridItem.Group -> DeckGroupCard(
                                        browser = browser,
                                        group = item,
                                        active = item.tabs.any { it.id == selected },
                                        pictureRevision = pictureRevision,
                                        onOpen = { openFolder(item.folder.id) },
                                        onRename = { renameFolder(item.folder) },
                                        onDissolve = { dissolveFolder(item.folder) },
                                        dragState = dragState,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            DeckDragGhost(browser, dragState, pictureRevision)
        }
    }
    if (!incognito) {
        when (val shown = prompt) {
            is GroupPrompt.New -> DeckNameDialog("New Tab Group", "", { prompt = null }) { name ->
                browser.tabFolders.create(name, shown.tabId)?.let { folderId = it }
                prompt = null
            }
            is GroupPrompt.Rename -> DeckNameDialog("Rename Tab Group", shown.group.name, { prompt = null }) { name ->
                browser.tabFolders.rename(shown.group.id, name)
                prompt = null
            }
            is GroupPrompt.Dissolve -> AlertDialog(
                onDismissRequest = { prompt = null },
                title = { Text("Ungroup tabs?") },
                text = { Text("The group is removed. Its tabs stay open.") },
                confirmButton = {
                    TextButton(onClick = {
                        if (folderId == shown.group.id) folderId = null
                        browser.tabFolders.unfolder(shown.group.id)
                        prompt = null
                    }) { Text("Ungroup") }
                },
                dismissButton = { TextButton(onClick = { prompt = null }) { Text("Cancel") } },
            )
            null -> Unit
        }
    }
    if (!incognito) {
        when (val shown = sectionPrompt) {
            SectionPrompt.New -> DeckNameDialog(
                "New Section", "", { sectionPrompt = null }, fieldLabel = "Section Name",
                existingNames = sections.sections.map { it.name },
            ) { name ->
                browser.createSection(name)?.let { folderId = null }
                sectionPrompt = null
            }
            is SectionPrompt.Rename -> DeckNameDialog(
                "Rename Section", shown.section.name, { sectionPrompt = null }, fieldLabel = "Section Name",
                existingNames = sections.sections.filterNot { it.id == shown.section.id }.map { it.name },
            ) { name ->
                browser.tabSections.rename(shown.section.id, name)
                sectionPrompt = null
            }
            is SectionPrompt.Remove -> AlertDialog(
                onDismissRequest = { sectionPrompt = null },
                title = { Text("Remove section?") },
                text = { Text("Its tabs move to the default environment. Website sessions do not move with them.") },
                confirmButton = {
                    TextButton(onClick = {
                        folderId = null
                        browser.removeSection(shown.section.id)
                        sectionPrompt = null
                    }) { Text("Remove Section") }
                },
                dismissButton = { TextButton(onClick = { sectionPrompt = null }) { Text("Cancel") } },
            )
            is SectionPrompt.Assign -> AssignSectionDialog(
                tab = shown.tab,
                state = sections,
                onDismiss = { sectionPrompt = null },
                onSelect = {
                    browser.moveTabToSection(shown.tab.id, it)
                    sectionPrompt = null
                },
            )
            null -> Unit
        }
    }
}

@Composable
private fun DeckToolbar(
    browser: Browser,
    incognito: Boolean,
    groupsOnly: Boolean,
    folder: TabFolder?,
    count: Int,
    privateCount: Int,
    canReopen: Boolean,
    canCloseAllRegular: Boolean,
    onRegular: () -> Unit,
    onGroups: () -> Unit,
    onPrivate: () -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
    onNewFolder: () -> Unit,
    onRename: (TabFolder) -> Unit,
    onDissolve: (TabFolder) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember(incognito, folder?.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (folder != null) {
            BarIconButton(ArdiaSymbols.chevronLeft, "Back to Tab Groups", onBack)
            Text(
                folder.name,
                modifier = Modifier.weight(1f),
                style = MaterialType.titleMedium,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val addLabel = when {
            folder != null -> "New Tab in ${folder.name}"
            groupsOnly -> "New Tab Group"
            incognito -> "New Incognito Tab"
            else -> "New Tab"
        }
        Surface(color = scheme.primaryContainer, shape = RoundedCornerShape(16.dp)) {
            BarIconButton(ArdiaSymbols.plus, addLabel, onAdd, tint = scheme.onPrimaryContainer)
        }
        if (folder == null) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.surfaceContainer)
                        .padding(3.dp)
                        .selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DeckModeButton(label = "Tabs, $count", active = !incognito && !groupsOnly, onSelect = onRegular) {
                        Box(
                            Modifier.size(26.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(tabCountLabel(count), style = MaterialType.labelLarge, color = scheme.onSurface)
                        }
                    }
                    DeckModeButton("Tab Groups", !incognito && groupsOnly, onGroups) {
                        Symbol(ArdiaSymbols.folderFill, tint = scheme.onSurface)
                    }
                    DeckModeButton("Incognito Tabs, $privateCount", incognito, onPrivate) {
                        Symbol(ArdiaSymbols.eyes, tint = scheme.onSurface)
                    }
                }
            }
        }
        Box {
            BarIconButton(ArdiaSymbols.ellipsis, "Tab Manager Menu", { menu = true }, modifier = Modifier.rotate(90f))
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (folder != null) {
                    DropdownMenuItem(text = { Text("Rename Group") }, onClick = { menu = false; onRename(folder) })
                    DropdownMenuItem(text = { Text("Ungroup Tabs") }, onClick = { menu = false; onDissolve(folder) })
                } else {
                    if (incognito) {
                        DropdownMenuItem(text = { Text("Close All Incognito Tabs") }, onClick = { menu = false; browser.closeIncognito() }, enabled = privateCount > 0)
                    } else {
                        DropdownMenuItem(text = { Text("New Tab Group") }, onClick = { menu = false; onNewFolder() })
                        DropdownMenuItem(text = { Text("New Incognito Tab") }, onClick = { menu = false; browser.newIncognitoTab() })
                        DropdownMenuItem(text = { Text("Reopen Closed Tab") }, onClick = { menu = false; browser.reopenLastClosed() }, enabled = canReopen)
                        DropdownMenuItem(text = { Text("Close All Tabs") }, onClick = { menu = false; browser.closeAll() }, enabled = count > 0 && canCloseAllRegular)
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Archive") }, onClick = { menu = false; browser.openArchive() })
                        DropdownMenuItem(text = { Text("History") }, onClick = { menu = false; browser.openLibrary(LibrarySection.History) })
                        DropdownMenuItem(text = { Text("Saved Links") }, onClick = { menu = false; browser.openSavedLinks() })
                        DropdownMenuItem(text = { Text("Bookmarks") }, onClick = { menu = false; browser.openLibrary(LibrarySection.Bookmarks) })
                        DropdownMenuItem(text = { Text("Downloads") }, onClick = { menu = false; browser.openLibrary(LibrarySection.Downloads) })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; browser.openSettings() })
                }
            }
        }
    }
}

@Composable
private fun DeckModeButton(label: String, active: Boolean, onSelect: () -> Unit, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (active) scheme.surfaceContainerHighest else Color.Transparent)
            .selectable(selected = active, onClick = onSelect, role = Role.Tab)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun DeckSearch(query: String, onChange: (String) -> Unit, label: String) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
            .height(Bar.touchTarget)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHigh)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Symbol(ArdiaSymbols.magnifyingglass, tint = scheme.onSurfaceVariant)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(label, style = MaterialType.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialType.bodyLarge.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
        if (query.isNotEmpty()) BarIconButton(ArdiaSymbols.xmark, "Clear Tab Search", { onChange("") }, size = 17.dp)
    }
}

@Composable
private fun DeckTabCard(
    browser: Browser,
    tab: Tab,
    active: Boolean,
    pictureRevision: Long,
    folders: List<TabFolder>,
    canAssignSection: Boolean,
    onAssignSection: () -> Unit,
    onNewFolder: () -> Unit,
    dragState: DeckDragState,
    visible: Map<String, DeckGridItem>,
    sectionTargets: Map<String, String?>,
    assignedSectionId: String?,
    onDrop: (DeckTabDrop) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val title = tab.title.ifBlank { shownHost(tab.url).ifBlank { "Untitled Tab" } }
    val current = folders.firstOrNull { tab.id in it.tabIds }
    var menu by remember { mutableStateOf(false) }
    val color = if (active) scheme.primaryContainer else scheme.surfaceContainerHigh
    val ink = if (active) scheme.onPrimaryContainer else scheme.onSurface
    val open = { browser.showTab(tab.id) }
    val key = "page:${tab.id}"
    val target = dragState.targetKey == key
    DeckCardSurface(
        color = color,
        outline = if (active || target) scheme.primary else color,
        dropTarget = target,
        modifier = Modifier.deckDragTarget(dragState, key).alpha(if (dragState.draggedId == tab.id) 0.45f else 1f),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(Bar.touchTarget)
                .padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.weight(1f).fillMaxHeight()
                    .deckTabGesture(tab, dragState, visible, folders, sectionTargets, assignedSectionId, open, { menu = true }, onDrop),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (tab.isPrivate) Symbol(ArdiaSymbols.eyes, size = 16.dp, tint = ink) else Favicon(tab.faviconUrl, tab.url, 18.dp)
                Text(title, style = MaterialType.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BarIconButton(ArdiaSymbols.xmark, "Close Tab: $title", { browser.closeTab(tab.id) }, tint = ink, size = 16.dp)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(start = 4.dp, end = 4.dp, bottom = 4.dp)
                .clip(RoundedCornerShape(16.dp))
                .deckTabGesture(tab, dragState, visible, folders, sectionTargets, assignedSectionId, open, { menu = true }, onDrop)
                .semantics { contentDescription = title; selected = active },
        ) {
            DeckPreview(browser, tab, pictureRevision)
            if (!tab.isPrivate) {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Move to New Group") }, onClick = { menu = false; onNewFolder() })
                    folders.filter { it.id != current?.id }.forEach { folder ->
                        DropdownMenuItem(
                            text = { Text("Move to ${folder.name}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            onClick = { menu = false; browser.tabFolders.move(tab.id, folder.id) },
                        )
                    }
                    if (current != null) {
                        DropdownMenuItem(text = { Text("Remove from Group") }, onClick = { menu = false; browser.tabFolders.move(tab.id, null) })
                    }
                    if (canAssignSection) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Move to Section") }, onClick = { menu = false; onAssignSection() })
                    }
                }
            }
        }
    }
}

@Composable
private fun DeckGroupCard(
    browser: Browser,
    group: DeckGridItem.Group,
    active: Boolean,
    pictureRevision: Long,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDissolve: () -> Unit,
    dragState: DeckDragState,
) {
    val scheme = MaterialTheme.colorScheme
    val color = if (active) scheme.primaryContainer else scheme.secondaryContainer
    val ink = if (active) scheme.onPrimaryContainer else scheme.onSecondaryContainer
    val count = if (group.tabs.size == 1) "1 tab" else "${group.tabs.size} tabs"
    var menu by remember { mutableStateOf(false) }
    val target = dragState.targetKey == group.key
    DeckCardSurface(
        color = color,
        outline = if (active || target) scheme.primary else color,
        dropTarget = target,
        modifier = Modifier.deckDragTarget(dragState, group.key),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(Bar.touchTarget)
                .padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).fillMaxHeight().combinedClickable(role = Role.Button, onClickLabel = "Open Tab Group", onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Symbol(ArdiaSymbols.folderFill, size = 18.dp, tint = ink)
                Column(Modifier.weight(1f)) {
                    Text(group.folder.name, style = MaterialType.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(count, style = MaterialType.bodySmall, color = ink, maxLines = 1)
                }
            }
            Box {
                BarIconButton(ArdiaSymbols.ellipsis, "Options for ${group.folder.name}", { menu = true }, modifier = Modifier.rotate(90f), tint = ink, size = 16.dp)
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Rename Group") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Ungroup Tabs") }, onClick = { menu = false; onDissolve() })
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(start = 4.dp, end = 4.dp, bottom = 4.dp)
                .clip(RoundedCornerShape(16.dp))
                .combinedClickable(role = Role.Button, onClickLabel = "Open Tab Group", onClick = onOpen)
                .semantics { contentDescription = "${group.folder.name}, $count"; selected = active },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            repeat(2) { row ->
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(2) { column ->
                        val tab = group.tabs.getOrNull(row * 2 + column)
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ink.copy(alpha = 0.09f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (tab != null) key(tab.id) { DeckPreview(browser, tab, pictureRevision, miniature = true) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeckCardSurface(
    color: Color,
    outline: Color,
    dropTarget: Boolean,
    modifier: Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth().aspectRatio(0.74f),
        color = color,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(if (dropTarget) 3.dp else 1.dp, outline),
    ) {
        Column(Modifier.fillMaxSize(), content = content)
    }
}

@Composable
private fun DeckDragGhost(browser: Browser, state: DeckDragState, pictureRevision: Long) {
    val preview = state.preview ?: return
    val scheme = MaterialTheme.colorScheme
    val width = 96.dp
    val height = 124.dp
    Surface(
        modifier = Modifier
            .absoluteOffset {
                IntOffset(
                    (preview.position.x - width.toPx() / 2f).roundToInt(),
                    (preview.position.y - height.toPx() - 10.dp.toPx()).roundToInt(),
                )
            }
            .size(width, height)
            .clearAndSetSemantics {},
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerHigh,
        border = BorderStroke(2.dp, scheme.primary),
        shadowElevation = 8.dp,
    ) {
        Box(Modifier.padding(3.dp).clip(RoundedCornerShape(13.dp))) {
            DeckPreview(browser, preview.tab, pictureRevision)
        }
    }
}

@Composable
private fun DeckPreview(browser: Browser, tab: Tab, pictureRevision: Long, miniature: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    var picture by remember(tab.id) { mutableStateOf<ImageBitmap?>(browser.pictures.cached(tab.id)) }
    LaunchedEffect(tab.snapshotFile, pictureRevision) {
        picture = browser.pictures.load(tab.id, tab.snapshotFile) ?: picture
    }
    val shown = picture
    val tone = parseTone(tab.themeColor)?.let { Color(it) }
    if (shown != null) {
        Image(bitmap = shown, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
    } else if (miniature) {
        Box(Modifier.fillMaxSize().background(tone ?: scheme.surfaceContainer), contentAlignment = Alignment.Center) {
            Favicon(tab.faviconUrl, tab.url, 24.dp)
        }
    } else {
        TabFace(tab, tab.title.ifBlank { shownHost(tab.url).ifBlank { "Untitled Tab" } }, tone)
    }
}

@Composable
fun TabFace(tab: Tab, title: String, tone: Color?) {
    val scheme = MaterialTheme.colorScheme
    val backdrop = readableTabTint(tone, scheme.surfaceContainerHigh, scheme.onSurface, scheme.onSurfaceVariant)
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(backdrop, scheme.surfaceContainerLow))),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(12.dp)) {
            if (tab.isPrivate) Symbol(ArdiaSymbols.eyes, size = 32.dp, tint = scheme.onSurfaceVariant) else Favicon(tab.faviconUrl, tab.url, 32.dp)
            Text(title, style = MaterialType.titleSmall, color = scheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(shownHost(tab.url), style = MaterialType.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DeckNameDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    fieldLabel: String = "Group Name",
    existingNames: List<String> = emptyList(),
    onConfirm: (String) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial) }
    val duplicate = existingNames.any { it.equals(name.trim(), ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(80) },
                label = { Text(fieldLabel) },
                isError = duplicate,
                supportingText = if (duplicate) ({ Text("This name is already in use.") }) else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank() && !duplicate) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DeckSectionPicker(
    state: TabSectionState,
    dragState: DeckDragState,
    canAssign: Boolean,
    onSelect: (String?) -> Unit,
    onCreate: () -> Unit,
    onRename: (TabSection) -> Unit,
    onRemove: (TabSection) -> Unit,
    onAssign: () -> Unit,
) {
    val current = state.selected
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeckSectionPill("All Tabs", null, current == null, dragState) { onSelect(null) }
        Row(
            Modifier.weight(1f).clipToBounds().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.sections.forEach { section ->
                key(section.id) {
                    DeckSectionPill(section.name, section.id, current?.id == section.id, dragState) { onSelect(section.id) }
                }
            }
        }
        Box {
            BarIconButton(ArdiaSymbols.ellipsis, "Manage Sections", { open = true }, size = 17.dp)
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text("New Section") },
                    onClick = { open = false; onCreate() },
                    enabled = state.sections.size < TabSectionState.MAX_SECTIONS,
                )
                if (canAssign && state.sections.isNotEmpty()) {
                    DropdownMenuItem(text = { Text("Move Current Tab to Section") }, onClick = { open = false; onAssign() })
                }
                if (current != null) {
                    DropdownMenuItem(text = { Text("Rename Section") }, onClick = { open = false; onRename(current) })
                    DropdownMenuItem(text = { Text("Remove Section") }, onClick = { open = false; onRemove(current) })
                }
            }
        }
    }
}

@Composable
private fun DeckSectionPill(label: String, id: String?, active: Boolean, dragState: DeckDragState, onSelect: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val targetKey = deckSectionKey(id)
    val highlighted = dragState.targetKey == targetKey
    val fill = if (active) scheme.primaryContainer else scheme.surfaceContainerHigh
    Surface(
        modifier = Modifier.deckDragTarget(dragState, targetKey).height(44.dp).clip(CircleShape)
            .selectable(selected = active, onClick = onSelect, role = Role.Tab),
        color = fill,
        contentColor = if (active) scheme.onPrimaryContainer else scheme.onSurface,
        shape = CircleShape,
        border = if (highlighted) BorderStroke(3.dp, scheme.primary) else null,
    ) {
        Box(Modifier.widthIn(max = 176.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialType.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AssignSectionDialog(tab: Tab, state: TabSectionState, onDismiss: () -> Unit, onSelect: (String?) -> Unit) {
    val selected = state.assignments[tab.id]
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move Tab to Section") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                DropdownMenuItem(
                    text = { Text("No Section") },
                    trailingIcon = if (selected == null) ({ Symbol(ArdiaSymbols.checkmark) }) else null,
                    onClick = { onSelect(null) },
                )
                state.sections.forEach { section ->
                    DropdownMenuItem(
                        text = { Text(section.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = if (selected == section.id) ({ Symbol(ArdiaSymbols.checkmark) }) else null,
                        onClick = { onSelect(section.id) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DeckEmpty(searching: Boolean, incognito: Boolean, groupsOnly: Boolean, inFolder: Boolean, inSection: Boolean, onArchive: () -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val title = when {
        searching -> "No Results"
        inFolder -> "No Tabs in This Group"
        groupsOnly -> "No Tab Groups"
        inSection -> "No Tabs in This Section"
        incognito -> "No Incognito Tabs"
        else -> "No Open Tabs"
    }
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(title, style = MaterialType.titleLarge, color = scheme.onSurface, textAlign = TextAlign.Center)
        if (!searching) {
            when {
                inFolder -> TextButton(onClick = onAdd) { Text("New Tab in Group") }
                groupsOnly -> TextButton(onClick = onAdd) { Text("New Tab Group") }
                inSection -> TextButton(onClick = onAdd) { Text("New Tab in Section") }
                incognito -> Text("Private tabs appear here only.", style = MaterialType.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
                else -> TextButton(onClick = onArchive) { Text("Open Archive") }
            }
        }
    }
}
