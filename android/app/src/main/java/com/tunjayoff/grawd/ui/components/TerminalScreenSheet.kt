package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.TerminalKeyReceipt
import com.tunjayoff.grawd.data.TerminalPanel
import com.tunjayoff.grawd.data.TerminalScreen
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** One calm line above the message box about the terminal. */
@Composable
private fun TerminalBanner(text: String, maxLines: Int, actions: @Composable RowScope.() -> Unit) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .padding(horizontal = 14.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surfaceSubtle)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = palette.textSecondary,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
        )
        actions()
    }
}

/** The terminal of this session goes on with another one, which is left to the user to open. */
@Composable
internal fun TerminalMovedBanner(onOpen: () -> Unit) {
    val s = LocalStrings.current
    TerminalBanner(s.terminalMoved, maxLines = 2) {
        TextButton(onClick = onOpen) {
            Text(s.openMoved, fontSize = 13.sp, color = LocalGrawdPalette.current.textPrimary)
        }
    }
}

/** Something in the terminal has the keyboard, and would get what is sent. */
@Composable
internal fun TerminalPanelBanner(panel: TerminalPanel, isClosing: Boolean, onClose: () -> Unit, onShow: () -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    // A title can be cut off, but not what there is to do
    TerminalBanner(if (panel.isKnown) s.terminalPanelOpen(panel.title) else s.terminalProgramOpen, maxLines = if (panel.isKnown) 1 else 2) {
        if (panel.canClose) {
            TextButton(onClick = onClose, enabled = !isClosing) {
                Text(s.close, fontSize = 13.sp, color = if (isClosing) palette.textMuted else palette.textPrimary)
            }
        }
        TextButton(onClick = onShow) {
            Text(s.showTerminal, fontSize = 13.sp, color = palette.textPrimary)
        }
    }
}

/**
 * The screen of the terminal, only to look at. It is loaded when it is opened and when the user asks for it, and kept
 * nowhere. [close] is offered while the workstation takes that key for what is on it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TerminalScreenSheet(
    load: suspend () -> TerminalScreen,
    close: suspend (TerminalScreen) -> TerminalKeyReceipt,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf<TerminalScreen?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var isBusy by remember { mutableStateOf(true) }

    /** Keeps what went wrong before, if the screen is only loaded again because of that. */
    suspend fun look(reason: String? = null) {
        isBusy = true
        try {
            screen = load()
            error = reason
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            screen = null // Nobody knows what is there now
            error = s.errorText(e)
        } finally {
            isBusy = false
        }
    }

    LaunchedEffect(attempt) { look() }

    fun pressEscape(shown: TerminalScreen) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                if (close(shown).isPanelGone) onDismiss() else look()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                look(reason = s.errorText(e))
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.canvas,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val shown = screen
            SheetHeader(shown?.title?.ifBlank { null } ?: s.terminalScreen) {
                IconButton(onClick = { attempt++ }, enabled = !isBusy) {
                    Icon(Icons.Rounded.Refresh, contentDescription = s.refresh, tint = palette.textSecondary, modifier = Modifier.size(19.dp))
                }
            }
            error?.let { Text(it, fontSize = 13.5.sp, lineHeight = 19.sp, color = palette.rose) }
            if (shown != null) {
                ScreenLines(shown.lines)
            } else if (isBusy) {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = palette.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp).semantics { contentDescription = s.loading },
                    )
                }
            }
            if (shown?.canClose == true) {
                TextButton(onClick = { pressEscape(shown) }, enabled = !isBusy, modifier = Modifier.align(Alignment.End)) {
                    Text(s.closePanel, color = if (isBusy) palette.textMuted else palette.accent, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/** As wide as the terminal is: what is drawn with characters would fall apart if its lines were wrapped. */
@Composable
private fun ScreenLines(lines: List<String>) {
    val palette = LocalGrawdPalette.current
    val text = remember(lines) { lines.dropLastWhile { it.isBlank() }.dropWhile { it.isBlank() }.joinToString("\n") }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.codeBg)
            .verticalScroll(rememberScrollState())
            .horizontalScroll(rememberScrollState())
            .padding(12.dp),
    ) {
        Text(
            text = text.ifEmpty { LocalStrings.current.terminalIsEmpty },
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = palette.textPrimary,
            softWrap = false,
        )
    }
}
