package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloText
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ardia.android.browse.AddressBarPosition
import com.ardia.android.browse.Browser
import com.ardia.android.reading.PinchPageHost
import com.ardia.android.theme.MaterialType
import com.ardia.browser.Page
import com.ardia.browser.PageSecurity
import com.ardia.browser.PageState
import com.ardia.browser.ScrollDirection
import com.ardia.phone.PageFrame
import com.ardia.design.ArdiaSymbols
import com.ardia.mobile.SettingKey
import com.ardia.mobile.SettingValue
import com.ardia.mobile.displayUrl

internal fun shouldFoldToolbar(
    enabled: Boolean,
    finding: Boolean,
    direction: ScrollDirection,
    atTop: Boolean,
    scrollRevision: Long,
    expandedAt: Long?,
): Boolean = enabled && !finding && direction == ScrollDirection.Down && !atTop && expandedAt != scrollRevision

internal data class ToolbarFold(val collapsed: Boolean, val expand: () -> Unit)

@Composable
internal fun rememberToolbarFold(browser: Browser, page: Page?): ToolbarFold {
    val tab by browser.selectedTab.collectAsState()
    val settings by browser.store.settingValues.collectAsState()
    val finding by browser.finding.collectAsState()
    val state = page?.state?.collectAsState()?.value ?: PageState()
    val scrolled = page?.scrollRevision?.collectAsState()?.value ?: 0L
    var expandedAt by remember(tab?.id) { mutableStateOf<Long?>(null) }
    val enabled = (settings[SettingKey.COLLAPSE_BOTTOM_BAR] as? SettingValue.Bool)?.v1 ?: true
    return ToolbarFold(
        shouldFoldToolbar(enabled, finding, state.scrollDirection, state.isScrolledToTop, scrolled, expandedAt),
        { expandedAt = scrolled },
    )
}

