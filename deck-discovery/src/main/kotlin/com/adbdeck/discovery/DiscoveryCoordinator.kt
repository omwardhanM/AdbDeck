package com.adbdeck.discovery

import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.ScanState
import com.adbdeck.core.ports.DiscoveryProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DiscoveryCoordinator(
    private val providers: List<DiscoveryProvider>,
    private val subnetScanner: SubnetScanner,
    private val scope: CoroutineScope
) {
    private val providerSnapshots = Array<List<DiscoveredEndpoint>>(providers.size) { emptyList() }
    private val probedEndpoints = MutableStateFlow<List<DiscoveredEndpoint>>(emptyList())
    private val providerJobs = mutableListOf<Job>()
    private var scanJob: Job? = null

    private val _endpoints = MutableStateFlow<List<DiscoveredEndpoint>>(emptyList())
    val endpoints: StateFlow<List<DiscoveredEndpoint>> = _endpoints.asStateFlow()

    private val _scanState = MutableStateFlow(ScanState())
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    fun start() {
        if (providerJobs.isNotEmpty()) return
        providers.forEachIndexed { index, provider ->
            providerJobs.add(
                scope.launch {
                    provider.endpoints.collect { list ->
                        synchronized(providerSnapshots) {
                            providerSnapshots[index] = list
                        }
                        publish()
                    }
                }
            )
            provider.start()
        }
    }

    fun stop() {
        cancelScan()
        providerJobs.forEach { it.cancel() }
        providerJobs.clear()
        providers.forEach { it.stop() }
        synchronized(providerSnapshots) {
            for (i in providerSnapshots.indices) {
                providerSnapshots[i] = emptyList()
            }
        }
        publish()
    }

    fun restart() {
        providers.forEach { it.restart() }
    }

    fun startSubnetScan(
        subnetPrefix: String,
        excludeHost: String? = null,
        onCompleted: (prefix: String, foundCount: Int) -> Unit = { _, _ -> }
    ) {
        cancelScan()
        probedEndpoints.value = emptyList()
        publish()
        scanJob = scope.launch {
            val found = mutableListOf<DiscoveredEndpoint>()
            var lastProgressEmitMs = 0L
            try {
                subnetScanner.scan(
                    subnetPrefix = subnetPrefix,
                    excludeHost = excludeHost,
                    onProgress = { scanned, total ->
                        val now = System.currentTimeMillis()
                        if (scanned == 0 || scanned == total || now - lastProgressEmitMs >= PROGRESS_THROTTLE_MS) {
                            lastProgressEmitMs = now
                            _scanState.value = ScanState(
                                isScanning = true,
                                scanned = scanned,
                                total = total,
                                subnetPrefix = subnetPrefix
                            )
                        }
                    },
                    onFound = { endpoint ->
                        synchronized(found) {
                            found.add(endpoint)
                            probedEndpoints.value = found.toList()
                        }
                        publish()
                    }
                )
                onCompleted(subnetPrefix, found.size)
            } catch (e: CancellationException) {
                throw e
            } finally {
                _scanState.update { it.copy(isScanning = false) }
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        _scanState.update { it.copy(isScanning = false) }
    }

    private fun publish() {
        val combined = mutableListOf<DiscoveredEndpoint>()
        synchronized(providerSnapshots) {
            providerSnapshots.forEach { combined.addAll(it) }
        }
        combined.addAll(probedEndpoints.value)
        _endpoints.value = combined
    }

    private companion object {
        const val PROGRESS_THROTTLE_MS = 50L
    }
}
