package com.adbdeck.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.DiscoverySource
import com.adbdeck.core.ports.DiscoveryProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Discovers devices over local mDNS using Android's built-in [NsdManager]:
 * - `_adb._tcp.` (classic ADB over TCP/IP)
 * - `_adb-tls-connect._tcp.` (Android 11+ Wireless Debugging connect port)
 * - `_adb-tls-pairing._tcp.` (Android 11+ Wireless Debugging pairing port)
 * - `_androidtvremote2._tcp.` (Android TV Remote v2 control port)
 */
class NsdDiscoveryProvider(context: Context) : DiscoveryProvider {

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val callbackExecutor: Executor = Dispatchers.IO.asExecutor()

    private val resolved = ConcurrentHashMap<String, DiscoveredEndpoint>()
    private val activeListeners = ConcurrentHashMap<String, NsdManager.DiscoveryListener>()
    private val api34Callbacks = ConcurrentHashMap<String, Any>()
    private var resolveQueue = Channel<PendingResolve>(Channel.UNLIMITED)
    private var queueClosed = false
    private var resolverJob: Job? = null

    private val _endpoints = MutableStateFlow<List<DiscoveredEndpoint>>(emptyList())
    override val endpoints: Flow<List<DiscoveredEndpoint>> = _endpoints.asStateFlow()

    private data class PendingResolve(
        val serviceType: String,
        val source: DiscoverySource,
        val requiresTls: Boolean,
        val info: NsdServiceInfo
    )

