package com.ccapibara.rpsync.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.ccapibara.rpsync.domain.PhotoState

@Entity(
    tableName = "photos",
    indices = [Index("cardPath"), Index("state"), Index("dayKey"), Index("sortKey")],
)
data class PhotoEntity(
    /** Clé d'unicité (PhotoKey) : provisoire « p: » tant que taille/date inconnues. */
    @PrimaryKey val uid: String,
    val cardPath: String,
    val name: String,
    val ext: String,
    val dir: String,
    val size: Long? = null,
    val captureDate: String? = null,
    val dayKey: String? = null,
    /** Tri : date de prise de vue, sinon chemin (numérotation). */
    val sortKey: String,
    val state: PhotoState = PhotoState.DISCOVERED,
    val attempts: Int = 0,
    val lastError: String? = null,
    val failedFrom: PhotoState? = null,
    val onCard: Boolean = true,
    val localUri: String? = null,
    val localSize: Long? = null,
    val downloadedAt: Long? = null,
    val localDeletedAt: Long? = null,
    /** Mode 2 : chemin distant tenté/obtenu (persisté AVANT le PUT, pour une reprise idempotente). */
    val remotePath: String? = null,
    val verifiedAt: Long? = null,
    val sharedAt: Long? = null,
    val thumbCached: Boolean = false,
    val previewCached: Boolean = false,
    /** Sélectionnée pour le backup automatique (format coché au moment de la découverte). */
    val wanted: Boolean = false,
    val discoveredAt: Long = System.currentTimeMillis(),
    /** Version à partager : null = original ; sinon id d'une retouche ([EditEntity]). */
    val shareEditId: Long? = null,
    /** Écart de la photo par rapport à la signature (relatif : la signature peut évoluer). */
    @ColumnInfo(defaultValue = "0") val adjEv: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val adjContrast: Double = 0.0,
    /** Écart choisi à la main : exemple pour l'apprentissage. */
    @ColumnInfo(defaultValue = "0") val adjusted: Boolean = false,
    /** Mesures de la scène (vignette), cf. Features.encode. */
    val features: String? = null,
    /** Sens de prise de vue (code EXIF, lu dans l'en-tête de l'original) ; 0 = pas encore lu. */
    @ColumnInfo(defaultValue = "0") val orientation: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** Version retouchée d'une photo, enregistrée sur kDrive à côté de l'original (jamais sur le téléphone). */
@Entity(tableName = "edits", indices = [Index("photoUid")])
data class EditEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val photoUid: String,
    val remotePath: String,
    /** Ex. « Ombres +0,30 IL ». */
    val label: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "dirs")
data class DirEntity(
    @PrimaryKey val path: String,
    val fileCount: Int,
    /** Empreinte de l'ensemble des fichiers listés (détection d'une carte réinitialisée). */
    val signature: String,
    val listedAt: Long,
)

data class StateCount(@ColumnInfo(name = "state") val state: PhotoState, @ColumnInfo(name = "n") val n: Int)
