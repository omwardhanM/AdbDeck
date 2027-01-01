package io.github.omwardhanm.adbdeck.state

import com.adbdeck.registry.JsonValue
import com.adbdeck.registry.MinimalJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AvailableUpdate(
    val version: String,
    val tagName: String,
    val htmlUrl: String,
    val downloadUrl: String,
    val assetLabel: String? = null
)

sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class UpdateAvailable(val update: AvailableUpdate) : UpdateCheckResult
    data class Failed(val message: String) : UpdateCheckResult
}

/**
 * Zero-dependency manual update checker backed by GitHub Releases REST API
 * and the project's existing [MinimalJson] parser.
 */
object UpdateChecker {
    const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/omwardhanM/AdbDeck/releases/latest"
    private const val ALLOWED_URL_PREFIX = "https://github.com/omwardhanM/AdbDeck/releases/"
    private const val ALLOWED_DOWNLOAD_PREFIX = "https://github.com/omwardhanM/AdbDeck/releases/download/"
    private val KNOWN_APK_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    private const val TIMEOUT_MS = 6_000
    private const val MAX_RESPONSE_BYTES = 128 * 1024

    fun normalizeVersion(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith('v') || trimmed.startsWith('V')) {
            trimmed.substring(1)
        } else {
            trimmed
        }
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val cand = parseSemVer(candidate) ?: return false
        val curr = parseSemVer(current) ?: return false

        val maxLen = maxOf(cand.core.size, curr.core.size)
        for (i in 0 until maxLen) {
            val a = cand.core.getOrElse(i) { 0 }
            val b = curr.core.getOrElse(i) { 0 }
            if (a != b) return a > b
        }

        val cPre = cand.prerelease
        val curPre = curr.prerelease
        if (cPre == null && curPre == null) return false
        if (cPre == null) return true
        if (curPre == null) return false

        val preMax = maxOf(cPre.size, curPre.size)
        for (i in 0 until preMax) {
            if (i >= cPre.size) return false
            if (i >= curPre.size) return true
            val idA = cPre[i]
            val idB = curPre[i]
            if (idA == idB) continue
            val numA = idA.toIntOrNull()
            val numB = idB.toIntOrNull()
            return when {
                numA != null && numB != null -> numA > numB
                numA != null -> false
                numB != null -> true
                else -> idA > idB
            }
        }
        return false
    }

    fun parseLatestRelease(
        json: String,
        currentVersion: String,
        preferredAbis: List<String> = emptyList()
    ): UpdateCheckResult {
        val root = MinimalJson.parse(json) as? JsonValue.Obj
            ?: return UpdateCheckResult.Failed("Unexpected response from GitHub.")

        if (root.bool("draft") == true || root.bool("prerelease") == true) {
            return UpdateCheckResult.UpToDate
        }

        val tagName = root.string("tag_name")?.trim().orEmpty()
        if (tagName.isEmpty()) {
            return UpdateCheckResult.Failed("Latest release is missing a version tag.")
        }

        val htmlUrl = root.string("html_url")?.trim().orEmpty()
        if (!htmlUrl.startsWith(ALLOWED_URL_PREFIX)) {
            return UpdateCheckResult.Failed("Release link failed validation.")
        }

        val normalized = normalizeVersion(tagName)
        return if (isNewerVersion(normalized, currentVersion)) {
            val selectedAsset = selectBestApkAsset(root.arr("assets"), preferredAbis)
            UpdateCheckResult.UpdateAvailable(
                AvailableUpdate(
                    version = normalized,
                    tagName = tagName,
                    htmlUrl = htmlUrl,
                    downloadUrl = selectedAsset?.first ?: htmlUrl,
                    assetLabel = selectedAsset?.second
                )
            )
        } else {
            UpdateCheckResult.UpToDate
        }
    }

    internal fun selectBestApkAsset(
        assets: JsonValue.Arr?,
        preferredAbis: List<String>
    ): Pair<String, String>? {
        val valid = assets?.items
            ?.mapNotNull { item ->
                val obj = item as? JsonValue.Obj ?: return@mapNotNull null
                val name = obj.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val url = obj.string("browser_download_url")?.trim().orEmpty()
                val state = obj.string("state")?.lowercase()
                if (!name.lowercase().endsWith(".apk")) return@mapNotNull null
                if (state != null && state != "uploaded") return@mapNotNull null
                if (!url.startsWith(ALLOWED_DOWNLOAD_PREFIX)) return@mapNotNull null
                name to url
            }
            .orEmpty()
        if (valid.isEmpty()) return null

        for (rawAbi in preferredAbis) {
            val abi = rawAbi.trim().lowercase()
            if (abi !in KNOWN_APK_ABIS) continue
            val match = valid.firstOrNull { (name, _) -> name.lowercase().endsWith("-$abi.apk") }
            if (match != null) return match.second to abi
        }
        val universal = valid.firstOrNull { (name, _) -> name.lowercase().endsWith("-universal.apk") }
        return universal?.let { it.second to "universal" }
    }

    suspend fun fetchLatestRelease(
        currentVersion: String,
        userAgent: String,
        preferredAbis: List<String> = emptyList()
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(LATEST_RELEASE_API_URL)
            if (!url.protocol.equals("https", ignoreCase = true)) {
                return@withContext UpdateCheckResult.Failed("HTTPS is required for update checks.")
            }
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", userAgent)
            }
            val code = connection.responseCode
            when (code) {
                HttpURLConnection.HTTP_OK -> {
                    val body = connection.inputStream.use { input ->
                        readBoundedUtf8(input, MAX_RESPONSE_BYTES)
                    } ?: return@withContext UpdateCheckResult.Failed("Release response was too large.")
                    parseLatestRelease(body, currentVersion, preferredAbis)
                }
                HttpURLConnection.HTTP_NOT_FOUND ->
                    UpdateCheckResult.Failed("No published release found.")
                HttpURLConnection.HTTP_FORBIDDEN, 429 ->
                    UpdateCheckResult.Failed("GitHub rate limit reached. Try again later.")
                else ->
                    UpdateCheckResult.Failed("Update check failed: HTTP $code")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            UpdateCheckResult.Failed("Couldn't reach GitHub. Check your connection.")
        } finally {
            connection?.disconnect()
        }
    }

    private fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private data class SemVer(val core: List<Int>, val prerelease: List<String>?)

    private fun parseSemVer(raw: String): SemVer? {
        val withoutBuild = normalizeVersion(raw).substringBefore('+')
        if (withoutBuild.isEmpty()) return null
        val dashIdx = withoutBuild.indexOf('-')
        val corePart = if (dashIdx >= 0) withoutBuild.substring(0, dashIdx) else withoutBuild
        val prePart = if (dashIdx >= 0) withoutBuild.substring(dashIdx + 1) else null

        val segments = corePart.split('.')
        if (segments.isEmpty() || segments.size > 4) return null
        val core = ArrayList<Int>(segments.size)
        for (seg in segments) {
            if (seg.isEmpty() || !seg.all { it in '0'..'9' }) return null
            val num = seg.toIntOrNull() ?: return null
            core.add(num)
        }

        val prerelease = if (prePart != null) {
            val ids = prePart.split('.')
            if (ids.any { it.isEmpty() }) return null
            ids
        } else {
            null
        }
        return SemVer(core, prerelease)
    }
}
