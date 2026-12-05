package com.ccapibara.rpsync.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
            Page(photos[page], vm, showInfo, onZoom = { zoomed = it })
        }
        if (!zoomed && stepPage(pager.currentPage, photos.size, -1) != null)
            IconButton({ go(-1) }, Modifier.align(Alignment.CenterStart).padding(8.dp).background(Color(0x66000000), CircleShape)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Photo précédente", tint = Color.White)
            }
        if (!zoomed && stepPage(pager.currentPage, photos.size, +1) != null)
            IconButton({ go(+1) }, Modifier.align(Alignment.CenterEnd).padding(8.dp).background(Color(0x66000000), CircleShape)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Photo suivante", tint = Color.White)
            }
        TopAppBar(
            title = { Text(photos.getOrNull(pager.currentPage)?.name ?: "", color = Color.White) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour", tint = Color.White) } },
            actions = { IconButton({ showInfo = !showInfo }) { Icon(Icons.Default.Info, "Infos", tint = Color.White) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0x66000000)),
        )
    }
}

@Composable
private fun Page(p: PhotoEntity, vm: ViewerViewModel, showInfo: Boolean, onZoom: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val src by produceState<JpegSource?>(null, p.uid) { value = vm.preview(p) }
    val exif by produceState<ExifSummary?>(null, src) { value = src?.let { vm.exif(it) } }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(Modifier.fillMaxSize()
        .pointerInput(p.uid) {
            detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f; onZoom(scale > 1f) })
        }
        .pointerInput(p.uid) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 8f)
                offset = if (scale == 1f) Offset.Zero else offset + pan
                onZoom(scale > 1f)
            }
        }) {
        val mod = Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
        // vignette immédiate, remplacée par l'aperçu (display / JPG / embarqué) dès qu'il est prêt
        AsyncImage(ImageRequest.Builder(ctx).data(ThumbRequest(p.uid, p.cardPath)).memoryCacheKey("t:" + p.uid).build(), p.name, mod, contentScale = ContentScale.Fit)
        when (val s = src) {
            is JpegSource.FileSrc -> AsyncImage(s.file, p.name, mod, contentScale = ContentScale.Fit)
            is JpegSource.UriSrc -> AsyncImage(s.uri, p.name, mod, contentScale = ContentScale.Fit)
            null -> {}
        }
        if (showInfo) Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xAA000000)).padding(12.dp)) {
            val t = MaterialTheme.typography.bodySmall
            Text(p.cardPath, color = Color.White, style = t)
            Text("Aperçu : ${src?.label ?: "indisponible"}", color = Color.White, style = t)
            Text("État : ${p.state}${p.lastError?.let { " — $it" } ?: ""}${p.sharedAt?.let { " · partagée le " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) } ?: ""}", color = Color.White, style = t)
            p.size?.let { Text("Taille : ${it / 1024} Ko", color = Color.White, style = t) }
            exif?.lines?.forEach { (k, v) -> Text("$k : $v", color = Color.White, style = t) }
            if (exif == null && src != null) Text("EXIF indisponible pour cet aperçu", color = Color.White, style = t)
        }
    }
}
