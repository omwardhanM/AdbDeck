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
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

class DiscoveryCoordinator(
    private val providers: List<DiscoveryProvider>,
    private val subnetScanner: SubnetScanner,
    private val scope: CoroutineScope
) {
    private val lock = Any()
    private val providerSnapshots = Array<List<DiscoveredEndpoint>>(providers.size) { emptyList() }
    private var probedEndpoints: List<DiscoveredEndpoint> = emptyList()
    private val providerJobs = mutableListOf<Job>()
    private var scanJob: Job? = null
    private val scanToken = AtomicLong(0L)

    private val _endpoints = MutableStateFlow<List<DiscoveredEndpoint>>(emptyList())
    val endpoints: StateFlow<List<DiscoveredEndpoint>> = _endpoints.asStateFlow()

    private val _scanState = MutableStateFlow(ScanState())
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    fun start() {
        val toStart = synchronized(lock) {
            if (providerJobs.isNotEmpty()) return
            providers.forEachIndexed { index, provider ->
                providerJobs.add(
                    scope.launch {
                        provider.endpoints.collect { list ->
                            synchronized(lock) {
                                providerSnapshots[index] = list
                                publishLocked()
                            }
                        }
                    }
                )
            }
            providers.toList()
        }
        toStart.forEach { it.start() }
    }

    fun stop() {
        val jobsToCancel: List<Job>
        val scanToCancel: Job?
        val toStop: List<DiscoveryProvider>
        synchronized(lock) {
            scanToken.incrementAndGet()
            scanToCancel = scanJob
            scanJob = null
            jobsToCancel = ArrayList(providerJobs)
            providerJobs.clear()
            for (i in providerSnapshots.indices) {
                providerSnapshots[i] = emptyList()
            }
            probedEndpoints = emptyList()
            publishLocked()
            _scanState.value = _scanState.value.copy(isScanning = false)
            toStop = providers.toList()
        }
        scanToCancel?.cancel()
        jobsToCancel.forEach { it.cancel() }
        toStop.forEach { it.stop() }
    }

    fun restart() {
        providers.forEach { it.restart() }
    }

    fun startSubnetScan(
        subnetPrefix: String,
        excludeHost: String? = null,
        onCompleted: (prefix: String, foundCount: Int) -> Unit = { _, _ -> }
    ) {
        val prevScan: Job?
        val token: Long
        synchronized(lock) {
            token = scanToken.incrementAndGet()
            prevScan = scanJob
            probedEndpoints = emptyList()
            publishLocked()
            _scanState.value = ScanState(isScanning = true, scanned = 0, total = 0, subnetPrefix = subnetPrefix)
        }
        prevScan?.cancel()

        val job = scope.launch {
            val found = mutableListOf<DiscoveredEndpoint>()
            val lastProgressEmitMs = AtomicLong(0L)
            try {
                val results = subnetScanner.scan(
                    subnetPrefix = subnetPrefix,
                    excludeHost = excludeHost,
                    onProgress = { scanned, total ->
                        if (scanToken.get() != token) return@scan
                        val now = System.currentTimeMillis()
                        val prevEmit = lastProgressEmitMs.get()
                        val shouldEmit = scanned == 0 || scanned == total || now - prevEmit >= PROGRESS_THROTTLE_MS
                        if (shouldEmit && lastProgressEmitMs.compareAndSet(prevEmit, now)) {
                            synchronized(lock) {
                                if (scanToken.get() == token) {
                                    val cur = _scanState.value
                                    if (!cur.isScanning || scanned >= cur.scanned || scanned == 0) {
                                        _scanState.value = ScanState(
                                            isScanning = true,
                                            scanned = scanned,
                                            total = total,
                                            subnetPrefix = subnetPrefix
                                        )
                                    }
                                }
                            }
                        }
                    },
                    onFound = { endpoint ->
                        synchronized(lock) {
                            if (scanToken.get() != token) return@scan
                            found.add(endpoint)
                            probedEndpoints = ArrayList(found)
                            publishLocked()
                        }
                    }
                )
                if (scanToken.get() == token) {
                    onCompleted(subnetPrefix, results.size)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                synchronized(lock) {
                    if (scanToken.get() == token) {
                        _scanState.value = _scanState.value.copy(isScanning = false)
                        scanJob = null
                    }
                }
            }
        }
        synchronized(lock) {
            if (scanToken.get() == token) scanJob = job else job.cancel()
        }
    }

    fun cancelScan() {
        val toCancel: Job?
        synchronized(lock) {
            scanToken.incrementAndGet()
            toCancel = scanJob
            scanJob = null
            _scanState.value = _scanState.value.copy(isScanning = false)
        }
        toCancel?.cancel()
    }

    private fun publishLocked() {
        val combined = mutableListOf<DiscoveredEndpoint>()
        for (snap in providerSnapshots) {
            combined.addAll(snap)
        }
        combined.addAll(probedEndpoints)
        _endpoints.value = combined
    }

    private companion object {
        const val PROGRESS_THROTTLE_MS = 50L
    }
}
