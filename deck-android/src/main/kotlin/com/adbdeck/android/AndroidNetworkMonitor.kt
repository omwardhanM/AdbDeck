package com.adbdeck.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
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
    private val lock = Any()
    private val wifiNetworks = linkedSetOf<Network>()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var stopped = false

    @Volatile
    private var cachedIpv4: String? = readIpv4(cm.activeNetwork)

    private val _isWifiConnected = MutableStateFlow(checkActiveWifi())
    override val isWifiConnected: StateFlow<Boolean> = _isWifiConnected.asStateFlow()

    override val localIpv4Address: String?
        get() = cachedIpv4

    override fun start(onNetworkAvailable: () -> Unit) {
        val cb: ConnectivityManager.NetworkCallback
        synchronized(lock) {
            if (callback != null) return
            stopped = false
            wifiNetworks.clear()
            cm.activeNetwork?.takeIf(::isWifiNetwork)?.let { net ->
                wifiNetworks.add(net)
                cachedIpv4 = readIpv4(net)
            }
            _isWifiConnected.value = wifiNetworks.isNotEmpty()
            cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val notify: Boolean
                    synchronized(lock) {
                        if (stopped) return
                        val added = wifiNetworks.add(network)
                        cachedIpv4 = readIpv4(network) ?: cachedIpv4
                        _isWifiConnected.value = true
                        notify = added
                    }
                    if (notify) onNetworkAvailable()
                }

                override fun onLost(network: Network) {
                    synchronized(lock) {
                        if (stopped) return
                        wifiNetworks.remove(network)
                        val remaining = wifiNetworks.lastOrNull()
                        cachedIpv4 = remaining?.let(::readIpv4)
                        _isWifiConnected.value = wifiNetworks.isNotEmpty()
                    }
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    synchronized(lock) {
                        if (stopped || network !in wifiNetworks) return
                        cachedIpv4 = extractIpv4(linkProperties)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    synchronized(lock) {
                        if (stopped) return
                        if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            wifiNetworks.add(network)
                            if (cachedIpv4 == null) cachedIpv4 = readIpv4(network)
                        } else {
                            wifiNetworks.remove(network)
                            cachedIpv4 = wifiNetworks.lastOrNull()?.let(::readIpv4)
                        }
                        _isWifiConnected.value = wifiNetworks.isNotEmpty()
                    }
                }
            }
            callback = cb
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        try {
            cm.registerNetworkCallback(request, cb)
        } catch (_: Exception) {
            synchronized(lock) {
                if (callback === cb) callback = null
            }
        }
    }

    override fun stop() {
        val cb: ConnectivityManager.NetworkCallback
        synchronized(lock) {
            stopped = true
            cb = callback ?: return
            callback = null
            wifiNetworks.clear()
        }
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun isWifiNetwork(network: Network): Boolean =
        cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    private fun checkActiveWifi(): Boolean =
        cm.activeNetwork?.let(::isWifiNetwork) == true

    private fun readIpv4(network: Network?): String? {
        network ?: return null
        if (!isWifiNetwork(network)) return null
        return cm.getLinkProperties(network)?.let(::extractIpv4)
    }

    private fun extractIpv4(props: LinkProperties): String? =
        props.linkAddresses
            .mapNotNull { it.address as? Inet4Address }
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
}
