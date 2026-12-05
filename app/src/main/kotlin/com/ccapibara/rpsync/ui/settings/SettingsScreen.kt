package com.ccapibara.rpsync.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ccapibara.rpsync.data.backup.PhotoDownloader
import com.ccapibara.rpsync.data.backup.WebDavService
import com.ccapibara.rpsync.data.settings.SecretStore
import com.ccapibara.rpsync.data.settings.Settings
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.domain.BackupMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    val secrets: SecretStore,
    private val dav: WebDavService,
) : ViewModel() {
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val testResult = MutableStateFlow<String?>(null)
    fun update(f: (Settings) -> Settings) = viewModelScope.launch { repo.update(f) }
    fun saveSecret(k: SecretStore.Key, v: String) { secrets.put(k, v) }
    fun test() = viewModelScope.launch {
        testResult.value = "Test en cours…"
        testResult.value = runCatching { dav.test() }.getOrElse { "Échec : " + PhotoDownloader.readable(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, openDebug: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val present by vm.secrets.present.collectAsStateWithLifecycle()
    val test by vm.testResult.collectAsStateWithLifecycle()
    var advanced by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    Scaffold(topBar = { TopAppBar(title = { Text("Réglages") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } }) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Section("Mode de backup")
            for ((m, label, desc) in listOf(
                Triple(BackupMode.MANUAL, "Manuel", "Aucun backup automatique. Sélection puis « Partager » en Original."),
                Triple(BackupMode.KDRIVE_APP, "Via l'app kDrive", "Les photos sont copiées automatiquement dans le dossier local ; la synchro photo de l'app kDrive fait l'upload (non vérifié)."),
                Triple(BackupMode.WEBDAV, "WebDAV direct", "Upload, vérification PROPFIND et nettoyage local par cette app."),
            )) {
                Row(Modifier.fillMaxWidth().selectable(s.mode == m) { vm.update { it.copy(mode = m) } }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(s.mode == m, { vm.update { it.copy(mode = m) } })
                    Column { Text(label); Text(desc, style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (s.mode == BackupMode.WEBDAV) Warning("Désactivez la synchro photo de l'app kDrive sur « ${s.localFolder} » : sinon chaque fichier serait envoyé deux fois.")
            if (s.mode == BackupMode.KDRIVE_APP) Warning("Configurez la synchro photo de l'app kDrive sur « ${s.localFolder} ». Suppression locale automatique désactivée dans ce mode.")

            Section("Stockage local")
            Field("Dossier (stockage partagé)", s.localFolder) { v -> vm.update { it.copy(localFolder = v) } }
            Text("Formats à sauvegarder automatiquement", style = MaterialTheme.typography.labelLarge)
            Row { Check("JPG", s.backupJpg) { v -> vm.update { it.copy(backupJpg = v) } }; Check("CR3", s.backupRaw) { v -> vm.update { it.copy(backupRaw = v) } }; Check("Vidéos", s.backupVideo) { v -> vm.update { it.copy(backupVideo = v) } } }

            Section("Boîtier")
            Field("IP du boîtier (vide = passerelle Wi-Fi)", s.cameraHost) { v -> vm.update { it.copy(cameraHost = v) } }
            Field("Port", s.cameraPort.toString(), KeyboardType.Number) { v -> v.toIntOrNull()?.let { p -> vm.update { it.copy(cameraPort = p) } } }
            Field("SSID (optionnel : connexion automatique)", s.cameraSsid) { v -> vm.update { it.copy(cameraSsid = v) } }
            SecretField("Mot de passe Wi-Fi du boîtier", present[SecretStore.Key.WIFI_PASSWORD] == true) { vm.saveSecret(SecretStore.Key.WIFI_PASSWORD, it) }

            Section("kDrive (WebDAV)")
            Field("ID kDrive", s.kdriveId) { v -> vm.update { it.copy(kdriveId = v) } }
            if (s.webDavUrl.isNotBlank()) Text(s.webDavUrl, style = MaterialTheme.typography.bodySmall)
            Field("E-mail du compte Infomaniak", s.kdriveEmail, KeyboardType.Email) { v -> vm.update { it.copy(kdriveEmail = v) } }
            SecretField("Mot de passe d'application", present[SecretStore.Key.KDRIVE_APP_PASSWORD] == true) { vm.saveSecret(SecretStore.Key.KDRIVE_APP_PASSWORD, it) }
            Field("Dossier racine distant", s.remoteRoot) { v -> vm.update { it.copy(remoteRoot = v) } }
            if (s.mode == BackupMode.KDRIVE_APP) Field("Dossier distant de la synchro photo kDrive (vérification)", s.kdriveAppRemoteFolder) { v -> vm.update { it.copy(kdriveAppRemoteFolder = v) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(vm::test) { Text("Tester la connexion") }
                test?.let { Text(it, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall) }
            }
            Toggle("Upload en données mobiles autorisé", s.allowCellularUpload) { v -> vm.update { it.copy(allowCellularUpload = v) } }
            if (s.mode == BackupMode.WEBDAV) {
                Toggle("Supprimer les originaux locaux après vérification", s.deleteLocalAfterVerified) { v -> vm.update { it.copy(deleteLocalAfterVerified = v) } }
                Field("… après N jours", s.deleteAfterDays.toString(), KeyboardType.Number) { v -> v.toIntOrNull()?.let { d -> vm.update { it.copy(deleteAfterDays = d.coerceIn(0, 3650)) } } }
            }
            Text("Les photos ne sont jamais supprimées de la carte du boîtier.", style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()
            TextButton({ advanced = !advanced }) { Text(if (advanced) "Masquer les options avancées" else "Options avancées") }
            if (advanced) {
                OutlinedButton(openDebug) { Text("Écran de debug") }
                OutlinedButton({ ctx.startActivity(com.ccapibara.rpsync.core.LogExport.intent(ctx, mapOf("mode" to s.mode.name))) }) { Text("Exporter les logs") }
            }
        }
    }
}

@Composable private fun Section(t: String) = Text(t, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))

@Composable private fun Warning(t: String) = Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
    Text(t, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType = KeyboardType.Text, onDone: (String) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    OutlinedTextField(v, { v = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        trailingIcon = { if (v != value) TextButton({ onDone(v.trim()) }) { Text("OK") } })
}

@Composable
private fun SecretField(label: String, stored: Boolean, onSave: (String) -> Unit) {
    var v by remember { mutableStateOf("") }
    OutlinedTextField(v, { v = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label + if (stored) " (enregistré, chiffré)" else "") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = { if (v.isNotEmpty()) TextButton({ onSave(v); v = "" }) { Text("Enregistrer") } })
}

@Composable private fun Check(l: String, v: Boolean, on: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(v, on); Text(l) }

@Composable private fun Toggle(l: String, v: Boolean, on: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(l, Modifier.weight(1f)); Switch(v, on) }
