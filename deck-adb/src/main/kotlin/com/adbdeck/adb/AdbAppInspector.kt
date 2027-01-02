package com.adbdeck.adb

import com.adbdeck.core.model.AppEntry
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PowerState

data class ProbeResult(
    val model: String? = null,
    val manufacturer: String? = null,
    val brand: String? = null,
    val productName: String? = null,
    val deviceName: String? = null,
    val sdkInt: Int? = null,
    val capabilities: DeviceCapabilities = DeviceCapabilities()
)

object AdbDeviceProbe {
    val PROBE_COMMAND: String = listOf(
        "echo MODEL=$(getprop ro.product.model)",
        "echo MFG=$(getprop ro.product.manufacturer)",
        "echo BRAND=$(getprop ro.product.brand)",
        "echo NAME=$(getprop ro.product.name)",
        "echo DEVICE=$(getprop ro.product.device)",
        "echo SDK=$(getprop ro.build.version.sdk)",
        "if command -v cmd >/dev/null 2>&1; then SERVICES=\$(cmd -l 2>/dev/null); echo \"\$SERVICES\" | grep -qw package && echo CMD_PKG=1 || echo CMD_PKG=0; cmd input help 2>&1 | grep -qi keyevent && echo CMD_INPUT=1 || echo CMD_INPUT=0; else echo CMD_INPUT=0; echo CMD_PKG=0; fi"
    ).joinToString("; ")

    fun parseProbeOutput(
        output: String,
        banner: AdbBanner,
        maxPayloadBytes: Int
    ): ProbeResult {
        val kv = mutableMapOf<String, String>()
        output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                kv[trimmed.substring(0, eq)] = trimmed.substring(eq + 1).trim()
            }
        }
        val sdkInt = kv["SDK"]?.toIntOrNull()
        val cmdInput = kv["CMD_INPUT"] == "1" && (sdkInt != null && sdkInt >= 31)
        val cmdPackage = kv["CMD_PKG"] == "1"
        val multiKey = sdkInt != null && sdkInt >= 29
        val longPress = sdkInt == null || sdkInt >= 26

        return ProbeResult(
            model = kv["MODEL"]?.takeIf { it.isNotBlank() } ?: banner.model,
            manufacturer = kv["MFG"]?.takeIf { it.isNotBlank() },
            brand = kv["BRAND"]?.takeIf { it.isNotBlank() },
            productName = kv["NAME"]?.takeIf { it.isNotBlank() } ?: banner.productName,
            deviceName = kv["DEVICE"]?.takeIf { it.isNotBlank() } ?: banner.device,
            sdkInt = sdkInt,
            capabilities = DeviceCapabilities(
                shellV2 = banner.supportsShellV2,
                cmdInput = cmdInput,
                multiKeyEvent = multiKey,
                longPressFlag = longPress,
                wakefulnessQuery = true,
                leanbackQuery = cmdPackage,
                maxPayloadBytes = maxPayloadBytes
            )
        )
    }

    suspend fun probe(
        connection: AdbConnection,
        timeoutMs: Long = 3_000L
    ): ProbeResult {
        val result = connection.exec(PROBE_COMMAND, timeoutMs = timeoutMs)
        val output = result.getOrNull()?.stdout.orEmpty()
        return parseProbeOutput(
            output = output,
            banner = connection.banner,
            maxPayloadBytes = connection.maxPayloadBytes
        )
    }
}

object AdbAppInspector {
    const val LEANBACK_QUERY_COMMAND =
        "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER"
    const val LAUNCHER_QUERY_COMMAND =
        "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER"
    const val PM_USER_PACKAGES_COMMAND = "pm list packages -3"
    const val HOME_PACKAGE_COMMAND =
        "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1"
    const val RECENTS_DUMP_COMMAND = "dumpsys activity recents"
    const val POWER_STATE_COMMAND = "dumpsys power | grep -m1 'mWakefulness='"

