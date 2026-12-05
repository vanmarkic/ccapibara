package com.ccapibara.rpsync.core

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Constats mesurés sur l'appareil réel (MediaStore et CR3, variantes CCAPI supportées, partage…),
 * affichés dans l'écran de debug et inclus dans l'export de logs.
 */
@Singleton
class Diagnostics @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
    private val _facts = MutableStateFlow(load())
    val facts: StateFlow<Map<String, String>> = _facts

    private fun load(): Map<String, String> = prefs.all.mapValues { it.value.toString() }.toSortedMap()

    fun record(key: String, value: String) {
        if (prefs.getString(key, null) == value) return
        prefs.edit().putString(key, value).apply(); _facts.value = load()
        AppLog.i("Diag", "$key = $value")
    }
}
