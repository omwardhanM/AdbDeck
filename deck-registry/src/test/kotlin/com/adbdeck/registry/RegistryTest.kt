package com.adbdeck.registry

import com.adbdeck.core.model.AppShortcut
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.DeviceCategory
import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProfile
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.KeyGroup
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.ports.InMemoryTextStorage
import com.adbdeck.core.ports.TextStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RegistryTest {

    @Test
    fun minimalJson_roundTripsComplexObjectsAndRejectsMalformed() {
        val original = MinimalJson.objOf(
            "text" to MinimalJson.str("hello \"jio\"\n\\path\tनमस्ते"),
            "count" to MinimalJson.num(42),
            "flag" to MinimalJson.bool(true),
            "none" to JsonValue.Null,
            "arr" to JsonValue.Arr(listOf(MinimalJson.num(1), MinimalJson.str("two")))
        )
        val encoded = MinimalJson.stringify(original)
        val decoded = MinimalJson.parse(encoded) as JsonValue.Obj
        assertEquals("hello \"jio\"\n\\path\tनमस्ते", decoded.string("text"))
        assertEquals(42, decoded.int("count"))
        assertEquals(true, decoded.bool("flag"))
        assertEquals(2, decoded.arr("arr")?.items?.size)

        assertNull(MinimalJson.parse("{unclosed"))
        assertNull(MinimalJson.parse("123 trailing"))
    }

    @Test
    fun profileClassifier_detectsJioStbAndOthers() {
        val jio = DeviceProfileClassifier.classifyProfile(
            model = "JHSD200",
            manufacturer = "Reliance",
            productName = "UHDHybridSTB"
        )
        assertEquals(DeviceProfile.JIO_STB, jio)
        assertEquals(DeviceCategory.STB, DeviceProfileClassifier.classifyCategory(jio))
        assertTrue(KeyGroup.STB_CHANNELS in DeviceProfileClassifier.recommendedKeyGroups(jio))
        assertTrue(KeyGroup.DIGITS in DeviceProfileClassifier.recommendedKeyGroups(jio))

        val xstream = DeviceProfileClassifier.classifyProfile(friendlyName = "Airtel Xstream Box")
        assertEquals(DeviceProfile.AIRTEL_XSTREAM, xstream)

        val googleTv = DeviceProfileClassifier.classifyProfile(friendlyName = "Chromecast with Google TV")
        assertEquals(DeviceProfile.GOOGLE_TV, googleTv)
    }

    @Test
    fun repository_migratesV1AndPersistsMultiProtocolWithCertPin() = runBlocking {
        // V1 schema JSON without protocol/pairingPort/pinnedCertSha256
        val v1Json = """{"schemaVersion":1,"activeDeviceId":"adb:192.168.29.201:5555","devices":[{"id":"adb:192.168.29.201:5555","host":"192.168.29.201","port":5555,"friendlyName":"JHSD200","category":"stb","profile":"jio_stb","isManual":true,"isTrusted":true,"lastConnectedAtMs":100}]}"""
        val migrated = DeviceRepository(InMemoryTextStorage(v1Json)).current()
        assertEquals(1, migrated.devices.size)
        assertEquals(DeviceProtocol.ADB_TCP, migrated.devices[0].endpoint.protocol)

        val storage = InMemoryTextStorage()
        val repo = DeviceRepository(storage)
        val atv = DeviceRecord(
            id = DeviceId("atv_v2:192.168.29.50:6466"),
            endpoint = DeviceEndpoint("192.168.29.50", 6466, DeviceProtocol.ATV_V2, pairingPort = 6467),
            friendlyName = "Living Room TV",
            category = DeviceCategory.TV,
            profile = DeviceProfile.GOOGLE_TV,
            isTrusted = true,
            pinnedCertSha256 = "abcdef123456",
            lastConnectedAtMs = 999L,
            capabilities = DeviceCapabilities(supportsVolumeFeedback = true, supportsNativeLongPress = true)
        )
        repo.upsertDevice(atv, setActive = true)
        repo.addShortcut(AppShortcut("custom:1", "Kodi", LaunchTarget.Package("org.xbmc.kodi")))
        repo.reorderShortcuts(listOf("custom:1", "builtin:youtube"))

        val reloaded = DeviceRepository(InMemoryTextStorage(storage.read())).current()
        assertEquals(DeviceProtocol.ATV_V2, reloaded.devices[0].endpoint.protocol)
        assertEquals(6467, reloaded.devices[0].endpoint.pairingPort)
        assertEquals("abcdef123456", reloaded.devices[0].pinnedCertSha256)
        assertTrue(reloaded.devices[0].capabilities.supportsVolumeFeedback)
        assertEquals("custom:1", reloaded.shortcuts[0].id)
    }

    @Test
    fun minimalJson_rejectsInvalidUnicodeEscapeAndExcessiveNesting() {
        assertNull(MinimalJson.parse(""""\u123Z""""))
        assertNull(MinimalJson.parse(""""\u12""""))
        val deep = "[".repeat(65) + "]".repeat(65)
        assertNull(MinimalJson.parse(deep))
        assertEquals("A", (MinimalJson.parse(""""\u0041"""") as JsonValue.Str).value)
    }

    @Test
    fun repository_rollsBackInMemorySnapshotOnWriteFailure() = runBlocking {
        var failWrite = false
        var backing = ""
        val flakyStorage = object : TextStorage {
            override fun read(): String? = backing.ifEmpty { null }
            override fun write(content: String) {
                if (failWrite) throw IOException("disk full")
                backing = content
            }
        }
        val repo = DeviceRepository(flakyStorage)
        val dev = DeviceRecord(
            id = DeviceId("adb_tcp:192.168.29.10:5555"),
            endpoint = DeviceEndpoint("192.168.29.10", 5555, DeviceProtocol.ADB_TCP),
            friendlyName = "Living Room"
        )
        repo.upsertDevice(dev, setActive = true)
        assertEquals(1, repo.current().devices.size)

        failWrite = true
        var threw = false
        try {
            repo.updateDevice(dev.id) { it.copy(customName = "Should Not Stick") }
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)
        assertNull(repo.current().devices.single().customName)
        assertFalse(backing.contains("Should Not Stick"))
    }

    @Test
    fun repository_upsertsByEndpointKeyPreservingProbedMetadataAndPatchesConditionally() = runBlocking {
        val repo = DeviceRepository(InMemoryTextStorage())
        val probed = DeviceRecord(
            id = DeviceId("adb_tcp:192.168.29.20:5555"),
            endpoint = DeviceEndpoint("192.168.29.20", 5555, DeviceProtocol.ADB_TCP),
            friendlyName = "JHSD200",
            model = "JHSD200",
            sdkInt = 31,
            profile = DeviceProfile.JIO_STB,
            isTrusted = true,
            lastConnectedAtMs = 500L
        )
        repo.upsertDevice(probed, setActive = true)

        // Different id string, same endpoint.key, generic name -> must preserve JHSD200 metadata.
        val generic = DeviceRecord(
            id = DeviceId("other_id"),
            endpoint = DeviceEndpoint("192.168.29.20", 5555, DeviceProtocol.ADB_TCP),
            friendlyName = "adb-SERIAL123"
        )
        repo.upsertDevice(generic)
        val kept = repo.current().devices.single()
        assertEquals(probed.id, kept.id)
        assertEquals("JHSD200", kept.friendlyName)
        assertEquals("JHSD200", kept.model)
        assertEquals(31, kept.sdkInt)
        assertEquals(DeviceProfile.JIO_STB, kept.profile)

        // Concurrent user rename is preserved by applyDiscoveryPatches; stale host/port patch is ignored.
        repo.updateDevice(probed.id) { it.copy(customName = "Renamed Box") }
        repo.applyDiscoveryPatches(
            listOf(
                DiscoveryPatch(
                    id = probed.id,
                    expectedHost = "192.168.29.99", // stale
                    expectedPort = 5555,
                    host = "192.168.29.88",
                    port = 5555,
                    pairingPort = null,
                    friendlyName = "Stale",
                    nsdServiceName = "stale-nsd"
                )
            )
        )
        assertEquals("192.168.29.20", repo.current().devices.single().endpoint.host)
        assertEquals("Renamed Box", repo.current().devices.single().customName)

        repo.applyDiscoveryPatches(
            listOf(
                DiscoveryPatch(
                    id = probed.id,
                    expectedHost = "192.168.29.20",
                    expectedPort = 5555,
                    host = "192.168.29.25",
                    port = 5555,
                    pairingPort = null,
                    friendlyName = "JHSD200",
                    nsdServiceName = "jio-nsd"
                )
            )
        )
        val patched = repo.current().devices.single()
        assertEquals("192.168.29.25", patched.endpoint.host)
        assertEquals("Renamed Box", patched.customName)
        assertEquals("jio-nsd", patched.nsdServiceName)
    }
}
