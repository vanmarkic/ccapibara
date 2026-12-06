package com.ccapibara.rpsync.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Contrat de clé v2, commun à Android et macOS (docs/android/usb-key-contract-review.md, docs/macos/SPEC.md Feature 3).
 * Les valeurs de référence sont partagées avec le client macOS : elles ne doivent jamais changer.
 */
class KeyContractV2Test {

    @Test fun reference_values_shared_with_macos() {
        assertEquals("k:cc2befb42e5378eeb82b350975d0cf83", PhotoKey.final("sd/100CANON/IMG_4739.JPG", 3372215, "2026-12-05T00:25:38"))
        assertEquals("p:fc5811642f5fbf3cd7dc3c45048efcec", PhotoKey.provisional("sd/100CANON/IMG_4739.JPG"))
    }

    @Test fun wifi_and_usb_give_the_same_key_for_the_same_file() {
        val wifi = PhotoKey.final(CardPath.fromCcapi("/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG")!!, 3372215,
            CardDate.fromCcapi("Sat, 05 Dec 2026 00:25:38 GMT")!!)
        val usb = PhotoKey.final(CardPath.fromPtp(0, "DCIM/100CANON/IMG_4739.JPG"), 3372215, CardDate.fromPtp("20261205T002538.0")!!)
        assertEquals("k:cc2befb42e5378eeb82b350975d0cf83", wifi)
        assertEquals(wifi, usb)
    }

    @Test fun ccapi_paths() {
        assertEquals("sd/100CANON/IMG_4739.JPG", CardPath.fromCcapi("/ccapi/ver100/contents/sd/100CANON/IMG_4739.JPG"))
        assertEquals("sd/100CANON/IMG_4739.JPG", CardPath.fromCcapi("/ccapi/ver110/contents/SD/100CANON/IMG_4739.JPG"))   // carte en minuscules
        assertEquals("sd/100CANON", CardPath.fromCcapi("/ccapi/ver100/contents/sd/100CANON"))
        assertEquals("sd/100CANON/img_1.jpg", CardPath.fromCcapi("/ccapi/ver100/contents/sd/100CANON/img_1.jpg"))   // casse du fichier inchangée
        assertNull(CardPath.fromCcapi("/ccapi/ver100/deviceinformation"))
        assertEquals("sd/100CANON/IMG_1.JPG", CardPath.fromCcapi("sd/100CANON/IMG_1.JPG"))   // déjà normalisé : idempotent
    }

    @Test fun ccapi_address_from_norm_path() {
        assertEquals("/ccapi/ver100/contents/sd/100CANON/IMG_1.JPG", CardPath.toCcapi("/ccapi/ver100/contents", "sd/100CANON/IMG_1.JPG"))
        assertEquals("/ccapi/ver100/contents/sd/100CANON/IMG_1.JPG", CardPath.toCcapi("/ccapi/ver100/contents/", "sd/100CANON/IMG_1.JPG"))
    }

    @Test fun ptp_paths() {
        assertEquals("sd/100CANON/IMG_1.JPG", CardPath.fromPtp(0, "DCIM/100CANON/IMG_1.JPG"))
        assertEquals("sd2/100CANON/IMG_1.JPG", CardPath.fromPtp(1, "DCIM/100CANON/IMG_1.JPG"))
        assertEquals("sd/MISC/AUTXFER.TXT", CardPath.fromPtp(0, "MISC/AUTXFER.TXT"))          // hors DCIM : chemin gardé
        assertEquals("sd/100CANON/DCIM/X.JPG", CardPath.fromPtp(0, "DCIM/100CANON/DCIM/X.JPG")) // DCIM retiré seulement en tête
        assertEquals("sd/100CANON/IMG_1.JPG", CardPath.fromPtp(0, "/DCIM/100CANON/IMG_1.JPG"))
    }

    @Test fun dates() {
        assertEquals("2026-12-05T00:25:38", CardDate.fromCcapi("Sat, 05 Dec 2026 00:25:38 GMT"))
        for (raw in listOf("20261205T002538", "20261205T002538.0", "20261205T002538Z", "20261205T002538+0100", "20261205T002538.5-0500"))
            assertEquals(raw, "2026-12-05T00:25:38", CardDate.fromPtp(raw))
        assertNull(CardDate.fromPtp(""))
        assertNull(CardDate.fromPtp(null))
        assertNull(CardDate.fromCcapi("n/a"))
    }

    @Test fun size_is_plain_decimal() {
        // 5 Go : au-delà de 32 bits, écrit tel quel
        val big = PhotoKey.final("sd/100CANON/MVI_1.MP4", 5_000_000_000L, "2026-12-05T00:25:38")
        assertEquals(PhotoKey.final("sd/100CANON/MVI_1.MP4", 5_000_000_000L, "2026-12-05T00:25:38"), big)
    }
}
