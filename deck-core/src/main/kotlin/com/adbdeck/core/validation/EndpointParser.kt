package com.adbdeck.core.validation

import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceProtocol

sealed interface EndpointParseResult {
    data class Success(val endpoint: DeviceEndpoint) : EndpointParseResult
    data class Error(val reason: String) : EndpointParseResult
}

object EndpointParser {
    private val HOSTNAME_LABEL_REGEX = Regex("^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$")
    private val SCHEME_PREFIX_REGEX = Regex("^(?:tcp|adb|https?)://", RegexOption.IGNORE_CASE)

    fun detectProtocolFromPort(port: Int): DeviceProtocol? = when (port) {
        DeviceEndpoint.DEFAULT_ADB_PORT -> DeviceProtocol.ADB_TCP
        DeviceEndpoint.DEFAULT_ATV_REMOTE_PORT,
        DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT -> DeviceProtocol.ATV_V2
        else -> null
    }

    fun parse(
        rawInput: String,
        defaultPort: Int = DeviceEndpoint.DEFAULT_ADB_PORT,
        protocol: DeviceProtocol? = null,
        pairingPortOverride: Int? = null
    ): EndpointParseResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return EndpointParseResult.Error("Enter an IP address or host name.")
        }
        if (trimmed.any { it.isWhitespace() }) {
            return EndpointParseResult.Error("IP address or host name cannot contain spaces.")
        }

        if (defaultPort !in 1..65535) {
            return EndpointParseResult.Error("Default port must be between 1 and 65535.")
        }

        val schemeMatch = SCHEME_PREFIX_REGEX.find(trimmed)
        val withoutScheme = (if (schemeMatch != null) trimmed.substring(schemeMatch.range.last + 1) else trimmed)
            .substringBefore("/")

        val host: String
        val inlinePort: Int?

        val colonCount = withoutScheme.count { it == ':' }
        when {
            colonCount == 0 -> {
                host = withoutScheme
                inlinePort = null
            }
            colonCount == 1 -> {
                val sep = withoutScheme.indexOf(':')
                host = withoutScheme.substring(0, sep).trim()
                val portStr = withoutScheme.substring(sep + 1).trim()
                val parsed = portStr.toIntOrNull()
                    ?: return EndpointParseResult.Error("Invalid port \"$portStr\". Use 1–65535.")
                if (parsed !in 1..65535) {
                    return EndpointParseResult.Error("Port must be between 1 and 65535.")
                }
                inlinePort = parsed
            }
            else -> {
                return EndpointParseResult.Error(
                    "Enter an IPv4 address (e.g. 192.168.29.201:5555) or host name."
                )
            }
        }

        if (!isValidHost(host)) {
            return EndpointParseResult.Error(
                "Enter a valid IPv4 address (e.g. 192.168.29.201) or host name."
            )
        }

        if (pairingPortOverride != null && pairingPortOverride !in 1..65535) {
            return EndpointParseResult.Error("Pairing port must be between 1 and 65535.")
        }

        val resolvedProtocol = protocol
            ?: inlinePort?.let(::detectProtocolFromPort)
            ?: DeviceProtocol.ADB_TCP

        val resolvedPort: Int
        val resolvedPairingPort: Int?
        when (resolvedProtocol) {
            DeviceProtocol.ATV_V2 -> {
                if (inlinePort == DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT) {
                    resolvedPort = DeviceEndpoint.DEFAULT_ATV_REMOTE_PORT
                    resolvedPairingPort = pairingPortOverride ?: DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT
                } else {
                    resolvedPort = inlinePort ?: DeviceEndpoint.DEFAULT_ATV_REMOTE_PORT
                    resolvedPairingPort = pairingPortOverride
                        ?: if (resolvedPort < 65535) resolvedPort + 1 else DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT
                }
            }
            DeviceProtocol.ADB_TLS -> {
                resolvedPort = inlinePort ?: defaultPort
                resolvedPairingPort = pairingPortOverride
            }
            DeviceProtocol.ADB_TCP -> {
                resolvedPort = inlinePort ?: defaultPort
                resolvedPairingPort = null
            }
        }

        return EndpointParseResult.Success(
            DeviceEndpoint(
                host = host,
                port = resolvedPort,
                protocol = resolvedProtocol,
                pairingPort = resolvedPairingPort
            )
        )
    }

    fun sanitizeHexCode(raw: String, length: Int = 6): String =
        raw.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(length)

    fun isValidHexCode(raw: String, length: Int = 6): Boolean =
        raw.length == length && raw.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }

    fun sanitizePinCode(raw: String, length: Int = 6): String =
        raw.filter { it in '0'..'9' }.take(length)

    fun isValidPinCode(raw: String, length: Int = 6): Boolean =
        raw.length == length && raw.all { it in '0'..'9' }

    fun isValidHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (isValidIpv4(host)) return true
        val labels = host.split('.')
        if (labels.all { label -> label.isNotEmpty() && label.all { it.isDigit() } }) {
            return false
        }
        return labels.all { HOSTNAME_LABEL_REGEX.matches(it) }
    }

    fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
            if (part.length > 1 && part.startsWith('0')) return false
            val num = part.toIntOrNull() ?: return false
            num in 0..255
        }
    }

    fun isValidSubnetPrefix(prefix: String): Boolean {
        val parts = prefix.trim().split('.')
        if (parts.size != 3) return false
        return parts.all { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
            if (part.length > 1 && part.startsWith('0')) return false
            val num = part.toIntOrNull() ?: return false
            num in 0..255
        }
    }
}
