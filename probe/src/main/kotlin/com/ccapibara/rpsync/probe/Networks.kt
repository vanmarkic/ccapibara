package com.ccapibara.rpsync.probe

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Routage réseau sans bindProcessToNetwork : chaque client OkHttp reçoit la socketFactory
 * du réseau voulu.
 *  - Wi-Fi du boîtier : TRANSPORT_WIFI, sans exiger NET_CAPABILITY_INTERNET (le Wi-Fi du boîtier n'en a pas).
 *  - Internet : TRANSPORT_CELLULAR + INTERNET.
 * Le callback reste enregistré tant que le réseau est utilisé (sinon Android peut le libérer).
 */
class NetworkHandle(val network: Network, private val cm: ConnectivityManager, private val cb: ConnectivityManager.NetworkCallback) {
    fun release() = runCatching { cm.unregisterNetworkCallback(cb) }
    /** Passerelle IPv4 par défaut du réseau — en mode point d'accès, probablement le boîtier (HYPOTHÈSE). */
    fun gateway(): String? = cm.getLinkProperties(network)?.routes
        ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
    fun describe(): String {
        val caps = cm.getNetworkCapabilities(network)
        val lp = cm.getLinkProperties(network)
        return "iface=${lp?.interfaceName} addr=${lp?.linkAddresses?.joinToString()} gw=${gateway()} " +
            "internet=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)} " +
            "validated=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)}"
    }
}

suspend fun requestNetwork(cm: ConnectivityManager, transport: Int, internet: Boolean, timeoutMs: Long = 10_000): NetworkHandle? {
    val req = NetworkRequest.Builder().addTransportType(transport).apply {
        if (internet) addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        else removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.build()
    var registered: ConnectivityManager.NetworkCallback? = null
    val handle = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (cont.isActive) cont.resume(NetworkHandle(network, cm, this))
                }
            }
            registered = cb
            cm.requestNetwork(req, cb)
        }
    }
    if (handle == null) registered?.let { runCatching { cm.unregisterNetworkCallback(it) } }
    return handle
}

/** Client dédié au boîtier : HTTP en clair autorisé uniquement vers cameraHost. */
fun cameraClient(network: Network?, cameraHost: String): OkHttpClient =
    OkHttpClient.Builder()
        .apply { if (network != null) socketFactory(network.socketFactory) }
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false) // la sonde doit voir les erreurs telles quelles
        .addInterceptor(Interceptor { chain ->
            val u = chain.request().url
            require(u.isHttps || u.host == cameraHost) { "HTTP en clair refusé vers ${u.host}" }
            chain.proceed(chain.request())
        })
        .build()

fun internetClient(network: Network?): OkHttpClient =
    OkHttpClient.Builder()
        .apply { if (network != null) socketFactory(network.socketFactory) }
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .addInterceptor(Interceptor { chain ->
            require(chain.request().url.isHttps) { "HTTPS obligatoire" }
            chain.proceed(chain.request())
        })
        .build()