@Composable
internal fun PageLayer(browser: Browser, page: Page?, toolbar: ToolbarFold) {
    val scheme = MaterialTheme.colorScheme
    val state = page?.state?.collectAsState()?.value ?: PageState()
    val fullscreen = page?.fullscreen?.collectAsState()?.value
    val tone = state.themeColor ?: state.backgroundColor
    val position by browser.addressBar.position.collectAsState()
    val reservedTop by animateDpAsState(
        targetValue = (if (toolbar.collapsed) Bar.pillHeight else Bar.height) + Bar.inset * 2,
        animationSpec = tween(300, easing = Emphasized),
        label = "toolbarTopInset",
    )
    Box(Modifier.fillMaxSize().background(scheme.surface)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(tone?.let { Color(it) } ?: scheme.surface))
            if (position == AddressBarPosition.Top && fullscreen == null) {
                Box(Modifier.fillMaxWidth().height(reservedTop))
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                val settings by browser.store.settingValues.collectAsState()
                val swipe = swipeModeOf((settings[SettingKey.SWIPE_NAVIGATION] as? SettingValue.Text)?.v1)
                if (page != null) key(page.id) { PinchPageHost(page, browser.reading, swipe, browser::showDeck) }
            }
        }
        if (fullscreen != null) {
            AndroidView(
                factory = { context -> FrameLayout(context).apply { setBackgroundColor(android.graphics.Color.BLACK) } },
                update = { host -> host.adopt(fullscreen.view) },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun PageHost(page: Page, swipeMode: String, onSwipedPastBack: () -> Unit) {
    val view by page.view.collectAsState()
    AndroidView(
        factory = { context -> PageFrame(context).apply { pullToRefresh = true } },
        update = { frame ->
            frame.page = page
            frame.swipeMode = swipeMode
            frame.onSwipedPastBack = onSwipedPastBack
            frame.show(view)
        },
        onRelease = { frame -> frame.release() },
        modifier = Modifier.fillMaxSize(),
    )
}

fun swipeModeOf(setting: String?): String = when (setting) {
    "anywhere" -> "anywhere"
    "disabled" -> "off"
    else -> "edges"
}

fun FrameLayout.adopt(view: View?) {
    if (view == null) {
        removeAllViews()
        return
    }
    if (view.parent === this && childCount == 1) return
    removeAllViews()
    (view.parent as? ViewGroup)?.removeView(view)
    addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
}

fun barModel(browser: Browser, state: PageState, tabUrl: String, tabFavicon: String?, isPrivate: Boolean, tabCount: Int): PageBarModel {
    val url = state.url ?: tabUrl
    val display = runCatching { displayUrl(url) }.getOrNull()
    val host = display?.hostUnicode?.takeIf { it.isNotEmpty() }?.removePrefix("www.") ?: shownHost(url)
    return PageBarModel(
        host = host.ifEmpty { url },
        iconUrl = state.faviconUrl ?: tabFavicon,
        pageUrl = url,
        isPrivate = isPrivate,
        insecure = state.security == PageSecurity.Insecure || state.security == PageSecurity.Mixed,
        tabCount = tabCount,
        canGoBack = state.canGoBack,
        canGoForward = state.canGoForward,
        progress = state.progress,
        loading = state.isLoading,
    )
}

@Composable
internal fun BrowsingBar(browser: Browser, page: Page?, toolbar: ToolbarFold) {
    val selected by browser.selectedTab.collectAsState()
    val tab = selected ?: return
    val snapshot by browser.snapshot.collectAsState()
    val finding by browser.finding.collectAsState()
    val position by browser.addressBar.position.collectAsState()
    val state = page?.state?.collectAsState()?.value ?: PageState(url = tab.url, title = tab.title)
    val fullscreen = page?.fullscreen?.collectAsState()?.value
    if (fullscreen != null) return
    val line = if (tab.isPrivate) snapshot.privates else snapshot.open.filter { !it.isPrivate }
    val model = barModel(browser, state, tab.url, tab.faviconUrl, tab.isPrivate, line.size)
    val recent = line.filter { it.id != tab.id }.sortedByDescending { it.lastActiveMs }.take(5).map { it.id to it.title.ifBlank { shownHost(it.url) } }
    Box(Modifier.fillMaxSize()) {
        BarPlace(position) {
            if (finding && page != null) {
                FindBar(page, onClose = browser::endFind)
            } else {
                FoldingPageBar(
                    collapsed = toolbar.collapsed,
                    position = position,
                    model = model,
                    bar = { modifier ->
                        PageBar(
                            model = model,
                            recentTabs = recent,
                            onTabs = browser::showDeck,
                            onPickTab = browser::showTab,
                            onNewTab = browser::newTab,
                            onCloseTab = { browser.closeTab(tab.id) },
                            onAddress = browser::editAddress,
                            onMenu = browser::openPageMenu,
                            onBack = { page?.goBack() },
                            onForward = { page?.goForward() },
                            onStep = browser::step,
                            onSwipeToTabs = browser::showDeck,
                            swipeDownToTabs = position == AddressBarPosition.Top,
                            modifier = modifier,
                        )
                    },
                    onExpand = toolbar.expand,
                    onMenu = browser::openPageMenu,
                )
            }
        }
    }
}

@Composable
fun FindBar(page: Page, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val result by page.find.collectAsState()
    var text by remember { mutableStateOf(result?.query ?: "") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BarSurface {
        BarIconButton(ArdiaSymbols.arrowRight, orloText(R.string.orlo_done_11a676), onClose, flipped = true, tint = scheme.onSurface)
        Row(
            modifier = Modifier
                .weight(1f)
                .height(Bar.field)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHigh)
                .padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Text(orloText(R.string.orlo_find_on_page_a8df32), style = MaterialType.bodyLarge, color = scheme.onSurfaceVariant)
                BasicTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        page.find(it)
                    },
                    singleLine = true,
                    textStyle = MaterialType.bodyLarge.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.secondary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { page.findNext() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            val found = result
            if (found != null && text.isNotEmpty()) {
                Text(
                    if (found.total == 0) "0/0" else "${found.activeIndex + 1}/${found.total}",
                    style = MaterialType.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            BarIconButton(ArdiaSymbols.chevronUp, orloText(R.string.orlo_previous_a57b08), { page.findPrevious() }, enabled = (result?.total ?: 0) > 0, width = 40.dp)
            BarIconButton(ArdiaSymbols.chevronDown, orloText(R.string.orlo_next_1ff57a), { page.findNext() }, enabled = (result?.total ?: 0) > 0, width = 40.dp)
        }
    }
}
