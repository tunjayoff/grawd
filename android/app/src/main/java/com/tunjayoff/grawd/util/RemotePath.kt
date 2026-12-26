package com.tunjayoff.grawd.util

/** Helpers for paths of the paired PC, which may run Linux (`/home/me/app`) or Windows (`C:\Users\me\app`). */

private val WINDOWS_DRIVE = Regex("""^[A-Za-z]:(?:[\\/]|$)""")

private fun isWindowsPath(path: String) = WINDOWS_DRIVE.containsMatchIn(path) || path.startsWith("\\\\")

private fun separatorsOf(path: String) = if (isWindowsPath(path)) charArrayOf('\\', '/') else charArrayOf('/')

fun String.trimTrailingSeparators(): String = trimEnd(*separatorsOf(this))

/** Last path segment, ignoring a trailing separator. */
fun String.pathName(): String {
    val trimmed = trimTrailingSeparators()
    return trimmed.substring(trimmed.lastIndexOfAny(separatorsOf(this)) + 1)
}

/** `label to path` pairs from the home folder (shown as `~`) or the filesystem root down to [current]. */
fun buildPathBreadcrumbs(current: String, home: String): List<Pair<String, String>> {
    val cleanCur = current.trimTrailingSeparators()
    val cleanHome = home.trimTrailingSeparators()
    if (cleanCur.isEmpty()) return listOf("~" to cleanHome)

    val windows = isWindowsPath(cleanCur)
    val separator = if (windows) "\\" else "/"
    val insideHome = cleanHome.isNotEmpty() &&
        (cleanCur.equals(cleanHome, ignoreCase = windows) || cleanCur.startsWith("$cleanHome$separator", ignoreCase = windows))

    val out = mutableListOf<Pair<String, String>>()
    if (insideHome) out.add("~" to cleanHome)
    var acc = if (insideHome) cleanHome else ""
    val rest = if (insideHome) cleanCur.substring(cleanHome.length) else cleanCur
    for (part in rest.split(*separatorsOf(cleanCur)).filter { it.isNotBlank() }) {
        acc = if (windows && acc.isEmpty()) part else "$acc$separator$part"
        out.add(part to acc)
    }
    return out
}

/** The path as it is called within [folder], or in full when it is somewhere else. */
fun String.relativeTo(folder: String): String {
    val base = folder.trimTrailingSeparators()
    val windows = isWindowsPath(this)
    val isInside = base.isNotEmpty() && startsWith(base, ignoreCase = windows) && getOrNull(base.length)?.let { it in separatorsOf(this) } == true
    return if (isInside) substring(base.length + 1) else this
}

private val HOME_FOLDER = Regex("""^(?:/home/[^/]+|/Users/[^/]+|/root|[A-Za-z]:\\Users\\[^\\]+)(?=[/\\]|$)""")

/** The path with `~` for what looks like the home folder of the PC. */
fun String.shortenHome(): String = replace(HOME_FOLDER, "~")
