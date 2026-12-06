package com.ccapibara.rpsync.data.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import com.ccapibara.rpsync.core.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Réseau obtenu par requestNetwork. Le trafic est routé par socketFactory, jamais par
 * bindProcessToNetwork (qui casserait l'autre flux). Garder le handle tant qu'on s'en sert.
 */
class NetHandle internal constructor(
    val network: Network,
    private val cm: ConnectivityManager,
    private val cb: ConnectivityManager.NetworkCallback,
    private val lostFlag: MutableStateFlow<Boolean>,
) {
    val lost: StateFlow<Boolean> = lostFlag
    fun release() { runCatching { cm.unregisterNetworkCallback(cb) } }
    /** Passerelle IPv4 par défaut : en mode point d'accès, probablement le boîtier (HYPOTHÈSE). */
    fun gateway(): String? = cm.getLinkProperties(network)?.routes
        ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
    /** Adresse IPv4 du téléphone et longueur de préfixe sur ce réseau. */
    fun ipv4(): Pair<String, Int>? = cm.getLinkProperties(network)?.linkAddresses
        ?.firstOrNull { it.address is Inet4Address }?.let { it.address.hostAddress!! to it.prefixLength }
    /** Serveur DHCP (Android 11+), souvent l'appareil lui-même en mode point d'accès. */
    fun dhcpServer(): String? = if (android.os.Build.VERSION.SDK_INT >= 30)
        (cm.getLinkProperties(network)?.dhcpServerAddress as? Inet4Address)?.hostAddress?.takeIf { it != "0.0.0.0" } else null
    /** Clé du réseau sans permission de localisation (le nom du Wi-Fi en exigerait une) : « 192.168.1.0/24 ». */
    fun subnetKey(): String? = ipv4()?.let { (ip, _) -> ip.substringBeforeLast('.') + ".0/24" }
    fun hasValidatedInternet() = cm.getNetworkCapabilities(network)?.let {
        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } ?: false
    fun describe(): String {
        val lp = cm.getLinkProperties(network); val c = cm.getNetworkCapabilities(network)
        return "iface=${lp?.interfaceName} gw=${gateway()} internet=${c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)} " +
            "validated=${c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)} wifi=${c?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)}"
    }
}

@Singleton
class NetworkProvider @Inject constructor(@ApplicationContext context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    /**
     * Wi-Fi du boîtier.
     *  - SSID connu : WifiNetworkSpecifier (Android affiche sa boîte de dialogue de connexion).
     *  - sinon : n'importe quel Wi-Fi, sans exiger Internet (l'utilisateur s'est connecté lui-même,
     *    ou mode infrastructure : même routeur / hotspot).
     */
    suspend fun cameraNetwork(ssid: String?, password: String?, timeoutMs: Long = 20_000): NetHandle? {
        val b = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (!ssid.isNullOrBlank()) {
            val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
                if (!password.isNullOrEmpty()) setWpa2Passphrase(password)
            }.build()
            b.setNetworkSpecifier(spec)
        }
        return request(b.build(), timeoutMs, "camera")
    }

    /**
     * Réseau Internet pour kDrive. Wi-Fi validé s'il existe ; sinon cellulaire si autorisé.
     * Ne retourne jamais le Wi-Fi du boîtier (non validé).
     */
    suspend fun internetNetwork(allowCellular: Boolean, timeoutMs: Long = 15_000): NetHandle? {
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).build()
        request(wifi, if (allowCellular) 2_000 else timeoutMs, "wifi-internet")?.let { return it }
        if (!allowCellular) return null
        val cell = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        return request(cell, timeoutMs, "cellular")
    }

    private suspend fun request(req: NetworkRequest, timeoutMs: Long, label: String): NetHandle? {
        val lost = MutableStateFlow(false)
        var cb: ConnectivityManager.NetworkCallback? = null
        val h = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (cont.isActive) cont.resume(NetHandle(network, cm, this, lost))
                    }
                    override fun onLost(network: Network) { lost.value = true }
                    override fun onUnavailable() { if (cont.isActive) cont.resume(null) }
                }
                cb = callback
                runCatching { cm.requestNetwork(req, callback) }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
        if (h == null) { cb?.let { runCatching { cm.unregisterNetworkCallback(it) } }; AppLog.w("Net", "$label : aucun réseau") }
        else AppLog.i("Net", "$label : ${h.describe()}")
        return h
    }
}
