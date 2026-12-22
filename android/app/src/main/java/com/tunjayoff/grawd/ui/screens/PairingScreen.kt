package com.tunjayoff.grawd.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings

@Composable
fun PairingScreen(repo: GrawdRepository) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    var pairUri by remember { mutableStateOf("") }
    var hostInput by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }
    var tokenInput by remember { mutableStateOf("") }
    var linkError by remember { mutableStateOf<String?>(null) }
    var formError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        Text(s.connectToGrawd, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
        Text(
            text = s.pairingInstructions,
            fontSize = 14.sp,
            color = palette.textSecondary,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(s.pairingLink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = palette.textPrimary)
            OutlinedTextField(
                value = pairUri,
                onValueChange = { pairUri = it },
                placeholder = { Text("grawd://pair?...", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            )
            linkError?.let { Text(it, color = palette.rose, fontSize = 13.sp) }
            Button(
                onClick = {
                    linkError = if (repo.proposePairing(pairUri)) null else s.invalidPairingUri
                },
                enabled = pairUri.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
            ) {
                Text(s.connectWithLink, color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(s.manualConnection, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = palette.textPrimary)
            OutlinedTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = { Text(s.endpointsCommaSeparated) },
                placeholder = { Text("192.168.1.10:7337, 127.0.0.1:7337") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            )
            OutlinedTextField(
                value = pinInput,
                onValueChange = { pinInput = it },
                label = { Text(s.fingerprintLabel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            )
            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = { Text(s.bearerTokenLabel) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            )
            formError?.let { Text(it, color = palette.rose, fontSize = 13.sp) }
            Button(
                onClick = {
                    val accepted = repo.pairManually(s.workstation, tokenInput, pinInput, hostInput.split(","))
                    formError = if (accepted) null else s.enterEndpointAndToken
                },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
            ) {
                Text(s.saveAndConnect, color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
