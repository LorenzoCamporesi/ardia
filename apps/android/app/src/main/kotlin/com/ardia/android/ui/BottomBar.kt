package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloQuantity
import com.ardia.android.orloText
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ardia.android.browse.AddressBarPosition
import com.ardia.design.ArdiaSymbols
import com.ardia.android.theme.MaterialType
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

fun tabCountLabel(count: Int): String = if (count > 99) "99+" else count.toString()

@Composable
internal fun BoxScope.BarPlace(position: AddressBarPosition, content: @Composable BoxScope.() -> Unit) {
    val top = position == AddressBarPosition.Top
    val anchor = if (top) Alignment.TopCenter else Alignment.BottomCenter
    Box(
        modifier = Modifier
            .align(anchor)
            .windowInsetsPadding(if (top) WindowInsets.statusBars else WindowInsets.navigationBars)
            .padding(start = Bar.edge, end = Bar.edge, top = if (top) Bar.inset else 0.dp, bottom = if (top) 0.dp else Bar.inset)
            .widthIn(max = 640.dp)
            .fillMaxWidth(),
        contentAlignment = anchor,
        content = content,
    )
}

@Composable
fun BarSurface(modifier: Modifier = Modifier, plain: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth().height(Bar.height),
        shape = CircleShape,
        color = if (plain) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = if (plain) 0.dp else 3.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxHeight().padding(horizontal = Bar.pad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Bar.gap),
            content = content,
        )
    }
}

@Composable
fun LoadWash(progress: Float, loading: Boolean, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(if (loading) progress.coerceIn(0.08f, 1f) else 0f, tween(if (loading) 250 else 350, easing = Emphasized), label = "wash")
    val tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    Box(modifier.drawBehind { if (shown > 0f) drawRect(tint, size = Size(size.width * shown, size.height)) })
}