    @Synchronized
    override fun start() {
        val manager = nsdManager ?: return
        if (activeListeners.isNotEmpty()) return
        startLegacyResolverIfNeeded()

        SERVICE_SPECS.forEach { spec ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (activeListeners[spec.serviceType] !== this) return
                    val name = serviceInfo.serviceName ?: return
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        registerApi34Callback(manager, spec, name, serviceInfo)
                    } else {
                        synchronized(this@NsdDiscoveryProvider) {
                            if (!queueClosed) {
                                resolveQueue.trySend(
                                    PendingResolve(spec.serviceType, spec.source, spec.requiresTls, serviceInfo)
                                )
                            }
                        }
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    if (activeListeners[spec.serviceType] !== this) return
                    val name = serviceInfo.serviceName ?: return
                    val key = "${spec.serviceType}:$name"
                    unregisterApi34Callback(key)
                    if (resolved.remove(key) != null) {
                        publish()
                    }
                }

                override fun onDiscoveryStopped(serviceType: String) {
                    activeListeners.remove(spec.serviceType)
                }

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    activeListeners.remove(spec.serviceType)
                    try {
                        manager.stopServiceDiscovery(this)
                    } catch (_: Exception) {
                    }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    activeListeners.remove(spec.serviceType)
                }
            }
            activeListeners[spec.serviceType] = listener
            try {
                manager.discoverServices(spec.serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: Exception) {
                activeListeners.remove(spec.serviceType)
            }
        }
    }

    @Synchronized
    override fun stop() {
        val manager = nsdManager
        ArrayList(activeListeners.values).forEach { listener ->
            try {
                manager?.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
        activeListeners.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && manager != null) {
            ArrayList(api34Callbacks.keys).forEach { unregisterApi34Callback(it) }
        }
        resolverJob?.cancel()
        resolverJob = null
        resolveQueue.close()
        queueClosed = true
        resolved.clear()
        publish()
    }

    private fun startLegacyResolverIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        if (resolverJob?.isActive == true) return
        if (queueClosed) {
            resolveQueue = Channel(Channel.UNLIMITED)
            queueClosed = false
        }
        val queue = resolveQueue
        resolverJob = scope.launch {
            for (pending in queue) {
                resolveLegacy(pending)
            }
        }
    }

    private fun registerApi34Callback(
        manager: NsdManager,
        spec: ServiceSpec,
        serviceName: String,
        serviceInfo: NsdServiceInfo
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val key = "${spec.serviceType}:$serviceName"
        unregisterApi34Callback(key)
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit

            override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                val host = extractPreferredIp(updatedInfo.hostAddresses) ?: return
                val port = updatedInfo.port.takeIf { it in 1..65535 } ?: return
                val name = updatedInfo.serviceName ?: serviceName
                resolved[key] = DiscoveredEndpoint(
                    id = "${spec.source.key}:$name:$port",
                    host = host,
                    port = port,
                    serviceName = name,
                    source = spec.source,
                    requiresTls = spec.requiresTls,
                    isReachable = true,
                    discoveredAtMs = System.currentTimeMillis()
                )
                publish()
            }

            override fun onServiceLost() {
                if (resolved.remove(key) != null) {
                    publish()
                }
            }

            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        api34Callbacks[key] = callback
        try {
            manager.registerServiceInfoCallback(serviceInfo, callbackExecutor, callback)
        } catch (_: Exception) {
            api34Callbacks.remove(key)
        }
    }

    private fun unregisterApi34Callback(key: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val manager = nsdManager ?: return
        val callback = api34Callbacks.remove(key) as? NsdManager.ServiceInfoCallback ?: return
        try {
            manager.unregisterServiceInfoCallback(callback)
        } catch (_: Exception) {
        }
    }

    private suspend fun resolveLegacy(pending: PendingResolve) {
        val manager = nsdManager ?: return
        repeat(2) { attempt ->
            val result = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                suspendCancellableCoroutine<LegacyOutcome> { cont ->
                    @Suppress("DEPRECATION")
                    manager.resolveService(pending.info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            if (cont.isActive) cont.resume(LegacyOutcome.Failed(errorCode))
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val hostAddr = serviceInfo.host
                            val host = hostAddr?.let { extractPreferredIp(listOf(it)) }
                            val port = serviceInfo.port.takeIf { it in 1..65535 }
                            val name = serviceInfo.serviceName ?: pending.info.serviceName ?: host.orEmpty()
                            if (cont.isActive) {
                                if (host != null && port != null) {
                                    cont.resume(
                                        LegacyOutcome.Ok(
                                            DiscoveredEndpoint(
                                                id = "${pending.source.key}:$name:$port",
                                                host = host,
                                                port = port,
                                                serviceName = name,
                                                source = pending.source,
                                                requiresTls = pending.requiresTls,
                                                isReachable = true,
                                                discoveredAtMs = System.currentTimeMillis()
                                            )
                                        )
                                    )
                                } else {
                                    cont.resume(LegacyOutcome.Failed(-1))
                                }
                            }
                        }
                    })
                }
            }
            when (result) {
                is LegacyOutcome.Ok -> {
                    resolved["${pending.serviceType}:${result.endpoint.serviceName}"] = result.endpoint
                    publish()
                    return
                }
                is LegacyOutcome.Failed -> {
                    if (result.code == NsdManager.FAILURE_ALREADY_ACTIVE && attempt == 0) {
                        delay(250L)
                    } else {
                        return
                    }
                }
                null -> return
            }
        }
    }

    private fun extractPreferredIp(addresses: List<InetAddress>): String? {
        val ipv4 = addresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        if (ipv4 != null) return ipv4.hostAddress
        return null
    }

    private fun publish() {
        _endpoints.value = ArrayList(resolved.values)
    }

    private data class ServiceSpec(
        val serviceType: String,
        val source: DiscoverySource,
        val requiresTls: Boolean
    )

    private sealed interface LegacyOutcome {
        data class Ok(val endpoint: DiscoveredEndpoint) : LegacyOutcome
        data class Failed(val code: Int) : LegacyOutcome
    }

    companion object {
        private const val RESOLVE_TIMEOUT_MS = 4_000L
        private val SERVICE_SPECS = listOf(
            ServiceSpec("_adb._tcp.", DiscoverySource.MDNS_ADB, requiresTls = false),
            ServiceSpec("_adb-tls-connect._tcp.", DiscoverySource.MDNS_ADB_TLS, requiresTls = true),
            ServiceSpec("_adb-tls-pairing._tcp.", DiscoverySource.MDNS_ADB_TLS_PAIRING, requiresTls = true),
            ServiceSpec("_androidtvremote2._tcp.", DiscoverySource.MDNS_ATV_REMOTE2, requiresTls = false)
        )
    }
}
