package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloText
import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ardia.android.browse.Browser
import com.ardia.android.browse.LibrarySection
import com.ardia.android.sync.OrloHistorySync
import com.ardia.android.BuildConfig
import com.ardia.android.sync.OrloSyncServer
import com.ardia.android.sync.orloNativeSpace
import com.ardia.android.theme.MaterialType
import com.ardia.design.ArdiaSymbols
import com.ardia.mobile.ArchiveCursor
import com.ardia.mobile.Bookmark
import com.ardia.mobile.BookmarkKind
import com.ardia.mobile.DownloadRecord
import com.ardia.mobile.DownloadState
import com.ardia.mobile.HistoryScope
import com.ardia.mobile.Tab
import com.ardia.mobile.TabOrigin
import com.ardia.mobile.Visit
import com.ardia.mobile.ViewBookmark
import com.ardia.mobile.ViewProfile
import com.ardia.mobile.VisitCursor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone

private val sectionNames get() = mapOf(
    LibrarySection.History to orloText(R.string.orlo_history_0e7696),
    LibrarySection.Bookmarks to orloText(R.string.orlo_bookmarks_96316f),
    LibrarySection.Downloads to orloText(R.string.orlo_downloads_d5fdc1),
)


fun dayTitle(dayStartMs: Long, now: Long = System.currentTimeMillis()): String {
    val today = localDayStart(now)
    val day = localDayStart(dayStartMs)
    val daysAgo = Math.round((today - day) / DateUtils.DAY_IN_MILLIS.toDouble())
    return when {
        daysAgo <= 0L -> orloText(R.string.orlo_today_2b065c)
        daysAgo == 1L -> orloText(R.string.orlo_yesterday_566181)
        daysAgo < 7L -> java.text.SimpleDateFormat("EEEE", java.util.Locale.getDefault()).format(Date(day))
        else -> DateFormat.getDateInstance(DateFormat.LONG).format(Date(day))
    }
}

private fun clock(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

@Composable
fun LibraryScreen(browser: Browser, section: LibrarySection) {
    val scheme = MaterialTheme.colorScheme
    var searching by remember(section) { mutableStateOf(false) }
    var query by remember(section) { mutableStateOf("") }
    val selectedTab by browser.selectedTab.collectAsState()
    val sectionState by browser.tabSections.state.collectAsState()
    val browsingSurface by browser.surface.collectAsState()
    val nativeProfile = remember(selectedTab, sectionState, browsingSurface) { browser.sectionForNewTab() }
    val privateMode by browser.incognito.collectAsState()
    var folders by remember(nativeProfile, privateMode) { mutableStateOf(listOf<BookmarkFolderRef>()) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    BackHandler {
        when {
            searching -> {
                searching = false
                query = ""
            }
            folders.isNotEmpty() && section == LibrarySection.Bookmarks -> folders = folders.dropLast(1)
            else -> browser.closeLibrary()
        }
    }
    Column(Modifier.fillMaxSize().background(scheme.surface).windowInsetsPadding(WindowInsets.statusBars)) {
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Row(Modifier.fillMaxWidth().height(Bar.topAppBar).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BarIconButton(ArdiaSymbols.arrowRight, orloText(R.string.orlo_close_search_713e78), { searching = false; query = "" }, flipped = true, tint = scheme.onSurface)
                Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(if (section == LibrarySection.Bookmarks) orloText(R.string.orlo_search_bookmarks_f50214) else orloText(R.string.orlo_search_history_66d7e4), style = MaterialType.bodyLarge, color = scheme.onSurfaceVariant)
                    BasicTextField(query, { query = it }, singleLine = true, textStyle = MaterialType.bodyLarge.copy(color = scheme.onSurface), cursorBrush = SolidColor(scheme.primary), modifier = Modifier.fillMaxWidth().focusRequester(focus))
                }
                if (query.isNotEmpty()) BarIconButton(ArdiaSymbols.xmark, orloText(R.string.orlo_clear_text_9d9389), { query = "" })
            }
        } else {
            val title = if (section == LibrarySection.Bookmarks && folders.isNotEmpty()) folders.last().title.ifBlank { orloText(R.string.orlo_untitled_folder_c25ba4) } else sectionNames.getValue(section)
            Row(Modifier.fillMaxWidth().height(Bar.topAppBar).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BarIconButton(ArdiaSymbols.arrowRight, if (folders.isNotEmpty()) orloText(R.string.orlo_back_76900f) else orloText(R.string.orlo_close_library_b5b817), {
                    if (section == LibrarySection.Bookmarks && folders.isNotEmpty()) folders = folders.dropLast(1) else browser.closeLibrary()
                }, flipped = true, tint = scheme.onSurface)
                Text(title, modifier = Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialType.titleLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (section != LibrarySection.Downloads) BarIconButton(ArdiaSymbols.magnifyingglass, orloText(R.string.orlo_search_49c266), { searching = true })
                if (section == LibrarySection.Downloads) {
                    Box {
                        var menu by remember { mutableStateOf(false) }
                        BarIconButton(ArdiaSymbols.ellipsis, orloText(R.string.orlo_more_d47d7c), { menu = true })
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(16.dp)) {
                            DropdownMenuItem(text = { Text(orloText(R.string.orlo_delete_all_ef85af), color = scheme.error) }, leadingIcon = { Symbol(ArdiaSymbols.trash, tint = scheme.error) }, onClick = { menu = false; confirmDeleteAll = true })
                        }
                    }
                }
            }
        }
        LibraryTabs(section) { next ->
            searching = false
            query = ""
            folders = emptyList()
            browser.openLibrary(next)
        }
        Box(Modifier.weight(1f)) {
            when (section) {
                LibrarySection.History -> HistoryList(browser, query, nativeProfile, privateMode)
                LibrarySection.Bookmarks -> BookmarkList(browser, query, folders.lastOrNull(), nativeProfile, privateMode) { folders = folders + it }
                LibrarySection.Downloads -> DownloadList(browser, confirmDeleteAll) { confirmDeleteAll = false }
            }
        }
    }
}

