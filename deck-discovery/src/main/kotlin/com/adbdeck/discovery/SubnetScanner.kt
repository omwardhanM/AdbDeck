package com.adbdeck.discovery

import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.DiscoverySource
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.SystemClock
import com.adbdeck.core.validation.EndpointParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

fun interface PortProbe {
    fun isPortOpen(host: String, port: Int, timeoutMs: Int): Boolean
}

object TcpPortProbe : PortProbe {
    override fun isPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: IOException) {
            false
        }
    }
}

/**
 * Fast bounded-concurrency `/24` TCP port scanner targeting classic ADB (port 5555)
 * so Jio STBs and other boxes that omit mDNS announcements are still discovered in ~2 s.
 */
class SubnetScanner(
    private val concurrency: Int = 32,
    private val timeoutMs: Int = 300,
    private val port: Int = DeviceEndpoint.DEFAULT_ADB_PORT,
    private val probe: PortProbe = TcpPortProbe,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = SystemClock
) {
    init {
        require(concurrency in 1..128) { "concurrency must be in 1..128, got $concurrency" }
        require(timeoutMs > 0) { "timeoutMs must be > 0, got $timeoutMs" }
        require(port in 1..65535) { "port must be in 1..65535, got $port" }
    }

    suspend fun scan(
        subnetPrefix: String,
        excludeHost: String? = null,
        hosts: IntRange = 1..254,
        onProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> },
        onFound: (DiscoveredEndpoint) -> Unit = {}
    ): List<DiscoveredEndpoint> = coroutineScope {
        val cleanPrefix = subnetPrefix.trim().trimEnd('.')
        require(EndpointParser.isValidSubnetPrefix(cleanPrefix)) {
            "Invalid IPv4 /24 subnet prefix: \"$subnetPrefix\""
        }
        val candidates = ArrayList<String>(hosts.count().coerceAtMost(254))
        for (octet in hosts) {
            if (octet !in 1..254) continue
            val host = "$cleanPrefix.$octet"
            if (host != excludeHost) candidates.add(host)
        }

        val total = candidates.size
        val nextIndex = AtomicInteger(0)
        val scanned = AtomicInteger(0)
        val results = Collections.synchronizedList(mutableListOf<DiscoveredEndpoint>())
        onProgress(0, total)

        val workerCount = minOf(concurrency, total)
        val workers = List(workerCount) {
            launch(ioDispatcher) {
                while (currentCoroutineContext().isActive) {
                    val idx = nextIndex.getAndIncrement()
                    if (idx >= total) break
                    val host = candidates[idx]
                    val open = probe.isPortOpen(host, port, timeoutMs)
                    if (open && currentCoroutineContext().isActive) {
                        val endpoint = DiscoveredEndpoint(
                            id = "probe:$host:$port",
                            host = host,
                            port = port,
                            serviceName = host,
                            source = DiscoverySource.SUBNET_PROBE,
                            requiresTls = false,
                            isReachable = true,
                            discoveredAtMs = clock.nowMs()
                        )
                        results.add(endpoint)
                        onFound(endpoint)
                    }
                    if (currentCoroutineContext().isActive) {
                        onProgress(scanned.incrementAndGet(), total)
                    }
                }
            }
        }
        workers.joinAll()
        ArrayList(results)
    }
}
