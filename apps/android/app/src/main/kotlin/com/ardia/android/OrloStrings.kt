package com.ardia.android

import android.content.Context
import android.icu.text.ListFormatter
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

// Retain the application only. Read its current resource configuration at each call
// so asynchronous callbacks and Compose labels use the same Android app language.
@Volatile
private lateinit var orloResourceContext: Context

internal fun installOrloStrings(context: Context) {
    orloResourceContext = context.applicationContext
}

// Android owns translations in the app. JVM-only callers can supply a catalog
// without constructing a mocked Android Context.
@Volatile
internal var orloStringLookup: (Int, Array<out Any?>) -> String = { id, arguments ->
    if (arguments.isEmpty()) orloResourceContext.getString(id)
    else orloResourceContext.getString(id, *arguments)
}

internal fun orloText(@StringRes id: Int, vararg arguments: Any?): String =
    orloStringLookup(id, arguments)

internal fun orloQuantity(@PluralsRes id: Int, quantity: Int, vararg arguments: Any?): String =
    orloResourceContext.resources.getQuantityString(id, quantity, *arguments)

internal fun orloList(items: List<String>): String =
    ListFormatter.getInstance(orloResourceContext.resources.configuration.locales[0]).format(items)
