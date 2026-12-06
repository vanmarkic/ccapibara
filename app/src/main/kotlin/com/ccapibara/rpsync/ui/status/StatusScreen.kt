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
import com.ccapibara.rpsync.ui.Words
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
    private val conn: CameraConnection,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    usb: com.ccapibara.rpsync.data.usb.UsbConnection,
) : ViewModel() {
    val usbState = usb.state
    val messages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val counts = dao.observeCounts().map { l -> l.associate { it.state to it.n } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val failed = dao.observeFailed().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val mode = settings.settings.map { it.mode }.stateIn(viewModelScope, SharingStarted.Eagerly, BackupMode.MANUAL)
    val camera = conn.state
    val work = WorkManager.getInstance(app).getWorkInfosLiveData(androidx.work.WorkQuery.fromUniqueWorkNames(
        WorkScheduling.SYNC, WorkScheduling.UPLOAD, WorkScheduling.VERIFY)).asFlow()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun retry(p: PhotoEntity) = viewModelScope.launch { dao.upsert(downloaderTransitionRetry(p)); kick(); messages.tryEmit(com.ccapibara.rpsync.ui.Words.retryHint(source.isConnected)) }
    fun retryAll() = viewModelScope.launch { failed.value.forEach { dao.upsert(downloaderTransitionRetry(it)) }; kick(); messages.tryEmit(com.ccapibara.rpsync.ui.Words.retryHint(source.isConnected)) }
    fun syncNow() = kick().also { messages.tryEmit(if (source.isConnected) "Synchronisation lancée." else "Synchronisation dès que l'appareil photo sera connecté.") }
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
    val usbSt by vm.usbState.collectAsStateWithLifecycle()
    val snack = androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.messages.collect { snack.showSnackbar(it) } }
    val n = { st: PhotoState -> counts[st] ?: 0 }
    val onPhone = n(PhotoState.DOWNLOADED) + n(PhotoState.UPLOADING) + n(PhotoState.UPLOADED)
    Scaffold(snackbarHost = { androidx.compose.material3.SnackbarHost(snack) },
        topBar = { TopAppBar(title = { Text("Sauvegarde") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } }) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // La réponse d'abord : « mes photos sont-elles à l'abri ? »
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(when (mode) {
                            BackupMode.MANUAL -> "Aucune copie en ligne automatique"
                            BackupMode.KDRIVE_APP -> "L'app kDrive envoie les photos copiées sur ce téléphone"
                            BackupMode.WEBDAV -> if (n(PhotoState.VERIFIED) > 0) "${Words.count(n(PhotoState.VERIFIED))} à l'abri sur kDrive" else "Rien n'est encore sur kDrive"
                        }, style = MaterialTheme.typography.titleMedium)
                        Text(when (mode) {
                            BackupMode.MANUAL -> "Mode manuel : vos photos sont sur l'appareil photo${if (onPhone > 0) " et, pour $onPhone d'entre elles, sur ce téléphone" else ""}. Pour une copie en ligne, envoyez-les vous-même ou changez de mode dans Réglages."
                            BackupMode.KDRIVE_APP -> "$onPhone copiées dans le dossier du téléphone. Cette app ne peut pas vérifier ce que l'app kDrive a envoyé."
                            BackupMode.WEBDAV -> "Une photo n'est comptée « à l'abri » qu'après vérification sur kDrive."
                        }, style = MaterialTheme.typography.bodyMedium)
                        Text("Rien n'est jamais effacé de la carte de l'appareil photo.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { ConnectionBanner(cam, false, usbSt) }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val labels = linkedMapOf(PhotoState.DISCOVERED to "Seulement sur l'appareil photo", PhotoState.DOWNLOADING to "Copie vers le téléphone en cours",
                            PhotoState.DOWNLOADED to "Sur ce téléphone", PhotoState.UPLOADING to "Envoi vers kDrive en cours",
                            PhotoState.UPLOADED to "Envoyées, vérification en cours", PhotoState.VERIFIED to "À l'abri sur kDrive (vérifié)", PhotoState.FAILED to "Problèmes")
                        // lignes à zéro masquées : les testeurs lisaient tous les compteurs pour rien
                        labels.filter { n(it.key) > 0 }.forEach { (st, l) ->
                            Row(Modifier.fillMaxWidth()) {
                                Text(l, Modifier.weight(1f), color = if (st == PhotoState.FAILED) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified)
                                Text("${n(st)}")
                            }
                        }
                        if (counts.values.sum() == 0) Text("Aucune photo pour l'instant.")
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode != BackupMode.MANUAL) Button(vm::syncNow) { Text("Synchroniser maintenant") }
                    if (failed.size > 1) OutlinedButton(vm::retryAll) { Text("Tout réessayer (${failed.size})") }
                }
            }
            items(failed, key = { it.uid }) { p ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleSmall)
                            Text(Words.error(p.lastError).replaceFirstChar { it.uppercase() } + when (p.failedFrom) {
                                PhotoState.DOWNLOADING -> ", pendant la copie vers le téléphone."
                                PhotoState.UPLOADING, PhotoState.UPLOADED -> ", pendant l'envoi vers kDrive."
                                else -> "."
                            }, style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton({ vm.retry(p) }) { Text("Réessayer") }
                    }
                }
            }
        }
    }
}
