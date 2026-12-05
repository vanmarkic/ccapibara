package com.ccapibara.rpsync.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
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
            Text("Les changements sont enregistrés automatiquement.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Section("Sauvegarde en ligne")
            for ((m, label, desc) in listOf(
                Triple(BackupMode.MANUAL, "Manuelle", "Rien ne part tout seul. Vous choisissez des photos et vous les envoyez vous-même."),
                Triple(BackupMode.KDRIVE_APP, "Avec l'app kDrive", "Cette app copie les photos sur le téléphone ; l'app kDrive les envoie dans votre cloud. Un réglage à faire une fois dans l'app kDrive."),
                Triple(BackupMode.WEBDAV, "Directement vers kDrive", "Cette app envoie elle-même les photos et vérifie qu'elles sont bien arrivées. Demande votre identifiant kDrive."),
            )) {
                Row(Modifier.fillMaxWidth().selectable(s.mode == m, role = androidx.compose.ui.semantics.Role.RadioButton) { vm.update { it.copy(mode = m) } }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(s.mode == m, null)
                    Column(Modifier.padding(start = 8.dp)) { Text(label); Text(desc, style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (s.mode == BackupMode.KDRIVE_APP) {
                val kdrive = remember { ctx.packageManager.getLaunchIntentForPackage(KDRIVE_PACKAGE) }
                Info("À faire une fois dans l'app kDrive : activez la sauvegarde des photos pour le dossier « ${s.localFolder} ».") {
                    if (kdrive != null) OutlinedButton({ ctx.startActivity(kdrive) }) { Text("Ouvrir l'app kDrive") }
                    else Text("App kDrive non trouvée sur ce téléphone.", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (s.mode == BackupMode.WEBDAV) Info("Si la sauvegarde des photos de l'app kDrive est active sur « ${s.localFolder} », désactivez-la : sinon chaque photo serait envoyée deux fois.") {}

            if (s.mode != BackupMode.MANUAL) {
                Text("Envoyer automatiquement", style = MaterialTheme.typography.labelLarge)
                Row { Check("Photos JPEG", s.backupJpg) { v -> vm.update { it.copy(backupJpg = v) } }; Check("RAW", s.backupRaw) { v -> vm.update { it.copy(backupRaw = v) } }; Check("Vidéos", s.backupVideo) { v -> vm.update { it.copy(backupVideo = v) } } }
            }

            if (s.mode != BackupMode.MANUAL) {
                Section("Compte kDrive")
                if (s.mode == BackupMode.KDRIVE_APP) Text("Facultatif : permet seulement de vérifier ce que l'app kDrive a envoyé.", style = MaterialTheme.typography.bodySmall)
                Field("Numéro du kDrive (dans l'adresse de kDrive)", s.kdriveId) { v -> vm.update { it.copy(kdriveId = v) } }
                Field("E-mail du compte Infomaniak", s.kdriveEmail, KeyboardType.Email) { v -> vm.update { it.copy(kdriveEmail = v) } }
                SecretField("Mot de passe d'application Infomaniak", present[SecretStore.Key.KDRIVE_APP_PASSWORD] == true) { vm.saveSecret(SecretStore.Key.KDRIVE_APP_PASSWORD, it) }
                Field("Dossier kDrive de destination", s.remoteRoot) { v -> vm.update { it.copy(remoteRoot = v) } }
                if (s.mode == BackupMode.KDRIVE_APP) Field("Dossier kDrive où l'app kDrive range les photos", s.kdriveAppRemoteFolder) { v -> vm.update { it.copy(kdriveAppRemoteFolder = v) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(vm::test) { Text("Tester le compte") }
                    test?.let { Text(it, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall) }
                }
                Toggle("Envoyer aussi en données mobiles", s.allowCellularUpload) { v -> vm.update { it.copy(allowCellularUpload = v) } }
            }
            if (s.mode == BackupMode.WEBDAV) {
                Section("Place sur le téléphone")
                Toggle("Libérer la place des photos déjà à l'abri sur kDrive", s.deleteLocalAfterVerified) { v -> vm.update { it.copy(deleteLocalAfterVerified = v) } }
                Field("… après combien de jours", s.deleteAfterDays.toString(), KeyboardType.Number) { v -> v.toIntOrNull()?.let { d -> vm.update { it.copy(deleteAfterDays = d.coerceIn(0, 3650)) } } }
                Text("Seule la copie du téléphone est retirée, et seulement après vérification sur kDrive.", style = MaterialTheme.typography.bodySmall)
            }
            Text("Rien n'est jamais effacé de la carte de l'appareil photo.", style = MaterialTheme.typography.bodySmall)

            var camOpen by remember { mutableStateOf(false) }
            TextButton({ camOpen = !camOpen }) { Text(if (camOpen) "Masquer la connexion à l'appareil photo" else "Connexion à l'appareil photo (facultatif)") }
            if (camOpen) {
                Field("Dossier des photos sur le téléphone", s.localFolder) { v -> vm.update { it.copy(localFolder = v) } }
                Field("Nom du Wi-Fi de l'appareil (connexion automatique)", s.cameraSsid) { v -> vm.update { it.copy(cameraSsid = v) } }
                SecretField("Mot de passe du Wi-Fi de l'appareil", present[SecretStore.Key.WIFI_PASSWORD] == true) { vm.saveSecret(SecretStore.Key.WIFI_PASSWORD, it) }
                Field("Adresse IP (vide = automatique)", s.cameraHost) { v -> vm.update { it.copy(cameraHost = v) } }
                Field("Port", s.cameraPort.toString(), KeyboardType.Number) { v -> v.toIntOrNull()?.let { p -> vm.update { it.copy(cameraPort = p) } } }
            }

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

/** Paquet de l'app kDrive d'Infomaniak (HYPOTHÈSE non vérifiée ; le bouton n'apparaît que s'il est trouvé). */
const val KDRIVE_PACKAGE = "com.infomaniak.drive"

/** Consigne (pas une erreur) : couleur neutre ; le rose « erreur » faisait croire à une panne. */
@Composable private fun Info(t: String, actions: @Composable () -> Unit) = Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(t, style = MaterialTheme.typography.bodyMedium); actions() }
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

@Composable private fun Check(l: String, v: Boolean, on: (Boolean) -> Unit) =
    Row(Modifier.toggleable(v, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = on).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) { Checkbox(v, null); Text(l) }

@Composable private fun Toggle(l: String, v: Boolean, on: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().toggleable(v, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = on), verticalAlignment = Alignment.CenterVertically) { Text(l, Modifier.weight(1f)); Switch(v, null) }
