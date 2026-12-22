package com.tunjayoff.grawd.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLDecoder

/**
 * Everything needed to reach one workstation and to recognise it: `pin` is the fingerprint of its TLS key.
 * `typedEndpoints` are those of the endpoints that the user entered, which the workstation may not know of.
 */
data class PairingConfig(
    val machineName: String = "",
    val token: String = "",
    val pin: String = "",
    val endpoints: List<String> = emptyList(),
    val typedEndpoints: List<String> = emptyList(),
) {
    val isPaired: Boolean get() = isValidToken(token) && isValidPin(pin) && endpoints.isNotEmpty()

    // Keeps the secret out of logs and crash reports
    override fun toString(): String = "PairingConfig(machineName=$machineName, endpoints=$endpoints)"
}

private const val DEFAULT_PORT = 7337
private const val LINK_PREFIX = "grawd://pair?"
private val PIN_REGEX = Regex("[A-Za-z0-9_-]{43}") // SHA-256 as unpadded base64url
private val EXPLICIT_PORT_REGEX = Regex(""":\d+$""")
private val CONVERSATION_ID_REGEX =
    Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)

fun isValidPin(pin: String): Boolean = PIN_REGEX.matches(pin)

/** Whether it can be sent in a header at all. Copying a token easily picks up a line break or an invisible character. */
private fun isValidToken(token: String): Boolean = token.isNotEmpty() && token.all { it in '!'..'~' }

/** Ids can arrive from other apps through an intent and end up in request paths. */
fun isConversationId(id: String): Boolean = CONVERSATION_ID_REGEX.matches(id)

/** Accepts `host`, `host:port` and URLs; the result always uses https because nothing else may carry the token. */
fun normalizeEndpoints(raw: List<String>): List<String> = raw.mapNotNull(::normalizeEndpoint).distinct()

private fun normalizeEndpoint(raw: String): String? {
    val authority = raw.trim().substringAfter("://").trimEnd('/')
    if (authority.isEmpty() || authority.any { it in "/?#@" || it.isWhitespace() }) return null
    val withPort = if (EXPLICIT_PORT_REGEX.containsMatchIn(authority)) authority else "$authority:$DEFAULT_PORT"
    return "https://$withPort".toHttpUrlOrNull()?.toString()?.trimEnd('/')
}

/** Returns null unless the link names a workstation, its fingerprint, a token and at least one endpoint. */
fun parsePairingLink(link: String): PairingConfig? {
    val trimmed = link.trim()
    if (!trimmed.startsWith(LINK_PREFIX)) return null
    val params = trimmed.removePrefix(LINK_PREFIX).substringBefore('#').split('&').associate { pair ->
        pair.substringBefore('=') to decode(pair.substringAfter('=', ""))
    }
    return PairingConfig(
        machineName = params["name"].orEmpty().trim().take(80).ifBlank { "Workstation" },
        token = params["token"].orEmpty().trim(),
        pin = params["pin"].orEmpty().trim(),
        endpoints = normalizeEndpoints(params["endpoints"].orEmpty().split(',')),
    ).takeIf { it.isPaired }
}

private fun decode(value: String): String = try {
    URLDecoder.decode(value, "UTF-8")
} catch (_: IllegalArgumentException) {
    ""
}
