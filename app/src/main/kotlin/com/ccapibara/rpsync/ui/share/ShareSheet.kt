package com.ccapibara.rpsync.ui.share

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ccapibara.rpsync.domain.SharePreset
import com.ccapibara.rpsync.ui.gallery.ShareUi

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(ui: ShareUi, count: Int, onStart: (SharePreset, Boolean) -> Unit, onDismiss: () -> Unit, onLaunched: () -> Unit) {
    val ctx = LocalContext.current
    var stripGps by remember { mutableStateOf(true) }
    var px by remember { mutableStateOf("1600") }
    var q by remember { mutableStateOf("80") }
    if (ui is ShareUi.Ready) LaunchedEffect(ui) { ctx.startActivity(ui.intent); onLaunched() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (ui) {
                ShareUi.Choosing -> {
                    Text("Partager $count élément(s)", style = MaterialTheme.typography.titleMedium)
                    Button({ onStart(SharePreset.Original, stripGps) }, Modifier.fillMaxWidth()) { Text("Original (fichiers complets, CR3 inclus)") }
                    Text("Les photos absentes du téléphone sont d'abord téléchargées depuis le boîtier.", style = MaterialTheme.typography.bodySmall)
                    for (p in listOf(SharePreset.MESSAGING, SharePreset.SOCIAL, SharePreset.INSTAGRAM)) {
                        OutlinedButton({ onStart(p, stripGps) }, Modifier.fillMaxWidth()) {
                            Text(when (p) { is SharePreset.LongEdge -> "${p.label} — ${p.px} px, q${p.quality}"; is SharePreset.Width -> "${p.label} — largeur ${p.px} px"; else -> p.label })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(px, { px = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Bord long px") },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedTextField(q, { q = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Qualité") },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedButton({ onStart(SharePreset.custom(px.toIntOrNull() ?: 1600, q.toIntOrNull() ?: 80), stripGps) }) { Text("Perso.") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(stripGps, { stripGps = it }); Text("Retirer la localisation GPS (versions redimensionnées)")
                    }
                    Text("Vidéos : toujours partagées en original. Les copies redimensionnées sont temporaires et jamais sauvegardées.",
                        style = MaterialTheme.typography.bodySmall)
                }
                is ShareUi.Preparing -> {
                    val p = ui.p
                    Text("Préparation ${minOf(p.done + 1, p.total)}/${p.total}", style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator({ if (p.total == 0) 0f else p.done.toFloat() / p.total }, Modifier.fillMaxWidth())
                    if (p.bytesTotal != null && p.bytesTotal > 0) {
                        Text("${p.current} — ${p.bytes / 1_048_576} / ${p.bytesTotal / 1_048_576} Mo", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator({ p.bytes.toFloat() / p.bytesTotal }, Modifier.fillMaxWidth())
                    } else Text(p.current, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onDismiss) { Text("Annuler") }
                }
                is ShareUi.Error -> { Text("Échec : ${ui.message}", color = MaterialTheme.colorScheme.error); OutlinedButton(onDismiss) { Text("Fermer") } }
                is ShareUi.Ready -> Text("Ouverture du sélecteur…" + if (ui.skipped.isNotEmpty()) "\nIgnorés : ${ui.skipped.joinToString()}" else "")
                ShareUi.Idle -> {}
            }
        }
    }
}
