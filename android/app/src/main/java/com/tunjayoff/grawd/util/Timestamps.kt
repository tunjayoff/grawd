package com.tunjayoff.grawd.util

import java.time.DateTimeException
import java.time.Instant

/** agy did not exist before. What claims to be older, such as the year 1, stands for "never". */
private val EARLIEST = Instant.parse("2000-01-01T00:00:00Z")

/** Reads the workstation's timestamps, which come as ISO-8601 or as `2025-01-31 10:00:00+00:00`. */
fun parseInstant(raw: String): Instant? {
    if (raw.isBlank()) return null
    val iso = raw.replace(' ', 'T')
    return try {
        Instant.parse(if (iso.endsWith("+00:00")) iso.dropLast(6) + "Z" else iso).takeIf { it >= EARLIEST }
    } catch (_: DateTimeException) {
        null
    }
}
