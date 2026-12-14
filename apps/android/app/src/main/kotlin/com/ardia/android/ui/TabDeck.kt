package com.ardia.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ardia.android.browse.Browser
import com.ardia.android.browse.LibrarySection
import com.ardia.android.browse.parseTone
import com.ardia.android.theme.MaterialType
import com.ardia.design.ArdiaSymbols
import com.ardia.mobile.Tab
import kotlinx.coroutines.launch

internal data class DeckGeometry(val cardWidth: Float, val cardHeight: Float, val sideInset: Float) {
    companion object {
        fun of(width: Float, height: Float): DeckGeometry {
            val safeWidth = width.coerceAtLeast(0f)
            val cardWidth = (safeWidth * 0.78f).coerceAtMost(400f)
            val cardHeight = (height - 72f).coerceIn(0f, cardWidth * 1.65f)
            return DeckGeometry(cardWidth, cardHeight, (safeWidth - cardWidth) / 2f)
        }
    }
}

internal fun deckStartPage(tabIds: List<String>, selectedId: String?): Int =
    selectedId?.let(tabIds::indexOf)?.takeIf { it >= 0 } ?: tabIds.lastIndex.coerceAtLeast(0)

@Composable
fun TabDeck(browser: Browser) {
    val scheme = MaterialTheme.colorScheme
    val incognito by browser.incognito.collectAsState()
    val snapshot by browser.snapshot.collectAsState()
    val pictureRevision by browser.pictures.revision.collectAsState()
    var query by remember(incognito) { mutableStateOf("") }
    val all = remember(snapshot, incognito) { browser.visibleTabs(incognito) }
    val needle = query.trim()
    val tabs = remember(all, needle) {
        if (needle.isEmpty()) all else all.filter {
            it.title.contains(needle, ignoreCase = true) || it.url.contains(needle, ignoreCase = true)
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(scheme.surface)
            .navigationBarsPadding()
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DeckTopBar(browser, incognito)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (tabs.isEmpty()) {
                DeckEmpty(
                    searching = needle.isNotEmpty(),
                    incognito = incognito,
                    onArchive = browser::openArchive,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
            } else {
                val g = DeckGeometry.of(maxWidth.value, maxHeight.value)
                key(incognito, needle, snapshot.selectedId) {
                    DeckCards(browser, tabs, g, snapshot.selectedId, pictureRevision)
                }
            }
        }
        DeckBar(
            incognito = incognito,
            query = query,
            onQuery = { query = it },
            privateCount = snapshot.privates.size,
            canReopen = snapshot.canReopen,
            onIncognito = browser::toggleDeckIncognito,
            onCloseIncognito = browser::closeIncognito,
            onNewTab = browser::newTab,
            onNewRegularTab = browser::newRegularTab,
            onNewIncognitoTab = browser::newIncognitoTab,
            onReopen = browser::reopenLastClosed,
            onCloseAll = browser::closeAll,
            modifier = Modifier
                .padding(start = Bar.edge, end = Bar.edge, bottom = Bar.inset)
                .widthIn(max = 640.dp),
        )
    }
}

@Composable
private fun DeckCards(browser: Browser, tabs: List<Tab>, g: DeckGeometry, selectedId: String?, pictureRevision: Long) {
    if (g.cardWidth <= 0f) return
    val pager = rememberPagerState(initialPage = deckStartPage(tabs.map { it.id }, selectedId)) { tabs.size }
    val haptics = LocalHapticFeedback.current
    HorizontalPager(
        state = pager,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = g.sideInset.dp),
        pageSize = PageSize.Fixed(g.cardWidth.dp),
        pageSpacing = 12.dp,
        key = { tabs[it].id },
        verticalAlignment = Alignment.CenterVertically,
    ) { index ->
        val tab = tabs[index]
        DeckCard(
            browser = browser,
            tab = tab,
            height = g.cardHeight.dp,
            pictureRevision = pictureRevision,
            active = tab.id == selectedId,
            onOpen = { browser.showTab(tab.id) },
            onClose = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                browser.closeTab(tab.id)
            },
        )
    }
}

