package com.adbdeck.core.ports

import com.adbdeck.core.model.DiscoveredEndpoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class StoredKeyPair(
    val privatePkcs8: ByteArray,
    val publicX509: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StoredKeyPair) return false
        return privatePkcs8.contentEquals(other.privatePkcs8) &&
            publicX509.contentEquals(other.publicX509)
    }

    override fun hashCode(): Int {
        var result = privatePkcs8.contentHashCode()
        result = 31 * result + publicX509.contentHashCode()
        return result
    }
}

interface KeyStoreProvider {
    fun load(): StoredKeyPair?
    fun save(pair: StoredKeyPair)
}

interface TextStorage {
    fun read(): String?
    fun write(content: String)
}

interface DiscoveryProvider {
    val endpoints: Flow<List<DiscoveredEndpoint>>
    fun start()
    fun stop()
    fun restart() {
        stop()
        start()
    }
}

interface NetworkMonitor {
    val isWifiConnected: StateFlow<Boolean>
    val localIpv4Address: String?
    val localIpv4SubnetPrefix: String?
        get() = localIpv4Address?.let { ip ->
            val lastDot = ip.lastIndexOf('.')
            if (lastDot > 0) ip.substring(0, lastDot) else null
        }
    fun start(onNetworkAvailable: () -> Unit) {}
    fun stop() {}
}

fun interface Clock {
    fun nowMs(): Long
}

object SystemClock : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()
}

class StaticNetworkMonitor(
    initialConnected: Boolean = true,
    override val localIpv4Address: String? = null
) : NetworkMonitor {
    override val isWifiConnected: StateFlow<Boolean> = MutableStateFlow(initialConnected)
}

class InMemoryKeyStore : KeyStoreProvider {
    @Volatile
    private var stored: StoredKeyPair? = null
    override fun load(): StoredKeyPair? = stored?.let {
        StoredKeyPair(it.privatePkcs8.copyOf(), it.publicX509.copyOf())
    }
    override fun save(pair: StoredKeyPair) {
        stored = StoredKeyPair(pair.privatePkcs8.copyOf(), pair.publicX509.copyOf())
    }
}

class InMemoryTextStorage(initial: String? = null) : TextStorage {
    @Volatile
    private var value: String? = initial
    override fun read(): String? = value
    override fun write(content: String) {
        value = content
    }
}
