package com.ccapibara.rpsync.ui.share

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ccapibara.rpsync.domain.SharePreset
import com.ccapibara.rpsync.ui.Words

/**
 * Tailles indicatives par photo d'un capteur 24 Mpx en JPEG : ESTIMATIONS, non mesurées sur ce boîtier.
 * Elles ne servent qu'à répondre à « est-ce trop lourd ? » ; le « ≈ » le dit à l'utilisateur.
 */
private fun approxPerPhoto(p: SharePreset): String = when (p) {
    SharePreset.MESSAGING -> "≈ 0,4 Mo"
    SharePreset.SOCIAL -> "≈ 0,8 Mo"
    SharePreset.INSTAGRAM -> "≈ 0,3 Mo"
    else -> ""
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(ui: ShareUi, onStart: (List<String>, SharePreset, Boolean) -> Unit, onDismiss: () -> Unit, onLaunched: () -> Unit) {
    val ctx = LocalContext.current
    var stripGps by remember { mutableStateOf(true) }
    var custom by remember { mutableStateOf(false) }
    var px by remember { mutableStateOf("1600") }
    var q by remember { mutableStateOf("80") }
    if (ui is ShareUi.Ready) LaunchedEffect(ui) { ctx.startActivity(ui.intent); onLaunched() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (ui) {
                is ShareUi.Choosing -> {
                    val n = ui.uids.size
                    Text("Envoyer ${Words.count(n)}", style = MaterialTheme.typography.titleLarge)
                    Text("Choisissez la taille :", style = MaterialTheme.typography.bodyMedium)
                    Option("Légère — messages (WhatsApp, SMS, e-mail)", "${approxPerPhoto(SharePreset.MESSAGING)} par photo") { onStart(ui.uids, SharePreset.MESSAGING, stripGps) }
                    Option("Moyenne — réseaux sociaux", "${approxPerPhoto(SharePreset.SOCIAL)} par photo") { onStart(ui.uids, SharePreset.SOCIAL, stripGps) }
                    Option("Instagram", "${approxPerPhoto(SharePreset.INSTAGRAM)} par photo") { onStart(ui.uids, SharePreset.INSTAGRAM, stripGps) }
                    Option("Originale — pleine qualité",
                        listOfNotNull(Words.size(ui.bytes)?.let { "$it au total" }, if (ui.hasRaw) "fichiers RAW inclus, lourds" else null)
                            .joinToString(" · ").ifEmpty { "fichiers complets" }) { onStart(ui.uids, SharePreset.Original, stripGps) }
                    if (ui.hasVideo) Text("Les vidéos sont toujours envoyées en original.", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().toggleable(stripGps, role = Role.Checkbox) { stripGps = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(stripGps, null); Text("Ne pas joindre le lieu de prise de vue")
                    }
                    TextButton({ custom = !custom }) { Text(if (custom) "Masquer la taille personnalisée" else "Taille personnalisée…") }
                    if (custom) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(px, { px = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Plus grand côté (pixels)") },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedTextField(q, { q = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Qualité (1–100)") },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedButton({ onStart(ui.uids, SharePreset.custom(px.toIntOrNull() ?: 1600, q.toIntOrNull() ?: 80), stripGps) }) { Text("Envoyer") }
                    }
                }
                is ShareUi.Preparing -> {
                    val p = ui.p
                    Text("Préparation de ${Words.count(p.total)}… (${minOf(p.done + 1, p.total)}/${p.total})", style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator({ if (p.total == 0) 0f else p.done.toFloat() / p.total }, Modifier.fillMaxWidth())
                    if (p.bytesTotal != null && p.bytesTotal > 0) {
                        Text("Copie depuis l'appareil photo : ${Words.size(p.bytes) ?: "0 Ko"} / ${Words.size(p.bytesTotal)}", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator({ p.bytes.toFloat() / p.bytesTotal }, Modifier.fillMaxWidth())
                    }
                    OutlinedButton(onDismiss) { Text("Annuler") }
                }
                is ShareUi.Error -> {
                    Text(ui.title, style = MaterialTheme.typography.titleMedium)
                    ui.hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ui.retry?.let { r -> Button(r) { Text("Réessayer") } }
                        OutlinedButton(onDismiss) { Text("Fermer") }
                    }
                }
                is ShareUi.Ready -> Text("Choix de l'application…" + if (ui.skipped.isNotEmpty()) "\nNon envoyées : ${ui.skipped.joinToString()}" else "")
                ShareUi.Idle -> {}
            }
        }
    }
}

@Composable
private fun Option(title: String, detail: String, onClick: () -> Unit) =
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(detail) },
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick))
