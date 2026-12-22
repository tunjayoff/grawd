package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.PairingConfig
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings

/** Asks before a pairing link takes effect: whoever it points to will receive every prompt and image. */
@Composable
fun PairingConfirmDialog(
    proposal: PairingConfig,
    current: PairingConfig,
    onConfirm: () -> Unit,
    onReject: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    AlertDialog(
        onDismissRequest = onReject,
        containerColor = palette.surface,
        title = { Text(s.confirmPairingTitle(proposal.machineName), color = palette.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (current.isPaired && current.pin != proposal.pin) {
                    Text(
                        text = s.replacesPairing(current.machineName),
                        color = palette.rose,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                }
                Text(s.confirmPairingBody, color = palette.textSecondary, fontSize = 14.sp)
                PairingDetail(s.fingerprintLabel, proposal.pin)
                PairingDetail(s.endpointsLabel, proposal.endpoints.joinToString("\n") { it.removePrefix("https://") })
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(s.pairBtn, color = palette.accent, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onReject) { Text(s.cancel, color = palette.textSecondary) }
        },
    )
}

@Composable
fun PairingDetail(label: String, value: String) {
    val palette = LocalGrawdPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = palette.textMuted, fontSize = 12.5.sp)
        Text(value, color = palette.textPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.5.sp)
    }
}
