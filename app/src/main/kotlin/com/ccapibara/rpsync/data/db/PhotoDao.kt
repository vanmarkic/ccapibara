package com.ccapibara.rpsync.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.ccapibara.rpsync.domain.PhotoState
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoDao {
    @Query("SELECT * FROM photos ORDER BY sortKey DESC, cardPath DESC")
    fun observeAll(): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photos WHERE uid = :uid") suspend fun get(uid: String): PhotoEntity?
    @Query("SELECT * FROM photos WHERE uid IN (:uids)") suspend fun getAll(uids: List<String>): List<PhotoEntity>
    @Query("SELECT * FROM photos WHERE uid = :uid") fun observe(uid: String): Flow<PhotoEntity?>
    @Query("SELECT * FROM photos WHERE cardPath = :path") suspend fun byPath(path: String): List<PhotoEntity>
    @Query("SELECT * FROM photos WHERE dir = :dir") suspend fun byDir(dir: String): List<PhotoEntity>
    @Query("SELECT * FROM photos WHERE state = :state AND wanted = 1 ORDER BY sortKey ASC LIMIT :limit")
    suspend fun wantedIn(state: PhotoState, limit: Int = 500): List<PhotoEntity>
    @Query("SELECT * FROM photos WHERE state = :state ORDER BY sortKey ASC")
    suspend fun inState(state: PhotoState): List<PhotoEntity>
    @Query("SELECT * FROM photos WHERE uid LIKE 'p:%' AND onCard = 1 ORDER BY sortKey DESC LIMIT :limit")
    suspend fun provisional(limit: Int): List<PhotoEntity>
    @Query("SELECT state, COUNT(*) AS n FROM photos GROUP BY state") fun observeCounts(): Flow<List<StateCount>>
    @Query("SELECT * FROM photos WHERE state = 'FAILED' ORDER BY updatedAt DESC") fun observeFailed(): Flow<List<PhotoEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertIgnore(p: PhotoEntity): Long
    @Upsert suspend fun upsert(p: PhotoEntity)
    @Query("DELETE FROM photos WHERE uid = :uid") suspend fun delete(uid: String)

    @Query("UPDATE photos SET onCard = :onCard WHERE dir = :dir") suspend fun setOnCardForDir(dir: String, onCard: Boolean)
    @Query("UPDATE photos SET thumbCached = 1 WHERE uid = :uid") suspend fun markThumb(uid: String)
    @Query("UPDATE photos SET previewCached = 1 WHERE uid = :uid") suspend fun markPreview(uid: String)
    @Query("UPDATE photos SET sharedAt = :t WHERE uid IN (:uids)") suspend fun markShared(uids: List<String>, t: Long)

    /** Reprise après arrêt brutal : états transitoires → état stable précédent. */
    @Query("UPDATE photos SET state = 'DISCOVERED' WHERE state = 'DOWNLOADING'") suspend fun resetDownloading()
    @Query("UPDATE photos SET state = 'DISCOVERED' WHERE state = 'UPLOADING'") suspend fun resetUploading()   // flux : on renvoie depuis l'appareil

    /** Remplace une ligne provisoire par sa clé définitive (fusion si elle existe déjà). */
    @Transaction
    suspend fun rekey(old: PhotoEntity, new: PhotoEntity): PhotoEntity {
        val existing = get(new.uid)
        delete(old.uid)
        return if (existing != null) existing.copy(onCard = true, cardPath = new.cardPath).also { upsert(it) }
        else new.also { upsert(it) }
    }

    // ---------------------------------------------------------------- versions retouchées
    @Insert suspend fun insertEdit(e: EditEntity): Long
    @Query("SELECT * FROM edits WHERE photoUid = :uid ORDER BY createdAt") fun observeEdits(uid: String): Flow<List<EditEntity>>
    @Query("SELECT * FROM edits WHERE id = :id") suspend fun edit(id: Long): EditEntity?
    @Query("SELECT DISTINCT photoUid FROM edits") fun observeEditedUids(): Flow<List<String>>
    @Query("SELECT * FROM edits ORDER BY photoUid, createdAt") fun observeAllEdits(): Flow<List<EditEntity>>
    @Query("UPDATE photos SET shareEditId = :editId WHERE uid = :uid") suspend fun setShareEdit(uid: String, editId: Long?)

    // ---------------------------------------------------------------- signature
    @Query("UPDATE photos SET adjEv = :ev, adjContrast = :contrast, adjusted = :adjusted WHERE uid = :uid")
    suspend fun setAdjustment(uid: String, ev: Double, contrast: Double, adjusted: Boolean)
    @Query("UPDATE photos SET features = :f WHERE uid = :uid") suspend fun setFeatures(uid: String, f: String)
    @Query("SELECT * FROM photos WHERE adjusted = 1 AND features IS NOT NULL") suspend fun examples(): List<PhotoEntity>
    @Query("SELECT * FROM photos WHERE adjusted = 1 AND features IS NOT NULL") fun observeExamples(): Flow<List<PhotoEntity>>
    /** Adopter une tendance : les photos ajustées gardent leur rendu (écarts recalés). */
    @Query("UPDATE photos SET adjEv = adjEv - :ev, adjContrast = adjContrast - :contrast WHERE adjusted = 1")
    suspend fun shiftAdjustments(ev: Double, contrast: Double)

    @Query("UPDATE photos SET orientation = :o WHERE uid = :uid") suspend fun setOrientation(uid: String, o: Int)

    @Upsert suspend fun upsertDir(d: DirEntity)
    @Query("SELECT * FROM dirs WHERE path = :path") suspend fun dir(path: String): DirEntity?
}
