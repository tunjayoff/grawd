package com.tunjayoff.grawd.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** Whether the app can be seen. In the background, clocks would only keep the phone awake. */
@Composable
internal fun rememberIsStarted(): State<Boolean> {
    val lifecycleOwner = LocalLifecycleOwner.current
    return produceState(initialValue = false, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = true
            try {
                awaitCancellation()
            } finally {
                value = false
            }
        }
    }
}

private const val MINUTE_MS = 60_000L

/** The time as ages are told by it: it moves on once a minute, and only while [isVisible]. Then it is right at once. */
@Composable
internal fun rememberMinuteClock(isVisible: Boolean, clock: () -> Instant): State<Instant> {
    val isStarted by rememberIsStarted()
    val isActive = isVisible && isStarted
    return produceState(initialValue = clock(), isActive) {
        while (isActive) {
            value = clock()
            delay(MINUTE_MS)
        }
    }
}
