package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloText
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ardia.android.browse.Browser
import com.ardia.android.browse.LinkMenu
import com.ardia.android.reading.ReadingMenuRows
import com.ardia.android.theme.MaterialType
import com.ardia.browser.Page
import com.ardia.browser.PageRequest
import com.ardia.browser.PageState
import com.ardia.browser.PageZoom
import com.ardia.browser.PressTarget
import com.ardia.design.ArdiaSymbols
import com.ardia.mobile.Tab
import kotlinx.coroutines.launch

fun copyLink(context: Context, url: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(orloText(R.string.orlo_link_a6a32d), url))
}

fun shareLink(context: Context, url: String, title: String?) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        if (!title.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageMenuSheet(browser: Browser, tab: Tab, page: Page?) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val state = page?.state?.collectAsState()?.value ?: PageState(url = tab.url, title = tab.title)
    val url = state.url ?: tab.url
    val blocking by browser.blocking.overview.collectAsState()
    val dismiss: (() -> Unit) -> Unit = { then ->
        scope.launch { sheet.hide() }.invokeOnCompletion {
            browser.closePageMenu()
            then()
        }
    }
    var feedback by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = browser::closePageMenu,
        sheetState = sheet,
        containerColor = scheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        feedback ?: (state.title.ifBlank { tab.title }.ifBlank { shownHost(url) }),
                        style = if (feedback != null) MaterialType.titleMedium else MaterialType.bodyMedium,
                        color = if (feedback != null) scheme.primary else scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(shownHost(url), style = MaterialType.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1)
                }
                BarIconButton(ArdiaSymbols.chevronLeft, orloText(R.string.orlo_back_76900f), { page?.goBack() }, enabled = state.canGoBack)
                BarIconButton(ArdiaSymbols.chevronRight, orloText(R.string.orlo_forward_f1c65e), { page?.goForward() }, enabled = state.canGoForward)
                if (state.isLoading) {
                    BarIconButton(ArdiaSymbols.xmark, orloText(R.string.orlo_stop_loading_105b47), { page?.stop() })
                } else {
                    BarIconButton(ArdiaSymbols.arrowClockwise, orloText(R.string.orlo_reload_bdc090), { dismiss { page?.reload() } })
                }
                BarIconButton(ArdiaSymbols.star, orloText(R.string.orlo_add_to_bookmarks_d686cd), {
                    browser.addBookmark(tab)
                    feedback = orloText(R.string.orlo_bookmark_saved_9a83b3)
                }, enabled = !tab.isPrivate)
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TonalAction(ArdiaSymbols.docOnDoc, orloText(R.string.orlo_copy_link_724e78), Modifier.weight(1f)) {
                    copyLink(context, url)
                    feedback = orloText(R.string.orlo_link_copied_93f102)
                }
                TonalAction(ArdiaSymbols.squareAndArrowUp, orloText(R.string.orlo_share_29887a), Modifier.weight(1f)) {
                    dismiss { shareLink(context, url, state.title) }
                }
                TonalAction(ArdiaSymbols.textMagnifyingglass, orloText(R.string.orlo_find_822b2a), Modifier.weight(1f)) {
                    dismiss(browser::startFind)
                }
            }
            MenuGroup {
                MenuRow(ArdiaSymbols.plus, if (tab.isPrivate) orloText(R.string.orlo_new_incognito_tab_1f1be3) else orloText(R.string.orlo_new_tab_b2f8fd)) { dismiss(browser::newTab) }
                if (!tab.isPrivate) MenuRow(ArdiaSymbols.eyes, orloText(R.string.orlo_new_incognito_tab_1f1be3)) { dismiss(browser::newIncognitoTab) }
                if (blocking.isEnabled && page != null && com.ardia.browser.BrowserUrl.isWeb(url)) {
                    MenuSwitchRow(ArdiaSymbols.handRaisedFill, orloText(R.string.orlo_content_blockers_da8923), browser.blocking.blockersEnabled(url, tab.isPrivate)) { enabled ->
                        browser.blocking.setBlockersEnabled(url, enabled, tab.isPrivate)?.let { message ->
                            feedback = message
                            page.reload()
                        }
                    }
                }
                MenuSwitchRow(ArdiaSymbols.laptopcomputer, orloText(R.string.orlo_desktop_site_c0a65b), state.isDesktopSite) { page?.setDesktopSite(it) }
                ZoomRow(state.pageZoom, onOut = { page?.zoomOut() }, onIn = { page?.zoomIn() }, onReset = { page?.setPageZoom(1.0) })
                MenuRow(ArdiaSymbols.arrowUpForwardAppFill, orloText(R.string.orlo_open_in_app_0c8bf6)) { dismiss { browser.openExternally(url) } }
                ReadingMenuRows(browser.reading, page, dismiss)
            }
            MenuGroup {
                MenuRow(ArdiaSymbols.clockArrowCirclepath, orloText(R.string.orlo_history_0e7696)) { dismiss { browser.openLibrary(com.ardia.android.browse.LibrarySection.History) } }
                MenuRow(ArdiaSymbols.folderFill, orloText(R.string.orlo_bookmarks_96316f)) { dismiss { browser.openLibrary(com.ardia.android.browse.LibrarySection.Bookmarks) } }
                if (!tab.isPrivate) {
                    MenuRow(ArdiaSymbols.link, orloText(R.string.orlo_save_link_f96d70), enabled = com.ardia.browser.BrowserUrl.isWeb(url)) {
                        feedback = if (browser.savePageLink(tab.id, url, state.title.ifBlank { tab.title })) orloText(R.string.orlo_link_saved_1bc3b3) else orloText(R.string.orlo_couldn_t_save_link_5e3bf7)
                    }
                    MenuRow(ArdiaSymbols.folderFill, orloText(R.string.orlo_saved_links_527bc6)) { dismiss(browser::openSavedLinks) }
                }
                MenuRow(ArdiaSymbols.arrowDownCircleFill, orloText(R.string.orlo_downloads_d5fdc1)) { dismiss { browser.openLibrary(com.ardia.android.browse.LibrarySection.Downloads) } }
                MenuRow(ArdiaSymbols.gearshape, orloText(R.string.orlo_settings_74a883)) { dismiss(browser::openSettings) }
            }
        }
    }
}

