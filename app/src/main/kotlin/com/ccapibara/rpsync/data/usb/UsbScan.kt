package com.ccapibara.rpsync.data.usb

import com.ccapibara.rpsync.data.camera.CcapiJson
import com.ccapibara.rpsync.domain.CardPath
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Fichier média vu en USB, avec les valeurs NORMALISÉES de la clé v2. */
data class UsbFile(val handle: Int, val norm: String, val size: Long, val date: String, val name: String)

object UsbScan {
    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    /**
     * Date normalisée depuis les millisecondes d'Android. Android décode « YYYYMMDDThhmmss » comme heure LOCALE du
     * téléphone (suffixe Z exclu) ; on la reformate dans ce même fuseau pour retrouver l'heure écrite par le boîtier.
     * HYPOTHÈSE à vérifier sur RP : identique à lastmodifieddate de la CCAPI pour un même fichier.
     */
    fun date(millis: Long, tz: ZoneId): String = ISO.format(Instant.ofEpochMilli(millis).atZone(tz))

    /** Parcourt tous les stockages (triés par StorageID croissant → sd, sd2…) ; dossiers et non-médias ignorés. */
    fun scan(s: PtpSession, tz: ZoneId = ZoneId.systemDefault()): List<UsbFile> {
        val out = mutableListOf<UsbFile>()
        s.storageIds().sortedBy { it.toUInt() }.forEachIndexed { index, storage ->
            val objs: Map<Int, PtpObject> = s.objectHandles(storage).toList().mapNotNull { h -> s.objectInfo(h) }.associateBy { o -> o.handle }
            fun rel(o: PtpObject): String {
                val parts = ArrayDeque<String>(); var cur: PtpObject? = o; var guard = 0
                while (cur != null && guard++ < 64) {
                    parts.addFirst(cur.name)
                    cur = if (cur.parent == 0 || cur.parent == -1) null else objs[cur.parent]   // 0 / 0xFFFFFFFF = racine
                }
                return parts.joinToString("/")
            }
            for (o in objs.values) {
                if (o.isFolder || !CcapiJson.isMedia(o.name)) continue
                val size = if (o.compressedSize == PtpObject.SIZE_UNKNOWN_32) s.objectSizeLong(o.handle) else o.compressedSize
                if (size < 0) continue   // taille inconnue : pas de clé fiable, ignoré
                out += UsbFile(o.handle, CardPath.fromPtp(index, rel(o)), size, date(o.modifiedMillis, tz), o.name)
            }
        }
        return out
    }
}
