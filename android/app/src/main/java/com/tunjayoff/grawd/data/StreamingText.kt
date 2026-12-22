package com.tunjayoff.grawd.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The reply that is being written. Kept apart from the chat state, because it changes with every token, and
 * published at most once per [intervalMs], because nobody can read faster than that.
 */
internal class StreamingText(private val scope: CoroutineScope, private val intervalMs: Long = 60) {
    private val buffer = StringBuilder()
    private var publishing: Job? = null

    /** Where the buffer goes on after text that may be missing: the tokens before it arrived over another connection. */
    private var gapAt = 0

    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text.asStateFlow()

    @Synchronized
    fun append(delta: String) {
        buffer.append(delta)
        if (publishing != null) return
        _text.value = buffer.toString()
        publishing = scope.launch {
            delay(intervalMs)
            publishPending()
        }
    }

    @Synchronized
    private fun publishPending() {
        publishing = null
        _text.value = buffer.toString()
    }

    @Synchronized
    fun clear() = replaceWith("")

    /** What is appended from now on need not continue what is there. */
    @Synchronized
    fun markGap() {
        gapAt = buffer.length
    }

    /**
     * Takes over a snapshot from the workstation. The events that arrived while it was on its way continue it:
     * the first of them may be part of the snapshot already, the others must not get lost.
     */
    @Synchronized
    fun catchUpWith(snapshot: String) {
        val received = buffer.substring(gapAt)
        if (gapAt == 0 && received.startsWith(snapshot)) return
        val overlap = (minOf(received.length, snapshot.length) downTo 0)
            .first { snapshot.regionMatches(snapshot.length - it, received, 0, it) }
        val isOutdated = snapshot.startsWith(received) || (overlap == 0 && received in snapshot)
        replaceWith(if (isOutdated) snapshot else snapshot + received.drop(overlap))
    }

    private fun replaceWith(text: String) {
        publishing?.cancel()
        publishing = null
        gapAt = 0
        buffer.setLength(0)
        buffer.append(text)
        _text.value = text
    }
}
