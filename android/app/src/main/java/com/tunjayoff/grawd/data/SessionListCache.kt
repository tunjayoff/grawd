package com.tunjayoff.grawd.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** Keeps the last session list of the paired workstation, so the home screen is filled before the connection is up. */
internal class SessionListCache(context: Context, private val json: Json) {
    @Serializable
    private data class Saved(val pin: String, val sessions: List<SessionSummary>)

    private val file = AtomicFile(File(context.noBackupFilesDir, "sessions.json"))
    private var lastSaved: Saved? = null

    @Synchronized
    fun load(pin: String): List<SessionSummary> {
        val saved = try {
            json.decodeFromString<Saved>(file.readFully().decodeToString())
        } catch (_: IOException) {
            return emptyList()
        } catch (_: SerializationException) {
            return emptyList()
        }
        return if (saved.pin == pin) saved.sessions.map { it.atRest() } else emptyList()
    }

    /** [isCurrent] is asked under the lock: a list that arrives while unpairing must not be written after [clear]. */
    @Synchronized
    fun save(pin: String, sessions: List<SessionSummary>, isCurrent: () -> Boolean) {
        val next = Saved(pin, sessions)
        if (next == lastSaved || !isCurrent()) return
        try {
            val out = file.startWrite()
            try {
                out.write(json.encodeToString(next).encodeToByteArray())
                file.finishWrite(out)
                lastSaved = next
            } catch (e: IOException) {
                file.failWrite(out)
                throw e
            }
        } catch (_: IOException) {
            // Only costs the head start of the next launch
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
        lastSaved = null
    }

    /** What was going on when the list was saved is not known to be going on now. */
    private fun SessionSummary.atRest() =
        copy(status = "idle", hasPendingPermission = false, hasPendingQuestion = false, terminalState = "none", terminalFocused = false)
}
