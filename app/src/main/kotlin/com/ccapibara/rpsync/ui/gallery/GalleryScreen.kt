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
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import com.ccapibara.rpsync.data.camera.CameraState
import com.ccapibara.rpsync.data.media.ThumbRequest
import com.ccapibara.rpsync.domain.MediaKind
import com.ccapibara.rpsync.domain.MediaTypes
import com.ccapibara.rpsync.ui.share.ShareSheet
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

private const val COLUMNS = 4

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, FlowPreview::class)
@Composable
fun GalleryScreen(openViewer: (String) -> Unit, openStatus: () -> Unit, openSettings: () -> Unit, vm: GalleryViewModel = hiltViewModel()) {
    val rows by vm.rows.collectAsStateWithLifecycle()
    val sel by vm.selection.collectAsStateWithLifecycle()
    val cam by vm.cameraState.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val shareUi by vm.shareUi.collectAsStateWithLifecycle()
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
            .debounce(200).collect { (scrolling, range) -> if (!scrolling) vm.prefetch(range.first, range.second, COLUMNS) }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if (sel.isEmpty()) "EOS RP" else "${sel.size} sélectionnée(s)") },
            navigationIcon = { if (sel.isNotEmpty()) IconButton(vm::clearSelection) { Icon(Icons.Default.Close, "Annuler la sélection") } },
            actions = {
                if (sel.isNotEmpty()) IconButton(vm::openShare) { Icon(Icons.Default.Share, "Partager") }
                else {
                    IconButton(vm::refresh, enabled = cam is CameraState.Connected && !refreshing) { Icon(Icons.Default.Refresh, "Actualiser") }
                    IconButton(openStatus) { Icon(Icons.Default.List, "État") }
                    IconButton(openSettings) { Icon(Icons.Default.Settings, "Réglages") }
                }
            },
        )
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            ConnectionBanner(cam, refreshing)
            if (rows.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(when (cam) {
                        is CameraState.Connected -> "Lecture de la carte…"
                        else -> "Aucune photo en cache.\nActivez la CCAPI sur le boîtier et connectez le téléphone à son Wi-Fi."
                    }, style = MaterialTheme.typography.bodyLarge)
                }
            }
            LazyVerticalGrid(GridCells.Fixed(COLUMNS), state = grid, modifier = Modifier.fillMaxSize()) {
                rows.forEachIndexed { _, row ->
                    when (row) {
                        is GalleryRow.Header -> item(key = "h:" + row.day, span = { GridItemSpan(maxLineSpan) }, contentType = "h") {
                            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${row.day}  ·  ${row.uids.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                if (sel.isNotEmpty()) Checkbox(sel.containsAll(row.uids), { vm.toggleDay(row.uids) })
                                else IconButton({ vm.toggleDay(row.uids) }) { Icon(Icons.Default.CheckCircle, "Sélectionner le jour", tint = MaterialTheme.colorScheme.outline) }
                            }
                        }
                        is GalleryRow.Item -> item(key = row.photo.uid, contentType = "p") {
                            val p = row.photo; val selected = p.uid in sel
                            Box(Modifier.padding(1.dp).aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
                                .combinedClickable(
                                    onClick = { if (sel.isNotEmpty()) vm.toggle(p.uid) else openViewer(p.uid) },
                                    onLongClick = { vm.toggle(p.uid) })) {
                                AsyncImage(
                                    model = ImageRequest.Builder(ctx).data(ThumbRequest(p.uid, p.cardPath)).memoryCacheKey("t:" + p.uid).build(),
                                    contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                Text(p.ext, color = Color.White, style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.align(Alignment.BottomStart).background(Color(0x88000000)).padding(horizontal = 3.dp))
                                BadgeIcon(p.badge(mode), Modifier.align(Alignment.TopEnd))
                                if (MediaTypes.kind(p.ext) == MediaKind.VIDEO) Text("▶", color = Color.White, modifier = Modifier.align(Alignment.Center))
                                if (p.sharedAt != null) Text("↗", color = Color.White, style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.align(Alignment.BottomEnd).background(Color(0x88000000)).padding(horizontal = 3.dp))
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

    if (shareUi !is ShareUi.Idle) ShareSheet(shareUi, sel.size, onStart = vm::startShare, onDismiss = vm::dismissShare, onLaunched = vm::onShareLaunched)
}

@Composable
private fun BadgeIcon(b: Badge, modifier: Modifier) {
    val (icon, tint, desc) = when (b) {
        Badge.ON_CAMERA -> Triple(Icons.Default.CameraAlt, Color.White, "sur le boîtier")
        Badge.LOCAL -> Triple(Icons.Default.PhoneAndroid, Color.White, "sur le téléphone")
        Badge.UPLOADING -> Triple(Icons.Default.CloudUpload, Color(0xFFFFE082), "envoi en cours")
        Badge.BACKED_UP -> Triple(Icons.Default.CloudDone, Color(0xFFA5D6A7), "sauvegardée")
        Badge.FAILED -> Triple(Icons.Default.ErrorOutline, Color(0xFFEF9A9A), "erreur")
    }
    Surface(modifier.padding(3.dp), shape = RoundedCornerShape(50), color = Color(0x88000000)) {
        Icon(icon, desc, tint = tint, modifier = Modifier.padding(2.dp).size(14.dp))
    }
}

@Composable
fun ConnectionBanner(cam: CameraState, refreshing: Boolean) {
    val (text, color) = when (cam) {
        is CameraState.Connected -> (if (refreshing) "Boîtier connecté · lecture de la carte…" else "Boîtier connecté${cam.model?.let { " · $it" } ?: ""}") to MaterialTheme.colorScheme.primaryContainer
        is CameraState.Connecting -> "Connexion au boîtier : ${cam.step}…" to MaterialTheme.colorScheme.secondaryContainer
        is CameraState.Reconnecting -> "Boîtier déconnecté · reconnexion… (${cam.reason})" to MaterialTheme.colorScheme.errorContainer
        CameraState.Idle -> "Boîtier déconnecté" to MaterialTheme.colorScheme.surfaceVariant
    }
    Text(text, Modifier.fillMaxWidth().background(color).padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
}