    private val COMPONENT_REGEX = Regex("^([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/([a-zA-Z0-9_.\\$]+)$")
    private val PACKAGE_REGEX = Regex("^[a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+$")
    private val RECENT_FIELD_REGEX = Regex(
        """\b(?:affinity|realActivity|baseActivity|origActivity|cmp)=([^\s}/,]+)"""
    )
    private val PROTECTED_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.tv.settings",
        "com.google.android.tvlauncher",
        "com.google.android.apps.tv.launcherx",
        "com.google.android.leanbacklauncher",
        "com.google.android.apps.nexuslauncher"
    )
    private val PROTECTED_PREFIXES = listOf(
        "com.android.launcher",
        "com.google.android.inputmethod.",
        "com.android.inputmethod."
    )

    fun parseActivities(output: String): List<AppEntry> {
        val seen = linkedMapOf<String, AppEntry>()
        output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            val match = COMPONENT_REGEX.matchEntire(trimmed) ?: return@forEach
            val pkg = match.groupValues[1]
            val activity = match.groupValues[2]
            seen.putIfAbsent(pkg, AppEntry(packageName = pkg, activityName = activity))
        }
        return seen.values.sortedBy { it.packageName }
    }

    fun parsePmPackages(output: String): List<AppEntry> {
        return output.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .map { AppEntry(packageName = it) }
            .toList()
    }

    fun parsePowerState(output: String): PowerState {
        val lower = output.lowercase()
        return when {
            "mwakefulness=awake" in lower -> PowerState.AWAKE
            "mwakefulness=asleep" in lower -> PowerState.ASLEEP
            "mwakefulness=dozing" in lower -> PowerState.DOZING
            else -> PowerState.UNKNOWN
        }
    }

    fun buildLaunchCommand(target: LaunchTarget): String = when (target) {
        is LaunchTarget.Package -> {
            if (!target.activityName.isNullOrBlank()) {
                val component = "${target.packageName}/${target.activityName}"
                "am start -n ${AdbProtocol.escapeShellArg(component)}"
            } else {
                val pkg = AdbProtocol.escapeShellArg(target.packageName)
                "monkey -p $pkg -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 " +
                    "|| monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1"
            }
        }
        is LaunchTarget.Uri -> {
            val trimmed = target.uri.trim()
            val escaped = AdbProtocol.escapeShellArg(trimmed)
            if (trimmed.startsWith("intent://", ignoreCase = true)) {
                "am start -d $escaped"
            } else {
                "am start -a android.intent.action.VIEW -d $escaped"
            }
        }
    }

    suspend fun listLaunchableApps(
        connection: AdbConnection,
        capabilities: DeviceCapabilities,
        timeoutMs: Long = 5_000L
    ): Result<List<AppEntry>> {
        if (capabilities.leanbackQuery) {
            val leanback = connection.exec(LEANBACK_QUERY_COMMAND, timeoutMs = timeoutMs)
            leanback.onFailure { err ->
                val deckErr = (err as? AdbDeckException)?.error
                if (!connection.isOpen || deckErr is DeckError.StreamClosed || deckErr is DeckError.Timeout) {
                    return Result.failure(err)
                }
            }
            leanback.getOrNull()?.let { res ->
                val entries = parseActivities(res.stdout)
                if (entries.isNotEmpty()) return Result.success(entries)
            }
            val launcher = connection.exec(LAUNCHER_QUERY_COMMAND, timeoutMs = timeoutMs)
            launcher.onFailure { err ->
                val deckErr = (err as? AdbDeckException)?.error
                if (!connection.isOpen || deckErr is DeckError.StreamClosed || deckErr is DeckError.Timeout) {
                    return Result.failure(err)
                }
            }
            launcher.getOrNull()?.let { res ->
                val entries = parseActivities(res.stdout)
                if (entries.isNotEmpty()) return Result.success(entries)
            }
        }
        return connection.exec(PM_USER_PACKAGES_COMMAND, timeoutMs = timeoutMs).map { res ->
            parsePmPackages(res.stdout)
        }
    }

    fun parseHomePackage(output: String): String? {
        val lastLine = output.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() }
            ?: return null
        val pkg = lastLine.substringBefore('/').trim()
        return pkg.takeIf { PACKAGE_REGEX.matches(it) }
    }

    fun parseRecentPackages(
        output: String,
        protectedPackages: Set<String> = emptySet()
    ): List<String> {
        val packages = linkedSetOf<String>()
        for (match in RECENT_FIELD_REGEX.findAll(output)) {
            val raw = match.groupValues[1].trim()
            // Android 10+ may prefix task affinity with "<uid>:" and/or suffix ":<process>".
            val head = raw.substringBefore(':')
            val withoutUid = if (head.isNotEmpty() && head.all { it.isDigit() }) {
                raw.substringAfter(':')
            } else {
                raw
            }
            val pkg = withoutUid.substringBefore(':').substringBefore('/').trim()
            if (!PACKAGE_REGEX.matches(pkg)) continue
            if (isProtectedPackage(pkg, protectedPackages)) continue
            packages.add(pkg)
        }
        return packages.toList()
    }

    fun buildClearAppsCommand(packages: List<String>): String {
        if (packages.isEmpty()) return "am kill-all"
        val stops = packages.joinToString("; ") { "am force-stop ${AdbProtocol.escapeShellArg(it)}" }
        return "$stops; am kill-all"
    }

    private fun isProtectedPackage(pkg: String, extraProtected: Set<String>): Boolean {
        if (pkg in PROTECTED_PACKAGES || pkg in extraProtected) return true
        return PROTECTED_PREFIXES.any { pkg.startsWith(it) }
    }

    suspend fun clearRecentApps(
        connection: AdbConnection,
        timeoutMs: Long = 5_000L
    ): Result<Int> {
        val homeResult = connection.exec(HOME_PACKAGE_COMMAND, timeoutMs = timeoutMs)
        homeResult.onFailure { err ->
            val deckErr = (err as? AdbDeckException)?.error
            if (!connection.isOpen || deckErr is DeckError.StreamClosed || deckErr is DeckError.Timeout) {
                return Result.failure(err)
            }
        }
        val homePkg = homeResult.getOrNull()?.stdout?.let(::parseHomePackage)
        val extraProtected = if (homePkg != null) setOf(homePkg) else emptySet()

        val recents = connection.exec(RECENTS_DUMP_COMMAND, timeoutMs = timeoutMs)
            .getOrElse { return Result.failure(it) }
        val packages = parseRecentPackages(recents.stdout, extraProtected)
        val command = buildClearAppsCommand(packages)
        return connection.exec(command, timeoutMs = timeoutMs).map { packages.size }
    }

    suspend fun queryPowerState(
        connection: AdbConnection,
        timeoutMs: Long = 3_000L
    ): Result<PowerState> =
        connection.exec(POWER_STATE_COMMAND, timeoutMs = timeoutMs).map { res ->
            if (res.stdout.isBlank() && res.exitCode != 0) PowerState.UNKNOWN
            else parsePowerState(res.stdout)
        }
}
