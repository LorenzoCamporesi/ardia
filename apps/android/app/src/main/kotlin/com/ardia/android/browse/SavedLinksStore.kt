package com.ardia.android.browse

import android.content.Context
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class SavedLink(
    val id: String,
    val url: String,
    val title: String,
    val tags: List<String>,
    val description: String,
)

internal data class SavedLinkSuggestion(val tags: List<String>, val description: String)

internal class SavedLinksStore(
    restored: List<SavedLink>,
    private val persist: (List<SavedLink>) -> Unit,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val state = MutableStateFlow(restored)
    val links = state.asStateFlow()

    constructor(context: Context) : this(context.getSharedPreferences("orlo-ui", Context.MODE_PRIVATE))

    private constructor(preferences: android.content.SharedPreferences) : this(
        readSavedLinks(preferences.getString(SAVED_LINKS_KEY, null)),
        { links -> preferences.edit().putString(SAVED_LINKS_KEY, encodeSavedLinks(links)).apply() },
    )

    fun save(
        url: String,
        title: String = "",
        tags: List<String>? = null,
        description: String? = null,
        id: String? = null,
    ): SavedLink? {
        val address = savedLinkUrl(url) ?: return null
        val current = state.value
        val duplicate = current.firstOrNull { it.url == address && it.id != id }
        if (duplicate != null) return if (id == null) duplicate else null
        if (id != null && current.none { it.id == id }) return null
        val cleanTitle = title.trim().take(240)
        val suggestion = savedLinkSuggestion(address, cleanTitle)
        val link = SavedLink(
            id ?: newId(),
            address,
            cleanTitle,
            cleanSavedLinkTags(tags ?: suggestion.tags),
            (description ?: suggestion.description).trim().take(600),
        )
        update(if (id == null) listOf(link) + current else current.map { if (it.id == id) link else it })
        return link
    }

    fun remove(id: String) {
        update(state.value.filterNot { it.id == id })
    }

    private fun update(next: List<SavedLink>) {
        if (next == state.value) return
        persist(next)
        state.value = next
    }
}

private const val SAVED_LINKS_KEY = "saved-links-v1"
private val linkScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
private val domainWithPort = Regex("^[a-zA-Z0-9.-]+:[0-9]+(?:[/#?].*)?$")
private val bracketedHost = Regex("^\\[[a-fA-F0-9:]+\\](?::[0-9]+)?(?:[/#?].*)?$")

internal fun savedLinkUrl(text: String): String? {
    val input = text.trim().takeIf { it.isNotEmpty() && it.length <= 8192 } ?: return null
    if (input.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    val hasScheme = linkScheme.containsMatchIn(input)
    val mayBeBare = ':' !in input.substringBefore('/').substringBefore('?').substringBefore('#') ||
        domainWithPort.matches(input) || bracketedHost.matches(input)
    val candidate = if (hasScheme) input else if (mayBeBare && !input.startsWith('/')) "https://$input" else return null
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
    val scheme = uri.scheme.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https" || uri.rawUserInfo != null) return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    if (!hasScheme && '.' !in host && host != "localhost" && !host.startsWith('[')) return null
    if (uri.port !in -1..65535 || uri.port == 0) return null
    val port = uri.port.takeUnless { it == -1 || scheme == "http" && it == 80 || scheme == "https" && it == 443 }
    return buildString {
        append(scheme).append("://").append(host)
        if (port != null) append(':').append(port)
        append(uri.rawPath.ifEmpty { "/" })
        uri.rawQuery?.let { append('?').append(it) }
        uri.rawFragment?.let { append('#').append(it) }
    }
}

internal fun savedLinkHost(url: String): String =
    runCatching { URI(url).host.lowercase(Locale.ROOT).removePrefix("www.") }.getOrDefault("")

internal fun savedLinkSuggestion(url: String, title: String): SavedLinkSuggestion {
    val host = savedLinkHost(savedLinkUrl(url) ?: return SavedLinkSuggestion(emptyList(), ""))
    val cleanedTitle = title.trim().take(180)
    val path = runCatching { URI(url).path }.getOrNull().orEmpty()
    val keywords = "$cleanedTitle $path"
    val tags = buildList {
        add(host)
        if (host in setOf("github.com", "gitlab.com", "bitbucket.org")) add("code")
        if (Regex("\\b(docs?|documentation|documentazione|manual)\\b", RegexOption.IGNORE_CASE).containsMatchIn(keywords)) add("documentation")
        if (host in setOf("youtube.com", "youtu.be", "vimeo.com")) add("video")
    }
    val description = if (cleanedTitle.isEmpty()) "Link on $host" else "$cleanedTitle · $host"
    return SavedLinkSuggestion(cleanSavedLinkTags(tags), description)
}

internal fun cleanSavedLinkTags(tags: List<String>): List<String> =
    tags.map { it.trim().take(80) }.filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }.take(12)

internal fun filterSavedLinks(links: List<SavedLink>, query: String, tag: String? = null): List<SavedLink> {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return links.filter { link ->
        (tag == null || link.tags.any { it.equals(tag, ignoreCase = true) }) &&
            words.all { word ->
                link.title.contains(word, ignoreCase = true) ||
                    link.url.contains(word, ignoreCase = true) ||
                    link.description.contains(word, ignoreCase = true) ||
                    link.tags.any { it.contains(word, ignoreCase = true) }
            }
    }
}

internal fun encodeSavedLinks(links: List<SavedLink>): String = JSONArray().apply {
    links.forEach { link ->
        put(JSONObject().put("id", link.id).put("url", link.url).put("title", link.title)
            .put("tags", JSONArray(link.tags)).put("description", link.description))
    }
}.toString()

internal fun readSavedLinks(raw: String?): List<SavedLink> {
    val source = runCatching { JSONArray(raw ?: "[]") }.getOrNull() ?: return emptyList()
    val ids = mutableSetOf<String>()
    val urls = mutableSetOf<String>()
    return buildList {
        for (index in 0 until source.length()) {
            val item = source.optJSONObject(index) ?: continue
            val id = (item.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: continue
            val url = (item.opt("url") as? String)?.let(::savedLinkUrl) ?: continue
            if (id in ids || url in urls) continue
            ids.add(id)
            urls.add(url)
            val tags = item.optJSONArray("tags") ?: JSONArray()
            add(
                SavedLink(id, url, (item.opt("title") as? String).orEmpty().take(240),
                    cleanSavedLinkTags((0 until tags.length()).mapNotNull { tags.opt(it) as? String }),
                    (item.opt("description") as? String).orEmpty().take(600)),
            )
        }
    }
}