@Composable
private fun DeckCard(
    browser: Browser,
    tab: Tab,
    height: Dp,
    pictureRevision: Long,
    active: Boolean,
    onOpen: () -> Unit,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val heightPx = with(LocalDensity.current) { height.toPx() }
    val shape = RoundedCornerShape(16.dp)
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    var lifted by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf(false) }
    var picture by remember(tab.id) { mutableStateOf<ImageBitmap?>(browser.pictures.cached(tab.id)) }
    LaunchedEffect(tab.snapshotFile, pictureRevision) {
        picture = browser.pictures.load(tab.id, tab.snapshotFile) ?: picture
    }
    val title = tab.title.ifBlank { shownHost(tab.url).ifBlank { "Untitled Tab" } }
    val tone = parseTone(tab.themeColor)?.let { Color(it) }
    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { translationY = lifted },
    ) {
        DeckHeader(tab, title, active, onOpen, onClose)
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(tone ?: scheme.surfaceContainerLow)
                .border(1.dp, if (active) scheme.primary else scheme.outlineVariant, shape)
                .clickable(role = Role.Button, onClickLabel = "Open Tab", onClick = onOpen)
                .semantics {
                    contentDescription = title
                    selected = active
                }
                .pointerInput(heightPx) {
                    if (heightPx <= 0f) return@pointerInput
                    fun settle(dismiss: Boolean) {
                        if (settling) return
                        settling = true
                        scope.launch {
                            if (dismiss) {
                                Animatable(lifted).animateTo(-heightPx * 1.5f, tween(180, easing = EmphasizedAccelerate)) { lifted = value }
                                close()
                            } else {
                                Animatable(lifted).animateTo(0f, spring(dampingRatio = Spring.DampingRatioNoBouncy)) { lifted = value }
                            }
                            lifted = 0f
                            settling = false
                        }
                    }
                    detectVerticalDragGestures(
                        onDragEnd = { settle(lifted < -heightPx * 0.22f) },
                        onDragCancel = { settle(false) },
                        onVerticalDrag = { change, amount ->
                            change.consume()
                            if (!settling) lifted = (lifted + amount).coerceAtMost(0f)
                        },
                    )
                },
        ) {
            val shown = picture
            if (shown != null) {
                Image(bitmap = shown, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
            } else {
                TabFace(tab, title, tone)
            }
        }
    }
}

@Composable
private fun DeckHeader(tab: Tab, title: String, active: Boolean, onOpen: () -> Unit, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .height(Bar.touchTarget)
                .clickable(role = Role.Button, onClickLabel = "Open Tab", onClick = onOpen)
                .padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (tab.isPrivate) {
                Box(Modifier.size(16.dp).clip(CircleShape).background(scheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                    Symbol(ArdiaSymbols.eyes, size = 12.dp, tint = scheme.onSurface)
                }
            } else {
                Favicon(tab.faviconUrl, tab.url, 16.dp)
            }
            Text(title, style = MaterialType.labelLarge, color = if (active) scheme.primary else scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BarIconButton(ArdiaSymbols.xmark, "Close Tab: $title", onClose)
    }
}

@Composable
fun TabFace(tab: Tab, title: String, tone: Color?) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(tone ?: scheme.surfaceContainerHigh, scheme.surfaceContainerLow))),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(16.dp)) {
            Favicon(tab.faviconUrl, tab.url, 40.dp)
            Text(title, style = MaterialType.titleSmall, color = scheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(shownHost(tab.url), style = MaterialType.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun DeckTopBar(browser: Browser, incognito: Boolean) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .height(Bar.topAppBar)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (incognito) "Incognito" else "Tabs",
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            style = MaterialType.titleMedium,
            color = scheme.onSurface,
            maxLines = 1,
        )
        Box {
            BarIconButton(ArdiaSymbols.ellipsis, "More", { menu = true }, modifier = Modifier.graphicsLayer { rotationZ = 90f })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(16.dp)) {
                DropdownMenuItem(text = { Text("Archive") }, leadingIcon = { Symbol(ArdiaSymbols.archivebox) }, onClick = { menu = false; browser.openArchive() })
                HorizontalDivider()
                DropdownMenuItem(text = { Text("History") }, leadingIcon = { Symbol(ArdiaSymbols.clockArrowCirclepath) }, onClick = { menu = false; browser.openLibrary(LibrarySection.History) })
                DropdownMenuItem(text = { Text("Bookmarks") }, leadingIcon = { Symbol(ArdiaSymbols.folderFill) }, onClick = { menu = false; browser.openLibrary(LibrarySection.Bookmarks) })
                DropdownMenuItem(text = { Text("Downloads") }, leadingIcon = { Symbol(ArdiaSymbols.arrowDownCircleFill) }, onClick = { menu = false; browser.openLibrary(LibrarySection.Downloads) })
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Symbol(ArdiaSymbols.gearshape) }, onClick = { menu = false; browser.openSettings() })
            }
        }
    }
}

@Composable
private fun DeckEmpty(searching: Boolean, incognito: Boolean, onArchive: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (searching) "No Results" else if (incognito) "No Incognito Tabs" else "No Open Tabs", style = MaterialType.titleLarge, color = scheme.onSurface, textAlign = TextAlign.Center)
        if (!searching) {
            Text(if (incognito) "Private tabs appear here only." else "Tabs you open appear here. Inactive tabs move to the Archive.", style = MaterialType.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
            if (!incognito) TextButton(onClick = onArchive) { Text("Open Archive", style = MaterialType.labelLarge, color = scheme.primary) }
        }
    }
}
