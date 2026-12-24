package org.dabula.vpn.data

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object DeepLinkParser {
    const val SCHEME_DABULA = "dabula"
    const val HOST_IMPORT = "import"
    const val HOST_ENROLL = "enroll"
    const val MAX_RAW_INPUT_LENGTH = 256 * 1024

    private val PAYLOAD_TOKEN_REGEX = Regex("^dabula1:[A-Za-z0-9_-]+={0,2}$")
    private val EMBEDDED_DABULA_URI_REGEX = Regex(
        """(?i)\bdabula://[^\s<>"'\)\]]+"""
    )
    private val EMBEDDED_PAYLOAD_REGEX = Regex(
        """dabula1:[A-Za-z0-9_-]+={0,2}"""
    )
    private val URI_SCHEME_PREFIX_REGEX = Regex("""^[A-Za-z][A-Za-z0-9+.-]*:""")
    private val ALLOWED_QUERY_KEYS = setOf("p", "payload")
    private val LEADING_DELIMITERS = setOf('(', '[', '{', '"', '\'', '<', ':')
    private val TRAILING_PUNCTUATION = setOf('.', ',', ';', '!', '?', ')', ']', '}', '"', '\'', '>')

    /**
     * Parses a deep-link URI string (e.g. `dabula://import?p=dabula1:...` or
     * `dabula://enroll?p=dabula1:...`) and returns a validated `dabula1:...` payload,
     * or `null` if the URI is malformed, oversized, or uses an unsupported scheme/host.
     */
    fun parseUri(rawUri: String?): String? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_RAW_INPUT_LENGTH) {
            return null
        }

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != SCHEME_DABULA) {
            return null
        }

        if (uri.isOpaque) {
            val part = uri.rawSchemeSpecificPart?.trim().orEmpty()
            val decoded = decodeQueryComponent(part)?.trim().orEmpty()
            return validatePayloadToken(decoded)
        }

        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.lowercase().orEmpty()
        val hostAllowed = when (host) {
            HOST_IMPORT, HOST_ENROLL -> true
            "" -> path == "/$HOST_IMPORT" || path == "/$HOST_ENROLL" || path.isEmpty()
            else -> false
        }
        if (!hostAllowed) {
            return null
        }

        val rawQuery = uri.rawQuery
        if (!rawQuery.isNullOrBlank()) {
            val extracted = extractPayloadFromQuery(rawQuery)
            if (extracted != null) {
                return extracted
            }
        }

        val rawFragment = uri.rawFragment
        if (!rawFragment.isNullOrBlank()) {
            val extracted = extractPayloadFromQuery(rawFragment)
            if (extracted != null) {
                return extracted
            }
        }

        return null
    }

    /**
     * Parses text shared via `ACTION_SEND` (or pasted by a user):
     * supports bare `dabula1:...`, `dabula://...` links, or explanatory prose
     * containing an embedded `dabula://...` link or standalone `dabula1:...` token.
     */
    fun parseSharedText(rawText: String?): String? {
        val trimmed = rawText?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_RAW_INPUT_LENGTH) {
            return null
        }

        if (!trimmed.any { it.isWhitespace() }) {
            if (trimmed.startsWith("$SCHEME_DABULA:", ignoreCase = true)) {
                return parseUri(trimmed)
            }
            if (URI_SCHEME_PREFIX_REGEX.containsMatchIn(trimmed) &&
                !trimmed.startsWith(QrPayloadMatcher.QR_PREFIX)
            ) {
                return null
            }
            return validatePayloadToken(trimmed)
        }

        for (match in EMBEDDED_DABULA_URI_REGEX.findAll(trimmed)) {
            val candidateUri = match.value.trimEnd { it in TRAILING_PUNCTUATION }
            val parsed = parseUri(candidateUri)
            if (parsed != null) {
                return parsed
            }
        }

        for (match in EMBEDDED_PAYLOAD_REGEX.findAll(trimmed)) {
            val start = match.range.first
            val end = match.range.last + 1
            val before = if (start > 0) trimmed[start - 1] else null
            val after = if (end < trimmed.length) trimmed[end] else null

            val validBefore = before == null || before.isWhitespace() || before in LEADING_DELIMITERS
            val validAfter = after == null || after.isWhitespace() || after in TRAILING_PUNCTUATION
            if (!validBefore || !validAfter) {
                continue
            }

            val validated = validatePayloadToken(match.value)
            if (validated != null) {
                return validated
            }
        }

        return null
    }

    /**
     * Unified entry point for strings coming from either `ACTION_VIEW` URIs or `ACTION_SEND` text.
     */
    fun parse(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_RAW_INPUT_LENGTH) {
            return null
        }
        if (trimmed.startsWith("$SCHEME_DABULA:", ignoreCase = true)) {
            return parseUri(trimmed)
        }
        return parseSharedText(trimmed)
    }

    internal fun validatePayloadToken(candidate: String?): String? {
        val trimmed = candidate?.trim().orEmpty()
        if (trimmed.length <= QrPayloadMatcher.QR_PREFIX.length ||
            trimmed.length > QrPayloadMatcher.MAX_QR_LEN
        ) {
            return null
        }
        return trimmed.takeIf { PAYLOAD_TOKEN_REGEX.matches(it) }
    }

    private fun extractPayloadFromQuery(rawQuery: String): String? {
        val pairs = rawQuery.split('&')
        for (pair in pairs) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val rawKey = pair.substring(0, eqIdx)
            val rawValue = pair.substring(eqIdx + 1)
            val key = decodeQueryComponent(rawKey)?.trim()?.lowercase() ?: continue
            if (key !in ALLOWED_QUERY_KEYS) continue
            val decodedValue = decodeQueryComponent(rawValue)?.trim() ?: continue
            val validated = validatePayloadToken(decodedValue)
            if (validated != null) {
                return validated
            }
        }
        return null
    }

    private fun decodeQueryComponent(encoded: String): String? {
        return runCatching {
            URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
        }.getOrNull()
    }
}
