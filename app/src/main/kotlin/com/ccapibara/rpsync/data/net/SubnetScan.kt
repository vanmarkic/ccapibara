package com.ccapibara.rpsync.data.net

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Recherche de l'appareil sur le sous-réseau du Wi-Fi : connexion TCP en parallèle sur le port CCAPI
 * (8080) de chaque adresse du /24, puis GET /ccapi uniquement sur les ports ouverts.
 * Au-delà d'un /24, on se limite au /24 du téléphone (65 000 adresses seraient trop lentes).
 */
object SubnetScan {
    /** Ordre des essais avant tout balayage : saisie manuelle, dernière adresse sur ce réseau, passerelle, serveur DHCP. */
    fun candidates(manual: String?, remembered: String?, gateway: String?, dhcp: String?): List<String> =
        listOfNotNull(manual, remembered, gateway, dhcp).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun hosts(ipv4: String, prefix: Int): List<String> {
        val p = ipv4.split('.').map { it.toInt() }
        val base = "${p[0]}.${p[1]}.${p[2]}."
        val range = if (prefix >= 24) {
            val size = 1 shl (32 - prefix); val start = p[3] / size * size
            (start + 1) until (start + size - 1)
        } else 1..254
        return range.map { base + it }.filter { it != ipv4 }
    }

    /** Premier hôte (ordre croissant) au port ouvert ET reconnu comme appareil par [confirm] ; null sinon. */
    suspend fun find(
        hosts: List<String>, port: Int,
        connect: suspend (host: String, port: Int, timeoutMs: Int) -> Boolean,
        confirm: suspend (host: String) -> Boolean,
        timeoutMs: Int = 400, parallelism: Int = 64,
    ): String? = coroutineScope {
        val gate = Semaphore(parallelism)
        val open = hosts.map { h -> async { gate.withPermit { h.takeIf { runCatching { connect(h, port, timeoutMs) }.getOrDefault(false) } } } }
            .awaitAll().filterNotNull()
        open.firstOrNull { runCatching { confirm(it) }.getOrDefault(false) }
    }
}