data class PageBarModel(
    val host: String,
    val iconUrl: String?,
    val pageUrl: String?,
    val isPrivate: Boolean,
    val insecure: Boolean,
    val tabCount: Int,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val progress: Float,
    val loading: Boolean,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PageBar(
    model: PageBarModel,
    recentTabs: List<Pair<String, String>>,
    onTabs: () -> Unit,
    onPickTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onCloseTab: () -> Unit,
    onAddress: () -> Unit,
    onMenu: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onStep: (Int) -> Unit,
    onSwipeToTabs: () -> Unit,
    swipeDownToTabs: Boolean,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    var tabsMenu by remember { mutableStateOf(false) }
    val swipeAt = with(density) { 72.dp.toPx() }
    val upAt = with(density) { 36.dp.toPx() }
    BarSurface(
        modifier = modifier.pointerInput(swipeDownToTabs) {
            var travelled = 0f
            detectVerticalDragGestures(
                onDragStart = { travelled = 0f },
                onVerticalDrag = { _, amount -> travelled += amount },
                onDragEnd = { if ((if (swipeDownToTabs) travelled else -travelled) > upAt) onSwipeToTabs() },
            )
        },
    ) {
        Box {
            Box(
                modifier = Modifier
                    .size(Bar.touchTarget)
                    .clip(CircleShape)
                    .combinedClickable(
                        onClick = onTabs,
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            tabsMenu = true
                        },
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = false, radius = 20.dp),
                    )
                    .semantics { contentDescription = orloQuantity(R.plurals.orlo_tab_count_accessibility, model.tabCount, model.tabCount) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                        .height(20.dp)
                        .border(2.dp, scheme.onSurfaceVariant, RoundedCornerShape(4.dp))
                        .padding(horizontal = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(tabCountLabel(model.tabCount), style = MaterialType.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = tabsMenu, onDismissRequest = { tabsMenu = false }, shape = RoundedCornerShape(16.dp)) {
                recentTabs.forEach { (id, title) ->
                    DropdownMenuItem(text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = {
                        tabsMenu = false
                        onPickTab(id)
                    })
                }
                if (recentTabs.isNotEmpty()) HorizontalDivider()
                DropdownMenuItem(text = { Text(if (model.isPrivate) orloText(R.string.orlo_new_incognito_tab_1f1be3) else orloText(R.string.orlo_new_tab_b2f8fd)) }, leadingIcon = { Symbol(ArdiaSymbols.plus) }, onClick = {
                    tabsMenu = false
                    onNewTab()
                })
                DropdownMenuItem(text = { Text(orloText(R.string.orlo_close_tab_f27189)) }, leadingIcon = { Symbol(ArdiaSymbols.xmark) }, onClick = {
                    tabsMenu = false
                    onCloseTab()
                })
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .height(Bar.field)
                .offset { IntOffset(drag.value.roundToInt(), 0) }
                .clip(CircleShape)
                .background(scheme.surfaceContainerHigh)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val moved = drag.value
                            scope.launch {
                                if (abs(moved) > swipeAt) {
                                    onStep(if (moved < 0) 1 else -1)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                drag.animateTo(0f, tween(250, easing = Emphasized))
                            }
                        },
                        onDragCancel = { scope.launch { drag.animateTo(0f) } },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            scope.launch { drag.snapTo((drag.value + amount * 0.6f).coerceIn(-swipeAt * 1.6f, swipeAt * 1.6f)) }
                        },
                    )
                }
                .combinedClickable(
                    onClick = onAddress,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onMenu()
                    },
                )
                .semantics { contentDescription = orloText(R.string.orlo_address_1e8844, model.host) },
        ) {
            LoadWash(model.progress, model.loading, Modifier.matchParentSize())
            Row(
                modifier = Modifier.fillMaxHeight().padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AddressGlyph(model)
                Text(
                    model.host,
                    modifier = Modifier.weight(1f),
                    style = MaterialType.bodyLarge,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BarIconButton(ArdiaSymbols.ellipsis, orloText(R.string.orlo_page_menu_2b7757), onMenu, size = Bar.fieldIcon, modifier = Modifier.rotate(90f), width = 40.dp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            BarIconButton(ArdiaSymbols.chevronLeft, orloText(R.string.orlo_back_76900f), onBack, enabled = model.canGoBack, width = if (model.canGoForward) 40.dp else Bar.touchTarget)
            if (model.canGoForward) BarIconButton(ArdiaSymbols.chevronRight, orloText(R.string.orlo_forward_f1c65e), onForward, width = 40.dp)
        }
    }
}

@Composable
fun AddressGlyph(model: PageBarModel, size: androidx.compose.ui.unit.Dp = Bar.fieldIcon) {
    val scheme = MaterialTheme.colorScheme
    when {
        model.isPrivate -> Symbol(ArdiaSymbols.eyes, size = size + 4.dp, tint = scheme.onSurfaceVariant)
        model.insecure -> Symbol(ArdiaSymbols.lockOpenFill, size = size, tint = scheme.error)
        model.pageUrl != null -> Favicon(model.iconUrl, model.pageUrl, size)
        else -> Symbol(ArdiaSymbols.magnifyingglass, tint = scheme.onSurfaceVariant)
    }
}

@Composable
fun BarPill(model: PageBarModel, onExpand: () -> Unit, onMenu: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    Surface(
        modifier = modifier.height(Bar.pillHeight).widthIn(max = Bar.pillMaxWidth),
        shape = CircleShape,
        color = scheme.surfaceContainer,
        shadowElevation = 3.dp,
    ) {
        Box(
            Modifier
                .combinedClickableCompat(onClick = onExpand, onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMenu()
                })
                .semantics { contentDescription = orloText(R.string.orlo_show_toolbar_6db611, model.host) },
        ) {
            LoadWash(model.progress, model.loading, Modifier.matchParentSize())
            Row(
                modifier = Modifier.fillMaxHeight().padding(horizontal = Bar.pillSideInset),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AddressGlyph(model, Bar.pillIcon)
                Text(model.host, style = MaterialType.labelLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLongClick: (() -> Unit)? = null): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick)

internal fun toolbarFoldOriginY(position: AddressBarPosition): Float =
    if (position == AddressBarPosition.Top) 0f else 1f

@Composable
internal fun FoldingPageBar(
    collapsed: Boolean,
    position: AddressBarPosition,
    model: PageBarModel,
    bar: @Composable (Modifier) -> Unit,
    onExpand: () -> Unit,
    onMenu: () -> Unit,
) {
    val fold by animateFloatAsState(if (collapsed) 1f else 0f, tween(300, easing = Emphasized), label = "fold")
    val top = position == AddressBarPosition.Top
    val origin = androidx.compose.ui.graphics.TransformOrigin(0.5f, toolbarFoldOriginY(position))
    Box(contentAlignment = if (top) Alignment.TopCenter else Alignment.BottomCenter) {
        if (fold < 1f) {
            bar(
                Modifier.graphicsLayer {
                    val scale = 1f + (Bar.PILL_SCALE - 1f) * fold
                    scaleX = scale
                    scaleY = scale
                    alpha = 1f - fold
                    transformOrigin = origin
                },
            )
        }
        if (fold > 0f) {
            BarPill(
                model,
                onExpand,
                onMenu,
                Modifier.graphicsLayer {
                    val scale = 1f / Bar.PILL_SCALE + (1f - 1f / Bar.PILL_SCALE) * fold
                    scaleX = scale
                    scaleY = scale
                    alpha = fold
                    transformOrigin = origin
                },
            )
        }
    }
}

@Composable
fun DeckBar(
    incognito: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    privateCount: Int,
    canReopen: Boolean,
    onIncognito: () -> Unit,
    onCloseIncognito: () -> Unit,
    onNewTab: () -> Unit,
    onNewRegularTab: () -> Unit,
    onNewIncognitoTab: () -> Unit,
    onReopen: () -> Unit,
    onCloseAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    var incognitoMenu by remember { mutableStateOf(false) }
    var plusMenu by remember { mutableStateOf(false) }
    BarSurface(modifier) {
        Box {
            Box(
                Modifier
                    .size(Bar.touchTarget)
                    .clip(CircleShape)
                    .combinedClickable(
                        onClick = onIncognito,
                        onLongClick = if (privateCount > 0) ({
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            incognitoMenu = true
                        }) else null,
                    )
                    .semantics { contentDescription = orloText(if (incognito) R.string.orlo_incognito_on_d89c29 else R.string.orlo_incognito_off_844163) },
                contentAlignment = Alignment.Center,
            ) {
                Symbol(ArdiaSymbols.eyes, tint = if (incognito) scheme.primary else scheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = incognitoMenu, onDismissRequest = { incognitoMenu = false }, shape = RoundedCornerShape(16.dp)) {
                DropdownMenuItem(text = { Text(orloText(R.string.orlo_close_incognito_tabs_ac8e09), color = scheme.error) }, leadingIcon = { Symbol(ArdiaSymbols.xmark, tint = scheme.error) }, onClick = {
                    incognitoMenu = false
                    onCloseIncognito()
                })
            }
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .height(Bar.field)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHigh)
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Symbol(ArdiaSymbols.magnifyingglass, tint = scheme.onSurfaceVariant)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Text(orloText(R.string.orlo_search_tabs_ee3c6a), style = MaterialType.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1)
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = MaterialType.bodyLarge.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.secondary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = orloText(R.string.orlo_search_tabs_ee3c6a) },
                )
            }
            if (query.isNotEmpty()) BarIconButton(ArdiaSymbols.xmark, orloText(R.string.orlo_clear_text_9d9389), { onQuery("") }, width = 40.dp)
        }
        Box {
            Box(
                Modifier
                    .size(Bar.touchTarget)
                    .clip(CircleShape)
                    .combinedClickable(onClick = onNewTab, onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        plusMenu = true
                    })
                    .semantics { contentDescription = if (incognito) orloText(R.string.orlo_new_incognito_tab_1f1be3) else orloText(R.string.orlo_new_tab_b2f8fd) },
                contentAlignment = Alignment.Center,
            ) {
                Symbol(ArdiaSymbols.plus, tint = scheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = plusMenu, onDismissRequest = { plusMenu = false }, shape = RoundedCornerShape(16.dp)) {
                if (incognito) {
                    DropdownMenuItem(text = { Text(orloText(R.string.orlo_new_tab_b2f8fd)) }, leadingIcon = { Symbol(ArdiaSymbols.plus) }, onClick = { plusMenu = false; onNewRegularTab() })
                } else {
                    DropdownMenuItem(text = { Text(orloText(R.string.orlo_new_incognito_tab_1f1be3)) }, leadingIcon = { Symbol(ArdiaSymbols.eyes) }, onClick = { plusMenu = false; onNewIncognitoTab() })
                }
                if (canReopen && !incognito) DropdownMenuItem(text = { Text(orloText(R.string.orlo_reopen_closed_tab_c5a521)) }, leadingIcon = { Symbol(ArdiaSymbols.arrowUturnBackward) }, onClick = { plusMenu = false; onReopen() })
                DropdownMenuItem(text = { Text(if (incognito) orloText(R.string.orlo_close_all_incognito_tabs_e87515) else orloText(R.string.orlo_close_all_tabs_8ef6db), color = scheme.error) }, leadingIcon = { Symbol(ArdiaSymbols.xmark, tint = scheme.error) }, onClick = { plusMenu = false; onCloseAll() })
            }
        }
    }
}
