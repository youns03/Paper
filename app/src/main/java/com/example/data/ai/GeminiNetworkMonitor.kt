package com.example.data.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Single centralized OkHttpClient shared by ViewModel and WorkManager workers.
 *
 * Ensures unified DNS policy (system DNS -> retry -> validated DoH fallback),
 * bounded connection pooling, explicit timeouts, and clean socket/DNS reset on
 * connectivity changes.
 */
internal object GeminiHttpClient {
    @Volatile
    private var dnsInstance: GeminiApiDns? = null
    @Volatile
    private var poolInstance: ConnectionPool? = null

    val dns: GeminiApiDns by lazy {
        GeminiApiDns(dohResolver = PublicDohResolver()).also { dnsInstance = it }
    }

    private val pool: ConnectionPool by lazy {
        ConnectionPool(5, 3, TimeUnit.MINUTES).also { poolInstance = it }
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(dns)
            .connectionPool(pool)
            .retryOnConnectionFailure(true)
            .connectTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .readTimeout(150, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()
    }

    /** Evicts pooled sockets if initialized so subsequent retries establish fresh connections. */
    fun evictIdleConnections() {
        runCatching { poolInstance?.evictAll() }
    }

    /** Clears cached DNS entries and dead sockets if initialized when the network drops or changes. */
    fun onNetworkChanged() {
        runCatching { dnsInstance?.clearCache() }
        evictIdleConnections()
    }
}

/**
 * Observes real Android connectivity (excluding unvalidated captive portals when possible)
 * and automatically clears stale Gemini sockets/DNS whenever the default network changes.
 */
class AndroidNetworkMonitor(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _isOnline = MutableStateFlow(checkCurrentlyOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runCatching {
                val nowOnline = checkCurrentlyOnline()
                _isOnline.value = nowOnline
                // Fresh network route available: clear any stale DNS/socket state from the prior network.
                GeminiHttpClient.onNetworkChanged()
            }
        }

        override fun onLost(network: Network) {
            runCatching {
                _isOnline.value = checkCurrentlyOnline()
                GeminiHttpClient.onNetworkChanged()
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            runCatching {
                val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                _isOnline.value = hasInternet && validated
            }
        }
    }

    private var registered = false

    init {
        registered = runCatching {
            connectivityManager?.registerDefaultNetworkCallback(callback)
            connectivityManager != null
        }.getOrDefault(false)
    }

    fun isCurrentlyOnline(): Boolean {
        val online = checkCurrentlyOnline()
        _isOnline.value = online
        return online
    }

    fun dispose() {
        if (registered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
            registered = false
        }
    }

    private fun checkCurrentlyOnline(): Boolean {
        val cm = connectivityManager ?: return true
        return runCatching {
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val notSuspended = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            hasInternet && notSuspended && validated
        }.getOrDefault(true)
    }
}
