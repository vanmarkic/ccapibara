package com.ccapibara.rpsync.data.media

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.ccapibara.rpsync.core.Diagnostics
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.camera.Variant
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.scheduler.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import javax.inject.Inject
import javax.inject.Singleton

/** Requête de vignette pour Coil : identifiant + chemin sur la carte. */
data class ThumbRequest(val uid: String, val cardPath: String, val priority: Priority = Priority.VISIBLE)

/**
 * Vignettes : cache disque persistant d'abord (jamais redemandées au boîtier), puis CCAPI kind=thumbnail
 * via le scheduler. Pendant un défilement, rien n'est demandé au boîtier (on attend l'arrêt).
 * Si Coil annule (vignette sortie de l'écran), la requête quitte la file du scheduler.
 */
@Singleton
class ThumbnailLoader @Inject constructor(
    private val cache: ThumbCache,
    private val source: com.ccapibara.rpsync.data.camera.CameraSource,
    private val dao: PhotoDao,
    private val diag: Diagnostics,
) {
    /** Mis à jour par la galerie (debounce sur isScrollInProgress). */
    val scrollIdle = MutableStateFlow(true)

    suspend fun load(r: ThumbRequest): java.io.File? {
        if (cache.has(r.uid, ThumbCache.Kind.THUMB)) return cache.file(r.uid, ThumbCache.Kind.THUMB)
        if (!source.isConnected) return null
        if (r.priority == Priority.VISIBLE) scrollIdle.first { it }
        if (cache.has(r.uid, ThumbCache.Kind.THUMB)) return cache.file(r.uid, ThumbCache.Kind.THUMB)
        return runCatching {
            val t = source.active() ?: return null
            val b = t.thumbnail(r.cardPath, r.priority)
            cache.put(r.uid, ThumbCache.Kind.THUMB, b).also { dao.markThumb(r.uid) }
        }.onFailure { diag.record("ccapi.thumbnail.${r.cardPath.substringAfterLast('.').uppercase()}", "échec : ${it.message?.take(80)}") }
            .getOrNull()
    }

    inner class Factory : Fetcher.Factory<ThumbRequest> {
        override fun create(data: ThumbRequest, options: Options, imageLoader: ImageLoader): Fetcher = Fetcher {
            val f = load(data) ?: throw java.io.IOException("vignette indisponible")
            SourceFetchResult(ImageSource(f.toOkioPath(), FileSystem.SYSTEM), "image/jpeg", DataSource.DISK)
        }
    }
}
