package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.StopTarget
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What the user wants to stop. [subject] is empty for everything at once. */
internal data class StopRequest(val target: StopTarget, val subject: String = "")

/** Asks once, and stays open until the workstation has confirmed that it has stopped, or says why not. */
@Composable
internal fun StopDialog(request: StopRequest, stop: suspend (StopTarget) -> Unit, onDismiss: () -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val isEverything = request.target == StopTarget.Everything
    var isStopping by remember { mutableStateOf(false) }
    var refusal by remember { mutableStateOf<String?>(null) }

    fun confirm() {
        if (isStopping) return
        isStopping = true
        refusal = null
        scope.launch {
            try {
                stop(request.target)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refusal = s.errorText(e)
            } finally {
                isStopping = false
            }
        }
    }

    val body = s.stopAllBody.takeIf { isEverything }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = { Text(if (isEverything) s.stopAllTitle else s.stopTitle(request.subject), color = palette.textPrimary, fontSize = 18.sp) },
        text = if (body == null && refusal == null) {
            null
        } else {
            {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    body?.let { Text(it, color = palette.textSecondary) }
                    refusal?.let { Text(it, color = palette.rose, fontSize = 13.5.sp) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = ::confirm, enabled = !isStopping) {
                Text(s.stop, color = if (isStopping) palette.textMuted else palette.rose, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(s.cancel, color = palette.textSecondary) }
        },
    )
}
