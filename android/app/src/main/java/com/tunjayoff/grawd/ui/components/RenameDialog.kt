package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.delete
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.RenameResponse
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.showNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** As many as the workstation keeps. */
internal const val MAX_TITLE_CHARS = 120

private const val FOCUS_DELAY_MS = 120L

/** Cuts off what is too long, also of a text that is pasted, but never in the middle of a sign. */
private val LimitLength = InputTransformation {
    val text = asCharSequence()
    if (Character.codePointCount(text, 0, length) > MAX_TITLE_CHARS) delete(Character.offsetByCodePoints(text, 0, MAX_TITLE_CHARS), length)
}

/** Asks for a new name and stays open until the workstation has accepted it, or says why not. [error] is why it was refused before. */
@Composable
internal fun RenameDialog(
    title: String,
    error: String? = null,
    rename: suspend (title: String) -> RenameResponse,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val name = rememberTextFieldState(title, TextRange(0, title.length))
    var isSaving by remember { mutableStateOf(false) }
    var refusal by rememberSaveable { mutableStateOf(error) }
    LaunchedEffect(Unit) {
        delay(FOCUS_DELAY_MS)
        runCatching { focusRequester.requestFocus() }
    }

    fun save() {
        if (isSaving || name.text.isBlank()) return
        isSaving = true
        refusal = null
        scope.launch {
            try {
                if (rename(name.text.trim().toString()).isOnlyInGrawd) context.showNote(s.renamedOnlyInGrawd)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refusal = s.errorText(e)
            } finally {
                isSaving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        title = { Text(s.renameSession, color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicTextField(
                    state = name,
                    inputTransformation = LimitLength,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = TextStyle(color = palette.textPrimary, fontSize = 16.sp),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    onKeyboardAction = { save() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.pill)
                        .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .focusRequester(focusRequester)
                        .semantics { contentDescription = s.sessionName },
                )
                refusal?.let { Text(it, color = palette.rose, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            val canSave = !isSaving && name.text.isNotBlank()
            TextButton(onClick = ::save, enabled = canSave) {
                Text(s.rename, color = if (canSave) palette.accent else palette.textMuted, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(s.cancel, color = palette.textSecondary) }
        },
    )
}
