package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.RewindPreview
import com.tunjayoff.grawd.data.RewindScope
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.relativeTo
import com.tunjayoff.grawd.util.shortenHome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MAX_FILES = 6

/**
 * Asks what a rewind to the message [text] is to take back. It names what is lost first, and leaves files alone unless that
 * is chosen. [rewind] closes the sheet itself when it has worked; until it has an answer, the sheet cannot be closed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RewindSheet(
    text: String,
    cwd: String,
    load: suspend () -> RewindPreview,
    rewind: suspend (RewindScope) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val coroutineScope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<RewindPreview?>(null) }
    var choice by remember { mutableStateOf(RewindScope.CHAT) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var isRewinding by remember { mutableStateOf(false) }
    val isLocked by rememberUpdatedState(isRewinding)

    LaunchedEffect(attempt) {
        error = null
        try {
            preview = load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = s.errorText(e)
        }
    }

    fun confirm() {
        if (isRewinding) return
        isRewinding = true
        error = null
        coroutineScope.launch {
            try {
                rewind(choice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = s.errorText(e)
            } finally {
                isRewinding = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isRewinding) onDismiss() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !isLocked },
        ),
        containerColor = palette.canvas,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHeader(s.rewindTitle)
            Text(
                text = text.trim(),
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                color = palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.userBubble)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
            val known = preview
            if (known != null) {
                // Before the first message, agy begins another session and leaves this one as it is: nothing is removed
                Text(
                    text = if (known.startsNewSession) s.rewindStartsNewSession else s.rewindRemoves(known.removedMessages),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = palette.textPrimary,
                )
                Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ScopeChoice(
                        title = s.rewindChatOnly,
                        isSelected = choice == RewindScope.CHAT,
                        isEnabled = !isRewinding,
                        color = palette.accent,
                        onSelect = { choice = RewindScope.CHAT },
                    ) { Note(s.rewindChatOnlyHint) }
                    ScopeChoice(
                        title = s.rewindChatAndFiles,
                        isSelected = choice == RewindScope.CHAT_AND_FILES,
                        isEnabled = !isRewinding && known.canRestoreFiles,
                        color = palette.rose,
                        onSelect = { choice = RewindScope.CHAT_AND_FILES },
                    ) {
                        if (known.canRestoreFiles) FileList(known.files, cwd) else Note(s.rewindFilesInherited)
                    }
                }
            } else if (error == null) {
                Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = palette.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp).semantics { contentDescription = s.loading },
                    )
                }
            }
            error?.let { Text(it, fontSize = 13.5.sp, lineHeight = 19.sp, color = palette.rose) }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss, enabled = !isRewinding) { Text(s.cancel, color = palette.textSecondary) }
                if (known != null) {
                    val color = if (choice == RewindScope.CHAT_AND_FILES) palette.rose else palette.accent
                    Button(
                        onClick = ::confirm,
                        enabled = !isRewinding,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = color,
                            contentColor = palette.canvas,
                            disabledContainerColor = color.copy(alpha = 0.5f),
                            disabledContentColor = palette.canvas,
                        ),
                    ) { Text(if (isRewinding) s.rewinding else s.rewindConfirm, fontWeight = FontWeight.Medium) }
                } else if (error != null) {
                    TextButton(onClick = { attempt++ }) { Text(s.tapToRetry, color = palette.textPrimary) }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = LocalGrawdPalette.current.textSecondary)
}

@Composable
private fun ScopeChoice(
    title: String,
    isSelected: Boolean,
    isEnabled: Boolean,
    color: Color,
    onSelect: () -> Unit,
    details: @Composable () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (isSelected) color.copy(alpha = 0.12f) else palette.surface)
            .selectable(selected = isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = isSelected,
            onClick = null,
            enabled = isEnabled,
            colors = RadioButtonDefaults.colors(selectedColor = color, unselectedColor = palette.textMuted),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                color = when {
                    !isEnabled && !isSelected -> palette.textMuted
                    isSelected -> color
                    else -> palette.textPrimary
                },
            )
            details()
        }
    }
}

/** The names within the working folder of the session, and what they do not tell. */
@Composable
private fun FileList(files: List<String>, cwd: String) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    if (files.isEmpty()) return Note(s.rewindNoFiles)
    for (file in files.take(MAX_FILES)) {
        Text(
            text = file.relativeTo(cwd).shortenHome(),
            fontSize = 12.5.sp,
            fontFamily = FontFamily.Monospace,
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
    }
    if (files.size > MAX_FILES) Note(s.moreFiles(files.size - MAX_FILES))
    Note(s.rewindFilesCaveat)
    Note(s.rewindLosesOwnEdits)
}
