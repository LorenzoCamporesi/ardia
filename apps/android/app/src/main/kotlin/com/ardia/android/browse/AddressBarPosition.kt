package com.ardia.android.browse

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AddressBarPosition(val value: String) {
    Top("top"), Bottom("bottom");

    companion object {
        fun read(value: String?): AddressBarPosition = entries.firstOrNull { it.value == value } ?: Bottom
    }
}

internal class AddressBarPreference(context: Context) {
    private val preferences = context.getSharedPreferences("orlo-ui", Context.MODE_PRIVATE)
    private val current = MutableStateFlow(AddressBarPosition.read(preferences.getString("address-bar-position", null)))
    val position = current.asStateFlow()

    fun set(position: AddressBarPosition) {
        preferences.edit().putString("address-bar-position", position.value).apply()
        current.value = position
    }
}