@Composable
private fun LibraryTabs(section: LibrarySection, onPick: (LibrarySection) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column {
        Row(Modifier.fillMaxWidth().height(48.dp)) {
            LibrarySection.entries.forEach { item ->
                val active = item == section
                Box(
                    Modifier.weight(1f).fillMaxSize().combinedClickableCompat(onClick = { onPick(item) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(sectionNames.getValue(item), style = MaterialType.titleSmall, color = if (active) scheme.primary else scheme.onSurfaceVariant)
                    if (active) Box(Modifier.align(Alignment.BottomCenter).width(48.dp).height(3.dp).clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)).background(scheme.primary))
                }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant)
    }
}

@Composable
fun SectionHeader(title: String) {
    Text(
        title,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
        style = MaterialType.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun EmptyState(vector: ImageVector, title: String, message: String? = null, action: (@Composable () -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Symbol(vector, size = 40.dp, tint = scheme.onSurfaceVariant)
        Text(title, style = MaterialType.titleMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (message != null) Text(message, style = MaterialType.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListItemRow(
    leading: @Composable () -> Unit,
    headline: String,
    supporting: String? = null,
    trailing: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .heightIn(min = if (supporting != null) 72.dp else 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { leading() }
        Column(Modifier.weight(1f)) {
            Text(headline, style = MaterialType.bodyLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (supporting != null) Text(supporting, style = MaterialType.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) Text(trailing, style = MaterialType.labelSmall, color = scheme.onSurfaceVariant)
        trailingContent?.invoke()
    }
}

sealed interface HistoryEntry {
    val key: String
    val url: String
    val title: String
    val atMs: Long

    data class Local(val visit: Visit) : HistoryEntry {
        override val key: String get() = "visit-${visit.id}"
        override val url: String get() = visit.url
        override val title: String get() = visit.title
        override val atMs: Long get() = visit.visitedMs
    }

    data class Synced(val entry: SyncedHistoryEntry) : HistoryEntry {
        override val key: String get() = "synced-${entry.url}"
        override val url: String get() = entry.url
        override val title: String get() = entry.title
        override val atMs: Long get() = entry.visitedMs
    }
    data class Volta(val entry: SyncedHistoryEntry) : HistoryEntry {
        override val key: String get() = "orlo-${entry.visitedMs}-${entry.url}"
        override val url: String get() = entry.url
        override val title: String get() = entry.title
        override val atMs: Long get() = entry.visitedMs
    }

}

data class MergedHistoryDay(val dayStartMs: Long, val entries: List<HistoryEntry>)

fun mergeHistoryDays(
    local: List<Visit>,
    synced: List<SyncedHistoryEntry>,
    complete: Boolean,
    orlo: List<SyncedHistoryEntry> = emptyList(),
): List<MergedHistoryDay> {
    val floor = when {
        complete -> Long.MIN_VALUE
        else -> local.minOfOrNull { it.visitedMs } ?: Long.MAX_VALUE
    }
    val byDay = LinkedHashMap<Long, MutableList<HistoryEntry>>()
    val localUrls = HashMap<Long, MutableSet<String>>()
    for (visit in local) {
        val day = localDayStart(visit.visitedMs)
        byDay.getOrPut(day) { ArrayList() }.add(HistoryEntry.Local(visit))
        localUrls.getOrPut(day) { HashSet() }.add(visit.url)
    }
    for (entry in synced) {
        if (entry.visitedMs < floor) continue
        val day = localDayStart(entry.visitedMs)
        if (localUrls[day]?.contains(entry.url) == true) continue
        byDay.getOrPut(day) { ArrayList() }.add(HistoryEntry.Synced(entry))
    }
    val localExact = local.mapTo(HashSet()) {
        it.visitedMs to it.url.substringBefore('#')
    }
    for (entry in orlo) {
        if (entry.visitedMs < floor || (entry.visitedMs to entry.url) in localExact) continue
        val day = localDayStart(entry.visitedMs)
        byDay.getOrPut(day) { ArrayList() }.add(HistoryEntry.Volta(entry))
    }
    return byDay.entries
        .sortedByDescending { it.key }
        .map { (day, entries) -> MergedHistoryDay(day, entries.sortedByDescending { it.atMs }) }
}

@Composable
private fun rememberLibraryProfile(browser: Browser): ViewProfile? {
    val state = syncStateOf(rememberAndroidSync())
    val snapshot by browser.snapshot.collectAsState()
    return shownProfile(syncedView(state), snapshot.spaces)
}

private fun openSyncedLink(browser: Browser, profile: ViewProfile?, url: String, title: String, select: Boolean = true) {
    val opened = openSynced(browser, url, title, profile?.syncId, select = select)
    when {
        !opened -> browser.notice(orloText(R.string.orlo_this_link_can_t_open_here_e8dd3c))
        select -> browser.closeLibrary()
        else -> browser.notice(orloText(R.string.orlo_opened_in_a_new_tab_d6f5c3))
    }
}

@Composable
private fun LoadFailedRow(message: String, onRetry: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Symbol(ArdiaSymbols.exclamationmarkTriangleFill, size = 18.dp, tint = scheme.onSurfaceVariant)
        Text(message, modifier = Modifier.weight(1f), style = MaterialType.bodyMedium, color = scheme.onSurfaceVariant)
        TextButton(onClick = onRetry) { Text(orloText(R.string.orlo_try_again_df0fe9)) }
    }
}

@Composable
private fun HistoryList(browser: Browser, query: String, nativeProfile: String?, privateMode: Boolean) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val revision by browser.store.historyRevision.collectAsState()
    val legacy = rememberLibraryProfile(browser)
    val profile = legacy.takeIf { nativeProfile == null && !privateMode }
    val isOrlo = BuildConfig.APPLICATION_ID == OrloSyncServer.APP_ID
    val cloud = remember(context, browser.store.history, privateMode, nativeProfile) {
        if (privateMode || !isOrlo) null else OrloHistorySync.create(context, browser.store.history, nativeProfile)
    }
    var cloudView by remember(cloud) { mutableStateOf<JSONObject?>(null) }
    var visits by remember(query, revision, nativeProfile, privateMode) { mutableStateOf(listOf<Visit>()) }
    var next by remember(query, revision, nativeProfile, privateMode) { mutableStateOf<VisitCursor?>(null) }
    var done by remember(query, revision, nativeProfile, privateMode) { mutableStateOf(false) }
    var loading by remember(query, revision, nativeProfile, privateMode) { mutableStateOf(false) }
    var failed by remember(query, revision, nativeProfile, privateMode) { mutableStateOf(false) }
    var menu by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val offset = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000
    suspend fun more() {
        if (loading || done || failed) return
        loading = true
        try {
            if (isOrlo) {
                val rows = if (privateMode) emptyList() else
                    browser.store.history.orloPage(next, query.trim(), 200u, nativeProfile, true)
                visits = visits + rows
                next = rows.lastOrNull()?.let { VisitCursor(it.visitedMs, it.id) }
                done = rows.size < 200
            } else {
                val result = browser.store.history.days(next, query.trim(), 200u, offset)
                visits = visits + result.days.flatMap { it.visits }
                next = result.next
                done = result.next == null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    val retry: () -> Unit = {
        failed = false
        scope.launch { more() }
    }
    val synced = remember(profile, query) { syncedHistory(profile, query) }
    val explicitlySynced = remember(cloudView, query) {
        val filter = query.trim()
        val rows = cloudView?.optJSONArray("rows")
        (0 until (rows?.length() ?: 0)).mapNotNull { index ->
            val row = rows?.optJSONObject(index) ?: return@mapNotNull null
            val url = row.optString("url")
            val title = row.optString("title")
            val time = row.optLong("visited_at_ms")
            if (time <= 0L || !(url.contains(filter, ignoreCase = true) || title.contains(filter, ignoreCase = true))) null
            else SyncedHistoryEntry(url, title, time)
        }
    }
    val days = remember(visits, synced, done, explicitlySynced) {
        mergeHistoryDays(visits, synced, done, explicitlySynced)
    }
    val syncRevision by browser.orloBrowserData.revision.collectAsState()
    LaunchedEffect(cloud, revision, syncRevision) {
        if (cloud == null) return@LaunchedEffect
        cloudView = try {
            cloud.cached()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun keepDeletion(write: suspend () -> JSONObject): Boolean = try {
        cloudView = browser.orloBrowserData.editHistory(write)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        browser.notice(orloText(R.string.orlo_history_sync_remove_failed))
        false
    }
    val list = rememberLazyListState()
    LaunchedEffect(query, revision, nativeProfile, privateMode) {
        if (query.isNotEmpty()) delay(150)
        more()
    }
    LaunchedEffect(query) {
        if (list.firstVisibleItemIndex > 0) list.scrollToItem(0)
    }
    LaunchedEffect(list, query, revision, nativeProfile, privateMode) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index to list.layoutInfo.totalItemsCount }
            .collect { (last, total) -> if (last != null && last >= total - 10) more() }
    }
    if (days.isEmpty()) {
        when {
            failed -> EmptyState(ArdiaSymbols.exclamationmarkTriangleFill, orloText(R.string.orlo_couldn_t_load_history_7005d8), action = { FilledTonalButton(onClick = retry) { Text(orloText(R.string.orlo_try_again_df0fe9)) } })
            done -> EmptyState(ArdiaSymbols.clockArrowCirclepath, if (query.isBlank()) orloText(R.string.orlo_no_history_aa51a8) else orloText(R.string.orlo_no_results_ed805f), if (query.isBlank()) orloText(R.string.orlo_pages_you_visit_show_up_here_0fb0d3) else orloText(R.string.orlo_nothing_matches_a189c3, query.trim()))
        }
        return
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
        days.forEach { day ->
            item(key = "day-${day.dayStartMs}") { SectionHeader(dayTitle(day.dayStartMs)) }
            items(day.entries, key = { it.key }) { entry ->
                val isSynced = entry is HistoryEntry.Synced
                val isOrlo = entry is HistoryEntry.Volta
                Box {
                    ListItemRow(
                        leading = { Favicon(null, entry.url, 24.dp) },
                        headline = entry.title.ifBlank { entry.url },
                        supporting = when {
                            isOrlo -> listOf(shownHost(entry.url), orloText(R.string.orlo_history_sync_source)).joinToString(" · ")
                            isSynced -> listOfNotNull(shownHost(entry.url), profile?.name).joinToString(" · ")
                            else -> shownHost(entry.url)
                        },
                        trailing = clock(entry.atMs),
                        onClick = {
                            if (isSynced) openSyncedLink(browser, profile, entry.url, entry.title) else {
                                browser.closeLibrary()
                                browser.openTab(entry.url, TabOrigin.TYPED, isPrivate = false, sectionId = nativeProfile)
                            }
                        },
                        onLongClick = { menu = entry.key },
                    )
                    DropdownMenu(expanded = menu == entry.key, onDismissRequest = { menu = null }, shape = RoundedCornerShape(16.dp)) {
                        DropdownMenuItem(text = { Text(orloText(R.string.orlo_open_in_new_tab_35e74c)) }, leadingIcon = { Symbol(ArdiaSymbols.plus) }, onClick = {
                            menu = null
                            if (isSynced) openSyncedLink(browser, profile, entry.url, entry.title, select = false) else {
                                browser.openTab(entry.url, TabOrigin.TYPED, isPrivate = false, select = false, sectionId = nativeProfile)
                                browser.notice(orloText(R.string.orlo_opened_in_a_new_tab_d6f5c3))
                            }
                        })
                        DropdownMenuItem(text = { Text(orloText(R.string.orlo_copy_link_724e78)) }, leadingIcon = { Symbol(ArdiaSymbols.docOnDoc) }, onClick = {
                            menu = null
                            copyLink(context, entry.url)
                        })
                        if (entry is HistoryEntry.Local) {
                            val syncing = cloud != null && cloudView != null && entry.visit.spaceId == orloNativeSpace(nativeProfile)
                            DropdownMenuItem(
                                text = { Text(orloText(if (syncing) R.string.orlo_history_sync_remove else R.string.orlo_history_remove_local), color = scheme.error) },
                                leadingIcon = { Symbol(ArdiaSymbols.trash, tint = scheme.error) },
                                onClick = {
                                    menu = null
                                    scope.launch {
                                        if (syncing && cloud != null && !keepDeletion { cloud.eraseVisit(entry.visit) }) return@launch
                                        runCatching { browser.store.history.deleteVisits(listOf(entry.visit.id)) }
                                    }
                                },
                            )
                            DropdownMenuItem(text = { Text(orloText(
                                if (syncing) R.string.orlo_history_sync_remove_site else R.string.orlo_history_remove_site_local,
                            ), color = scheme.error) }, leadingIcon = { Symbol(ArdiaSymbols.trash, tint = scheme.error) }, onClick = {
                                menu = null
                                scope.launch {
                                    if (syncing && cloud != null && !keepDeletion { cloud.forget(entry.url, System.currentTimeMillis()) }) return@launch
                                    val localScope = if (isOrloBrowser() || cloudView != null) {
                                        entry.visit.spaceId?.let { HistoryScope.Space(it) } ?: HistoryScope.NoSpace
                                    } else HistoryScope.Everywhere
                                    runCatching { browser.store.history.deleteUrls(listOf(entry.url), localScope) }
                                }
                            })
                        } else if (isOrlo && cloud != null) {
                            DropdownMenuItem(
                                text = { Text(orloText(R.string.orlo_history_sync_remove_shared), color = scheme.error) },
                                leadingIcon = { Symbol(ArdiaSymbols.trash, tint = scheme.error) },
                                onClick = {
                                    menu = null
                                    scope.launch { keepDeletion { cloud.eraseSyncedVisit(entry.url, entry.atMs) } }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (failed) item(key = "history-failed") { LoadFailedRow(orloText(R.string.orlo_couldn_t_load_more_history_663368), retry) }
    }
}

private sealed interface BookmarkRow {
    val key: String

    data class Header(override val key: String, val title: String) : BookmarkRow
    data class SyncedItem(val item: ViewBookmark) : BookmarkRow {
        override val key: String get() = "synced-${item.key}"
    }
    data class LocalItem(val item: Bookmark) : BookmarkRow {
        override val key: String get() = "local-${item.id}"
    }
}

private fun localOrder(items: List<Bookmark>): List<Bookmark> = items.sortedWith(compareBy({ it.kind != BookmarkKind.FOLDER }, { it.position }))

@Composable
private fun BookmarkList(browser: Browser, query: String, folder: BookmarkFolderRef?, nativeProfile: String?, privateMode: Boolean, onFolder: (BookmarkFolderRef) -> Unit) {
    val context = LocalContext.current
    val revision by browser.store.bookmarkRevision.collectAsState()
    val legacy = rememberLibraryProfile(browser)
    val profile = legacy.takeIf { nativeProfile == null && !privateMode }
    val syncedRoots = profile?.bookmarks.orEmpty()
    val scheme = MaterialTheme.colorScheme
    val bookmarkActions = rememberCoroutineScope()
    var menu by remember(nativeProfile, privateMode) { mutableStateOf<String?>(null) }
    val localFolder = (folder as? BookmarkFolderRef.Local)?.bookmark
    val needsLocal = folder !is BookmarkFolderRef.Synced
    var attempt by remember { mutableStateOf(0) }
    var local by remember(query, localFolder?.id, revision, nativeProfile, privateMode) { mutableStateOf<List<Bookmark>?>(null) }
    var failed by remember(query, localFolder?.id, revision, nativeProfile, privateMode) { mutableStateOf(false) }
    LaunchedEffect(query, localFolder?.id, revision, attempt, needsLocal, nativeProfile, privateMode) {
        if (!needsLocal) return@LaunchedEffect
        if (query.isNotBlank()) delay(150)
        runCatching {
            val bookmarks = browser.store.bookmarks
            when {
                isOrloBrowser() && privateMode -> emptyList()
                query.isNotBlank() && isOrloBrowser() -> bookmarks.searchOrloProfile(query.trim(), nativeProfile, 100u)
                query.isNotBlank() -> localBookmarkMatches(bookmarks, query)
                localFolder != null -> bookmarks.children(localFolder.spaceId, localFolder.id)
                isOrloBrowser() -> {
                    val scoped = bookmarks.children(orloNativeSpace(nativeProfile), null)
                    if (nativeProfile == null) scoped + bookmarks.children(null, null) else scoped
                }
                else -> bookmarks.children(null, null)
            }
        }.onSuccess {
            local = it
            failed = false
        }.onFailure { failed = true }
    }
    val retry: () -> Unit = {
        failed = false
        attempt++
    }
    val rows = remember(query, folder, syncedRoots, local) {
        val syncedUrls = syncedBookmarkUrls(syncedRoots)
        fun withoutSynced(items: List<Bookmark>) = items.filter { it.kind == BookmarkKind.FOLDER || it.url?.let(syncedUrls::contains) != true }
        buildList<BookmarkRow> {
            when {
                query.isNotBlank() -> {
                    syncedBookmarkMatches(syncedRoots, query).forEach { add(BookmarkRow.SyncedItem(it)) }
                    withoutSynced(local.orEmpty()).forEach { add(BookmarkRow.LocalItem(it)) }
                }
                folder is BookmarkFolderRef.Synced -> findSyncedFolder(syncedRoots, folder.key)?.children.orEmpty().forEach { add(BookmarkRow.SyncedItem(it)) }
                folder is BookmarkFolderRef.Local -> localOrder(local.orEmpty()).forEach { add(BookmarkRow.LocalItem(it)) }
                else -> {
                    val groups = syncedBookmarkGroups(syncedRoots)
                    groups.forEach { group ->
                        group.title?.let { add(BookmarkRow.Header("header-${group.key}", it)) }
                        group.items.forEach { add(BookmarkRow.SyncedItem(it)) }
                    }
                    val phone = localOrder(withoutSynced(local.orEmpty()))
                    if (groups.isNotEmpty() && phone.isNotEmpty()) add(BookmarkRow.Header("header-local", orloText(R.string.orlo_on_this_phone_13f0c3)))
                    phone.forEach { add(BookmarkRow.LocalItem(it)) }
                }
            }
        }
    }
    val loadFailed = failed && needsLocal
    val waiting = needsLocal && local == null && !failed
    if (rows.isEmpty()) {
        when {
            waiting -> Unit
            loadFailed -> EmptyState(ArdiaSymbols.exclamationmarkTriangleFill, orloText(R.string.orlo_couldn_t_load_bookmarks_5d629c), action = { FilledTonalButton(onClick = retry) { Text(orloText(R.string.orlo_try_again_df0fe9)) } })
            else -> EmptyState(ArdiaSymbols.star, if (query.isNotBlank()) orloText(R.string.orlo_no_results_ed805f) else if (folder != null) orloText(R.string.orlo_empty_folder_f503ef) else orloText(R.string.orlo_no_bookmarks_cae3e0), if (query.isBlank() && folder == null) orloText(R.string.orlo_pages_you_bookmark_show_up_here_f5b083) else null)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
        items(rows, key = { it.key }) { row ->
            when (row) {
                is BookmarkRow.Header -> SectionHeader(row.title)
                is BookmarkRow.SyncedItem -> {
                    val item = row.item
                    val url = item.url
                    if (url == null) {
                        val title = item.title.ifBlank { orloText(R.string.orlo_untitled_folder_c25ba4) }
                        ListItemRow(
                            leading = { Symbol(ArdiaSymbols.folderFill, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                            headline = title,
                            onClick = { onFolder(BookmarkFolderRef.Synced(item.key, title)) },
                        )
                    } else {
                        ListItemRow(
                            leading = { Favicon(null, url, 24.dp) },
                            headline = remoteTitle(item.title, url),
                            supporting = shownHost(url),
                            onClick = { openSyncedLink(browser, profile, url, item.title) },
                            onLongClick = {
                                copyLink(context, url)
                                browser.notice(orloText(R.string.orlo_link_copied_93f102))
                            },
                        )
                    }
                }
                is BookmarkRow.LocalItem -> {
                    val item = row.item
                    val url = item.url
                    if (item.kind == BookmarkKind.FOLDER) {
                        ListItemRow(
                            leading = { Symbol(ArdiaSymbols.folderFill, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                            headline = item.title.ifBlank { orloText(R.string.orlo_untitled_folder_c25ba4) },
                            onClick = { onFolder(BookmarkFolderRef.Local(item)) },
                        )
                    } else if (url != null) {
                        val copy = {
                            copyLink(context, url)
                            browser.notice(orloText(R.string.orlo_link_copied_93f102))
                        }
                        Box {
                            ListItemRow(
                                leading = { Favicon(null, url, 24.dp) },
                                headline = item.title.ifBlank { url },
                                supporting = shownHost(url),
                                onClick = {
                                    browser.closeLibrary()
                                    browser.openTab(url, TabOrigin.TYPED, isPrivate = false, sectionId = nativeProfile)
                                },
                                onLongClick = { if (isOrloBrowser() && !privateMode) menu = item.id else copy() },
                            )
                            DropdownMenu(expanded = menu == item.id, onDismissRequest = { menu = null }) {
                                DropdownMenuItem(text = { Text(orloText(R.string.orlo_copy_link_724e78)) }, onClick = {
                                    menu = null
                                    copy()
                                })
                                DropdownMenuItem(text = {
                                    Text(orloText(R.string.orlo_browser_data_remove_bookmark), color = scheme.error)
                                }, onClick = {
                                    menu = null
                                    bookmarkActions.launch {
                                        if (browser.incognito.value) return@launch
                                        try {
                                            check(browser.store.bookmarks.removeOrloBookmark(item.id, nativeProfile, item.spaceId == null, false))
                                            if (item.spaceId != null) browser.orloBrowserData.edited()
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            browser.notice(orloText(R.string.orlo_browser_data_failed))
                                        }
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
        if (loadFailed) item(key = "bookmarks-failed") { LoadFailedRow(orloText(R.string.orlo_couldn_t_load_bookmarks_on_this_phone_bae8a8), retry) }
    }
}

@Composable
private fun DownloadList(browser: Browser, confirmDeleteAll: Boolean, onConfirmed: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val revision by browser.store.downloadRevision.collectAsState()
    val running by browser.downloads.active.collectAsState()
    var records by remember(revision) { mutableStateOf<List<DownloadRecord>?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) {
        records = runCatching { browser.store.downloads.list(500u) }.getOrDefault(emptyList())
    }
    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = onConfirmed,
            title = { Text(orloText(R.string.orlo_delete_all_downloads_788a18)) },
            text = { Text(orloText(R.string.orlo_they_re_removed_from_this_list_files_stay_in_your_do_dc304d)) },
            confirmButton = {
                TextButton(onClick = {
                    onConfirmed()
                    val ids = records.orEmpty().map { it.id }
                    scope.launch { runCatching { browser.store.downloads.remove(ids) } }
                }) { Text(orloText(R.string.orlo_delete_all_ef85af), color = scheme.error) }
            },
            dismissButton = { TextButton(onClick = onConfirmed) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
    }
    val finished = records.orEmpty().filter { it.state != DownloadState.RUNNING }
    if (records != null && finished.isEmpty() && running.isEmpty()) {
        EmptyState(ArdiaSymbols.arrowDownCircleFill, orloText(R.string.orlo_no_downloads_794c5a), orloText(R.string.orlo_files_you_download_show_up_here_92a4be))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (running.isNotEmpty()) {
            item(key = "running") { SectionHeader(orloText(R.string.orlo_in_progress_b4cc4b)) }
            items(running, key = { "running-${it.id}" }) { progress ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(progress.fileName, modifier = Modifier.weight(1f), style = MaterialType.bodyLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        BarIconButton(ArdiaSymbols.xmark, orloText(R.string.orlo_cancel_download_c0c05b), { browser.downloads.cancel(progress.id) })
                    }
                    val fraction = progress.fraction
                    if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
        val failed = finished.filter { it.state == DownloadState.FAILED || it.state == DownloadState.CANCELLED }
        val done = finished.filter { it.state == DownloadState.FINISHED }
        if (failed.isNotEmpty()) {
            item(key = "failed") { SectionHeader(orloText(R.string.orlo_failed_downloads_1d04f4)) }
            items(failed, key = { it.id }) { record ->
                ListItemRow(
                    leading = { Symbol(ArdiaSymbols.exclamationmarkTriangleFill, tint = scheme.error) },
                    headline = record.fileName,
                    supporting = shownHost(record.sourceUrl),
                    onClick = { },
                    onLongClick = { scope.launch { runCatching { browser.store.downloads.remove(listOf(record.id)) } } },
                    trailingContent = {
                        FilledTonalButton(onClick = {
                            browser.openTab(record.sourceUrl, TabOrigin.TYPED, isPrivate = false, select = false)
                            scope.launch { runCatching { browser.store.downloads.remove(listOf(record.id)) } }
                        }) { Text(orloText(R.string.orlo_retry_942087)) }
                    },
                )
            }
        }
        if (done.isNotEmpty()) {
            item(key = "done") { SectionHeader(orloText(R.string.orlo_downloaded_files_324421)) }
            items(done, key = { it.id }) { record ->
                ListItemRow(
                    leading = { Symbol(ArdiaSymbols.docText, tint = scheme.onSurfaceVariant) },
                    headline = record.fileName,
                    supporting = listOfNotNull(shownHost(record.sourceUrl), record.receivedBytes.takeIf { it > 0 }?.let { android.text.format.Formatter.formatShortFileSize(context, it) }).joinToString(" · "),
                    trailing = record.finishedMs?.let { DateUtils.getRelativeTimeSpanString(it).toString() },
                    onClick = {
                        val uri = browser.downloads.locate(record.fileName)
                        if (uri == null) browser.notice(orloText(R.string.orlo_this_file_isn_t_in_downloads_anymore_9de181)) else {
                            val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, record.mimeType ?: context.contentResolver.getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(open) }.onFailure { browser.notice(orloText(R.string.orlo_no_app_can_open_this_file_c6c7a5)) }
                        }
                    },
                    onLongClick = { scope.launch { runCatching { browser.store.downloads.remove(listOf(record.id)) } } },
                )
            }
        }
    }
}

@Composable
fun ArchiveScreen(browser: Browser) {
    val scheme = MaterialTheme.colorScheme
    val snapshot by browser.snapshot.collectAsState()
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val tabs = remember(snapshot.revision, query) { mutableStateListOf<Tab>() }
    var cursor by remember(snapshot.revision, query) { mutableStateOf<ArchiveCursor?>(null) }
    var done by remember(snapshot.revision, query) { mutableStateOf(false) }
    var loading by remember(snapshot.revision, query) { mutableStateOf(false) }
    suspend fun more() {
        if (done || loading) return
        loading = true
        val page = runCatching { browser.store.tabs.archivePage(cursor, query.trim(), null, 100u) }.getOrDefault(emptyList())
        loading = false
        tabs.addAll(page)
        cursor = page.lastOrNull()?.let { ArchiveCursor(it.archivedAtMs ?: 0L, it.id) }
        done = page.size < 100
    }
    LaunchedEffect(snapshot.revision, query) {
        if (query.isNotEmpty()) delay(150)
        more()
    }
    BackHandler { if (searching) { searching = false; query = "" } else browser.closeArchive() }
    Column(Modifier.fillMaxSize().background(scheme.surface).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().height(Bar.topAppBar).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarIconButton(ArdiaSymbols.arrowRight, orloText(R.string.orlo_close_archive_20083e), { if (searching) { searching = false; query = "" } else browser.closeArchive() }, flipped = true, tint = scheme.onSurface)
            if (searching) {
                Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(orloText(R.string.orlo_search_archive_85e76c), style = MaterialType.bodyLarge, color = scheme.onSurfaceVariant)
                    BasicTextField(query, { query = it }, singleLine = true, textStyle = MaterialType.bodyLarge.copy(color = scheme.onSurface), cursorBrush = SolidColor(scheme.primary), modifier = Modifier.fillMaxWidth())
                }
            } else {
                Text(orloText(R.string.orlo_archive_66f480), modifier = Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialType.titleLarge, color = scheme.onSurface)
                BarIconButton(ArdiaSymbols.magnifyingglass, orloText(R.string.orlo_search_49c266), { searching = true })
                Box {
                    var menu by remember { mutableStateOf(false) }
                    BarIconButton(ArdiaSymbols.ellipsis, orloText(R.string.orlo_more_d47d7c), { menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(16.dp)) {
                        DropdownMenuItem(text = { Text(orloText(R.string.orlo_clear_archive_4e7394), color = scheme.error) }, leadingIcon = { Symbol(ArdiaSymbols.trash, tint = scheme.error) }, onClick = { menu = false; confirmClear = true })
                    }
                }
            }
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text(orloText(R.string.orlo_clear_archive_4862bd)) },
                text = { Text(orloText(R.string.orlo_every_archived_tab_is_deleted_a14729)) },
                confirmButton = { TextButton(onClick = { confirmClear = false; browser.clearArchive() }) { Text(orloText(R.string.orlo_clear_83b12c), color = scheme.error) } },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(orloText(R.string.orlo_cancel_19766e)) } },
            )
        }
        if (tabs.isEmpty() && !loading) {
            EmptyState(ArdiaSymbols.archivebox, if (query.isBlank()) orloText(R.string.orlo_archive_is_empty_bf6b1d) else orloText(R.string.orlo_no_results_ed805f), if (query.isBlank()) orloText(R.string.orlo_tabs_you_haven_t_used_for_a_while_move_here_446caf) else null)
            return@Column
        }
        val list = rememberLazyListState()
        LaunchedEffect(list) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index to list.layoutInfo.totalItemsCount }
                .collect { (last, total) -> if (last != null && last >= total - 10) more() }
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
            archiveRows(tabs, browser)
        }
    }
}

private fun LazyListScope.archiveRows(tabs: List<Tab>, browser: Browser) {
    var lastDay: Long? = null
    tabs.forEach { tab ->
        val at = tab.archivedAtMs ?: tab.lastActiveMs
        val day = localDayStart(at)
        if (day != lastDay) {
            lastDay = day
            item(key = "archive-day-$day") { SectionHeader(dayTitle(day)) }
        }
        item(key = "archive-${tab.id}") {
            ListItemRow(
                leading = { Favicon(tab.faviconUrl, tab.url, 24.dp) },
                headline = tab.title.ifBlank { tab.url },
                supporting = shownHost(tab.url),
                onClick = { browser.restoreArchived(tab.id) },
                onLongClick = { browser.deleteArchived(listOf(tab.id)) },
            )
        }
    }
}

private fun isOrloBrowser() = BuildConfig.APPLICATION_ID == OrloSyncServer.APP_ID
