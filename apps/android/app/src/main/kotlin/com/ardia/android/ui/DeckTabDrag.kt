package com.ardia.android.ui

import com.ardia.android.R
import com.ardia.android.orloText
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.ardia.android.browse.TabFolder
import com.ardia.mobile.Tab

internal sealed interface DeckTabDrop {
    val sourceId: String

    data class OntoTab(override val sourceId: String, val tabId: String) : DeckTabDrop
    data class IntoGroup(override val sourceId: String, val folderId: String) : DeckTabDrop
    data class ToSection(override val sourceId: String, val sectionId: String?) : DeckTabDrop
}

internal fun deckSectionKey(sectionId: String?): String =
    if (sectionId == null) "section:" else "section:$sectionId"

internal fun resolveDeckTabDrop(
    sourceId: String,
    targetKey: String?,
    visible: Map<String, DeckGridItem>,
    folders: List<TabFolder>,
    sectionTargets: Map<String, String?> = emptyMap(),
    currentSectionId: String? = null,
): DeckTabDrop? {
    if (targetKey == null) return null
    val source = visible["page:$sourceId"] as? DeckGridItem.Page ?: return null
    if (source.tab.isPrivate || targetKey == source.key) return null
    if (targetKey in sectionTargets) {
        val sectionId = sectionTargets[targetKey]
        return if (sectionId == currentSectionId) null else DeckTabDrop.ToSection(sourceId, sectionId)
    }
    val currentFolder = folders.firstOrNull { sourceId in it.tabIds }?.id
    return when (val target = visible[targetKey]) {
        is DeckGridItem.Page -> if (target.tab.isPrivate || (currentFolder != null && folders.any { it.id == currentFolder && target.tab.id in it.tabIds })) {
            null
        } else {
            DeckTabDrop.OntoTab(sourceId, target.tab.id)
        }
        is DeckGridItem.Group -> if (target.folder.id == currentFolder || folders.none { it.id == target.folder.id }) {
            null
        } else {
            DeckTabDrop.IntoGroup(sourceId, target.folder.id)
        }
        null -> null
    }
}

internal data class DeckDragPreview(val tab: Tab, val position: Offset)

internal class DeckDragState {
    var viewport: LayoutCoordinates? = null
    var preview by mutableStateOf<DeckDragPreview?>(null)
        private set
    var draggedId by mutableStateOf<String?>(null)
        private set
    var targetKey by mutableStateOf<String?>(null)
        private set
    private val cards = mutableMapOf<String, LayoutCoordinates>()

    fun record(key: String, coordinates: LayoutCoordinates) {
        cards[key] = coordinates
    }

    fun forget(key: String) {
        cards.remove(key)
    }

    private fun LayoutCoordinates?.usable(): LayoutCoordinates? = this?.takeIf { it.isAttached }

    fun toViewport(source: LayoutCoordinates?, local: Offset): Offset? {
        val window = viewport.usable() ?: return null
        val origin = source.usable() ?: return null
        return runCatching { window.localPositionOf(origin, local) }.getOrNull()?.takeIf { it.x.isFinite() && it.y.isFinite() }
    }

    fun targetAt(position: Offset): String? {
        val window = viewport.usable() ?: return null
        if (!Rect(Offset.Zero, Offset(window.size.width.toFloat(), window.size.height.toFloat())).contains(position)) return null
        return cards.entries.firstOrNull {
            val card = it.value.usable() ?: return@firstOrNull false
            runCatching { window.localBoundingBoxOf(card, clipBounds = true).contains(position) }.getOrDefault(false)
        }?.key
    }

    fun update(tab: Tab, position: Offset, targetKey: String?) {
        draggedId = tab.id
        this.targetKey = targetKey
        preview = DeckDragPreview(tab, position)
    }

    fun clear(tabId: String) {
        if (draggedId != tabId) return
        draggedId = null
        targetKey = null
        preview = null
    }
}

@Composable
internal fun Modifier.deckDragTarget(state: DeckDragState, key: String): Modifier {
    DisposableEffect(state, key) {
        onDispose { state.forget(key) }
    }
    return onGloballyPositioned { state.record(key, it) }
}

@Composable
internal fun Modifier.deckTabGesture(
    tab: Tab,
    state: DeckDragState,
    visible: Map<String, DeckGridItem>,
    folders: List<TabFolder>,
    sectionTargets: Map<String, String?>,
    assignedSectionId: String?,
    onOpen: () -> Unit,
    onOptions: () -> Unit,
    onDrop: (DeckTabDrop) -> Unit,
): Modifier {
    if (tab.isPrivate) return clickable(role = Role.Button, onClickLabel = orloText(R.string.orlo_open_tab_b15663), onClick = onOpen)
    val haptics = LocalHapticFeedback.current
    val latestTab by rememberUpdatedState(tab)
    val currentVisible by rememberUpdatedState(visible)
    val currentFolders by rememberUpdatedState(folders)
    val currentTargets by rememberUpdatedState(sectionTargets)
    val currentAssignment by rememberUpdatedState(assignedSectionId)
    val open by rememberUpdatedState(onOpen)
    val options by rememberUpdatedState(onOptions)
    val drop by rememberUpdatedState(onDrop)
    var coordinates by remember(tab.id, state) { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { coordinates = it }
        .semantics {
            role = Role.Button
            onClick(label = orloText(R.string.orlo_open_tab_b15663)) { open(); true }
            customActions = listOf(CustomAccessibilityAction(orloText(R.string.orlo_tab_options_a54f9b)) { options(); true })
        }
        .pointerInput(tab.id, state, haptics) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val held = awaitLongPressOrCancellation(down.id)
                val slop = viewConfiguration.touchSlop
                if (held == null) {
                    val up = currentEvent.changes.singleOrNull()
                    if (up != null && up.id == down.id && up.changedToUp() && (up.position - down.position).getDistance() <= slop) {
                        up.consume()
                        open()
                    }
                    return@awaitEachGesture
                }
                if (held.id != down.id || (held.position - down.position).getDistance() > slop || coordinates?.isAttached != true) return@awaitEachGesture
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                var moved = false
                var rejected = false
                try {
                    val ended = drag(held.id) { change ->
                        if (change.id != held.id || currentEvent.changes.count { it.pressed } > 1) rejected = true
                        moved = moved || (change.position - held.position).getDistance() > slop
                        if (moved && !rejected) {
                            state.toViewport(coordinates, change.position)?.let { position ->
                                val hit = state.targetAt(position)
                                val target = hit?.takeIf { resolveDeckTabDrop(tab.id, it, currentVisible, currentFolders, currentTargets, currentAssignment) != null }
                                state.update(latestTab, position, target)
                            }
                        }
                        change.consume()
                    }
                    if (!ended || rejected || currentEvent.changes.any { it.pressed }) return@awaitEachGesture
                    val up = currentEvent.changes.singleOrNull { it.id == held.id && it.changedToUp() } ?: return@awaitEachGesture
                    up.consume()
                    if (!moved) {
                        options()
                    } else {
                        val target = state.toViewport(coordinates, up.position)?.let(state::targetAt)
                        resolveDeckTabDrop(tab.id, target, currentVisible, currentFolders, currentTargets, currentAssignment)?.let(drop)
                    }
                } finally {
                    state.clear(tab.id)
                }
            }
        }
}
