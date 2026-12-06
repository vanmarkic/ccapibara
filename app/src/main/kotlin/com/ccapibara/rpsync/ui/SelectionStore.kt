package com.ccapibara.rpsync.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Sélection partagée entre la galerie et le plein écran (on sélectionne aussi en regardant les photos en grand). */
@Singleton
class SelectionStore @Inject constructor() {
    private val _uids = MutableStateFlow<Set<String>>(emptySet())
    val uids = _uids.asStateFlow()
    fun toggle(uid: String) { _uids.value = _uids.value.let { if (uid in it) it - uid else it + uid } }
    fun toggleAll(uids: List<String>) { val s = _uids.value; _uids.value = if (s.containsAll(uids)) s - uids.toSet() else s + uids }
    fun clear() { _uids.value = emptySet() }
}
