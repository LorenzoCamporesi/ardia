package com.ardia.android.sync

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object OrloSyncServer {
    const val APP_ID = "io.github.lorenzocamporesi.orlo"

    fun normalize(input: String): String? {
        val raw = input.trim()
        if (raw.length > 512 || raw.any { it.code > 127 }) return null
        val scheme = raw.substringBefore("://", "")
        if (!scheme.equals("https", ignoreCase = true)) return null
        val authority = raw.substringAfter("://").removeSuffix("/")
        if (authority.isEmpty() || authority.endsWith(':') || authority.any {
                it.isWhitespace() || it.isISOControl() || it in "/\\@?#%"
            }
        ) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps) return null
        return url.toString().removeSuffix("/")
    }

    fun effective(override: String?, buildDefault: String): String =
        when {
            override == "" -> ""
            override != null -> normalize(override) ?: normalize(buildDefault).orEmpty()
            else -> normalize(buildDefault).orEmpty()
        }
}

internal class OrloSyncServerPreference(context: Context) {
    private val preferences = context.getSharedPreferences("orlo-sync", Context.MODE_PRIVATE)

    fun override(): String? = preferences.getString(KEY, null)

    fun save(value: String?) {
        val editor = preferences.edit()
        if (value == null) editor.remove(KEY) else editor.putString(KEY, value)
        editor.apply()
    }

    private companion object {
        const val KEY = "server-origin"
    }
}
