package io.github.omwardhanm.adbdeck

import io.github.omwardhanm.adbdeck.state.UpdateCheckResult
import io.github.omwardhanm.adbdeck.state.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun normalizeVersionStripsSinglePrefixAndWhitespace() {
        assertEquals("1.0.2", UpdateChecker.normalizeVersion("v1.0.2"))
        assertEquals("1.2.0", UpdateChecker.normalizeVersion(" V1.2.0 "))
        assertEquals("1.0.1", UpdateChecker.normalizeVersion("1.0.1"))
    }

    @Test
    fun isNewerVersionComparesSemVerCorrectly() {
        assertTrue(UpdateChecker.isNewerVersion("v1.0.2", "1.0.1"))
        assertTrue(UpdateChecker.isNewerVersion("v1.1.0", "1.0.9"))
        assertTrue(UpdateChecker.isNewerVersion("v2.0.0", "1.9.9"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.1", "1.0.1-rc.1"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.1-rc.2", "1.0.1-rc.1"))
        assertTrue(UpdateChecker.isNewerVersion("1.0.1-beta", "1.0.1-alpha"))

        assertFalse(UpdateChecker.isNewerVersion("v1.0.1", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("v1.0.0", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.1+build.4", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.1-rc.1", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("invalid", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.2", "bad"))
    }

    @Test
    fun parseLatestReleaseReturnsUpdateWhenNewer() {
        val json = """
            {
              "tag_name": "v1.0.2",
              "html_url": "https://github.com/omwardhanM/AdbDeck/releases/tag/v1.0.2",
              "draft": false,
              "prerelease": false
            }
        """.trimIndent()

        val result = UpdateChecker.parseLatestRelease(json, "1.0.1")
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        val available = (result as UpdateCheckResult.UpdateAvailable).update
        assertEquals("1.0.2", available.version)
        assertEquals("v1.0.2", available.tagName)
        assertEquals("https://github.com/omwardhanM/AdbDeck/releases/tag/v1.0.2", available.htmlUrl)
    }

    @Test
    fun parseLatestReleaseReturnsUpToDateForSameDraftOrPrerelease() {
        val same = """{"tag_name":"v1.0.1","html_url":"https://github.com/omwardhanM/AdbDeck/releases/tag/v1.0.1","draft":false,"prerelease":false}"""
        val draft = """{"tag_name":"v1.1.0","html_url":"https://github.com/omwardhanM/AdbDeck/releases/tag/v1.1.0","draft":true,"prerelease":false}"""
        val pre = """{"tag_name":"v1.1.0-rc1","html_url":"https://github.com/omwardhanM/AdbDeck/releases/tag/v1.1.0-rc1","draft":false,"prerelease":true}"""

        assertEquals(UpdateCheckResult.UpToDate, UpdateChecker.parseLatestRelease(same, "1.0.1"))
        assertEquals(UpdateCheckResult.UpToDate, UpdateChecker.parseLatestRelease(draft, "1.0.1"))
        assertEquals(UpdateCheckResult.UpToDate, UpdateChecker.parseLatestRelease(pre, "1.0.1"))
    }

    @Test
    fun parseLatestReleaseRejectsBadUrlOrMalformedJson() {
        val badHost = """{"tag_name":"v1.0.2","html_url":"https://evil.example.com/v1.0.2","draft":false,"prerelease":false}"""
        assertTrue(UpdateChecker.parseLatestRelease(badHost, "1.0.1") is UpdateCheckResult.Failed)
        assertTrue(UpdateChecker.parseLatestRelease("not json", "1.0.1") is UpdateCheckResult.Failed)
    }

    @Test
    fun parseLatestReleaseSelectsMatchingAbiAssetOrUniversal() {
        val json = """
            {
              "tag_name": "v1.0.3",
              "html_url": "https://github.com/omwardhanM/AdbDeck/releases/tag/v1.0.3",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "AdbDeck-v1.0.3-armeabi-v7a.apk",
                  "browser_download_url": "https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.3/AdbDeck-v1.0.3-armeabi-v7a.apk",
                  "state": "uploaded"
                },
                {
                  "name": "AdbDeck-v1.0.3-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.3/AdbDeck-v1.0.3-arm64-v8a.apk",
                  "state": "uploaded"
                },
                {
                  "name": "AdbDeck-v1.0.3-x86_64.apk",
                  "browser_download_url": "https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.3/AdbDeck-v1.0.3-x86_64.apk",
                  "state": "uploaded"
                },
                {
                  "name": "AdbDeck-v1.0.3-universal.apk",
                  "browser_download_url": "https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.3/AdbDeck-v1.0.3-universal.apk",
                  "state": "uploaded"
                }
              ]
            }
        """.trimIndent()

        val arm64 = (UpdateChecker.parseLatestRelease(json, "1.0.2", listOf("arm64-v8a", "armeabi-v7a"))
            as UpdateCheckResult.UpdateAvailable).update
        assertEquals("arm64-v8a", arm64.assetLabel)
        assertTrue(arm64.downloadUrl.endsWith("AdbDeck-v1.0.3-arm64-v8a.apk"))

        val arm32 = (UpdateChecker.parseLatestRelease(json, "1.0.2", listOf("armeabi-v7a"))
            as UpdateCheckResult.UpdateAvailable).update
        assertEquals("armeabi-v7a", arm32.assetLabel)
        assertTrue(arm32.downloadUrl.endsWith("AdbDeck-v1.0.3-armeabi-v7a.apk"))

        val x86 = (UpdateChecker.parseLatestRelease(json, "1.0.2", listOf("x86_64"))
            as UpdateCheckResult.UpdateAvailable).update
        assertEquals("x86_64", x86.assetLabel)
        assertTrue(x86.downloadUrl.endsWith("AdbDeck-v1.0.3-x86_64.apk"))

        val fallback = (UpdateChecker.parseLatestRelease(json, "1.0.2", listOf("riscv64"))
            as UpdateCheckResult.UpdateAvailable).update
        assertEquals("universal", fallback.assetLabel)
        assertTrue(fallback.downloadUrl.endsWith("AdbDeck-v1.0.3-universal.apk"))
    }

    @Test
    fun parseLatestReleaseFallsBackToHtmlUrlWhenAssetUrlUntrusted() {
        val json = """
            {
              "tag_name": "v1.0.3",
              "html_url": "https://github.com/omwardhanM/AdbDeck/releases/tag/v1.0.3",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "AdbDeck-v1.0.3-arm64-v8a.apk",
                  "browser_download_url": "https://evil.example.com/AdbDeck-v1.0.3-arm64-v8a.apk",
                  "state": "uploaded"
                }
              ]
            }
        """.trimIndent()

        val update = (UpdateChecker.parseLatestRelease(json, "1.0.2", listOf("arm64-v8a"))
            as UpdateCheckResult.UpdateAvailable).update
        assertEquals(update.htmlUrl, update.downloadUrl)
        assertEquals(null, update.assetLabel)
    }
}
