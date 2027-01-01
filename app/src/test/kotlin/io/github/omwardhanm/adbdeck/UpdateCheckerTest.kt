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
}
