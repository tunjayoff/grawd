package com.tunjayoff.grawd.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.tunjayoff.grawd.R
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.CustomizationsSummary
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.PairingConfig
import com.tunjayoff.grawd.data.ReleaseChecker
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.service.GrawdBackgroundService
import com.tunjayoff.grawd.ui.components.CircleIconPill
import com.tunjayoff.grawd.ui.components.PairingDetail
import com.tunjayoff.grawd.ui.components.UsageBottomSheet
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import java.io.IOException
import kotlinx.coroutines.launch

private enum class RowPosition { SINGLE, TOP, MIDDLE, BOTTOM }

/** Of a check for updates that was asked for on this screen. */
private enum class UpdateCheck { NONE, RUNNING, ANSWERED, FAILED }

private fun groupedShape(pos: RowPosition): RoundedCornerShape = when (pos) {
    RowPosition.SINGLE -> RoundedCornerShape(20.dp)
    RowPosition.TOP -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
    RowPosition.MIDDLE -> RoundedCornerShape(4.dp)
    RowPosition.BOTTOM -> RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
}

@Composable
fun SettingsScreen(
    repo: GrawdRepository,
    releases: ReleaseChecker,
    onBack: () -> Unit,
    onOpenReleaseNotes: () -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val connection by repo.connectionState.collectAsState()
    val pairing by repo.settings.pairing.collectAsState()
    val usage by repo.usage.collectAsState()
    val isRefreshingUsage by repo.isRefreshingUsage.collectAsState()
    val customizations by repo.customizations.collectAsState()
    val themeMode by repo.settings.themeMode.collectAsState()
    val language by repo.settings.language.collectAsState()
    val keepAlive by repo.settings.keepAlive.collectAsState()
    val backgroundLink by repo.settings.backgroundLink.collectAsState()
    val showGrawd by repo.settings.showGrawd.collectAsState()
    val update by releases.state.collectAsState()
    val scope = rememberCoroutineScope()
    var updateCheck by remember { mutableStateOf(UpdateCheck.NONE) }

    fun checkForUpdate() {
        if (updateCheck == UpdateCheck.RUNNING) return
        updateCheck = UpdateCheck.RUNNING
        scope.launch { updateCheck = if (releases.check(force = true)) UpdateCheck.ANSWERED else UpdateCheck.FAILED }
    }

    var showUsageSheet by remember { mutableStateOf(false) }
    var showWorkstationSheet by remember { mutableStateOf(false) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showLanguageSheet by remember { mutableStateOf(false) }
    var showCapabilitiesSheet by remember { mutableStateOf(false) }
    var showNotificationsSheet by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }

    val weeklyUsedPct = remember(usage) {
        val item = usage.items.firstOrNull {
            it.group.contains("Gemini", ignoreCase = true) && it.window.contains("Weekly", ignoreCase = true)
        } ?: usage.items.firstOrNull()
        if (item != null) (100 - item.remainingPercent).coerceIn(0, 100) else 0
    }

    val (machineTitle, connSubtitle, transportShort) = when (val c = connection) {
        is ConnectionState.Connected -> Triple(c.machineName, s.connectedVia(c.transport), c.transport)
        ConnectionState.Connecting -> Triple(pairing.machineName.ifBlank { s.workstation }, "${s.connecting}...", s.connecting)
        is ConnectionState.Disconnected -> Triple(pairing.machineName.ifBlank { s.workstation }, s.disconnectReason(c.cause), s.offline)
        ConnectionState.Unpaired -> Triple(s.notPaired, s.pairYourPc, s.notPaired)
    }

    val capCount = customizations.skills.size + customizations.mcpServers.size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.chrome)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CircleIconPill(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = s.back,
                onClick = onBack,
            )
            CircleIconPill(
                icon = Icons.Rounded.Refresh,
                contentDescription = s.refresh,
                onClick = {
                    repo.refreshStatus(forceUsage = true)
                    if (connection is ConnectionState.Disconnected) repo.connect()
                    checkForUpdate()
                },
            )
        }

        // Bold editorial Settings headline
        Text(
            text = s.settings,
            style = MaterialTheme.typography.headlineMedium,
            color = palette.textPrimary,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 18.dp),
        )

        // Hero identity pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(palette.canvas)
                .clickable { showWorkstationSheet = true }
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(palette.pill),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = machineTitle.take(2).uppercase(),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = machineTitle,
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                )
                Text(
                    text = connSubtitle,
                    fontSize = 14.sp,
                    color = palette.textSecondary,
                )
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(22.dp),
            )
        }

        Spacer(Modifier.height(18.dp))

        val newRelease = update.newRelease
        if (newRelease != null && !update.isSkipped) {
            ExpressiveSettingsRow(
                icon = Icons.Rounded.SystemUpdate,
                title = s.updateAvailable,
                position = RowPosition.SINGLE,
                trailingContent = { AccentPill(newRelease.tagName) },
                onClick = onOpenReleaseNotes,
            )
            Spacer(Modifier.height(18.dp))
        }

        // Group 1: Workstation, Usage, Capabilities (Expressive 2dp gap grouped pills)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ExpressiveSettingsRow(
                icon = Icons.Rounded.Computer,
                title = s.workstation,
                position = RowPosition.TOP,
                trailingText = transportShort,
                onClick = { showWorkstationSheet = true },
            )
            ExpressiveSettingsRow(
                icon = Icons.Rounded.Speed,
                title = s.usage,
                position = RowPosition.MIDDLE,
                trailingContent = { MiniUsageRing(percent = weeklyUsedPct) },
                onClick = {
                    repo.refreshStatus(forceUsage = true)
                    showUsageSheet = true
                },
            )
            ExpressiveSettingsRow(
                icon = Icons.Rounded.Extension,
                title = s.capabilities,
                position = RowPosition.BOTTOM,
                trailingText = if (capCount > 0) "$capCount" else null,
                onClick = { showCapabilitiesSheet = true },
            )
        }

        Spacer(Modifier.height(18.dp))

        // Group 2: Appearance, Language, Grawd mascot, Notifications
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ExpressiveSettingsRow(
                icon = Icons.Rounded.Palette,
                title = s.appearance,
                position = RowPosition.TOP,
                trailingText = s.themeModeLabel(themeMode),
                onClick = { showAppearanceSheet = true },
            )
            ExpressiveSettingsRow(
                icon = Icons.Rounded.Language,
                title = s.language,
                position = RowPosition.MIDDLE,
                trailingText = s.languageLabel(language),
                onClick = { showLanguageSheet = true },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(groupedShape(RowPosition.MIDDLE))
                    .background(palette.canvas)
                    .clickable { repo.settings.setShowGrawd(!showGrawd) }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Image(
                    painter = painterResource(id = R.drawable.mascot_grawd),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = s.grawdMascot,
                    fontSize = 16.sp,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = showGrawd,
                    onCheckedChange = { repo.settings.setShowGrawd(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = palette.accent,
                        checkedThumbColor = Color.White,
                    ),
                )
            }
            ExpressiveSettingsRow(
                icon = Icons.Rounded.NotificationsNone,
                title = s.notifications,
                position = RowPosition.BOTTOM,
                trailingText = if (keepAlive) s.on else s.off,
                onClick = { showNotificationsSheet = true },
            )
        }

        Spacer(Modifier.height(18.dp))

        // Group 3: Version, unless a new one is announced at the top
        if (!update.showBadge) {
            val version = "v${update.currentVersion}"
            ExpressiveSettingsRow(
                icon = if (newRelease != null) Icons.Rounded.SystemUpdate else Icons.Rounded.Info,
                title = if (newRelease != null) s.update else s.appVersion,
                position = RowPosition.SINGLE,
                trailingText = when {
                    newRelease != null -> s.skippedRelease(newRelease.tagName)
                    updateCheck == UpdateCheck.ANSWERED -> "$version · ${s.upToDate}"
                    updateCheck == UpdateCheck.FAILED -> s.updateCheckFailed
                    else -> version
                },
                trailingContent = if (newRelease == null && updateCheck == UpdateCheck.RUNNING) ({ CheckingSpinner() }) else null,
                onClick = if (newRelease != null) onOpenReleaseNotes else ::checkForUpdate,
            )
            Spacer(Modifier.height(18.dp))
        }

        // Group 4: Unpair
        ExpressiveSettingsRow(
            icon = Icons.Rounded.LinkOff,
            title = s.unpairWorkstation,
            position = RowPosition.SINGLE,
            tint = palette.rose,
            onClick = { confirmUnpair = true },
        )

        Spacer(Modifier.height(28.dp))
    }

    if (showUsageSheet) {
        UsageBottomSheet(
            usage = usage,
            isRefreshing = isRefreshingUsage,
            onRefresh = { repo.refreshStatus(forceUsage = true) },
            onDismiss = { showUsageSheet = false },
        )
    }

    if (showWorkstationSheet) {
        WorkstationDetailSheet(
            repo = repo,
            connection = connection,
            pairing = pairing,
            onDismiss = { showWorkstationSheet = false },
        )
    }

    if (showAppearanceSheet) {
        AppearancePickerSheet(
            current = themeMode,
            onSelect = {
                repo.settings.setThemeMode(it)
                showAppearanceSheet = false
            },
            onDismiss = { showAppearanceSheet = false },
        )
    }

    if (showLanguageSheet) {
        LanguagePickerSheet(
            current = language,
            onSelect = {
                repo.settings.setLanguage(it)
                showLanguageSheet = false
            },
            onDismiss = { showLanguageSheet = false },
        )
    }

    if (showNotificationsSheet) {
        NotificationsSheet(
            keepAlive = keepAlive,
            onToggle = onToggleKeepAlive,
            backgroundLink = backgroundLink,
            onToggleBackgroundLink = repo.settings::setBackgroundLink,
            onDismiss = { showNotificationsSheet = false },
        )
    }

    if (showCapabilitiesSheet) {
        CapabilitiesSheet(
            customizations = customizations,
            onDismiss = { showCapabilitiesSheet = false },
        )
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            containerColor = palette.surface,
            title = { Text(s.unpairDialogTitle, color = palette.textPrimary) },
            text = { Text(s.unpairDialogBody, color = palette.textSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    repo.unpair()
                }) { Text(s.unpairBtn, color = palette.rose) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnpair = false }) { Text(s.cancel, color = palette.textSecondary) }
            },
        )
    }
}

