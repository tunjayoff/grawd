package com.tunjayoff.grawd.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ApiClient
import com.tunjayoff.grawd.data.ToolCallItem
import com.tunjayoff.grawd.data.ToolDiff
import com.tunjayoff.grawd.ui.theme.AppStrings
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

private sealed interface DrillView {
    data object Overview : DrillView
    data class ToolDetail(val tool: ToolCallItem) : DrillView
    data object ThinkingDetail : DrillView
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityInspectorSheet(
    toolCalls: List<ToolCallItem>,
    thoughts: List<String>,
    api: ApiClient? = null,
    cwd: String = "",
    onOpenFile: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var drill by remember(toolCalls, thoughts) {
        mutableStateOf<DrillView>(if (toolCalls.isEmpty() && thoughts.isNotEmpty()) DrillView.ThinkingDetail else DrillView.Overview)
    }

    val headerTitle = remember(toolCalls, thoughts, s) { buildActivityHeader(toolCalls, thoughts.size, s) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
        // The sheet would take Back for itself and close from the details as well
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        BackHandler {
            if (drill != DrillView.Overview && toolCalls.isNotEmpty()) drill = DrillView.Overview
            else scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
        }
        when (val view = drill) {
            DrillView.Overview -> {
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 26.dp)) {
                    // Centered summary title with left Close button
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.align(Alignment.CenterStart),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = s.close, tint = palette.textPrimary)
                        }
                        Text(
                            text = headerTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 52.dp),
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    val totalTimelineRows = toolCalls.size + if (thoughts.isNotEmpty()) 1 else 0
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 540.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        // The same call can be listed twice, and ids may be missing altogether
                        itemsIndexed(toolCalls, key = { idx, tc -> "${tc.id}#$idx" }) { idx, tc ->
                            val isFileEdit = (tc.name == "edit_file" || tc.name == "write_file") &&
                                (tc.diff != null || tc.args["Replacement"] != null || tc.args["Content"] != null)
                            val showTopRail = idx > 0
                            val showBottomRail = idx < totalTimelineRows - 1
                            if (isFileEdit) {
                                InlineDiffPreviewCard(
                                    toolCall = tc,
                                    onClick = { drill = DrillView.ToolDetail(tc) },
                                )
                            } else {
                                CleanActivityRow(
                                    toolCall = tc,
                                    api = api,
                                    cwd = cwd,
                                    showTopRail = showTopRail,
                                    showBottomRail = showBottomRail,
                                    onOpenImage = onOpenFile,
                                    onClick = { drill = DrillView.ToolDetail(tc) },
                                )
                            }
                        }

                        if (thoughts.isNotEmpty()) {
                            item(key = "thinking-row") {
                                val railColor = palette.border.copy(alpha = 0.6f)
                                val showTopRail = toolCalls.isNotEmpty()
                                val thoughtPreview = remember(thoughts) {
                                    thoughts.firstOrNull()?.replace('\n', ' ')?.trim().orEmpty()
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { drill = DrillView.ThinkingDetail }
                                        .drawBehind {
                                            val x = 12.dp.toPx()
                                            val cy = size.height / 2f
                                            val gap = 10.dp.toPx()
                                            if (showTopRail && cy - gap > 0f) {
                                                drawLine(railColor, Offset(x, 0f), Offset(x, cy - gap), strokeWidth = 1.dp.toPx())
                                            }
                                        }
                                        .padding(vertical = 14.dp, horizontal = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Box(modifier = Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(palette.textMuted),
                                        )
                                    }
                                    Text(
                                        text = thoughtPreview.ifBlank { s.thoughtProcessCount(thoughts.size) },
                                        fontSize = 15.sp,
                                        color = palette.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }

            is DrillView.ToolDetail -> {
                ToolDetailDrillView(
                    toolCall = view.tool,
                    onBack = { drill = DrillView.Overview },
                    onOpenFile = onOpenFile,
                )
            }

            DrillView.ThinkingDetail -> {
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 26.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            if (toolCalls.isNotEmpty()) drill = DrillView.Overview else onDismiss()
                        }) {
                            Icon(
                                imageVector = if (toolCalls.isNotEmpty()) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.Close,
                                contentDescription = s.back,
                                tint = palette.textPrimary,
                            )
                        }
                        Text(s.thoughtProcess, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    }
                    HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(thoughts) { idx, t ->
                            Text(text = t, fontSize = 15.sp, lineHeight = 23.sp, color = palette.textSecondary)
                            if (idx < thoughts.lastIndex) {
                                HorizontalDivider(color = palette.border.copy(alpha = 0.5f), modifier = Modifier.padding(top = 16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CleanActivityRow(
    toolCall: ToolCallItem,
    api: ApiClient?,
    cwd: String,
    showTopRail: Boolean,
    showBottomRail: Boolean,
    onOpenImage: (String) -> Unit,
    onClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val isRunning = toolCall.status == "in_progress" || toolCall.status == "pending"
    val isFailed = toolCall.status == "failed" || (toolCall.exitCode != null && toolCall.exitCode != 0)
    val thumbPath = remember(toolCall) { extractToolImagePaths(toolCall).firstOrNull() }
    val railColor = palette.border.copy(alpha = 0.6f)
    val icon = when (toolCall.kind) {
        "execute" -> Icons.Rounded.Terminal
        "read" -> Icons.AutoMirrored.Rounded.MenuBook
        "edit" -> Icons.Rounded.Edit
        "search" -> Icons.Rounded.Search
        "agent" -> Icons.Rounded.AutoAwesome
        else -> Icons.Rounded.Build
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .drawBehind {
                val x = 12.dp.toPx()
                val cy = size.height / 2f
                val gap = 14.dp.toPx()
                if (showTopRail && cy - gap > 0f) {
                    drawLine(railColor, Offset(x, 0f), Offset(x, cy - gap), strokeWidth = 1.dp.toPx())
                }
                if (showBottomRail && cy + gap < size.height) {
                    drawLine(railColor, Offset(x, cy + gap), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                }
            }
            .padding(vertical = 13.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (isRunning) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.amber)
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isFailed) palette.rose else palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = toolCall.title.ifBlank { toolCall.name },
            fontSize = 15.5.sp,
            color = if (isFailed) palette.rose else palette.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (thumbPath != null) {
            RemoteImageThumbnail(
                path = thumbPath,
                api = api,
                cwd = cwd,
                width = 60.dp,
                height = 40.dp,
                cornerRadius = 7.dp,
                onClick = { onOpenImage(thumbPath) },
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun InlineDiffPreviewCard(
    toolCall: ToolCallItem,
    onClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val previewLines = remember(toolCall) {
        fun cleanRaw(raw: String): List<String> {
            val trimmed = raw.trim().removePrefix("\"").removeSuffix("\"")
            return trimmed
                .replace("\\n", "\n")
                .split("\n")
                .filterNot { it.trim().startsWith("<truncated ") && it.trim().endsWith(">") }
        }
        val oldRaw = toolCall.diff?.oldText?.takeIf { it.isNotBlank() }
            ?: (toolCall.args["Target"] as? JsonPrimitive)?.content
            ?: ""
        val newRaw = toolCall.diff?.newText?.takeIf { it.isNotBlank() }
            ?: (toolCall.args["Replacement"] as? JsonPrimitive)?.content
            ?: (toolCall.args["Content"] as? JsonPrimitive)?.content
            ?: ""
        val removed = if (oldRaw.isNotBlank()) cleanRaw(oldRaw).take(3).map { false to it } else emptyList()
        val added = if (newRaw.isNotBlank()) cleanRaw(newRaw).take(if (removed.isEmpty()) 8 else 5).map { true to it } else emptyList()
        removed + added
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.codeBg)
            .border(1.dp, palette.border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = toolCall.title.ifBlank { toolCall.name },
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
        }

        if (previewLines.any { it.second.isNotBlank() }) {
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                var delNum = 0
                var addNum = 0
                previewLines.forEach { (isAdd, line) ->
                    val prefix = if (isAdd) "+${++addNum}" else "-${++delNum}"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isAdd) palette.diffAddBg else palette.diffDelBg)
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = prefix,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            color = palette.textMuted,
                            modifier = Modifier.width(26.dp),
                        )
                        Text(
                            text = line.ifEmpty { " " },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = if (isAdd) palette.emerald else palette.rose,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolDetailDrillView(
    toolCall: ToolCallItem,
    onBack: () -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1400)
            copied = false
        }
    }

    val cmdText = (toolCall.args["CommandLine"] as? JsonPrimitive)?.content
    val filePath = (toolCall.args["Path"] as? JsonPrimitive)?.content
    val diff = remember(toolCall.diff) { toolCall.diff?.let(::diffLines) }
    val diffPanel = diff?.let { rememberCodePanel(it) }
    val output = remember(toolCall.output) { toolCall.output.ifBlank { null }?.let(::CodeLines) }

    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 26.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = s.back, tint = palette.textPrimary)
            }
            Text(
                text = toolCall.title.ifBlank { toolCall.name },
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!filePath.isNullOrBlank()) {
                TextButton(onClick = { onOpenFile(filePath) }) {
                    Text(s.openFile, color = palette.accent, fontSize = 13.5.sp)
                }
            }
        }
        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        ) {
            if (!cmdText.isNullOrBlank()) item(key = "command") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.codeBg)
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "$ $cmdText",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = palette.inlineCodeFg,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(cmdText))
                                copied = true
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = s.copy,
                                tint = if (copied) palette.emerald else palette.textMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            if (diffPanel != null) {
                if (!cmdText.isNullOrBlank()) item(key = "above-diff") { Spacer(Modifier.height(12.dp)) }
                codeLines(diffPanel, key = "diff", isDiff = true) { index ->
                    panelSlice(index == 0, index == diffPanel.code.lines.lastIndex, palette.codeBg, palette.border)
                }
            }

            if (output != null) {
                if (!cmdText.isNullOrBlank() || diffPanel != null) item(key = "above-output") { Spacer(Modifier.height(12.dp)) }
                wrappedLines(output, key = "output") { index ->
                    panelSlice(index == 0, index == output.lines.lastIndex, palette.codeBg, palette.border)
                }
            }
        }
    }
}

private fun diffLines(diff: ToolDiff): CodeLines? {
    val removed = diff.oldText.lineSequence().filter { it.isNotEmpty() }.map { "- $it" }
    val added = diff.newText.lineSequence().filter { it.isNotEmpty() }.map { "+ $it" }
    return (removed + added).joinToString("\n").ifEmpty { null }?.let(::CodeLines)
}

private fun buildActivityHeader(tools: List<ToolCallItem>, thoughtCount: Int, s: AppStrings): String {
    if (tools.isEmpty()) {
        return if (thoughtCount == 1) s.thoughtProcess else s.thoughtSteps(thoughtCount)
    }
    val runs = tools.count { it.kind == "execute" }
    val edits = tools.count { it.kind == "edit" }
    val reads = tools.count { it.kind == "read" }
    val failed = tools.count { it.status == "failed" || (it.exitCode != null && it.exitCode != 0) }
    val other = tools.size - runs - edits - reads
    return s.summarizeActivity(runs, reads, edits, other, failed)
}
