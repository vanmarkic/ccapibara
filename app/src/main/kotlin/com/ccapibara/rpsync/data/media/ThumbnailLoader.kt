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

    /**
     * Sens de prise de vue de la photo : mémorisé en base, sinon lu une fois dans l'en-tête de l'original
     * (64 Ko, Range en Wi-Fi, lecture partielle en USB). 0 si inconnu et appareil injoignable.
     */
    private suspend fun orientation(r: ThumbRequest): Int {
        dao.get(r.uid)?.orientation?.takeIf { it != 0 }?.let { return it }
        val t = source.active() ?: return 0
        val o = runCatching { Orient.fromHeader(t.header(r.cardPath, priority = r.priority)) }.getOrDefault(0)
        if (o != 0) dao.setOrientation(r.uid, o)
        return o
    }

    suspend fun load(r: ThumbRequest): java.io.File? {
        if (cache.has(r.uid, ThumbCache.Kind.THUMB)) return cache.file(r.uid, ThumbCache.Kind.THUMB)
        // vignette d'avant la 0.6.2 : redressée dès que le sens est connu, sinon servie telle quelle
        if (cache.has(r.uid, ThumbCache.Kind.LEGACY_THUMB)) {
            val legacy = cache.file(r.uid, ThumbCache.Kind.LEGACY_THUMB)
            val o = orientation(r)
            if (o == 0) return legacy
            return cache.put(r.uid, ThumbCache.Kind.THUMB, Orient.fix(legacy.readBytes(), o)).also { legacy.delete() }
        }
        if (!source.isConnected) return null
        if (r.priority == Priority.VISIBLE) scrollIdle.first { it }
        if (cache.has(r.uid, ThumbCache.Kind.THUMB)) return cache.file(r.uid, ThumbCache.Kind.THUMB)
        return runCatching {
            val t = source.active() ?: return null
            val b = t.thumbnail(r.cardPath, r.priority)
            // les vignettes de l'appareil n'ont pas d'EXIF : on les redresse d'après l'original
            cache.put(r.uid, ThumbCache.Kind.THUMB, Orient.fix(b, orientation(r))).also { dao.markThumb(r.uid) }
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
