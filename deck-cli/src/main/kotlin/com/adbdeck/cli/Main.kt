package com.adbdeck.cli

import com.adbdeck.adb.AdbCrypto
import com.adbdeck.adbtls.AdbTlsTransportProvider
import com.adbdeck.adbtls.TlsKeyExporter
import com.adbdeck.atvv2.AtvV2TransportProvider
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckEvent
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PairingChallenge
import com.adbdeck.core.model.PairingSecret
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.ports.CertificateStoreProvider
import com.adbdeck.core.ports.KeyStoreProvider
import com.adbdeck.core.ports.StaticNetworkMonitor
import com.adbdeck.core.ports.StoredCertificatePair
import com.adbdeck.core.ports.StoredKeyPair
import com.adbdeck.core.ports.TextStorage
import com.adbdeck.engine.AdbDeckEngine
import com.adbdeck.tls.TlsContexts
import com.adbdeck.tls.TlsIdentity
import com.adbdeck.tls.TrustMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.conscrypt.Conscrypt
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.Provider
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager

private fun writeAtomicOwnerOnly(target: File, bytes: ByteArray, ownerOnly: Boolean) {
    val parent = target.parentFile ?: error("No parent directory for ${target.path}")
    parent.mkdirs()
    val tmpPath = try {
        if (ownerOnly) {
            Files.createTempFile(
                parent.toPath(),
                "${target.name}.",
                ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
            )
        } else {
            Files.createTempFile(parent.toPath(), "${target.name}.", ".tmp")
        }
    } catch (_: UnsupportedOperationException) {
        Files.createTempFile(parent.toPath(), "${target.name}.", ".tmp")
    }
    try {
        Files.write(tmpPath, bytes)
        try {
            Files.move(tmpPath, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.io.IOException) {
            Files.move(tmpPath, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } catch (e: Exception) {
        Files.deleteIfExists(tmpPath)
        throw e
    }
}

private class FileKeyStore(private val dir: File) : KeyStoreProvider {
    private val priv get() = File(dir, "adbkey.pk8")
    private val pub get() = File(dir, "adbkey.x509")
    override fun load(): StoredKeyPair? {
        if (!priv.exists() || !pub.exists()) return null
        return StoredKeyPair(priv.readBytes(), pub.readBytes())
    }
    override fun save(pair: StoredKeyPair) {
        writeAtomicOwnerOnly(priv, pair.privatePkcs8, ownerOnly = true)
        writeAtomicOwnerOnly(pub, pair.publicX509, ownerOnly = false)
    }
}

private class FileCertStore(private val dir: File) : CertificateStoreProvider {
    private val key get() = File(dir, "client.pk8")
    private val cert get() = File(dir, "client.der")
    override fun load(): StoredCertificatePair? {
        if (!key.exists() || !cert.exists()) return null
        return StoredCertificatePair(key.readBytes(), cert.readBytes())
    }
    override fun save(pair: StoredCertificatePair) {
        writeAtomicOwnerOnly(key, pair.privatePkcs8, ownerOnly = true)
        writeAtomicOwnerOnly(cert, pair.certificateDer, ownerOnly = false)
    }
}

private class FileTextStorage(private val file: File) : TextStorage {
    override fun read(): String? = if (file.exists()) file.readText(Charsets.UTF_8) else null
    override fun write(content: String) {
        writeAtomicOwnerOnly(file, content.toByteArray(Charsets.UTF_8), ownerOnly = true)
    }
}

private class ConscryptJvmKeyExporter : TlsKeyExporter {
    private val provider: Provider by lazy { Conscrypt.newProvider() }
    override fun createTls13Context(identity: TlsIdentity, trustMode: TrustMode): SSLContext {
        val ctx = SSLContext.getInstance("TLSv1.3", provider)
        ctx.init(
            TlsContexts.buildKeyManagers(identity),
            arrayOf<TrustManager>(TlsContexts.buildTrustManager(trustMode)),
            SecureRandom()
        )
        return ctx
    }
    override fun exportKeyingMaterial(socket: SSLSocket, label: String, context: ByteArray?, length: Int): ByteArray =
        Conscrypt.exportKeyingMaterial(socket, label, context, length)
            ?: error("Conscrypt exportKeyingMaterial returned null")
}

private fun detectLocalIpv4(): String? {
    val ifaces = try {
        Collections.list(NetworkInterface.getNetworkInterfaces())
    } catch (_: Exception) {
        return null
    }
    for (iface in ifaces) {
        try {
            if (!iface.isUp || iface.isLoopback) continue
            val match = Collections.list(iface.inetAddresses)
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            if (match != null) return match.hostAddress
        } catch (_: Exception) {
            continue
        }
    }
    return null
}

private fun parseProtocolArg(raw: String?): DeviceProtocol? = when (raw?.lowercase()) {
    "adb", "adb_tcp", "tcp" -> DeviceProtocol.ADB_TCP
    "atv", "atv_v2", "v2" -> DeviceProtocol.ATV_V2
    "tls", "adb_tls", "wireless" -> DeviceProtocol.ADB_TLS
    else -> null
}

fun main() = runBlocking {
    val homeDir = File(System.getProperty("user.home"), ".adbdeck")
    val config = DeckConfig()
    val keyStore = FileKeyStore(File(homeDir, "keys"))
    val certStore = FileCertStore(File(homeDir, "tls"))
    val cryptoRef = AtomicReference(AdbCrypto.loadOrCreate(keyStore))

    val engine = AdbDeckEngine(
        keyStore = keyStore,
        registryStorage = FileTextStorage(File(homeDir, "registry.json")),
        networkMonitor = StaticNetworkMonitor(initialConnected = true, localIpv4Address = detectLocalIpv4()),
        config = config,
        extraTransportProviders = listOf(
            AtvV2TransportProvider(certStore = certStore, config = config),
            AdbTlsTransportProvider(
                cryptoProvider = { cryptoRef.get() },
                certStore = certStore,
                exporter = ConscryptJvmKeyExporter(),
                config = config
            )
        ),
        cryptoRef = cryptoRef
    )
    engine.start()
    Runtime.getRuntime().addShutdownHook(Thread {
        runBlocking { runCatching { engine.shutdown() } }
    })

    val eventScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    eventScope.launch {
        engine.events.collect { event ->
            when (event) {
                is DeckEvent.AuthorizationRequired -> when (val ch = event.challenge) {
                    PairingChallenge.ConfirmOnDevice ->
                        println("[auth] Accept the USB/Network Debugging popup on ${event.deviceId.value}...")
                    is PairingChallenge.EnterHexCode ->
                        println("[pair] Enter the ${ch.length}-char hex code shown on TV: pair <HEX>")
                    is PairingChallenge.EnterWirelessPin ->
                        println("[pair] Enter the ${ch.length}-digit Wireless Debugging PIN: pair <PIN6> ${ch.pairingPort ?: "<pairingPort>"}")
                }
                is DeckEvent.PairingRejected ->
                    println("[pair-rejected] ${event.deviceId.value}: ${event.reason}")
                is DeckEvent.VolumeChanged ->
                    println("[volume] ${event.deviceId.value}: ${event.volume.level}/${event.volume.maxLevel} muted=${event.volume.muted}")
                is DeckEvent.DeviceConnected ->
                    println("[connected] ${event.deviceId.value} model=${event.model ?: "?"} caps=${event.capabilities}")
                is DeckEvent.DeviceDisconnected ->
                    println("[disconnected] ${event.deviceId.value} manual=${event.manual} err=${event.error?.message ?: "-"}")
                is DeckEvent.ErrorOccurred ->
                    println("[error] ${event.deviceId?.value ?: "global"}: ${event.error.message}")
                is DeckEvent.SubnetScanCompleted -> {
                    println("[scan] Finished ${event.subnetPrefix}.0/24 — found ${event.foundCount} endpoint(s).")
                    engine.state.value.nearby.forEach { println("  nearby: ${it.protocol.key} ${it.host}:${it.port} (${it.serviceName})") }
                }
                is DeckEvent.TextUnsupportedCharsSkipped ->
                    println("[text] Skipped ${event.skippedCount} non-ASCII character(s).")
                else -> Unit
            }
        }
    }

    println("AdbDeck CLI ready (protocols: ${engine.supportedProtocols().joinToString { it.key }}). Type 'help'.")
    val reader = System.`in`.bufferedReader()
    while (true) {
        print("adbdeck> ")
        System.out.flush()
        val line = reader.readLine() ?: break
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        val parts = trimmed.split(Regex("\\s+"))
        val cmd = parts[0].lowercase()

        when (cmd) {
            "quit", "exit" -> break
            "help" -> println(
                """
                Commands:
                  scan [prefix]                     Scan /24 subnet on TCP:5555
                  add <ip[:port]> [name] [adb|atv|tls]  Add, select, and connect a TV/STB
                  pair <code> [pairingPort]         Submit 6-char hex (ATV v2) or 6-digit PIN (ADB TLS)
                  cancel                            Cancel active pairing
                  list                              List saved devices and nearby endpoints
                  use <id>                          Instant-switch active device
                  connect [id] / disconnect [id]    Connect or disconnect
                  rm <id>                           Remove saved device
                  w/a/s/d, ok, b, h, m, p, g        Navigation / Back / Home / Mute / Power / Guide
                  + / -   [ / ]   0..9              Volume / Channel / Digits
                  key <NAME> [long]                 Send RemoteKey
                  t <text>                          Send text
                  apps / launch <pkg|uri>           Inspect / launch apps
                  bench [N]                         Measure N DPAD_RIGHT dispatches
                """.trimIndent()
            )
            "scan" -> engine.scanSubnet(parts.getOrNull(1))
                .onSuccess { println("Scanning $it.0/24...") }
                .onFailure { println("Error: ${it.message}") }
            "add" -> {
                val endpoint = parts.getOrNull(1)
                if (endpoint == null) {
                    println("Usage: add <ip[:port]> [name] [adb|atv|tls]")
                } else {
                    val lastProto = parseProtocolArg(parts.lastOrNull())
                    val nameParts = if (lastProto != null && parts.size > 2) parts.drop(2).dropLast(1) else parts.drop(2)
                    val name = nameParts.takeIf { it.isNotEmpty() }?.joinToString(" ")
                    engine.addManualDevice(endpoint, customName = name, protocol = lastProto)
                        .onSuccess { println("Added & connecting: ${it.id.value} (${it.endpoint.protocol.key} ${it.displayName})") }
                        .onFailure { println("Error: ${it.message}") }
                }
            }
            "pair" -> {
                val code = parts.getOrNull(1)
                val activeId = engine.state.value.activeDeviceId
                val rawPort = parts.getOrNull(2)
                val pairingPort = rawPort?.toIntOrNull()
                if (code == null || activeId == null) {
                    println("Usage: pair <code> [pairingPort] (with an active device)")
                } else if (rawPort != null && (pairingPort == null || pairingPort !in 1..65535)) {
                    println("Error: pairingPort must be 1..65535")
                } else {
                    engine.submitPairingSecret(activeId, PairingSecret(code, pairingPort))
                        .onFailure { println("Error: ${it.message}") }
                }
            }
            "cancel" -> engine.cancelPairing()
            "list" -> {
                val st = engine.state.value
                println("Saved devices (${st.devices.size}):")
                st.devices.forEach { d ->
                    val marker = if (d.isActive) "*" else " "
                    val vol = d.volume?.let { " vol=${it.level}/${it.maxLevel}" }.orEmpty()
                    println(" $marker ${d.device.id.value} | ${d.device.displayName} | ${d.device.endpoint.protocol.key} | ${d.device.profile} | ${d.status}$vol")
                }
                if (st.nearby.isNotEmpty()) {
                    println("Nearby (${st.nearby.size}):")
                    st.nearby.forEach { println("   ${it.protocol.key} ${it.host}:${it.port} pair=${it.pairingPort ?: "-"} (${it.serviceName})") }
                }
            }
            "use" -> parts.getOrNull(1)?.let(::DeviceId)?.let { id ->
                engine.selectDevice(id).onFailure { println("Error: ${it.message}") }
            } ?: println("Usage: use <id>")
            "connect" -> engine.connect(parts.getOrNull(1)?.let(::DeviceId)).onFailure { println("Error: ${it.message}") }
            "disconnect" -> engine.disconnect(parts.getOrNull(1)?.let(::DeviceId))
            "rm" -> parts.getOrNull(1)?.let(::DeviceId)?.let { engine.removeDevice(it) } ?: println("Usage: rm <id>")
            "w" -> engine.sendKey(RemoteKey.DPAD_UP).onFailure { println("Error: ${it.message}") }
            "a" -> engine.sendKey(RemoteKey.DPAD_LEFT).onFailure { println("Error: ${it.message}") }
            "s" -> engine.sendKey(RemoteKey.DPAD_DOWN).onFailure { println("Error: ${it.message}") }
            "d" -> engine.sendKey(RemoteKey.DPAD_RIGHT).onFailure { println("Error: ${it.message}") }
            "ok", "enter" -> engine.sendKey(RemoteKey.DPAD_CENTER).onFailure { println("Error: ${it.message}") }
            "b" -> engine.sendKey(RemoteKey.BACK).onFailure { println("Error: ${it.message}") }
            "h" -> engine.sendKey(RemoteKey.HOME).onFailure { println("Error: ${it.message}") }
            "m" -> engine.sendKey(RemoteKey.VOLUME_MUTE).onFailure { println("Error: ${it.message}") }
            "p" -> engine.sendKey(RemoteKey.POWER).onFailure { println("Error: ${it.message}") }
            "g" -> engine.sendKey(RemoteKey.GUIDE).onFailure { println("Error: ${it.message}") }
            "+" -> engine.sendKey(RemoteKey.VOLUME_UP).onFailure { println("Error: ${it.message}") }
            "-" -> engine.sendKey(RemoteKey.VOLUME_DOWN).onFailure { println("Error: ${it.message}") }
            "[" -> engine.sendKey(RemoteKey.CHANNEL_DOWN).onFailure { println("Error: ${it.message}") }
            "]" -> engine.sendKey(RemoteKey.CHANNEL_UP).onFailure { println("Error: ${it.message}") }
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9" ->
                engine.sendKey(RemoteKey.valueOf("DIGIT_$cmd")).onFailure { println("Error: ${it.message}") }
            "key" -> {
                val name = parts.getOrNull(1)?.uppercase()
                val mode = if (parts.getOrNull(2).equals("long", true)) PressMode.LONG_PRESS else PressMode.TAP
                val key = name?.let { runCatching { RemoteKey.valueOf(it) }.getOrNull() }
                if (key == null) println("Unknown RemoteKey: $name")
                else engine.sendKey(key, mode).onFailure { println("Error: ${it.message}") }
            }
            "t" -> {
                val text = trimmed.removePrefix(parts[0]).trimStart()
                if (text.isEmpty()) println("Usage: t <text>")
                else engine.sendText(text).onFailure { println("Error: ${it.message}") }
            }
            "apps" -> engine.listInstalledApps()
                .onSuccess { apps -> apps.forEach { println("  ${it.componentName ?: it.packageName}") } }
                .onFailure { println("Error: ${it.message}") }
            "launch" -> {
                val arg = parts.getOrNull(1)
                if (arg == null) println("Usage: launch <package|uri>")
                else {
                    val target = if (arg.contains("://")) LaunchTarget.Uri(arg) else LaunchTarget.Package(arg)
                    engine.launchApp(target).onFailure { println("Error: ${it.message}") }
                }
            }
            "bench" -> {
                val count = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 200) ?: 20
                val start = System.currentTimeMillis()
                var sent = 0
                var failed = false
                for (i in 0 until count) {
                    val res = engine.sendKey(RemoteKey.DPAD_RIGHT)
                    if (res.isFailure) {
                        println("Error: ${res.exceptionOrNull()?.message}")
                        failed = true
                        break
                    }
                    sent++
                }
                if (!failed) {
                    delay(150L)
                    val status = engine.state.value.activeDevice?.status as? ConnectionStatus.Connected
                    println("Dispatched $sent taps in ${System.currentTimeMillis() - start}ms (last RTT=${status?.lastLatencyMs ?: "?"}ms)")
                }
            }
            else -> println("Unknown command '$cmd'. Type 'help'.")
        }
    }

    eventScope.cancel()
    engine.shutdown()
}
