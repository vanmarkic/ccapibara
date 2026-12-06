package com.ccapibara.rpsync.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.ui.Words
import com.ccapibara.rpsync.ui.share.ShareSheet
import com.ccapibara.rpsync.ui.share.ShareUi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.JpegSource
import com.ccapibara.rpsync.data.media.ThumbRequest
import kotlinx.coroutines.launch

/** Clé de cache Coil qui change avec le contenu (préréglage, ◀ ▶, version) : sinon l'ancienne image reste affichée. */
fun bytesKey(prefix: String, bytes: ByteArray) = "$prefix:${bytes.size}:${java.util.Arrays.hashCode(bytes)}"

/** Page voisine pour les flèches, ou null au bord. */
fun stepPage(current: Int, count: Int, delta: Int): Int? = (current + delta).takeIf { it in 0 until count }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(startUid: String, onBack: () -> Unit, vm: ViewerViewModel = hiltViewModel()) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    if (photos.isEmpty()) return
    val start = photos.indexOfFirst { it.uid == startUid }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = start) { photos.size }
    var zoomed by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    val mode by vm.mode.collectAsStateWithLifecycle()
    val shareUi by vm.shareCtl.ui.collectAsStateWithLifecycle()
    val sel by vm.selection.collectAsStateWithLifecycle()
    val sig by vm.signature.collectAsStateWithLifecycle()
    val original by vm.showOriginal.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    var tuning by remember { mutableStateOf(false) }
    val edits by vm.edits.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.messages.collect { snack.showSnackbar(it) } }
    val ctx = LocalContext.current

    // Plein écran ouvert : backup en pause ; chaque changement de page compte comme activité.
    DisposableEffect(Unit) { val release = vm.conn.scheduler.holdBackup(); onDispose { release() } }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { vm.conn.scheduler.notifyUserActivity(); zoomed = false } }

    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    fun go(delta: Int): Boolean {
        if (zoomed) return false
        val target = stepPage(pager.currentPage, photos.size, delta) ?: return false
        scope.launch { pager.animateScrollToPage(target) }
        return true
    }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Box(Modifier.fillMaxSize().background(Color.Black)
        .focusRequester(focus).focusable()
        .onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) false
            else when (e.key) { Key.DirectionLeft -> go(-1); Key.DirectionRight -> go(+1); else -> false }
        }) {
        HorizontalPager(pager, userScrollEnabled = !zoomed, beyondViewportPageCount = 1, key = { photos[it].uid }) { page ->
            Page(photos[page], vm, showInfo, mode, signed = sig.enabled && !original, sigKey = sig.toString(), onZoom = { zoomed = it })
        }
        if (!zoomed && stepPage(pager.currentPage, photos.size, -1) != null)
            IconButton({ go(-1) }, Modifier.align(Alignment.CenterStart).padding(8.dp).background(Color(0x66000000), CircleShape)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Plus récente", tint = Color.White)
            }
        if (!zoomed && stepPage(pager.currentPage, photos.size, +1) != null)
            IconButton({ go(+1) }, Modifier.align(Alignment.CenterEnd).padding(8.dp).background(Color(0x66000000), CircleShape)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Plus ancienne", tint = Color.White)
            }
        TopAppBar(
            title = {
                Column {
                    Text(photos.getOrNull(pager.currentPage)?.name ?: "", color = Color.White)
                    if (sel.isNotEmpty()) Text(if (sel.size == 1) "1 photo sélectionnée" else "${sel.size} photos sélectionnées",
                        color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
            },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = Color.White) } },
            actions = {
                // bascule globale signature / original
                if (sig.enabled) TextButton({ vm.toggleOriginal() }) { Text(if (original) "Original" else "Signature", color = Color.White) }
                photos.getOrNull(pager.currentPage)?.let { cur ->
                    val on = cur.uid in sel
                    IconButton({ vm.toggleSelected(cur) }) {
                        Icon(if (on) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            if (on) "Retirer de la sélection" else "Sélectionner cette photo", tint = Color.White)
                    }
                }
                IconButton({ showInfo = !showInfo }) { Icon(Icons.Default.Info, if (showInfo) "Masquer les détails" else "Détails (date, heure, emplacement)", tint = Color.White) }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0x66000000)),
        )
        // Actions de la photo affichée : partager, lire (vidéo), réessayer (en erreur)
        photos.getOrNull(pager.currentPage)?.let { cur ->
            Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (Words.isVideo(cur)) FilledTonalButton({ vm.play(cur) { ctx.startActivity(it) } }) {
                    Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Lire la vidéo") }
                if (com.ccapibara.rpsync.domain.MediaTypes.kind(cur.ext) == com.ccapibara.rpsync.domain.MediaKind.JPEG && !tuning)
                    FilledTonalButton({ tuning = true }) { Icon(Icons.Default.AutoFixHigh, "Ajuster cette photo (par rapport à ta signature)") }
                if (cur.state == PhotoState.FAILED) FilledTonalButton({ vm.retry(cur) }) {
                    Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Réessayer") }
                FilledTonalButton({ vm.share(cur) }) { Icon(Icons.Default.Share, null); Spacer(Modifier.width(6.dp)); Text(if (sel.isEmpty()) "Partager" else "Partager (${sel.size})") }
            }
        }
        // Versions : la version choisie est affichée ET partagée
        photos.getOrNull(pager.currentPage)?.takeIf { com.ccapibara.rpsync.domain.MediaTypes.kind(it.ext) == com.ccapibara.rpsync.domain.MediaKind.JPEG }?.let { cur -> (edits[cur.uid] ?: emptyList()).let { list ->
            Row(Modifier.align(Alignment.TopStart).padding(top = 104.dp, start = 8.dp).background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                .padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Version :", color = Color.White, style = MaterialTheme.typography.labelMedium)
                if (sig.enabled) androidx.compose.material3.FilterChip(cur.shareEditId == null, { vm.chooseVersion(cur, null) }, { Text("Signature") })
                androidx.compose.material3.FilterChip(cur.shareEditId == -1L || (!sig.enabled && cur.shareEditId == null), { vm.chooseVersion(cur, -1L) }, { Text("Original") })
                list.forEach { e -> androidx.compose.material3.FilterChip(cur.shareEditId == e.id, { vm.chooseVersion(cur, e.id) }, { Text(e.label) }) }
            }
        } }
        // Réglage fin de la photo, RELATIF à la signature (enregistré aussitôt), suggestion apprise, export kDrive
        if (tuning) photos.getOrNull(pager.currentPage)?.let { cur ->
            val sugg by produceState<com.ccapibara.rpsync.domain.signature.Offset?>(null, cur.uid, cur.adjusted, cur.features) { value = vm.suggestion(cur) }
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 64.dp).fillMaxWidth()
                .background(Color(0xCC000000)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (cur.adjEv == 0.0 && cur.adjContrast == 0.0) "Ta signature, sans écart"
                    else "Ta signature %+.2f IL · contraste %+.2f".format(java.util.Locale.FRANCE, cur.adjEv, cur.adjContrast),
                    color = Color.White, style = MaterialTheme.typography.labelLarge)
                sugg?.let { o ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("D'après tes photos semblables : %+.2f IL".format(java.util.Locale.FRANCE, o.ev) + if (o.contrast != 0.0) ", contraste %+.2f".format(java.util.Locale.FRANCE, o.contrast) else "",
                            color = Color(0xFFFFE082), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton({ vm.applySuggestion(cur, o) }) { Text("Appliquer") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ vm.adjust(cur, dEv = -com.ccapibara.rpsync.domain.AutoTone.EV_STEP) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Plus sombre", tint = Color.White) }
                    Text("IL", color = Color.White)
                    IconButton({ vm.adjust(cur, dEv = com.ccapibara.rpsync.domain.AutoTone.EV_STEP) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Plus clair", tint = Color.White) }
                    IconButton({ vm.adjust(cur, dContrast = -0.1) }) { Text("C−", color = Color.White) }
                    IconButton({ vm.adjust(cur, dContrast = 0.1) }) { Text("C+", color = Color.White) }
                    TextButton({ vm.resetAdjustment(cur) }) { Text("Réinitialiser", color = Color.White) }
                    IconButton({ tuning = false }) { Icon(Icons.Default.Close, "Fermer le réglage", tint = Color.White) }
                }
                FilledTonalButton({ vm.saveVersion(cur) }, enabled = cur.uid !in saving) { Text(if (cur.uid in saving) "Envoi…" else "Enregistrer cette version sur kDrive") }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
    }
    if (shareUi !is ShareUi.Idle) ShareSheet(shareUi, onStart = vm::startShare, onDismiss = vm.shareCtl::dismiss, onLaunched = vm::onShareLaunched)
}

@Composable
private fun Page(p: PhotoEntity, vm: ViewerViewModel, showInfo: Boolean, mode: BackupMode, signed: Boolean, sigKey: String, onZoom: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    // version retouchée choisie : son aperçu (kDrive) remplace celui de l'original
    val src by produceState<JpegSource?>(null, p.uid, p.shareEditId) { value = p.shareEditId?.takeIf { it > 0 }?.let { vm.editPreview(it) } ?: vm.preview(p) }
    val exif by produceState<ExifSummary?>(null, src) { value = src?.let { vm.exif(it) } }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(Modifier.fillMaxSize()
        .pointerInput(p.uid) {
            detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f; onZoom(scale > 1f) })
        }
        .pointerInput(p.uid) {
            // Pincer pour zoomer ; glisser à un doigt sans zoom est laissé au pager (photo suivante/précédente).
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    val fingers = event.changes.count { it.pressed }
                    if (fingers >= 2 || scale > 1f) {
                        scale = (scale * event.calculateZoom()).coerceIn(1f, 8f)
                        offset = if (scale == 1f) Offset.Zero else offset + event.calculatePan()
                        onZoom(scale > 1f)
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }) {
        val mod = Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
        // vignette immédiate, remplacée par l'aperçu (display / JPG / embarqué) dès qu'il est prêt
        AsyncImage(ImageRequest.Builder(ctx).data(ThumbRequest(p.uid, p.cardPath)).memoryCacheKey("t:" + p.uid).build(), p.name, mod, contentScale = ContentScale.Fit)
        when (val s = src) {
            is JpegSource.FileSrc -> AsyncImage(s.file, p.name, mod, contentScale = ContentScale.Fit)
            is JpegSource.UriSrc -> AsyncImage(s.uri, p.name, mod, contentScale = ContentScale.Fit)
            // clé = contenu : l'aperçu de l'original et celui d'une retouche ne doivent jamais partager le cache de Coil
            is JpegSource.BytesSrc -> AsyncImage(ImageRequest.Builder(ctx).data(s.bytes).memoryCacheKey(bytesKey("p:" + p.uid, s.bytes)).build(), p.name, mod, contentScale = ContentScale.Fit)
            null -> {}
        }
        // version retouchée choisie mais aperçu introuvable : le dire plutôt que montrer l'original en silence
        if ((p.shareEditId ?: 0) > 0 && src == null) Text("Version retouchée : aperçu en cours de chargement depuis kDrive, ou indisponible (pas d'Internet ?)",
            Modifier.align(Alignment.Center).background(Color(0xCC000000)).padding(12.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        // signature (+ écart de la photo) par-dessus l'aperçu ; pas sur une version retouchée déjà choisie
        val sp by produceState<com.ccapibara.rpsync.data.media.Wand.Preview?>(null, src, signed, sigKey, p.adjEv, p.adjContrast, p.shareEditId) {
            value = if (signed && p.shareEditId == null && com.ccapibara.rpsync.domain.MediaTypes.kind(p.ext) == com.ccapibara.rpsync.domain.MediaKind.JPEG) vm.signed(p, src) else null
        }
        sp?.let { AsyncImage(ImageRequest.Builder(ctx).data(it.bytes).memoryCacheKey(bytesKey("s:" + p.uid, it.bytes)).build(), "${p.name} avec ta signature", mod, contentScale = ContentScale.Fit) }
        // Problème : visible sans ouvrir les détails (les testeurs ne trouvaient pas quoi faire)
        if (p.state == PhotoState.FAILED && !showInfo) Text("Problème : " + Words.error(p.lastError),
            Modifier.align(Alignment.TopCenter).padding(top = 96.dp).background(Color(0xCCB3261E), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        if (showInfo) Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xDD000000)).padding(16.dp).padding(bottom = 64.dp)) {
            val t = MaterialTheme.typography.bodyMedium
            Text(Words.captured(p.captureDate) ?: exif?.lines?.firstOrNull { it.first == "Date" }?.second ?: "Date de prise de vue inconnue",
                color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text(Words.where(p, mode), color = Color.White, style = t)
            p.sharedAt?.let { Text("Déjà partagée le " + java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, java.util.Locale.FRANCE).format(java.util.Date(it)), color = Color.White, style = t) }
            listOfNotNull(Words.size(p.size), if (Words.isRaw(p)) "fichier RAW" else null).joinToString(" · ").takeIf { it.isNotEmpty() }
                ?.let { Text(it, color = Color.White, style = t) }
            exif?.lines?.filter { it.first != "Date" }?.takeIf { it.isNotEmpty() }
                ?.let { l -> Text(l.joinToString("  ·  ") { it.second }, color = Color.White, style = t) }
            var tech by remember { mutableStateOf(false) }
            TextButton({ tech = !tech }) { Text(if (tech) "Masquer les détails techniques" else "Détails techniques", color = Color.LightGray) }
            if (tech) {
                val s2 = MaterialTheme.typography.bodySmall
                Text(p.cardPath, color = Color.LightGray, style = s2)
                Text("État interne : ${p.state}${p.lastError?.let { " — $it" } ?: ""}", color = Color.LightGray, style = s2)
                Text("Aperçu : ${src?.label ?: "indisponible"}", color = Color.LightGray, style = s2)
            }
        }
    }
}
