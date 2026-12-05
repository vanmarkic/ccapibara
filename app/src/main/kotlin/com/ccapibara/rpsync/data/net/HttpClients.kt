package com.ccapibara.rpsync.data.net

import android.net.Network
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class CameraHttpException(val code: Int, msg: String) : java.io.IOException("HTTP $code $msg")

object HttpClients {
    /**
     * Client dédié au boîtier : pool limité + keep-alive, connexion courte, lecture adaptée.
     * HTTP en clair autorisé UNIQUEMENT vers l'hôte du boîtier (2e barrière après network_security_config).
     */
    fun camera(network: Network?, host: String): OkHttpClient = OkHttpClient.Builder()
        .apply { if (network != null) socketFactory(network.socketFactory) }
        .connectionPool(ConnectionPool(8, 30, TimeUnit.SECONDS))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)      // le scheduler gère les retries
        .addInterceptor(Interceptor { chain ->
            val u = chain.request().url
            if (!u.isHttps && u.host != host) throw java.io.IOException("HTTP en clair refusé vers ${u.host}")
            chain.proceed(chain.request())
        })
        .build()

    /** Client Internet (kDrive) : HTTPS obligatoire, routé sur le réseau Internet choisi. */
    fun internet(network: Network?): OkHttpClient = OkHttpClient.Builder()
        .apply { if (network != null) socketFactory(network.socketFactory) }
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .addInterceptor(Interceptor { chain ->
            if (!chain.request().url.isHttps) throw java.io.IOException("HTTPS obligatoire")
            chain.proceed(chain.request())
        })
        .build()
}
