package com.tvpulte.app.remote

import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * HTTP-клиенты для локальных протоколов ТВ.
 *
 * Телевизоры Samsung (wss://…:8002) и LG (wss://…:3001) используют
 * самоподписанные сертификаты, Philips — тоже. Верификация там
 * невозможна в принципе, поэтому для домашней сети применяем
 * trust-all клиент. Это осознанный компромисс локальных ТВ-протоколов:
 * трафик не должен выходить за пределы домашней LAN.
 */
object HttpClients {

    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Сокетная фабрика для не-HTTP протоколов поверх TLS (MQTT Hisense). */
    val trustAllSocketFactoryPublic: javax.net.ssl.SSLSocketFactory
        get() = trustAllSocketFactory

    private val trustAllSocketFactory by lazy {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(trustAllManager), SecureRandom())
        ctx.socketFactory
    }

    private val acceptAllHosts = HostnameVerifier { _, _ -> true }

    /** Обычный клиент с щедрыми таймаутами — для команд и REST. */
    val trustAll: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .sslSocketFactory(trustAllSocketFactory, trustAllManager)
            .hostnameVerifier(acceptAllHosts)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .applyWebSocketPingRule()
            .build()
    }

    /** Короткие таймауты — для сканирования сети. */
    val scanner: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .sslSocketFactory(trustAllSocketFactory, trustAllManager)
            .hostnameVerifier(acceptAllHosts)
            .connectTimeout(700, TimeUnit.MILLISECONDS)
            .readTimeout(900, TimeUnit.MILLISECONDS)
            .writeTimeout(700, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun OkHttpClient.Builder.applyWebSocketPingRule(): OkHttpClient.Builder = this
}
