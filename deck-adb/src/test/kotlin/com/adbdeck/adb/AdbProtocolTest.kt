package com.adbdeck.adb

import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PowerState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class AdbProtocolTest {

    @Test
    fun packetRoundTrip_preservesAllFields() {
        val payload = "shell,raw:\u0000".toByteArray(Charsets.UTF_8)
        val encoded = AdbProtocol.encodePacket(AdbProtocol.A_OPEN, 11, 0, payload)
        assertEquals(AdbProtocol.HEADER_SIZE + payload.size, encoded.size)

        val decoded = AdbProtocol.readPacket(ByteArrayInputStream(encoded))
        assertEquals(AdbProtocol.A_OPEN, decoded.command)
        assertEquals(11, decoded.arg0)
        assertEquals(0, decoded.arg1)
        assertArrayEquals(payload, decoded.payload)
    }

    @Test(expected = IOException::class)
    fun readPacket_rejectsCorruptMagic() {
        val encoded = AdbProtocol.encodePacket(AdbProtocol.A_CNXN, 1, 2, AdbProtocol.CONNECT_PAYLOAD)
        encoded[20] = (encoded[20].toInt() xor 0xFF).toByte()
        AdbProtocol.readPacket(ByteArrayInputStream(encoded))
    }

    @Test
    fun parseBanner_extractsJioModelAndFeatures() {
        val banner = "device::ro.product.name=UHDHybridSTB;ro.product.model=JHSD200;ro.product.device=jio;features=shell_v2,cmd,stat_v2\u0000"
            .toByteArray(Charsets.UTF_8)
        val parsed = AdbProtocol.parseBanner(banner)
        assertEquals("device", parsed.type)
        assertEquals("JHSD200", parsed.model)
        assertEquals("UHDHybridSTB", parsed.productName)
        assertTrue(parsed.supportsShellV2)
        assertTrue("cmd" in parsed.features)
    }

    @Test
    fun buildShellTextCommands_escapesAsciiAndCountsNonAscii() {
        val result = AdbProtocol.buildShellTextCommands("hi 'jio'\$1\nok\tनमस्ते", useCmdInput = true)
        assertEquals(
            listOf(
                "cmd input text 'hi'",
                "cmd input keyevent 62",
                "cmd input text ''\\''jio'\\''\$1'",
                "cmd input keyevent 66",
                "cmd input text 'ok'",
                "cmd input keyevent 61"
            ),
            result.commands
        )
        assertEquals(6, result.skippedNonAscii)
    }

    @Test
    fun buildKeyEventCommand_supportsBatchAndLongPress() {
        assertEquals(
            "cmd input keyevent 22 22 20",
            AdbProtocol.buildKeyEventCommand(true, intArrayOf(22, 22, 20), longPress = false)
        )
        assertEquals(
            "input keyevent --longpress 23",
            AdbProtocol.buildKeyEventCommand(false, intArrayOf(23), longPress = true)
        )
    }

    @Test
    fun shellV2Decoder_handlesSplitAndCoalescedFrames() {
        val f1 = ShellV2Codec.encodeFrame(ShellV2Codec.ID_STDOUT, "hello ".toByteArray())
        val f2 = ShellV2Codec.encodeFrame(ShellV2Codec.ID_STDERR, "warn".toByteArray())
        val f3 = ShellV2Codec.encodeFrame(ShellV2Codec.ID_EXIT, byteArrayOf(7))
        val combined = f1 + f2 + f3

        val decoder = ShellV2Decoder()
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        var exit = -1

        // Feed 2 bytes at a time to verify fragmentation handling
        var i = 0
        while (i < combined.size) {
            val end = minOf(i + 2, combined.size)
            decoder.feed(combined.copyOfRange(i, end)) { ev ->
                when (ev) {
                    is ShellV2Event.Stdout -> stdout.append(ev.bytes.toString(Charsets.UTF_8))
                    is ShellV2Event.Stderr -> stderr.append(ev.bytes.toString(Charsets.UTF_8))
                    is ShellV2Event.Exit -> exit = ev.code
                    is ShellV2Event.Unknown -> Unit
                }
            }
            i = end
        }
        assertEquals("hello ", stdout.toString())
        assertEquals("warn", stderr.toString())
        assertEquals(7, exit)
    }

    @Test
    fun deviceProbe_gatesCmdInputOnApi30Plus() {
        val banner = AdbBanner("device", mapOf("ro.product.model" to "JHSD200"), setOf("shell_v2"))
        val api28 = AdbDeviceProbe.parseProbeOutput(
            "MODEL=JHSD200\nMFG=Reliance\nBRAND=Jio\nNAME=UHDHybridSTB\nSDK=28\nCMD_INPUT=1\nCMD_PKG=1\n",
            banner = banner,
            maxPayloadBytes = 256 * 1024
        )
        assertFalse(api28.capabilities.cmdInput)
        assertFalse(api28.capabilities.multiKeyEvent)
        assertTrue(api28.capabilities.shellV2)
        assertTrue(api28.capabilities.longPressFlag)

        val api30 = AdbDeviceProbe.parseProbeOutput(
            "MODEL=JHSD200\nSDK=30\nCMD_INPUT=1\nCMD_PKG=1\n",
            banner = AdbBanner("device", emptyMap(), setOf("shell_v2")),
            maxPayloadBytes = 256 * 1024
        )
        assertFalse(api30.capabilities.cmdInput)

        val api31 = AdbDeviceProbe.parseProbeOutput(
            "MODEL=Google TV\nSDK=31\nCMD_INPUT=1\nCMD_PKG=1\n",
            banner = banner,
            maxPayloadBytes = 256 * 1024
        )
        assertTrue(api31.capabilities.cmdInput)
        assertTrue(api31.capabilities.multiKeyEvent)
    }

    @Test
    fun appInspector_parsesActivitiesPackagesPowerAndLaunchCommands() {
        val activities = AdbAppInspector.parseActivities(
            """
            priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false
            com.jio.media.jiotvplus/.MainActivity
            com.google.android.youtube.tv/com.google.android.apps.youtube.tv.activity.ShellActivity
            """.trimIndent()
        )
        assertEquals(2, activities.size)
        assertEquals("com.google.android.youtube.tv", activities[0].packageName)

        val pm = AdbAppInspector.parsePmPackages("package:com.netflix.ninja\npackage:com.jio.media.jiotvplus\n")
        assertEquals(listOf("com.jio.media.jiotvplus", "com.netflix.ninja"), pm.map { it.packageName })

        assertEquals(PowerState.AWAKE, AdbAppInspector.parsePowerState("  mWakefulness=Awake"))
        assertEquals(PowerState.ASLEEP, AdbAppInspector.parsePowerState("  mWakefulness=Asleep"))
        assertEquals(PowerState.DOZING, AdbAppInspector.parsePowerState("  mWakefulness=Dozing"))

        assertEquals(
            "am start -n 'com.netflix.ninja/.MainActivity'",
            AdbAppInspector.buildLaunchCommand(LaunchTarget.Package("com.netflix.ninja", ".MainActivity"))
        )
        assertTrue(
            AdbAppInspector.buildLaunchCommand(LaunchTarget.Package("com.netflix.ninja"))
                .contains("LEANBACK_LAUNCHER")
        )
        assertEquals(
            "am start -a android.intent.action.VIEW -d 'https://www.youtube.com'",
            AdbAppInspector.buildLaunchCommand(LaunchTarget.Uri("https://www.youtube.com"))
        )
    }

    @Test
    fun appInspector_parsesHomeAndRecentsFilteringProtectedPackagesAndBuildsClearCmd() {
        val home = AdbAppInspector.parseHomePackage(
            "priority=0 preferredOrder=0\ncom.google.android.apps.tv.launcherx/.home.HomeActivity\n"
        )
        assertEquals("com.google.android.apps.tv.launcherx", home)
        assertEquals(null, AdbAppInspector.parseHomePackage("No activity found"))

        val recentsDump = """
            ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
              * Recent #0: Task{1234 #10 visible=true type=home A=10012:com.custom.tvhome}
                affinity=10012:com.custom.tvhome
                realActivity=com.custom.tvhome/.MainActivity
              * Recent #1: Task{2345 #11 A=10042:com.netflix.ninja}
                affinity=10042:com.netflix.ninja:remote
                baseActivity=com.netflix.ninja/.MainActivity
                intent={act=android.intent.action.MAIN cmp=com.netflix.ninja/.MainActivity}
              * Recent #2: Task{3456 #12 A=10045:com.google.android.youtube.tv}
                realActivity=com.google.android.youtube.tv/com.google.android.apps.youtube.tv.activity.ShellActivity
              * Recent #3: Task{4567 #13 A=1000:com.android.tv.settings}
                realActivity=com.android.tv.settings/.MainSettings
              * Recent #4: Task{5678 #14 A=10020:com.android.systemui}
                realActivity=com.google.android.inputmethod.latin/.LatinIME
                origActivity=com.jio.media.jiotvplus/.LauncherAlias
                cmp=bad;rm -rf /
              * Recent #5: Task{6789 #15 A=1000:android}
                realActivity=com.android.launcher3/.Launcher
        """.trimIndent()

        val filtered = AdbAppInspector.parseRecentPackages(recentsDump, protectedPackages = setOf("com.custom.tvhome"))
        assertEquals(
            listOf("com.netflix.ninja", "com.google.android.youtube.tv", "com.jio.media.jiotvplus"),
            filtered
        )

        assertEquals(
            "am force-stop 'com.netflix.ninja'; am force-stop 'com.google.android.youtube.tv'; am kill-all",
            AdbAppInspector.buildClearAppsCommand(listOf("com.netflix.ninja", "com.google.android.youtube.tv"))
        )
        assertEquals("am kill-all", AdbAppInspector.buildClearAppsCommand(emptyList()))
    }
}
