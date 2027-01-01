package com.adbdeck.discovery

import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.DiscoverySource
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.SystemClock
import com.adbdeck.core.validation.EndpointParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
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
        val candidates = hosts
            .filter { it in 1..254 }
            .map { "$cleanPrefix.$it" }
            .filter { it != excludeHost }

        val total = candidates.size
        val scanned = AtomicInteger(0)
        val semaphore = Semaphore(concurrency)
        onProgress(0, total)

        candidates.map { host ->
            async(ioDispatcher) {
                val found = semaphore.withPermit {
                    if (probe.isPortOpen(host, port, timeoutMs)) {
                        DiscoveredEndpoint(
                            id = "probe:$host:$port",
                            host = host,
                            port = port,
                            serviceName = host,
                            source = DiscoverySource.SUBNET_PROBE,
                            requiresTls = false,
                            isReachable = true,
                            discoveredAtMs = clock.nowMs()
                        ).also(onFound)
                    } else {
                        null
                    }
                }
                onProgress(scanned.incrementAndGet(), total)
                found
            }
        }.awaitAll().filterNotNull()
    }
}
