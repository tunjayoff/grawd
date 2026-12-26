package com.tunjayoff.grawd.util

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns

private const val MAX_NAME_CHARS = 120
private const val UNNAMED_IMAGE = "image.jpg"

private val INVISIBLE = Regex("""[\p{Cf}\p{Cs}]""")
private val BREAKS = Regex("""[\p{Cc}\p{Z}]+""")
private val MENTION_START = Regex("""(?<![A-Za-z0-9_])@""")
private val COMMAND_START = Regex("""^[ !]+""")

/**
 * The name of a picture as text that agy takes for nothing but text: "/" and "!" at the beginning would run something,
 * and an "@" opens the list of files unless it follows a letter or a digit. Keep in sync with image-names.js
 */
private fun plainName(name: String): String {
    val cleaned = name.substring(name.lastIndexOfAny(charArrayOf('/', '\\')) + 1)
        .replace(INVISIBLE, "")
        .replace(BREAKS, " ")
        .replace(MENTION_START, "")
        .replace(COMMAND_START, "")
    val isTooLong = cleaned.codePointCount(0, cleaned.length) > MAX_NAME_CHARS
    return (if (isTooLong) cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_NAME_CHARS)) else cleaned).trim()
}

/** The message for pictures that are sent to a terminal without any text: agy ignores Enter in an empty input box. */
fun imagePromptText(names: List<String>): String =
    names.map { plainName(it).ifEmpty { UNNAMED_IMAGE } }.distinct().joinToString(", ")

/** What the file is called on the phone, or "" when its app does not tell. */
fun ContentResolver.displayName(uri: Uri): String = runCatching {
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull().orEmpty()