@Composable
private fun ExpressiveSettingsRow(
    icon: ImageVector,
    title: String,
    position: RowPosition,
    onClick: () -> Unit,
    trailingText: String? = null,
    tint: Color = LocalGrawdPalette.current.textPrimary,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(groupedShape(position))
            .background(palette.canvas)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(
            text = title,
            fontSize = 16.sp,
            color = tint,
            modifier = Modifier.weight(1f),
        )
        if (trailingContent != null) {
            trailingContent()
        } else if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                fontSize = 14.5.sp,
                color = palette.textSecondary,
            )
        }
    }
}

@Composable
private fun AccentPill(text: String) {
    val palette = LocalGrawdPalette.current
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.accent,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(palette.accentSoft)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@Composable
private fun CheckingSpinner() {
    val label = LocalStrings.current.checkingForUpdates
    CircularProgressIndicator(
        color = LocalGrawdPalette.current.accent,
        strokeWidth = 2.dp,
        modifier = Modifier.size(18.dp).semantics { contentDescription = label },
    )
}

@Composable
private fun MiniUsageRing(percent: Int) {
    val palette = LocalGrawdPalette.current
    val clamped = percent.coerceIn(0, 100)
    val arcColor = when {
        clamped >= 90 -> palette.rose
        clamped >= 70 -> palette.amber
        else -> palette.accent
    }
    Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(30.dp)) {
            val stroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
            drawArc(color = palette.border, startAngle = -90f, sweepAngle = 360f, useCenter = false, style = stroke)
            drawArc(color = arcColor, startAngle = -90f, sweepAngle = (clamped / 100f) * 360f, useCenter = false, style = stroke)
        }
        Text(text = "$clamped", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearancePickerSheet(
    current: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = palette.canvas) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(s.appearance, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surface),
            ) {
                ThemeMode.entries.forEachIndexed { idx, mode ->
                    val selected = mode == current
                    if (idx > 0) {
                        HorizontalDivider(
                            color = palette.border.copy(alpha = 0.45f),
                            thickness = 0.6.dp,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (selected) palette.pill else Color.Transparent)
                            .clickable { onSelect(mode) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            s.themeModeLabel(mode),
                            fontSize = 15.5.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguagePickerSheet(
    current: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = palette.canvas) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(s.language, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surface),
            ) {
                AppLanguage.entries.forEachIndexed { idx, lang ->
                    val selected = lang == current
                    if (idx > 0) {
                        HorizontalDivider(
                            color = palette.border.copy(alpha = 0.45f),
                            thickness = 0.6.dp,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (selected) palette.pill else Color.Transparent)
                            .clickable { onSelect(lang) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            s.languageLabel(lang),
                            fontSize = 15.5.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotificationsSheet(
    keepAlive: Boolean,
    onToggle: (Boolean) -> Unit,
    backgroundLink: Boolean,
    onToggleBackgroundLink: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val context = LocalContext.current
    var isExempt by remember { mutableStateOf(GrawdBackgroundService.isExemptFromSleep(context)) }
    // Android's question covers the app; the answer is known once it is back in front
    LifecycleResumeEffect(Unit) {
        isExempt = GrawdBackgroundService.isExemptFromSleep(context)
        onPauseOrDispose {}
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = palette.canvas) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(s.notifications, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            NotificationToggleRow(s.keepLinkAliveTitle, s.keepLinkAliveSub, keepAlive, onToggle)
            NotificationToggleRow(s.backgroundLinkTitle, s.backgroundLinkSub, backgroundLink) { enabled ->
                onToggleBackgroundLink(enabled)
                if (enabled && !isExempt) GrawdBackgroundService.askForSleepExemption(context)
            }
            if (backgroundLink && !isExempt) {
                SettingHint(s.sleepHint, palette.amber) { GrawdBackgroundService.askForSleepExemption(context) }
            }
            if (backgroundLink && GrawdBackgroundService.needsAutostart) {
                SettingHint(s.autostartHint, palette.textSecondary) { GrawdBackgroundService.openAutostartSettings(context) }
            }
        }
    }
}

@Composable
private fun SettingHint(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text = text,
        fontSize = 13.sp,
        color = color,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun NotificationToggleRow(title: String, subtitle: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .clickable { onToggle(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 15.5.sp, color = palette.textPrimary, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 13.sp, color = palette.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onToggle,
            colors = SwitchDefaults.colors(checkedTrackColor = palette.accent, checkedThumbColor = Color.White),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CapabilitiesSheet(
    customizations: CustomizationsSummary,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = palette.canvas) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(s.capabilities, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                Spacer(Modifier.height(6.dp))
                Text("${s.mcpServers} (${customizations.mcpServers.size})", fontSize = 13.5.sp, color = palette.textSecondary)
            }
            if (customizations.mcpServers.isEmpty()) {
                item { Text(s.noMcpConfigured, fontSize = 14.sp, color = palette.textMuted) }
            } else {
                items(customizations.mcpServers) { srv ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surface)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(srv.name, fontSize = 15.sp, color = palette.textPrimary)
                        Text(
                            text = if (srv.disabled) s.disabled else srv.transport,
                            fontSize = 12.5.sp,
                            color = if (srv.disabled) palette.textMuted else palette.emerald,
                        )
                    }
                }
            }
            item {
                Spacer(Modifier.height(8.dp))
                Text("${s.skills} (${customizations.skills.size})", fontSize = 13.5.sp, color = palette.textSecondary)
            }
            items(customizations.skills) { skill ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.surface)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text("/${skill.name}", fontFamily = FontFamily.Monospace, fontSize = 13.5.sp, color = palette.inlineCodeFg)
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkstationDetailSheet(
    repo: GrawdRepository,
    connection: ConnectionState,
    pairing: PairingConfig,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editing by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(pairing.machineName) }
    var endpointsText by remember { mutableStateOf(pairing.endpoints.joinToString(", ") { it.removePrefix("https://") }) }
    var pin by remember { mutableStateOf(pairing.pin) }
    var token by remember { mutableStateOf("") }
    var pairUri by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }
    var renewing by remember { mutableStateOf(false) }
    var renewResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = palette.canvas) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(s.workstation, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                TextButton(onClick = { editing = !editing }) {
                    Text(if (editing) s.cancel else s.edit, color = palette.accent)
                }
            }

            if (!editing) {
                pairing.endpoints.forEach { ep ->
                    val isActive = (connection as? ConnectionState.Connected)?.endpoint == ep
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.surface)
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(repo.api.classifyTransport(ep), fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                            Text(ep.removePrefix("https://"), fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (isActive) {
                            Text(s.active, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.emerald)
                        }
                    }
                }
                PairingDetail(s.fingerprintLabel, pairing.pin)
                TextButton(
                    enabled = connection is ConnectionState.Connected && !renewing,
                    onClick = {
                        renewing = true
                        scope.launch {
                            renewResult = try {
                                repo.renewToken()
                                s.tokenRenewed
                            } catch (e: IOException) {
                                s.errorText(e)
                            }
                            renewing = false
                        }
                    },
                ) {
                    Text(s.renewToken, fontWeight = FontWeight.SemiBold)
                }
                Text(renewResult ?: s.renewTokenHint, fontSize = 13.sp, color = palette.textSecondary)
                Button(
                    onClick = {
                        repo.connect()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                ) {
                    Text(s.reconnectNow, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            } else {
                OutlinedTextField(
                    value = pairUri,
                    onValueChange = { pairUri = it },
                    label = { Text(s.pastePairLinkLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                if (pairUri.startsWith("grawd://pair")) {
                    Button(
                        onClick = {
                            if (repo.proposePairing(pairUri)) onDismiss() else formError = s.invalidPairingUri
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    ) { Text(s.applyPairLink, color = Color.White) }
                }
                HorizontalDivider(color = palette.border)
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(s.machineNameLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
                OutlinedTextField(value = endpointsText, onValueChange = { endpointsText = it }, label = { Text(s.endpointsLabel) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
                OutlinedTextField(value = pin, onValueChange = { pin = it }, label = { Text(s.fingerprintLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(s.bearerTokenLabel) },
                    supportingText = { Text(s.keepTokenHint) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                formError?.let { Text(it, fontSize = 13.sp, color = palette.rose) }
                Button(
                    onClick = {
                        val accepted = repo.pairManually(name.ifBlank { s.workstation }, token, pin, endpointsText.split(","))
                        if (accepted) onDismiss() else formError = s.enterEndpointAndToken
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                ) {
                    Text(s.saveAndReconnect, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
