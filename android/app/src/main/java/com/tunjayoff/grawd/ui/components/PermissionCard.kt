package com.tunjayoff.grawd.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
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

/**
 * An approval, in the place of the input box and in the form of [QuestionDockPanel]: the agent waits for nothing else.
 * It can be folded away to read the chat above it.
 */
@Composable
fun PermissionDockPanel(
    permission: PermissionRequest,
    onSelect: (optionId: String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    waitingCount: Int = 1,
    isResponding: Boolean = false,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val title = if (waitingCount > 1) s.approvalsWaiting(waitingCount) else s.approvalRequired
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val dock = modifier
        .fillMaxWidth()
        .clip(shape)
        .background(palette.surface)
        .border(1.dp, palette.border.copy(alpha = 0.65f), shape)
    var isCollapsed by remember(permission.requestId) { mutableStateOf(false) }
    var showsLasting by remember(permission.requestId) { mutableStateOf(false) }

    if (isCollapsed) {
        Row(
            modifier = dock
                .clickable(role = Role.Button) { isCollapsed = false }
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AttentionDot()
            Text(title, fontSize = 14.5.sp, color = palette.textPrimary, modifier = Modifier.weight(1f))
            Text(
                text = s.review,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = palette.canvas,
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.textPrimary)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            )
        }
        return
    }

    val details = remember(permission) { permissionDetails(permission.rawInput) }
    val options = remember(permission) { permission.options.map(::classify) }
    val (lasting, once) = options.partition { it.isPermanent }
    val scroll = rememberScrollState()
    // What has just been unfolded is at the end, and grows into view
    LaunchedEffect(showsLasting, scroll.maxValue) { if (showsLasting) scroll.animateScrollTo(scroll.maxValue) }

    Column(
        modifier = dock
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 34.dp, height = 3.5.dp)
                .clip(CircleShape)
                .background(palette.border),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AttentionDot()
            Text(
                text = title,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textMuted,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { isCollapsed = true }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.ExpandMore, contentDescription = s.collapseApproval, tint = palette.textMuted, modifier = Modifier.size(20.dp))
            }
        }
        // Gives way in a low window: the agent stays blocked for as long as the buttons cannot be reached
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .heightIn(max = 360.dp)
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = s.approvalTitle(permission.title),
                color = palette.textPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 16.5.sp,
                lineHeight = 23.sp,
            )
            if (details.isNotBlank()) {
                Text(
                    text = details,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = palette.textPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surfaceSubtle)
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                )
            }
            if (!permission.isVerified) Text(s.allowOnPcOnly, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 18.sp)
            if (lasting.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(palette.surfaceSubtle).animateContentSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { showsLasting = !showsLasting }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(s.rememberAnswer, fontSize = 14.sp, color = palette.textSecondary, modifier = Modifier.weight(1f))
                        Icon(
                            imageVector = if (showsLasting) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (showsLasting) lasting.forEach { (option, isReject) ->
                        SheetRowDivider()
                        Text(
                            text = s.lastingAnswer(option.name),
                            color = if (isReject) palette.textSecondary else palette.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isResponding, role = Role.Button) { onSelect(option.optionId) }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                        )
                    }
                }
            }
        }
        // The answer that lets the agent go on is the one next to the thumb
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (options.isEmpty()) {
                AnswerButton(s.deny, isPrimary = false, enabled = !isResponding, onClick = onCancel, modifier = Modifier.weight(1f))
                AnswerButton(s.allow, isPrimary = true, enabled = !isResponding, onClick = { onSelect("allow") }, modifier = Modifier.weight(1f))
            }
            once.sortedBy { !it.isReject }.forEach { (option, isReject) ->
                val isOnlyOne = once.count { it.isReject == isReject } == 1
                AnswerButton(
                    text = if (!isOnlyOne) option.name else if (isReject) s.deny else s.allow,
                    isPrimary = !isReject,
                    enabled = !isResponding,
                    onClick = { onSelect(option.optionId) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun AttentionDot() {
    Box(Modifier.size(7.dp).clip(CircleShape).background(LocalGrawdPalette.current.amber))
}

@Composable
private fun AnswerButton(text: String, isPrimary: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalGrawdPalette.current
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(if (isPrimary && enabled) palette.textPrimary else palette.surfaceSubtle)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = if (!enabled) palette.textMuted else if (isPrimary) palette.canvas else palette.textPrimary,
        )
    }
}
