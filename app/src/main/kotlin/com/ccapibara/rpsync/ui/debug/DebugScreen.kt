package com.ccapibara.rpsync.ui.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ccapibara.rpsync.core.AppLog
import com.ccapibara.rpsync.core.Diagnostics
import com.ccapibara.rpsync.core.LogExport
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.media.ThumbCache
import com.ccapibara.rpsync.data.settings.Settings
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.scheduler.LoadClass
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DebugViewModel @Inject constructor(
    val conn: CameraConnection,
    val diag: Diagnostics,
    private val settings: SettingsRepository,
    val cache: ThumbCache,
) : ViewModel() {
    val s = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    fun adjust(f: (Settings) -> Settings) = viewModelScope.launch {
        settings.update(f)
        val n = settings.current()
        conn.scheduler.config = conn.scheduler.config.copy(maxConcurrency = n.schedMaxConcurrency, lowLatencyFactor = n.schedLowFactor,
            highLatencyFactor = n.schedHighFactor, breakerThreshold = n.schedBreakerThreshold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugScreen(onBack: () -> Unit, vm: DebugViewModel = hiltViewModel()) {
    val st by vm.conn.scheduler.stats.collectAsStateWithLifecycle()
    val cam by vm.conn.state.collectAsStateWithLifecycle()
    val facts by vm.diag.facts.collectAsStateWithLifecycle()
    val logs by AppLog.lines.collectAsStateWithLifecycle()
    val s by vm.s.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val mono = Modifier.fillMaxWidth()

    Scaffold(topBar = { TopAppBar(title = { Text("Debug") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } }) }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Text("Scheduler", style = MaterialTheme.typography.titleMedium) }
            item {
                Text(buildString {
                    appendLine("Boîtier : $cam")
                    appendLine("Disjoncteur : ${st.breaker} (échecs consécutifs ${st.consecutiveFailures})")
                    appendLine("Taux d'erreurs : ${"%.1f".format(st.errorRate * 100)} %")
                    for (c in LoadClass.entries) appendLine("$c : limite ${st.limits[c]} (plateau ${st.plateau[c] ?: "-"}) · en cours ${st.inFlight[c]} · p50 ${"%.0f".format(st.p50Ms[c] ?: 0.0)} ms · p95 ${"%.0f".format(st.p95Ms[c] ?: 0.0)} ms · réf. ${st.baselineMs[c]?.let { "%.0f".format(it) } ?: "?"} ms")
                    appendLine("Concurrence effective vignettes : ${st.effectiveSmallLimit}")
                    appendLine("File : ${st.queued.entries.joinToString { "${it.key}=${it.value}" }.ifEmpty { "vide" }}")
                    appendLine("Backup en pause : ${st.backupPaused} · préchargement : ${st.prefetchScreens} écran(s)")
                    append("Cache vignettes/aperçus : ${vm.cache.sizeBytes() / 1_048_576} Mo")
                }, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = mono)
            }
            item { Text("Seuils (provisoires, à caler sur docs/ccapi-benchmarks.md)", style = MaterialTheme.typography.titleSmall) }
            item { Stepper("Concurrence max", s.schedMaxConcurrency.toString(), { vm.adjust { it.copy(schedMaxConcurrency = (it.schedMaxConcurrency - 1).coerceAtLeast(1)) } }, { vm.adjust { it.copy(schedMaxConcurrency = (it.schedMaxConcurrency + 1).coerceAtMost(16)) } }) }
            item { Stepper("Facteur latence basse", "%.1f".format(s.schedLowFactor), { vm.adjust { it.copy(schedLowFactor = (it.schedLowFactor - 0.25).coerceAtLeast(1.0)) } }, { vm.adjust { it.copy(schedLowFactor = it.schedLowFactor + 0.25) } }) }
            item { Stepper("Facteur latence haute", "%.1f".format(s.schedHighFactor), { vm.adjust { it.copy(schedHighFactor = (it.schedHighFactor - 0.5).coerceAtLeast(1.5)) } }, { vm.adjust { it.copy(schedHighFactor = it.schedHighFactor + 0.5) } }) }
            item { Stepper("Seuil disjoncteur", s.schedBreakerThreshold.toString(), { vm.adjust { it.copy(schedBreakerThreshold = (it.schedBreakerThreshold - 1).coerceAtLeast(1)) } }, { vm.adjust { it.copy(schedBreakerThreshold = it.schedBreakerThreshold + 1) } }) }
            item { Stepper("Forcer limite vignettes", "${st.limits[LoadClass.SMALL]}", { vm.conn.scheduler.forceLimit(LoadClass.SMALL, (st.limits[LoadClass.SMALL] ?: 1) - 1) }, { vm.conn.scheduler.forceLimit(LoadClass.SMALL, (st.limits[LoadClass.SMALL] ?: 1) + 1) }) }
            item { Text("Constats sur l'appareil", style = MaterialTheme.typography.titleMedium) }
            item { Text(vm.conn.capabilities?.let { "CCAPI : ${it.paths.size} endpoints · contents=${it.contentsRoots} · polling=${it.pollingPath}" } ?: "CCAPI : pas encore découverte", fontSize = 12.sp) }
            items(facts.entries.toList()) { (k, v) -> Text("$k : $v", fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
            item { OutlinedButton({ ctx.startActivity(LogExport.intent(ctx, facts + ("scheduler" to st.toString()))) }) { Text("Exporter les logs") } }
            item { Text("Journal", style = MaterialTheme.typography.titleMedium) }
            items(logs.takeLast(200).reversed()) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 12.sp) }
        }
    }
}

@Composable
private fun Stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); OutlinedButton(minus) { Text("−") }; Text(value, Modifier.padding(horizontal = 8.dp)); OutlinedButton(plus) { Text("+") }
    }
