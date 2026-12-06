package com.ccapibara.rpsync.ui.signature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.media.ThumbRequest
import com.ccapibara.rpsync.data.settings.SettingsRepository
import com.ccapibara.rpsync.domain.AutoTone
import com.ccapibara.rpsync.domain.MediaKind
import com.ccapibara.rpsync.domain.MediaTypes
import com.ccapibara.rpsync.domain.signature.Example
import com.ccapibara.rpsync.domain.signature.Features
import com.ccapibara.rpsync.domain.signature.Learner
import com.ccapibara.rpsync.domain.signature.Offset
import com.ccapibara.rpsync.domain.signature.Signature
import com.ccapibara.rpsync.domain.signature.SignatureCodec
import com.ccapibara.rpsync.ui.gallery.SignatureTransformation
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class SignatureViewModel @Inject constructor(private val settings: SettingsRepository, private val dao: PhotoDao,
    private val sync: com.ccapibara.rpsync.data.backup.SignatureSync) : ViewModel() {
    val signature: StateFlow<Signature> = settings.settings.map { SignatureCodec.decode(it.signatureJson) ?: Signature() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Signature())
    /** 9 photos JPEG récentes avec vignette, pour juger la signature sur des scènes variées. */
    val samples = dao.observeAll().map { l -> l.filter { it.thumbCached && MediaTypes.kind(it.ext) == MediaKind.JPEG }.take(9) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** Tendance apprise sur les photos ajustées à la main (null : rien de cohérent sur plusieurs familles de scènes). */
    val trend: StateFlow<Offset?> = combine(dao.observeExamples(), signature) { ex, _ ->
        Learner().globalTrend(ex.mapNotNull { e -> Features.decode(e.features)?.let { Example(it, Offset(e.adjEv, e.adjContrast)) } })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun set(s: Signature) = viewModelScope.launch { settings.update { it.copy(signatureJson = SignatureCodec.encode(s)) }; sync.localChanged() }
    /** Adopter : la base bouge, les photos ajustées gardent exactement leur rendu (écarts recalés). */
    fun adopt(t: Offset) = viewModelScope.launch {
        val (s2, _) = Learner.adopt(signature.value, t, Offset())
        settings.update { it.copy(signatureJson = SignatureCodec.encode(s2)) }
        dao.shiftAdjustments(t.ev, t.contrast)
        sync.localChanged()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignatureScreen(onBack: () -> Unit, vm: SignatureViewModel = hiltViewModel()) {
    val sig by vm.signature.collectAsStateWithLifecycle()
    val samples by vm.samples.collectAsStateWithLifecycle()
    val trend by vm.trend.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf<AutoTone.Params?>(null) }   // pendant un glissement de curseur
    var before by remember { mutableStateOf(false) }
    val p = draft ?: sig.base
    val ctx = LocalContext.current
    fun commit(np: AutoTone.Params) { draft = null; vm.set(sig.copy(base = np)) }

    Scaffold(topBar = { TopAppBar(title = { Text("Ma signature") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
        actions = { TextButton({ before = !before }) { Text(if (before) "Avant" else "Après") } }) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ta façon de retoucher, appliquée à chaque photo de manière relative : chaque scène est d'abord mesurée, puis amenée vers ton rendu. Tu peux ensuite affiner photo par photo.",
                style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth().toggleable(sig.enabled, role = androidx.compose.ui.semantics.Role.Switch) { vm.set(sig.copy(enabled = it)) },
                verticalAlignment = Alignment.CenterVertically) {
                Text("Appliquer ma signature partout", Modifier.weight(1f)); Switch(sig.enabled, null)
            }
            trend?.let { t ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Tes réglages photo par photo vont dans le même sens, quelles que soient les scènes : " +
                            listOfNotNull(t.ev.takeIf { it != 0.0 }?.let { "%+.2f IL".format(Locale.FRANCE, it) }, t.contrast.takeIf { it != 0.0 }?.let { "contraste %+.2f".format(Locale.FRANCE, it) }).joinToString(", ") +
                            ". L'intégrer à ta signature ? Les photos déjà réglées garderont leur rendu.", style = MaterialTheme.typography.bodyMedium)
                        FilledTonalButton({ vm.adopt(t) }) { Text("Adopter") }
                    }
                }
            }
            // grille d'aperçus : 3 × 3 vignettes avec la signature en cours de réglage
            samples.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    row.forEach { ph ->
                        AsyncImage(ImageRequest.Builder(ctx).data(ThumbRequest(ph.uid, ph.cardPath)).apply {
                            if (!before) { transformations(SignatureTransformation(p)); memoryCacheKey("sig:${ph.uid}:$p") } else memoryCacheKey("t:" + ph.uid)
                        }.build(), ph.name, Modifier.weight(1f).aspectRatio(1f), contentScale = ContentScale.Crop)
                    }
                }
            }
            if (samples.isEmpty()) Text("Les aperçus apparaîtront quand des vignettes seront disponibles.", style = MaterialTheme.typography.bodySmall)
            Text("Point de départ", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AutoTone.PRESETS.forEach { (name, pr) -> FilterChip(p == pr, { commit(pr) }, { Text(name) }) }
            }
            Setting("Tons : plus sombre ← → plus clair", p.ev, -1f..1f, "%+.2f IL") { v, done -> draft = p.copy(ev = v); if (done) commit(p.copy(ev = v)) }
            Setting("Contraste : S inversé (doux) ← → S (punchy)", p.contrast, -1f..1f, "%+.2f") { v, done -> draft = p.copy(contrast = v); if (done) commit(p.copy(contrast = v)) }
            Setting("Retenue des clairs (visages, ciels)", p.highlights, 0f..0.75f, "%.2f") { v, done -> draft = p.copy(highlights = v); if (done) commit(p.copy(highlights = v)) }
            Setting("Normalisation de l'exposition (0 = aucune)", p.strength, 0f..1f, "%.2f") { v, done -> draft = p.copy(strength = v); if (done) commit(p.copy(strength = v)) }
        }
    }
}

@Composable
private fun Setting(label: String, value: Double, range: ClosedFloatingPointRange<Float>, fmt: String, on: (Double, Boolean) -> Unit) {
    var v by remember(value) { mutableStateOf(value.toFloat()) }
    LaunchedEffect(value) { v = value.toFloat() }
    Column {
        Row { Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Text(fmt.format(Locale.FRANCE, v)) }
        Slider(v, { v = it; on(it.toDouble(), false) }, valueRange = range, onValueChangeFinished = { on(((v * 100).toInt() / 100.0), true) })
    }
}
