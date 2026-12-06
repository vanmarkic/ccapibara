package com.ccapibara.rpsync.data.usb

import android.mtp.MtpDevice

/**
 * [PtpSession] sur android.mtp.MtpDevice (USB Host). Lecture seule : seules des méthodes de lecture sont appelées.
 * NON TESTÉ sur le RP (aucun appareil branché pendant le développement) : à valider sur matériel.
 */
class MtpPtpSession(private val device: MtpDevice) : PtpSession {
    override fun storageIds(): IntArray = device.storageIds ?: IntArray(0)
    override fun objectHandles(storageId: Int): IntArray = device.getObjectHandles(storageId, 0, 0) ?: IntArray(0)   // 0 = tous les objets
    override fun objectInfo(handle: Int): PtpObject? = device.getObjectInfo(handle)?.let {
        PtpObject(it.objectHandle, it.storageId, it.parent, it.name, it.format, it.compressedSizeLong,
            if (it.dateCreated > 0) it.dateCreated else it.dateModified)   // CaptureDate, sinon ModificationDate
    }
    /**
     * ObjectSize 64 bits : MtpDevice.getObjectSizeLong existe mais n'est pas publique ; appel par réflexion,
     * sans garantie (restrictions d'API cachées). Échec → -1 : le fichier > 4 Go est ignoré en USB, reste visible en Wi-Fi.
     */
    override fun objectSizeLong(handle: Int): Long = runCatching {
        val m = MtpDevice::class.java.getMethod("getObjectSizeLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        m.invoke(device, handle, device.getObjectInfo(handle)?.format ?: 0) as Long
    }.getOrDefault(-1L)
    override fun thumbnail(handle: Int): ByteArray? = device.getThumbnail(handle)
    override fun partialObject(handle: Int, offset: Long, size: Int, buffer: ByteArray): Int =
        device.getPartialObject64(handle, offset, size.toLong(), buffer).toInt()
}
