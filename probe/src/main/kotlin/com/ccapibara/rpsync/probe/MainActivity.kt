package com.ccapibara.rpsync.probe

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: ProbeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = dynamicLightColorScheme(LocalContext.current)) { ProbeScreen(vm, ::share) }
        }
    }

    private fun share() {
        lifecycleScope.launch {
            val zip = vm.zipLastRun() ?: return@launch
            val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", zip)
            val send = Intent(Intent.ACTION_SEND).setType("application/zip")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Partager les résultats de la sonde"))
        }
    }
}

@Composable
private fun ProbeScreen(vm: ProbeViewModel, onShare: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val busy = s.running != null
    val list = rememberLazyListState()
    LaunchedEffect(s.log.size) { if (s.log.isNotEmpty()) list.scrollToItem(s.log.size - 1) }

    Scaffold { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Sonde CCAPI — EOS RP (phase 0, lecture seule)", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(s.host, { v -> vm.edit { it.copy(host = v) } }, Modifier.weight(2f),
                    label = { Text("IP boîtier") }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(s.port, { v -> vm.edit { it.copy(port = v) } }, Modifier.weight(1f),
                    label = { Text("Port") }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(s.maxConcurrency, { v -> vm.edit { it.copy(maxConcurrency = v) } }, Modifier.weight(1f),
                    label = { Text("Concurrence max") }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(s.requestsPerStep, { v -> vm.edit { it.copy(requestsPerStep = v) } }, Modifier.weight(1f),
                    label = { Text("Req./palier") }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            FlowRow(verticalArrangement = Arrangement.Center) {
                Check("Lier au Wi-Fi", s.bindWifi, !busy) { v -> vm.edit { it.copy(bindWifi = v) } }
                Check("Charge", s.load, !busy) { v -> vm.edit { it.copy(load = v) } }
                Check("Masquer n° série", s.redact, !busy) { v -> vm.edit { it.copy(redact = v) } }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(vm::detect, enabled = !busy) { Text("Détecter") }
                Button(vm::runProbe, enabled = !busy) { Text("Lancer la sonde") }
                OutlinedButton(vm::eventTest, enabled = !busy) { Text("Événements 30 s") }
                OutlinedButton(vm::dualNetworkTest, enabled = !busy) { Text("Double réseau") }
                OutlinedButton(vm::portScan, enabled = !busy) { Text("Ports") }
                OutlinedButton(onShare, enabled = !busy && s.lastRun != null) { Text("Partager (zip)") }
                if (busy) Button(vm::cancel) { Text("Annuler") }
            }
            Text(s.running?.let { "En cours : $it…" } ?: "Prêt", style = MaterialTheme.typography.labelMedium)
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list) {
                items(s.log) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 13.sp) }
            }
        }
    }
}

@Composable
private fun Check(label: String, v: Boolean, enabled: Boolean, on: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(v, on, enabled = enabled); Text(label, style = MaterialTheme.typography.bodySmall)
    }
