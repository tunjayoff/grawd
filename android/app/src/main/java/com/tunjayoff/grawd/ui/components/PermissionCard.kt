package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.PermissionOption
import com.tunjayoff.grawd.data.PermissionRequest
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Everything the tool was asked to do: leaving a parameter out would mean approving it unseen. */
internal fun permissionDetails(rawInput: Map<String, JsonElement>): String {
    val command = rawInput["CommandLine"] as? JsonPrimitive
    val others = rawInput.filterValues { it !== command }.map { (key, value) ->
        "$key: ${(value as? JsonPrimitive)?.content ?: value}"
    }
    return (listOfNotNull(command?.content) + others).joinToString("\n")
}

private data class OptionButton(val option: PermissionOption, val isReject: Boolean, val isPermanent: Boolean)

private fun classify(option: PermissionOption) = OptionButton(
    option = option,
    isReject = option.kind.contains("reject", ignoreCase = true) ||
        option.name.contains("deny", ignoreCase = true) ||
        option.name.contains("reject", ignoreCase = true),
    isPermanent = option.kind.contains("always", ignoreCase = true),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PermissionCard(
    permission: PermissionRequest,
    onSelect: (optionId: String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    waitingCount: Int = 1,
    isResponding: Boolean = false,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val detailText = remember(permission) { permissionDetails(permission.rawInput) }
    val options = remember(permission) { permission.options.map(::classify) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface)
            .border(1.5.dp, palette.amber, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = palette.amber,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (waitingCount > 1) s.approvalsWaiting(waitingCount) else s.approvalRequired,
                color = palette.amber,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
        }
        Spacer(Modifier.height(6.dp))
        // Gives way in a low window: the agent stays blocked for as long as the buttons cannot be reached
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .heightIn(max = 260.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = permission.title,
                color = palette.textPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 14.5.sp,
            )
            if (detailText.isNotBlank()) {
                Text(
                    text = detailText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.codeBg)
                        .padding(10.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (permission.options.isEmpty()) {
                Button(
                    enabled = !isResponding,
                    onClick = { onSelect("allow") },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                ) {
                    Text(s.allow, color = Color.White)
                }
                OutlinedButton(enabled = !isResponding, onClick = onCancel) {
                    Text(s.deny, color = palette.rose)
                }
            } else {
                options.forEach { (opt, isReject, isPermanent) ->
                    if (isReject) {
                        OutlinedButton(enabled = !isResponding, onClick = { onSelect(opt.optionId) }) {
                            Text(opt.name, color = palette.rose, fontSize = 13.sp)
                        }
                    } else {
                        Button(
                            enabled = !isResponding,
                            onClick = { onSelect(opt.optionId) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isPermanent) {
                                    palette.emerald
                                } else {
                                    palette.accent
                                },
                            ),
                        ) {
                            Text(opt.name, color = Color.White, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}
