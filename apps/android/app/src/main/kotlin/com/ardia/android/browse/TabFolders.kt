package com.ardia.android.browse

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class TabFolder(val id: String, val name: String, val tabIds: List<String>)

private const val MAX_NAME_LENGTH = 64
private const val FOLDERS_KEY = "tab-folders-v1"

internal class TabFolders(
    initial: List<TabFolder>,
    private val isRegularTab: (String) -> Boolean,
    private val save: (List<TabFolder>) -> Unit,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val state = MutableStateFlow(initial)
    val folders = state.asStateFlow()

    fun create(name: String, tabId: String? = null): String? {
        val label = name.normalizedName() ?: return null
        if (tabId != null && !isRegularTab(tabId)) return null
        val id = newId()
        val insert = TabFolder(id, label, listOfNotNull(tabId))
        val current = state.value
        update(if (tabId == null) current + insert else current.withoutTabs(setOf(tabId)) + insert)
        return id
    }

    fun move(tabId: String, folderId: String?) {
        val current = state.value
        if (!isRegularTab(tabId)) return
        val target = current.firstOrNull { it.id == folderId }
        if (folderId != null && target == null || target?.tabIds?.contains(tabId) == true) return
        update(current.withoutTabs(setOf(tabId)).map { folder ->
            if (folder.id == folderId) folder.copy(tabIds = folder.tabIds + tabId) else folder
        })
    }

    fun combine(sourceId: String, targetId: String): String? {
        if (sourceId == targetId || !isRegularTab(sourceId) || !isRegularTab(targetId)) return null
        val current = state.value
        val destination = current.firstOrNull { targetId in it.tabIds }
        if (destination != null) {
            move(sourceId, destination.id)
            return destination.id
        }
        val id = newId()
        val members = listOf(targetId, sourceId)
        update(current.withoutTabs(members.toSet()) + TabFolder(id, "New group", members))
        return id
    }

    fun rename(folderId: String, name: String) {
        val label = name.normalizedName() ?: return
        update(state.value.map { if (it.id == folderId) it.copy(name = label) else it })
    }

    fun unfolder(folderId: String) {
        update(state.value.filterNot { it.id == folderId })
    }

    fun removeClosedTabs(ids: Collection<String>) {
        update(state.value.withoutTabs(ids.toSet()))
    }

    private fun update(folders: List<TabFolder>) {
        if (state.value == folders) return
        save(folders)
        state.value = folders
    }

    companion object {
        fun local(context: Context, isRegularTab: (String) -> Boolean): TabFolders {
            val preferences = context.getSharedPreferences("orlo-ui", Context.MODE_PRIVATE)
            return TabFolders(readTabFolders(preferences.getString(FOLDERS_KEY, null)), isRegularTab, { folders ->
                preferences.edit().putString(FOLDERS_KEY, encodeTabFolders(folders)).apply()
            })
        }
    }
}

private fun String.normalizedName(): String? = trim().take(MAX_NAME_LENGTH).takeIf { it.isNotBlank() }

private fun List<TabFolder>.withoutTabs(ids: Set<String>): List<TabFolder> =
    map { it.copy(tabIds = it.tabIds.filterNot(ids::contains)) }

internal fun encodeTabFolders(folders: List<TabFolder>): String =
    JSONArray().apply {
        folders.forEach { folder ->
            put(JSONObject().put("id", folder.id).put("name", folder.name).put("tabs", JSONArray(folder.tabIds)))
        }
    }.toString()

internal fun readTabFolders(raw: String?): List<TabFolder> {
    val entries = runCatching { JSONArray(raw ?: "[]") }.getOrNull() ?: return emptyList()
    val seenFolders = mutableSetOf<String>()
    val seenTabs = mutableSetOf<String>()
    return buildList {
        for (index in 0 until entries.length()) {
            val folder = entries.optJSONObject(index) ?: continue
            val id = (folder.opt("id") as? String)?.takeIf(String::isNotBlank) ?: continue
            val name = (folder.opt("name") as? String)?.normalizedName() ?: continue
            if (!seenFolders.add(id)) continue
            val members = folder.optJSONArray("tabs") ?: JSONArray()
            val tabs = (0 until members.length()).mapNotNull { members.opt(it) as? String }
                .filter { it.isNotBlank() && seenTabs.add(it) }
            add(TabFolder(id, name, tabs))
        }
    }
}
