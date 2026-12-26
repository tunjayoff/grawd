package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ModeInfo
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings

const val BYPASS_MODE = "bypass"

fun modeIcon(modeId: String): ImageVector = when (modeId) {
    BYPASS_MODE -> Icons.Rounded.WarningAmber
    "plan" -> Icons.Rounded.AutoAwesome
    "auto", "accept-edits" -> Icons.Rounded.CheckCircle
    else -> Icons.Rounded.Shield
}

@Composable
internal fun SheetHeader(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (onBack != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(palette.pill)
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = LocalStrings.current.back,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = palette.textPrimary,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        actions()
    }
}

/** Rows that belong together, on one rounded surface. */
@Composable
internal fun SheetGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(LocalGrawdPalette.current.surface),
        content = content,
    )
}

@Composable
internal fun SheetRowDivider() {
    HorizontalDivider(
        color = LocalGrawdPalette.current.border.copy(alpha = 0.45f),
        thickness = 0.6.dp,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

/** One choice of a list ([isChoice]), or a way to another page, which an arrow shows. */
@Composable
internal fun SheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String = "",
    subtitleOverflow: TextOverflow = TextOverflow.Ellipsis,
    trailing: String = "",
    isSelected: Boolean = false,
    isChoice: Boolean = false,
    isWarning: Boolean = false,
    onClick: (() -> Unit)?,
) {
    val palette = LocalGrawdPalette.current
    val emphasis = if (isWarning) palette.amber else palette.textPrimary
    val action = when {
        onClick == null -> Modifier
        isChoice -> Modifier.selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
        else -> Modifier.clickable(role = Role.Button, onClick = onClick)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) palette.pill else Color.Transparent)
            .then(action)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = when {
                isWarning -> palette.amber.copy(alpha = if (isSelected || !isChoice) 1f else 0.72f)
                isSelected -> palette.textPrimary
                else -> palette.textSecondary
            },
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 15.5.sp,
                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                color = if (isSelected || !isChoice) emphasis else palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = palette.textSecondary,
                    maxLines = if (subtitleOverflow == TextOverflow.Ellipsis) 2 else 1, // Android cuts others off only on one line
                    overflow = subtitleOverflow,
                )
            }
        }
        if (trailing.isNotBlank()) Text(trailing, fontSize = 14.sp, color = palette.textSecondary)
        when {
            isSelected -> Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null, // The row itself tells that it is selected
                tint = emphasis,
                modifier = Modifier.size(18.dp),
            )
            !isChoice && onClick != null -> Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun ModeList(modes: List<ModeInfo>, selectedModeId: String, alwaysProceed: Boolean, onSelectMode: (String) -> Unit) {
    val s = LocalStrings.current
    if (alwaysProceed) AlwaysProceedNotice()
    SheetGroup {
        modes.forEachIndexed { index, mode ->
            if (index > 0) SheetRowDivider()
            SheetRow(
                icon = modeIcon(mode.id),
                title = s.modeName(mode.id, mode.name),
                subtitle = s.modeDescription(mode.id, mode.description),
                isSelected = mode.id == selectedModeId,
                isChoice = true,
                isWarning = mode.id == BYPASS_MODE,
                onClick = { onSelectMode(mode.id) },
            )
        }
    }
}

/** The modes describe what they ask for, and with this setting of agy they ask for nothing. */
@Composable
private fun AlwaysProceedNotice() {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(palette.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(Icons.Rounded.Info, contentDescription = null, tint = palette.amber, modifier = Modifier.size(20.dp))
        Text(
            text = LocalStrings.current.alwaysProceedNotice,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = palette.textSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}

/** [alwaysProceed]: agy is set to ask for no approval in any mode. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModePickerSheet(
    modes: List<ModeInfo>,
    selectedModeId: String,
    alwaysProceed: Boolean = false,
    onSelectMode: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalGrawdPalette.current.canvas,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader(LocalStrings.current.executionMode)
            ModeList(modes, selectedModeId, alwaysProceed, onSelectMode)
        }
    }
}
