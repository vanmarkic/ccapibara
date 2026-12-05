package com.ccapibara.rpsync.ui.viewer

import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ccapibara.rpsync.data.camera.CameraConnection
import com.ccapibara.rpsync.data.db.PhotoDao
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.data.media.JpegSource
import com.ccapibara.rpsync.data.media.LocalMediaStore
import com.ccapibara.rpsync.data.media.PreviewResolver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class ExifSummary(val lines: List<Pair<String, String>>)

@HiltViewModel
class ViewerViewModel @Inject constructor(
    dao: PhotoDao,
    private val resolver: PreviewResolver,
    private val local: LocalMediaStore,
    val conn: CameraConnection,
) : ViewModel() {
    val photos: StateFlow<List<PhotoEntity>> = dao.observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    suspend fun preview(p: PhotoEntity): JpegSource? = resolver.best(p, allowNetwork = true)

    suspend fun exif(src: JpegSource): ExifSummary? = withContext(Dispatchers.IO) {
        runCatching {
            val e = when (src) {
                is JpegSource.FileSrc -> ExifInterface(src.file)
                is JpegSource.UriSrc -> local.open(src.uri)?.use { ExifInterface(it) } ?: return@runCatching null
            }
            fun a(t: String) = e.getAttribute(t)
            val l = mutableListOf<Pair<String, String>>()
            a(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { l += "Date" to it }
            a(ExifInterface.TAG_FOCAL_LENGTH)?.let { l += "Focale" to (e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).let { f -> "%.0f mm".format(f) }) }
            e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { l += "Ouverture" to "f/%.1f".format(it) }
            e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { l += "Vitesse" to (if (it < 1) "1/${Math.round(1 / it)} s" else "%.1f s".format(it)) }
            a(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { l += "ISO" to it }
            a(ExifInterface.TAG_LENS_MODEL)?.let { l += "Objectif" to it }
            ExifSummary(l)
        }.getOrNull()
    }
}
