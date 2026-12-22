package com.tunjayoff.grawd.data

/** Type and session of a socket event. */
internal data class SocketEnvelope(val type: String, val sessionId: String?)

/**
 * Reads only the envelope of an event. Events carry whole transcripts, and most of them can be recognised as
 * irrelevant without decoding those. Returns null when the event has to be decoded to know what it is.
 */
internal fun peekEnvelope(raw: String): SocketEnvelope? {
    var type: String? = null
    var sessionId: String? = null
    var i = raw.skipBlanks(0)
    if (raw.getOrNull(i) != '{') return null
    i++
    while (type == null || sessionId == null) {
        i = raw.skipBlanks(i)
        when (raw.getOrNull(i)) {
            ',' -> { i++; continue }
            '}' -> break
            '"' -> Unit
            else -> return null
        }
        val keyEnd = raw.endOfString(i)
        if (keyEnd < 0) return null
        val key = raw.substring(i + 1, keyEnd)
        i = raw.skipBlanks(keyEnd + 1)
        if (raw.getOrNull(i) != ':') return null
        i = raw.skipBlanks(i + 1)
        val valueEnd = raw.endOfValue(i)
        if (valueEnd < 0) return null
        if (raw[i] == '"' && (key == "type" || key == "sessionId")) {
            val value = raw.substring(i + 1, valueEnd - 1)
            if ('\\' in value) return null
            if (key == "type") type = value else sessionId = value
        }
        i = valueEnd
    }
    return type?.let { SocketEnvelope(it, sessionId) }
}

private fun String.skipBlanks(from: Int): Int {
    var i = from
    while (i < length && this[i].isWhitespace()) i++
    return i
}

/** Index of the closing quote of the string that opens at [start], or -1. */
private fun String.endOfString(start: Int): Int {
    var i = start + 1
    while (i < length) {
        when (this[i]) {
            '\\' -> i++
            '"' -> return i
        }
        i++
    }
    return -1
}

/** Index after the JSON value that begins at [start], or -1. */
private fun String.endOfValue(start: Int): Int {
    var depth = 0
    var i = start
    while (i < length) {
        when (this[i]) {
            '"' -> {
                i = endOfString(i)
                if (i < 0) return -1
                if (depth == 0) return i + 1
            }
            '{', '[' -> depth++
            '}', ']' -> {
                if (depth == 0) return i // End of the object around a number or literal
                if (--depth == 0) return i + 1
            }
            ',' -> if (depth == 0) return i
        }
        i++
    }
    return -1
}
