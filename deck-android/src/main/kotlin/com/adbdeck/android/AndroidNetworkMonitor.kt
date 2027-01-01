package com.adbdeck.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.adbdeck.core.ports.NetworkMonitor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address

class AndroidNetworkMonitor(context: Context) : NetworkMonitor {

    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val _isWifiConnected = MutableStateFlow(checkWifi())
    override val isWifiConnected: StateFlow<Boolean> = _isWifiConnected.asStateFlow()

    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var lastNetworkHandle: Long? = cm.activeNetwork?.takeIf { checkWifi() }?.networkHandle

    override val localIpv4Address: String?
        get() {
            val network = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
            val props = cm.getLinkProperties(network) ?: return null
            return props.linkAddresses
                .mapNotNull { it.address as? Inet4Address }
                .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                ?.hostAddress
        }

    override fun start(onNetworkAvailable: () -> Unit) {
        if (callback != null) return
        lastNetworkHandle = cm.activeNetwork?.takeIf { checkWifi() }?.networkHandle
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val handle = network.networkHandle
                val changed = lastNetworkHandle != handle
                lastNetworkHandle = handle
                _isWifiConnected.value = true
                if (changed) {
                    onNetworkAvailable()
                }
            }

            override fun onLost(network: Network) {
                if (lastNetworkHandle == network.networkHandle) {
                    lastNetworkHandle = null
                }
                _isWifiConnected.value = checkWifi()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                _isWifiConnected.value = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        }
        callback = cb
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        try {
            cm.registerNetworkCallback(request, cb)
        } catch (_: Exception) {
            callback = null
        }
    }

    override fun stop() {
        val cb = callback ?: return
        callback = null
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun checkWifi(): Boolean {
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}
