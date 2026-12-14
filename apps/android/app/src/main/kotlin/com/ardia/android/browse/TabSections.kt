package com.ardia.android.browse

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class TabSection(val id: String, val name: String)

internal data class TabSectionState(
    val sections: List<TabSection> = emptyList(),
    val selectedId: String? = null,
    val assignments: Map<String, String> = emptyMap(),
) {
    val selected: TabSection? get() = sections.firstOrNull { it.id == selectedId }

    fun includes(tabId: String): Boolean = selected?.id?.let { assignments[tabId] == it } ?: true

    fun create(id: String, name: String): TabSectionState {
        val label = name.trim().take(MAX_SECTION_NAME)
        if (id.isBlank() || label.isEmpty() || sections.size >= MAX_SECTIONS || sections.any { it.id == id || it.name.equals(label, ignoreCase = true) }) return this
        return copy(sections = sections + TabSection(id, label), selectedId = id)
    }

    fun select(id: String?): TabSectionState =
        copy(selectedId = id?.takeIf { target -> sections.any { it.id == target } })

    fun rename(id: String, name: String): TabSectionState {
        val label = name.trim().take(MAX_SECTION_NAME)
        if (label.isEmpty() || sections.none { it.id == id } || sections.any { it.id != id && it.name.equals(label, ignoreCase = true) }) return this
        return copy(sections = sections.map { if (it.id == id) it.copy(name = label) else it })
    }

    fun assign(tabId: String, sectionId: String?): TabSectionState {
        if (tabId.isBlank()) return this
        if (sectionId == null) return copy(assignments = assignments - tabId)
        if (sections.none { it.id == sectionId } || (assignments.size >= MAX_ASSIGNMENTS && tabId !in assignments)) return this
        return copy(assignments = assignments + (tabId to sectionId))
    }

    fun withoutTabs(ids: Collection<String>): TabSectionState = copy(assignments = assignments - ids.toSet())

    fun remove(id: String): TabSectionState = copy(
        sections = sections.filterNot { it.id == id },
        selectedId = selectedId?.takeUnless { it == id },
        assignments = assignments.filterValues { it != id },
    )

    companion object {
        const val MAX_SECTIONS = 40
        const val MAX_SECTION_NAME = 80
        const val MAX_ASSIGNMENTS = 10_000
    }
}

internal class TabSections(context: Context, private val isRegularTab: (String) -> Boolean) {
    private val preferences = context.getSharedPreferences("orlo-ui", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read(preferences.getString(KEY, null)))
    val state = mutable.asStateFlow()

    @Synchronized
    fun create(name: String): String? {
        val id = UUID.randomUUID().toString()
        return if (update { it.create(id, name) }) id else null
    }

    @Synchronized
    fun select(id: String?) {
        update { it.select(id) }
    }

    @Synchronized
    fun rename(id: String, name: String) {
        update { it.rename(id, name) }
    }

    @Synchronized
    fun assign(tabId: String, id: String?) {
        if (isRegularTab(tabId)) update { it.assign(tabId, id) }
    }

    @Synchronized
    fun remove(id: String) {
        update { it.remove(id) }
    }

    @Synchronized
    fun removeClosedTabs(ids: Collection<String>) {
        update { it.withoutTabs(ids) }
    }

    private fun update(change: (TabSectionState) -> TabSectionState): Boolean {
        val next = change(mutable.value)
        if (next == mutable.value) return false
        val names = JSONArray()
        next.sections.forEach { names.put(JSONObject().put("id", it.id).put("name", it.name)) }
        val assignments = JSONObject()
        next.assignments.forEach { (tabId, sectionId) -> assignments.put(tabId, sectionId) }
        val record = JSONObject()
            .put("sections", names)
            .put("selected", next.selectedId ?: JSONObject.NULL)
            .put("assignments", assignments)
        preferences.edit().putString(KEY, record.toString()).apply()
        mutable.value = next
        return true
    }

    companion object {
        private const val KEY = "tab-sections"

        private fun read(raw: String?): TabSectionState {
            if (raw.isNullOrBlank()) return TabSectionState()
            return runCatching {
                val record = JSONObject(raw)
                val names = record.optJSONArray("sections") ?: JSONArray()
                val sections = buildList<TabSection> {
                    for (i in 0 until names.length().coerceAtMost(TabSectionState.MAX_SECTIONS)) {
                        val item = names.optJSONObject(i) ?: continue
                        val id = item.optString("id")
                        val name = item.optString("name").trim().take(TabSectionState.MAX_SECTION_NAME)
                        if (id.isNotBlank() && name.isNotEmpty() && none { it.id == id || it.name.equals(name, ignoreCase = true) }) add(TabSection(id, name))
                    }
                }
                val valid = sections.mapTo(mutableSetOf()) { it.id }
                val links = record.optJSONObject("assignments") ?: JSONObject()
                val assignments = buildMap<String, String> {
                    val keys = links.keys()
                    while (keys.hasNext() && size < TabSectionState.MAX_ASSIGNMENTS) {
                        val tabId = keys.next()
                        val sectionId = links.optString(tabId)
                        if (tabId.isNotBlank() && sectionId in valid) put(tabId, sectionId)
                    }
                }
                TabSectionState(sections, record.optString("selected").takeIf { it in valid }, assignments)
            }.getOrElse { TabSectionState() }
        }
    }
}
