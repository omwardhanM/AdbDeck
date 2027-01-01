package com.adbdeck.core.validation

import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointParserTest {

    @Test
    fun parse_defaultsToAdbPort5555() {
        val res = EndpointParser.parse(" 192.168.29.201 ")
        assertTrue(res is EndpointParseResult.Success)
        val ok = (res as EndpointParseResult.Success).endpoint
        assertEquals("192.168.29.201", ok.host)
        assertEquals(DeviceEndpoint.DEFAULT_ADB_PORT, ok.port)
        assertEquals(DeviceProtocol.ADB_TCP, ok.protocol)
    }

    @Test
    fun parse_autoDetectsAtvV2PortsAndNormalizesPairingPort() {
        val remote = (EndpointParser.parse("192.168.29.50:6466") as EndpointParseResult.Success).endpoint
        assertEquals(DeviceProtocol.ATV_V2, remote.protocol)
        assertEquals(6466, remote.port)
        assertEquals(6467, remote.pairingPort)

        val pairing = (EndpointParser.parse("192.168.29.50:6467") as EndpointParseResult.Success).endpoint
        assertEquals(DeviceProtocol.ATV_V2, pairing.protocol)
        assertEquals(6466, pairing.port)
        assertEquals(6467, pairing.pairingPort)

        val tls = (EndpointParser.parse("192.168.29.90:41235", protocol = DeviceProtocol.ADB_TLS, pairingPortOverride = 37891)
            as EndpointParseResult.Success).endpoint
        assertEquals(DeviceProtocol.ADB_TLS, tls.protocol)
        assertEquals(41235, tls.port)
        assertEquals(37891, tls.pairingPort)
    }

    @Test
    fun parse_supportsInlinePortAndStripsSchemes() {
        val ok1 = (EndpointParser.parse("adb://192.168.29.201:5556") as EndpointParseResult.Success).endpoint
        assertEquals("192.168.29.201", ok1.host)
        assertEquals(5556, ok1.port)

        val ok2 = (EndpointParser.parse("http://jio-stb.local:5555/extra") as EndpointParseResult.Success).endpoint
        assertEquals("jio-stb.local", ok2.host)
        assertEquals(5555, ok2.port)
    }

    @Test
    fun parse_rejectsInvalidHostsAndPorts() {
        assertTrue(EndpointParser.parse("") is EndpointParseResult.Error)
        assertTrue(EndpointParser.parse("192.168.1.999") is EndpointParseResult.Error)
        assertTrue(EndpointParser.parse("192.168.1") is EndpointParseResult.Error)
        assertTrue(EndpointParser.parse("192.168.1.01") is EndpointParseResult.Error)
        assertTrue(EndpointParser.parse("192.168.1.10:0") is EndpointParseResult.Error)
        assertTrue(EndpointParser.parse("192.168.1.10:70000") is EndpointParseResult.Error)
        assertTrue(EndpointParser.parse("my stb") is EndpointParseResult.Error)
        assertTrue(EndpointParser.parse("fe80::1::2") is EndpointParseResult.Error)
    }

    @Test
    fun codeValidators_handleHexAndPinCodes() {
        assertEquals("A1B2C3", EndpointParser.sanitizeHexCode("a1-b2 c3z"))
        assertTrue(EndpointParser.isValidHexCode("A1B2C3"))
        assertFalse(EndpointParser.isValidHexCode("A1B2G3"))

        assertEquals("123456", EndpointParser.sanitizePinCode("123-456789"))
        assertTrue(EndpointParser.isValidPinCode("123456"))
        assertFalse(EndpointParser.isValidPinCode("12A456"))
    }

    @Test
    fun isValidSubnetPrefix_validatesThreeOctets() {
        assertTrue(EndpointParser.isValidSubnetPrefix("192.168.29"))
        assertTrue(EndpointParser.isValidSubnetPrefix("10.0.0"))
        assertFalse(EndpointParser.isValidSubnetPrefix("192.168.29.1"))
        assertFalse(EndpointParser.isValidSubnetPrefix("192.168.300"))
        assertFalse(EndpointParser.isValidSubnetPrefix("192.168.01"))
    }
}
