package io.github.omwardhanm.adbdeck

import io.github.omwardhanm.adbdeck.state.DeckUiFormat
import io.github.omwardhanm.adbdeck.state.DeckUiState
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckState
import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProfile
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.DeviceState
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.DiscoverySource
import com.adbdeck.core.model.PairingChallenge
import com.adbdeck.core.model.PowerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckUiFormattingTest {

    @Test
    fun protocolBadgeAndStbClassification() {
        assertEquals("ADB", DeckUiFormat.protocolBadge(DeviceProtocol.ADB_TCP))
        assertEquals("ATV", DeckUiFormat.protocolBadge(DeviceProtocol.ATV_V2))
        assertEquals("TLS", DeckUiFormat.protocolBadge(DeviceProtocol.ADB_TLS))

        assertTrue(DeckUiFormat.isStbProfile(DeviceProfile.JIO_STB))
        assertTrue(DeckUiFormat.isStbProfile(DeviceProfile.AIRTEL_XSTREAM))
        assertTrue(DeckUiFormat.isStbProfile(DeviceProfile.OTHER_STB))
        assertFalse(DeckUiFormat.isStbProfile(DeviceProfile.GOOGLE_TV))
        assertFalse(DeckUiFormat.isStbProfile(DeviceProfile.GENERIC_ANDROID_TV))
    }

    @Test
    fun pairingCodeSanitizers() {
        assertEquals("A1B2F9", DeckUiFormat.sanitizeHexCode("a1-b2:z!f9c0", maxLength = 6))
        assertEquals("482913", DeckUiFormat.sanitizeNumericPin("48-29 a13 99", maxLength = 6))
    }

    @Test
    fun statusAndPowerLabels() {
        assertEquals("Connected", DeckUiFormat.statusLabel(ConnectionStatus.Connected(10L, "TV", 7L)))
        assertEquals("Connected", DeckUiFormat.statusLabel(ConnectionStatus.Connected(10L, "TV", null)))
        assertEquals("Allow on TV", DeckUiFormat.statusLabel(ConnectionStatus.AwaitingAuthorization(PairingChallenge.ConfirmOnDevice)))
        assertEquals("Enter hex code", DeckUiFormat.statusLabel(ConnectionStatus.AwaitingAuthorization(PairingChallenge.EnterHexCode(6))))
        assertEquals("Enter 6-digit PIN", DeckUiFormat.statusLabel(ConnectionStatus.AwaitingAuthorization(PairingChallenge.EnterWirelessPin(6, 37891))))
        assertEquals("Enter 4-digit PIN", DeckUiFormat.statusLabel(ConnectionStatus.AwaitingAuthorization(PairingChallenge.EnterWirelessPin(4, 37891))))
        assertEquals("Reconnecting · #2", DeckUiFormat.statusLabel(ConnectionStatus.Reconnecting(2, null)))
        assertEquals("Awake", DeckUiFormat.powerLabel(PowerState.AWAKE))
        assertEquals(
            "Connect to JHSD200 to browse installed apps.",
            DeckUiFormat.appsDisconnectedMessage("JHSD200")
        )
        assertEquals(
            "Connect to a TV or STB to browse installed apps.",
            DeckUiFormat.appsDisconnectedMessage(null)
        )
        assertEquals(
            "App browsing isn't available over ATV on Living Room TV. Use shortcuts or ADB port 5555.",
            DeckUiFormat.appsUnsupportedMessage(DeviceProtocol.ATV_V2, "Living Room TV")
        )
        assertEquals(
            "App browsing isn't available over this protocol on this device. Use shortcuts or ADB port 5555.",
            DeckUiFormat.appsUnsupportedMessage(null, null)
        )
    }

    @Test
    fun displayNamePreferenceAndStbColorRow() {
        val d1 = DeviceId("d1")
        val adbSerial = DeviceRecord(
            d1,
            DeviceEndpoint("192.168.29.201"),
            friendlyName = "adb-STBSERIAL1",
            model = "JHSD200",
            profile = DeviceProfile.JIO_STB
        )
        assertEquals("JHSD200", adbSerial.displayName)

        val atvNamed = DeviceRecord(
            DeviceId("d2"),
            DeviceEndpoint("192.168.29.202", 6466, DeviceProtocol.ATV_V2),
            friendlyName = "Living Room TV",
            model = "Y Series"
        )
        assertEquals("Living Room TV", atvNamed.displayName)

        val ui = DeckUiState(
            deck = DeckState(
                activeDeviceId = d1,
                devices = listOf(DeviceState(device = adbSerial, status = ConnectionStatus.Connected(1L)))
            )
        )
        assertTrue(ui.showStbColorRow)
    }

    @Test
    fun nearbyKeyAndUnseenNearbyCount() {
        val probeEp = DiscoveredEndpoint(
            id = "subnet_probe:192.168.29.201:5555",
            host = "192.168.29.201",
            port = 5555,
            serviceName = "192.168.29.201",
            source = DiscoverySource.SUBNET_PROBE
        )
        val mdnsSameEp = DiscoveredEndpoint(
            id = "mdns_adb:adb-STBSERIAL1:5555",
            host = "192.168.29.201",
            port = 5555,
            serviceName = "adb-STBSERIAL1",
            source = DiscoverySource.MDNS_ADB
        )
        val tvEp = DiscoveredEndpoint(
            id = "mdns_atv_remote2:Living Room TV:6466",
            host = "192.168.29.202",
            port = 6466,
            serviceName = "Living Room TV",
            source = DiscoverySource.MDNS_ATV_REMOTE2
        )

        assertEquals(DeckUiFormat.nearbyKey(probeEp), DeckUiFormat.nearbyKey(mdnsSameEp))
        val ui = DeckUiState(
            deck = DeckState(nearby = listOf(mdnsSameEp, tvEp)),
            seenNearbyKeys = setOf(DeckUiFormat.nearbyKey(probeEp))
        )
        assertEquals(1, ui.unseenNearbyCount)

        val allSeen = ui.copy(seenNearbyKeys = setOf(DeckUiFormat.nearbyKey(probeEp), DeckUiFormat.nearbyKey(tvEp)))
        assertEquals(0, allSeen.unseenNearbyCount)
    }

    @Test
    fun supportsAdbShellMatchesProtocol() {
        fun stateFor(protocol: DeviceProtocol): DeckUiState {
            val id = DeviceId("d-${protocol.key}")
            val rec = DeviceRecord(id, DeviceEndpoint("192.168.1.10", protocol.defaultPort, protocol), "Box")
            return DeckUiState(deck = DeckState(activeDeviceId = id, devices = listOf(DeviceState(rec))))
        }

        assertTrue(stateFor(DeviceProtocol.ADB_TCP).supportsAdbShell)
        assertTrue(stateFor(DeviceProtocol.ADB_TLS).supportsAdbShell)
        assertFalse(stateFor(DeviceProtocol.ATV_V2).supportsAdbShell)
        assertFalse(DeckUiState().supportsAdbShell)
    }
}
