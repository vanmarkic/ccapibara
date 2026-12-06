package com.ccapibara.rpsync.data.usb

/**
 * Accès PTP minimal, en LECTURE SEULE (aucune suppression, aucune écriture d'objet).
 * Implémenté par [MtpPtpSession] (android.mtp.MtpDevice) ; un faux en test.
 * Appels bloquants, une transaction à la fois (sérialisés par [UsbTransport]).
 */
interface PtpSession {
    fun storageIds(): IntArray
    /** Tous les objets d'un stockage (fichiers et dossiers). */
    fun objectHandles(storageId: Int): IntArray
    fun objectInfo(handle: Int): PtpObject?
    /** Propriété ObjectSize (0xDC04, 64 bits) ; -1 si indisponible. */
    fun objectSizeLong(handle: Int): Long
    fun thumbnail(handle: Int): ByteArray?
    /** Lit [size] octets à partir de [offset] dans [buffer] ; renvoie le nombre lu. */
    fun partialObject(handle: Int, offset: Long, size: Int, buffer: ByteArray): Int
}

/**
 * [compressedSize] = ObjectCompressedSize (32 bits, non signé ; 0xFFFFFFFF au-delà de 4 Go).
 * [modifiedMillis] = ModificationDate PTP telle que décodée par Android (heure locale du boîtier interprétée dans le
 * fuseau du téléphone, cf. [UsbScan]). Contrat v3 : JAMAIS CaptureDate, qui diffère de ±1 s de la date Wi-Fi sur
 * 29 fichiers sur 53 (mesuré sur RP, session macOS) ; ModificationDate = lastmodifieddate CCAPI.
 */
data class PtpObject(
    val handle: Int, val storageId: Int, val parent: Int, val name: String, val format: Int,
    val compressedSize: Long, val modifiedMillis: Long,
) {
    val isFolder get() = format == FORMAT_ASSOCIATION
    companion object { const val FORMAT_ASSOCIATION = 0x3001; const val SIZE_UNKNOWN_32 = 0xFFFFFFFFL }
}