@Composable
private fun TonalAction(vector: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = modifier.heightIn(min = 72.dp), shape = RoundedCornerShape(20.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Symbol(vector, size = 22.dp)
            Text(label, style = MaterialType.labelMedium, maxLines = 1)
        }
    }
}

@Composable
fun MenuGroup(content: @Composable () -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) { content() }
}

@Composable
fun MenuRow(vector: ImageVector, title: String, tint: Color = MaterialTheme.colorScheme.onSurface, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Symbol(vector, tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
        Text(title, style = MaterialType.bodyLarge, color = if (enabled) tint else tint.copy(alpha = 0.38f))
    }
}

@Composable
private fun MenuSwitchRow(vector: ImageVector, title: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!on) }
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Symbol(vector, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, modifier = Modifier.weight(1f), style = MaterialType.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
private fun ZoomRow(zoom: Double, onOut: () -> Unit, onIn: () -> Unit, onReset: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Symbol(ArdiaSymbols.textformatSize, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(orloText(R.string.orlo_zoom_509c51), modifier = Modifier.weight(1f).padding(start = 8.dp), style = MaterialType.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        BarIconButton(ArdiaSymbols.textformatSizeSmaller, orloText(R.string.orlo_zoom_out_24649e), onOut, enabled = PageZoom.previous(zoom) != null)
        TextButton(onClick = onReset) { Text("${(zoom * 100).toInt()}%", style = MaterialType.labelLarge) }
        BarIconButton(ArdiaSymbols.textformatSizeLarger, orloText(R.string.orlo_zoom_in_5a982c), onIn, enabled = PageZoom.next(zoom) != null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkMenuSheet(browser: Browser, menu: LinkMenu) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val target = menu.target
    val link = when (target) {
        is PressTarget.Link -> target.url
        is PressTarget.Image -> target.linkUrl
    }
    val privately = browser.tab(menu.tabId)?.isPrivate == true
    ModalBottomSheet(onDismissRequest = browser::dismissLinkMenu, containerColor = scheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                (target as? PressTarget.Link)?.text?.takeIf { it.isNotBlank() } ?: link ?: target.url,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialType.titleSmall,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            MenuGroup {
                if (link != null) {
                    MenuRow(ArdiaSymbols.plus, if (privately) orloText(R.string.orlo_open_in_new_incognito_tab_94d88a) else orloText(R.string.orlo_open_in_new_tab_35e74c)) { browser.openLink(link, privately, background = true) }
                    if (!privately) MenuRow(ArdiaSymbols.eyes, orloText(R.string.orlo_open_in_incognito_tab_7df212)) { browser.openLink(link, true, background = false) }
                    MenuRow(ArdiaSymbols.docOnDoc, orloText(R.string.orlo_copy_link_724e78)) {
                        copyLink(context, link)
                        browser.dismissLinkMenu()
                    }
                    MenuRow(ArdiaSymbols.squareAndArrowUp, orloText(R.string.orlo_share_link_6480bb)) {
                        browser.dismissLinkMenu()
                        shareLink(context, link, null)
                    }
                }
                if (target is PressTarget.Image) {
                    MenuRow(ArdiaSymbols.globe, orloText(R.string.orlo_open_image_in_new_tab_66d3bb)) { browser.openLink(target.url, privately, background = true) }
                    MenuRow(ArdiaSymbols.arrowDownCircleFill, orloText(R.string.orlo_download_image_8fc231)) {
                        browser.dismissLinkMenu()
                        browser.pageOf(menu.tabId)?.download(target.url)
                    }
                    MenuRow(ArdiaSymbols.docOnDoc, orloText(R.string.orlo_copy_image_link_c03da7)) {
                        copyLink(context, target.url)
                        browser.dismissLinkMenu()
                    }
                }
            }
        }
    }
}

@Composable
fun PageRequestDialog(request: PageRequest, onChooseFiles: (PageRequest) -> Unit) {
    val context = LocalContext.current
    val title = remember(request.id) { runCatching { request.title(context) }.getOrDefault(request.host) }
    when (val kind = request.kind) {
        is PageRequest.Kind.Alert -> AlertDialog(
            onDismissRequest = request::dismiss,
            title = { Text(title) },
            text = { Text(kind.message) },
            confirmButton = { TextButton(onClick = { request.answer(PageRequest.Answer.Accepted) }) { Text("OK") } },
        )
        is PageRequest.Kind.Confirm -> AlertDialog(
            onDismissRequest = request::dismiss,
            title = { Text(title) },
            text = { Text(kind.message) },
            confirmButton = { TextButton(onClick = { request.answer(PageRequest.Answer.Accepted) }) { Text("OK") } },
            dismissButton = { TextButton(onClick = request::dismiss) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
        is PageRequest.Kind.Prompt -> {
            var text by remember(request.id) { mutableStateOf(kind.defaultText) }
            AlertDialog(
                onDismissRequest = request::dismiss,
                title = { Text(title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (kind.message.isNotBlank()) Text(kind.message)
                        OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true)
                    }
                },
                confirmButton = { TextButton(onClick = { request.answer(PageRequest.Answer.Text(text)) }) { Text("OK") } },
                dismissButton = { TextButton(onClick = request::dismiss) { Text(orloText(R.string.orlo_cancel_19766e)) } },
            )
        }
        is PageRequest.Kind.HttpAuthentication -> {
            var user by remember(request.id) { mutableStateOf("") }
            var password by remember(request.id) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = request::dismiss,
                title = { Text(title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        runCatching { request.message(context) }.getOrNull()?.let { Text(it) }
                        OutlinedTextField(value = user, onValueChange = { user = it }, singleLine = true, label = { Text(orloText(R.string.orlo_username_e3b89e)) })
                        OutlinedTextField(value = password, onValueChange = { password = it }, singleLine = true, label = { Text(orloText(R.string.orlo_password_e7cf3e)) }, visualTransformation = PasswordVisualTransformation())
                    }
                },
                confirmButton = { TextButton(onClick = { request.answer(PageRequest.Answer.Credential(user, password)) }) { Text(orloText(R.string.orlo_sign_in_bcc0bc)) } },
                dismissButton = { TextButton(onClick = request::dismiss) { Text(orloText(R.string.orlo_cancel_19766e)) } },
            )
        }
        is PageRequest.Kind.Permission -> AlertDialog(
            onDismissRequest = request::dismiss,
            title = { Text(title) },
            confirmButton = { TextButton(onClick = { request.answer(PageRequest.Answer.Accepted) }) { Text(orloText(R.string.orlo_allow_e213c1)) } },
            dismissButton = { TextButton(onClick = request::dismiss) { Text(orloText(R.string.orlo_don_t_allow_5e0170)) } },
        )
        is PageRequest.Kind.OpenExternal -> AlertDialog(
            onDismissRequest = request::dismiss,
            title = { Text(title) },
            confirmButton = { TextButton(onClick = { request.answer(PageRequest.Answer.Accepted) }) { Text(orloText(R.string.orlo_open_ed077f)) } },
            dismissButton = { TextButton(onClick = request::dismiss) { Text(orloText(R.string.orlo_cancel_19766e)) } },
        )
        is PageRequest.Kind.FileChooser -> androidx.compose.runtime.LaunchedEffect(request.id) { onChooseFiles(request) }
    }
}
