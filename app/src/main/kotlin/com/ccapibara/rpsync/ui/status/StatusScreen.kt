package com.ccapibara.rpsync.ui.status

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.ccapibara.rpsync.data.backup.downloaderTransitionRetry
import com.ccapibara.rpsync.data.backup.targetFor
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.camera.CameraState
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.ui.gallery.ConnectionBanner
import com.ccapibara.rpsync.work.WorkScheduling
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class StatusViewModel @Inject constructor(
    @ApplicationContext private val app: Context,
    private val dao: PhotoDao,
    private val settings: SettingsRepository,
    conn: CameraConnection,
) : ViewModel() {
    val counts = dao.observeCounts().map { l -> l.associate { it.state to it.n } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val failed = dao.observeFailed().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val mode = settings.settings.map { it.mode }.stateIn(viewModelScope, SharingStarted.Eagerly, BackupMode.MANUAL)
    val camera = conn.state
    val work = WorkManager.getInstance(app).getWorkInfosLiveData(androidx.work.WorkQuery.fromUniqueWorkNames(
        WorkScheduling.SYNC, WorkScheduling.UPLOAD, WorkScheduling.VERIFY)).asFlow()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun retry(p: PhotoEntity) = viewModelScope.launch { dao.upsert(downloaderTransitionRetry(p)); kick() }
    fun retryAll() = viewModelScope.launch { failed.value.forEach { dao.upsert(downloaderTransitionRetry(it)) }; kick() }
    fun syncNow() = kick()
    private fun kick() = viewModelScope.launch {
        val s = settings.current()
        if (s.mode != BackupMode.MANUAL) WorkScheduling.enqueueSync(app)
        if (s.mode == BackupMode.WEBDAV) WorkScheduling.enqueueUpload(app, s.allowCellularUpload)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(onBack: () -> Unit, vm: StatusViewModel = hiltViewModel()) {
    val counts by vm.counts.collectAsStateWithLifecycle()
    val failed by vm.failed.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val cam by vm.camera.collectAsStateWithLifecycle()
    val work by vm.work.collectAsStateWithLifecycle()
    Scaffold(topBar = { TopAppBar(title = { Text("État du backup") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } }) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { ConnectionBanner(cam, false) }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Mode : " + when (mode) { BackupMode.MANUAL -> "Manuel"; BackupMode.KDRIVE_APP -> "Via l'app kDrive"; BackupMode.WEBDAV -> "WebDAV direct" }, style = MaterialTheme.typography.titleMedium)
                        Text(targetFor(mode).statusNote, style = MaterialTheme.typography.bodySmall)
                        val labels = linkedMapOf(PhotoState.DISCOVERED to "Sur le boîtier (non téléchargées)", PhotoState.DOWNLOADING to "Téléchargement en cours",
                            PhotoState.DOWNLOADED to if (mode == BackupMode.KDRIVE_APP) "Sur le téléphone (backup délégué, non vérifié)" else "Sur le téléphone",
                            PhotoState.UPLOADING to "Envoi en cours", PhotoState.UPLOADED to "Envoyées, vérification en attente",
                            PhotoState.VERIFIED to "Sauvegardées et vérifiées", PhotoState.FAILED to "En erreur")
                        labels.forEach { (st, l) -> Row(Modifier.fillMaxWidth()) { Text(l, Modifier.weight(1f)); Text("${counts[st] ?: 0}") } }
                    }
                }
            }
            item {
                Column {
                    work.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
                        .forEach { Text("Tâche ${it.tags.firstOrNull { t -> !t.contains('.') } ?: ""} : ${it.state}", style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (mode != BackupMode.MANUAL) Button(vm::syncNow) { Text("Synchroniser maintenant") }
                        if (failed.isNotEmpty()) OutlinedButton(vm::retryAll) { Text("Réessayer tout (${failed.size})") }
                    }
                }
            }
            items(failed, key = { it.uid }) { p ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleSmall)
                            Text("${p.lastError ?: "erreur inconnue"} · étape ${p.failedFrom ?: "?"} · ${p.attempts} tentative(s)", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton({ vm.retry(p) }) { Text("Réessayer") }
                    }
                }
            }
        }
    }
}
