package com.ccapibara.rpsync.ui.gallery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import com.ccapibara.rpsync.domain.BackupMode
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.ui.Words
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import com.ccapibara.rpsync.data.camera.CameraState
import com.ccapibara.rpsync.data.media.ThumbRequest
import com.ccapibara.rpsync.ui.share.ShareSheet
import com.ccapibara.rpsync.ui.share.ShareUi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged


@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, FlowPreview::class)
@Composable
fun GalleryScreen(openViewer: (String) -> Unit, openStatus: () -> Unit, openSettings: () -> Unit, openSignature: () -> Unit = {}, vm: GalleryViewModel = hiltViewModel()) {
    val rows by vm.rows.collectAsStateWithLifecycle()
    val sel by vm.selection.collectAsStateWithLifecycle()
    val cam by vm.cameraState.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val shareUi by vm.shareUi.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val usbSt by vm.usbState.collectAsStateWithLifecycle()
    val columns by vm.columns.collectAsStateWithLifecycle()
    val edited by vm.editedUids.collectAsStateWithLifecycle()
    val sig by vm.signature.collectAsStateWithLifecycle()
    val trend by vm.signatureTrend.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.messages.collect { snack.showSnackbar(it) } }
    val grid = rememberLazyGridState()
    val ctx = LocalContext.current

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_START) vm.onStart(); if (e == Lifecycle.Event.ON_STOP) vm.onStop() }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    // Défilement : pause du backup ; chargement des vignettes à l'arrêt (debounce) ; préchargement adaptatif.
    LaunchedEffect(grid) {
        snapshotFlow { grid.isScrollInProgress }.distinctUntilChanged().collect { vm.onScrolling(it) }
    }
    LaunchedEffect(grid) {
        snapshotFlow { grid.isScrollInProgress to grid.layoutInfo.visibleItemsInfo.let { (it.firstOrNull()?.index ?: 0) to (it.lastOrNull()?.index ?: 0) } }
            .debounce(200).collect { (scrolling, range) -> if (!scrolling) vm.prefetch(range.first, range.second, columns) }
    }

    Scaffold(snackbarHost = { SnackbarHost(snack) }, topBar = {
        TopAppBar(
            title = { Text(if (sel.isEmpty()) "EOS RP" else if (sel.size == 1) "1 photo sélectionnée" else "${sel.size} photos sélectionnées") },
            navigationIcon = { if (sel.isNotEmpty()) IconButton(vm::clearSelection) { Icon(Icons.Default.Close, "Annuler la sélection") } },
            actions = {
                if (sel.isNotEmpty()) IconButton(vm::openShare) { Icon(Icons.Default.Share, "Partager") }
                else {
                    // toujours actif : hors connexion, un message explique pourquoi rien ne se passe
                    IconButton(vm::refresh, enabled = !refreshing) { Icon(Icons.Default.Refresh, "Relire la carte de l'appareil photo") }
                    IconButton(openSignature) { Icon(Icons.Default.AutoFixHigh, "Ma signature") }
                    IconButton(openSettings) { Icon(Icons.Default.Settings, "Réglages") }
                }
            },
        )
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            ConnectionBanner(cam, refreshing, usbSt)
            if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (sel.isEmpty()) BackupSummary(counts, mode, openStatus)
            if (sel.isEmpty() && trend != null) Text("Ta signature pourrait évoluer d'après tes réglages : voir la proposition ›",
                Modifier.fillMaxWidth().clickable(onClick = openSignature).padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            else Text("Touchez d'autres photos pour les ajouter, puis « Partager » en haut.", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall)
            if (rows.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(when (cam) {
                        is CameraState.Connected -> "Lecture de la carte…"
                        else -> "Aucune photo pour l'instant.\nBranchez l'appareil photo en USB-C, ou activez son Wi-Fi (« Camera Control API ») et connectez-y le téléphone."
                    }, style = MaterialTheme.typography.bodyLarge)
                }
            }
            // Pincer à deux doigts : taille des vignettes ; un doigt : défilement normal (non consommé)
            val zoomScope = androidx.compose.runtime.rememberCoroutineScope()
            LazyVerticalGrid(GridCells.Fixed(columns), state = grid, modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var cols = vm.columns.value; var accum = 1f
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val (c, a) = GridZoom.step(cols, accum, event.calculateZoom())
                                accum = a
                                if (c != cols) {
                                    val anchor = grid.firstVisibleItemIndex; cols = c; vm.setColumns(c)
                                    zoomScope.launch { grid.scrollToItem(anchor) }   // la photo du haut reste en place
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }) {
                rows.forEachIndexed { _, row ->
                    when (row) {
                        is GalleryRow.Header -> item(key = "h:" + row.day, span = { GridItemSpan(maxLineSpan) }, contentType = "h") {
                            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(Words.day(row.day), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                // Sélection du jour : seulement en mode sélection (une coche permanente se lisait « jour sauvegardé »)
                                if (sel.isNotEmpty()) Row(Modifier.toggleable(sel.containsAll(row.uids), role = Role.Checkbox) { vm.toggleDay(row.uids) },
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("Tout le jour", style = MaterialTheme.typography.labelMedium); Checkbox(sel.containsAll(row.uids), null)
                                } else Text(Words.count(row.uids.size), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp, top = 12.dp, bottom = 12.dp))
                            }
                        }
                        is GalleryRow.Item -> item(key = row.photo.uid, contentType = "p") {
                            val p = row.photo; val selected = p.uid in sel
                            Box(Modifier.padding(1.dp).aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
                                .combinedClickable(
                                    onClick = { if (sel.isNotEmpty()) vm.toggle(p.uid) else openViewer(p.uid) },
                                    onLongClick = { vm.toggle(p.uid) })) {
                                AsyncImage(
                                    model = ImageRequest.Builder(ctx).data(ThumbRequest(p.uid, p.cardPath)).apply {
                                        val params = if (sig.enabled && p.shareEditId == null && !Words.isVideo(p)) sig.apply(com.ccapibara.rpsync.domain.signature.Offset(p.adjEv, p.adjContrast)) else null
                                        if (params != null) { transformations(SignatureTransformation(params)); memoryCacheKey("t:${p.uid}:$params") } else memoryCacheKey("t:" + p.uid)
                                    }.build(),
                                    contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                // Seul le RAW est signalé : JPG/MP4 étaient du bruit pour les testeurs
                                if (Words.isRaw(p)) Text("RAW", color = Color.White, style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.align(Alignment.BottomStart).background(Color(0x88000000)).padding(horizontal = 3.dp))
                                BadgeIcon(p.badge(mode), Modifier.align(Alignment.TopEnd))
                                if (Words.isVideo(p)) Icon(Icons.Default.PlayCircle, "vidéo", tint = Color.White, modifier = Modifier.align(Alignment.Center).size(28.dp))
                                if (p.uid in edited && (p.shareEditId ?: 0) >= 0) Surface(Modifier.align(Alignment.TopStart).padding(3.dp), shape = RoundedCornerShape(50), color = Color(0x88000000)) {
                                    Icon(Icons.Default.AutoFixHigh, if ((p.shareEditId ?: 0) > 0) "version enregistrée choisie" else "a une version enregistrée",
                                        tint = if ((p.shareEditId ?: 0) > 0) Color(0xFFFFE082) else Color.White, modifier = Modifier.padding(2.dp).size(12.dp))
                                }
                                if (p.sharedAt != null) Surface(Modifier.align(Alignment.BottomEnd).padding(3.dp), shape = RoundedCornerShape(50), color = Color(0x88000000)) {
                                    Icon(Icons.Default.Share, "déjà partagée", tint = Color.White, modifier = Modifier.padding(2.dp).size(12.dp))
                                }
                                if (selected) Box(Modifier.fillMaxSize().background(Color(0x553366FF))) {
                                    Icon(Icons.Default.CheckCircle, null, tint = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(4.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (shareUi !is ShareUi.Idle) ShareSheet(shareUi, onStart = vm::startShare, onDismiss = vm::dismissShare, onLaunched = vm::onShareLaunched)
}

@Composable
private fun BadgeIcon(b: Badge, modifier: Modifier) {
    val (icon, tint, desc) = when (b) {
        Badge.ON_CAMERA -> Triple(Icons.Default.CameraAlt, Color.White, "seulement sur l'appareil photo")
        Badge.DOWNLOADING -> Triple(Icons.Default.Download, Color.White, "copie vers le téléphone en cours")
        Badge.LOCAL -> Triple(Icons.Default.PhoneAndroid, Color.White, "sur ce téléphone")
        Badge.UPLOADING -> Triple(Icons.Default.CloudUpload, Color(0xFFFFE082), "envoi vers kDrive en cours")
        Badge.BACKED_UP -> Triple(Icons.Default.CloudDone, Color(0xFFA5D6A7), "sauvegardée sur kDrive")
        Badge.FAILED -> Triple(Icons.Default.ErrorOutline, Color(0xFFEF9A9A), "problème, voir Sauvegarde")
    }
    Surface(modifier.padding(3.dp), shape = RoundedCornerShape(50), color = Color(0x88000000)) {
        Icon(icon, desc, tint = tint, modifier = Modifier.padding(2.dp).size(14.dp))
    }
}

@Composable
fun ConnectionBanner(cam: CameraState, refreshing: Boolean, usb: com.ccapibara.rpsync.data.usb.UsbState = com.ccapibara.rpsync.data.usb.UsbState.None) {
    val (text, color) = when (usb) {
        // USB prioritaire : son état remplace celui du Wi-Fi dès qu'un appareil est branché
        is com.ccapibara.rpsync.data.usb.UsbState.Connected -> (if (refreshing) "Appareil photo branché en USB-C · lecture de la carte…"
            else "Appareil photo branché en USB-C${usb.model?.let { " ($it)" } ?: ""}") to MaterialTheme.colorScheme.primaryContainer
        com.ccapibara.rpsync.data.usb.UsbState.WaitingPermission -> "Appareil photo branché : autorisez l'accès USB dans la fenêtre d'Android." to MaterialTheme.colorScheme.secondaryContainer
        com.ccapibara.rpsync.data.usb.UsbState.Connecting -> "Appareil photo branché : lecture de la carte en USB…" to MaterialTheme.colorScheme.secondaryContainer
        is com.ccapibara.rpsync.data.usb.UsbState.Failed -> "Connexion USB impossible : ${usb.reason}. Débranchez puis rebranchez." to MaterialTheme.colorScheme.errorContainer
        com.ccapibara.rpsync.data.usb.UsbState.None -> wifiBanner(cam, refreshing)
    }
    Text(text, Modifier.fillMaxWidth().background(color).padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun wifiBanner(cam: CameraState, refreshing: Boolean): Pair<String, androidx.compose.ui.graphics.Color> {
    return when (cam) {
        is CameraState.Connected -> (if (refreshing) "Appareil photo connecté · lecture de la carte…" else "Appareil photo connecté${cam.model?.let { " ($it)" } ?: ""}") to MaterialTheme.colorScheme.primaryContainer
        is CameraState.Connecting -> "Recherche de l'appareil photo… Branchez-le en USB-C, ou allumez son Wi-Fi." to MaterialTheme.colorScheme.secondaryContainer
        is CameraState.Reconnecting -> "Connexion à l'appareil photo perdue · nouvel essai…" to MaterialTheme.colorScheme.errorContainer
        CameraState.Idle -> "Appareil photo non connecté" to MaterialTheme.colorScheme.surfaceVariant
    }
}

/** Une ligne qui répond à « mes photos sont-elles à l'abri ? » ; ouvre l'écran Sauvegarde. */
@Composable
fun BackupSummary(counts: Map<PhotoState, Int>, mode: BackupMode, open: () -> Unit) {
    val n = { s: PhotoState -> counts[s] ?: 0 }
    val pending = n(PhotoState.DISCOVERED) + n(PhotoState.DOWNLOADING) + n(PhotoState.DOWNLOADED) + n(PhotoState.UPLOADING) + n(PhotoState.UPLOADED)
    val main = when (mode) {
        BackupMode.MANUAL -> "Mode manuel : rien n'est envoyé automatiquement" + if (n(PhotoState.VERIFIED) > 0) " · ${n(PhotoState.VERIFIED)} déjà sur kDrive" else ""
        BackupMode.WEBDAV -> "À l'abri sur kDrive : ${n(PhotoState.VERIFIED)} · à envoyer : $pending"
    }
    val problems = n(PhotoState.FAILED)
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Voir la sauvegarde", onClick = open)
        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(main, style = MaterialTheme.typography.bodySmall)
            if (problems > 0) Text("${Words.count(problems, "problème")} à régler", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}
