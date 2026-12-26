package com.tunjayoff.grawd.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.SESSION_LIST_LIMIT
import com.tunjayoff.grawd.data.SessionSummary
import com.tunjayoff.grawd.ui.components.BYPASS_MODE
import com.tunjayoff.grawd.ui.components.CircleIconPill
import com.tunjayoff.grawd.ui.components.ErrorBanner
import com.tunjayoff.grawd.ui.components.GrawdPlayground
import com.tunjayoff.grawd.ui.components.MAX_SAVED_DRAFT_CHARS
import com.tunjayoff.grawd.ui.components.modeIcon
import com.tunjayoff.grawd.ui.components.rememberMinuteClock
import com.tunjayoff.grawd.ui.components.speechIntent
import com.tunjayoff.grawd.ui.components.FolderPickerSheet
import com.tunjayoff.grawd.ui.components.ModePickerSheet
import com.tunjayoff.grawd.ui.components.ModelEffortPickerSheet
import com.tunjayoff.grawd.ui.components.NewSessionSheet
import com.tunjayoff.grawd.ui.components.RenameDialog
import com.tunjayoff.grawd.ui.components.UsageBottomSheet
import com.tunjayoff.grawd.ui.theme.AppStrings
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.parseInstant
import com.tunjayoff.grawd.util.pathName
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private enum class SessionViewFilter { ACTIVE, ARCHIVED, ALL }
private enum class SessionGroupBy { NONE, DATE, STATUS, FOLDER }

/** In the corner of a round button of 44 dp, its center lies on the edge of the circle. The button itself has to tell what it means. */
@Composable
private fun UpdateDot(modifier: Modifier = Modifier) {
    val palette = LocalGrawdPalette.current
    Box(
        modifier = modifier
            .size(13.dp)
            .background(palette.canvas, CircleShape)
            .padding(2.dp)
            .background(palette.accent, CircleShape),
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SessionsScreen(
    repo: GrawdRepository,
    isVisible: Boolean = true,
    onOpenSession: (SessionSummary) -> Unit,
    onOpenCreatedSession: (String) -> Unit,
    onOpenSettings: () -> Unit,
    hasUpdate: Boolean = false,
    clock: () -> Instant = Instant::now,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val now = rememberMinuteClock(isVisible, clock)
    val today by remember(now) { derivedStateOf { now.value.atZone(ZoneId.systemDefault()).toLocalDate() } }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val connection by repo.connectionState.collectAsState()
    val sessions by repo.sessions.collectAsState()
    val sessionCounts by repo.sessionCounts.collectAsState()
    val areSessionsLoaded by repo.areSessionsLoaded.collectAsState()
    val isRefreshing by repo.isRefreshingSessions.collectAsState()
    val usage by repo.usage.collectAsState()
    val isRefreshingUsage by repo.isRefreshingUsage.collectAsState()
    val models by repo.models.collectAsState()
    val workspaces by repo.workspaces.collectAsState()
    val unreadSessionIds by repo.unreadSessionIds.collectAsState()
    val showGrawd by repo.settings.showGrawd.collectAsState()
    val homeError by repo.homeError.collectAsState()
    val alwaysProceed by repo.alwaysProceed.collectAsState()

    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var viewFilter by remember { mutableStateOf(SessionViewFilter.ACTIVE) }
    var groupBy by remember { mutableStateOf(SessionGroupBy.NONE) }
    var archiveExpanded by remember { mutableStateOf(false) }

    var showUsageSheet by remember { mutableStateOf(false) }
    var showNewOptionsSheet by remember { mutableStateOf(false) }
    var showWorkspacePicker by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showModePicker by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<SessionSummary?>(null) }
    var renameCandidate by remember { mutableStateOf<SessionSummary?>(null) }
    val capabilities by repo.capabilities.collectAsState()
    val askForName: ((SessionSummary) -> Unit)? = if ("rename" in capabilities) ({ renameCandidate = it }) else null

    val isSearching by remember { derivedStateOf { searchQuery.isNotBlank() } }
    fun closeSearch() {
        searchOpen = false
        searchQuery = ""
    }
    // Behind the chat or the settings, Back is not for this screen
    BackHandler(enabled = searchOpen && isVisible) { closeSearch() }

    // Whoever waits for an answer comes first; the others keep their order
    val activeSessions = remember(sessions) { sessions.filter { it.isActive }.sortedByDescending { it.needsAttention } }
    val archivedSessions = remember(sessions) { sessions.filterNot { it.isActive } }

    // An older workstation does not tell how many there are; then a full list may not be all
    val isListCut = sessionCounts?.let { sessions.size < it.all } ?: (sessions.size >= SESSION_LIST_LIMIT)
    fun countLabel(listed: Int, total: Int?) = "${total ?: listed}" + if (total == null && isListCut) "+" else ""
    val allCount = countLabel(sessions.size, sessionCounts?.all)
    val archivedCount = countLabel(archivedSessions.size, sessionCounts?.let { it.all - it.active })

    // Home quick-start composer state
    val draft = rememberSaveable(saver = HomeDraftSaver) { HomeDraft() }
    var selectedCwd by rememberSaveable { mutableStateOf("") }
    var selectedModel by rememberSaveable { mutableStateOf("") }
    var selectedMode by rememberSaveable { mutableStateOf("auto") }
    var startingSession by remember { mutableStateOf(false) }

    // Folders and models are those of one workstation
    val pairing by repo.settings.pairing.collectAsState()
    var chosenOnPin by rememberSaveable { mutableStateOf(pairing.pin) }
    LaunchedEffect(pairing.pin) {
        if (chosenOnPin == pairing.pin) return@LaunchedEffect
        chosenOnPin = pairing.pin
        selectedCwd = ""
        selectedModel = ""
    }
    LaunchedEffect(workspaces, selectedCwd) {
        if (selectedCwd.isBlank() && workspaces.isNotEmpty()) {
            selectedCwd = workspaces.first().path
        }
    }
    // An update of agy can drop a model as well
    LaunchedEffect(models, selectedModel) {
        if (models.isNotEmpty() && models.none { it.modelId == selectedModel }) {
            selectedModel = models.firstOrNull { it.modelId.contains("neon-high") }?.modelId
                ?: models.first().modelId
        }
    }

    LaunchedEffect(repo) {
        snapshotFlow { searchQuery }.collectLatest { query ->
            if (query.isNotBlank()) delay(220)
            repo.searchSessions(query)
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            if (spoken.isNotBlank()) {
                draft.prompt = if (draft.prompt.isBlank()) spoken else "${draft.prompt} $spoken"
            }
        }
    }

    val weeklyUsedPct = remember(usage) {
        val item = usage.items.firstOrNull {
            it.group.contains("Gemini", ignoreCase = true) && it.window.contains("Weekly", ignoreCase = true)
        } ?: usage.items.firstOrNull()
        if (item != null) (100 - item.remainingPercent).coerceIn(0, 100) else 0
    }

    fun startQuickSession() {
        if (startingSession) return
        val cwd = selectedCwd.ifBlank { workspaces.firstOrNull()?.path.orEmpty() }
        if (cwd.isBlank()) {
            repo.reportHomeError(s.chooseFolderFirst)
            return
        }
        val prompt = draft.prompt.trim()
        startingSession = true
        repo.reportHomeError(null)
        focusManager.clearFocus()
        scope.launch {
            runCatching {
                repo.createAndOpenSession(
                    cwd = cwd,
                    modelId = selectedModel.ifBlank { null },
                    modeId = selectedMode,
                    thoughtLevel = null,
                    initialPrompt = prompt,
                )
            }.onSuccess { sid ->
                draft.prompt = ""
                startingSession = false
                onOpenCreatedSession(sid)
            }.onFailure {
                startingSession = false
                // Rotating the screen is no failure; the prompt is still there
                if (it !is CancellationException) repo.reportHomeError(s.errorText(it))
            }
        }
    }

    val selectedWsLabel = remember(selectedCwd, s) {
        selectedCwd.pathName().ifBlank { s.noFolder }
    }
    val selectedModelLabel = remember(selectedModel, models, s) {
        val raw = models.firstOrNull { it.modelId == selectedModel }?.name ?: selectedModel
        raw.removePrefix("Gemini ").replace("(", "").replace(")", "").trim().ifBlank { s.defaultModel }
    }
    val selectedModeLabel = remember(selectedMode, s) {
        val mode = GrawdRepository.DEFAULT_MODES.firstOrNull { it.id == selectedMode }
        s.modeName(selectedMode, mode?.name ?: "Auto")
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.chrome)
            .statusBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar — calm left menu pill + right Expressive split Search | More pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box {
                    CircleIconPill(
                        icon = Icons.Rounded.Menu,
                        contentDescription = if (hasUpdate) s.settingsWithUpdate else s.settings,
                        onClick = onOpenSettings,
                    )
                    if (hasUpdate) UpdateDot(Modifier.align(Alignment.TopEnd))
                }

                // Expressive split pill pair: [ Search | ⋮ ]
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val leftShape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp, topEnd = 8.dp, bottomEnd = 8.dp)
                        val rightShape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 22.dp, bottomEnd = 22.dp)
                        Box(
                            modifier = Modifier
                                .size(width = 48.dp, height = 42.dp)
                                .clip(leftShape)
                                .background(if (searchOpen) palette.surfaceSubtle else palette.pill)
                                .clickable { if (searchOpen) closeSearch() else searchOpen = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (searchOpen) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = s.searchSessions,
                                tint = palette.textPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(width = 48.dp, height = 42.dp)
                                .clip(rightShape)
                                .background(if (moreMenuOpen) palette.surfaceSubtle else palette.pill)
                                .clickable { moreMenuOpen = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = s.viewOptions,
                                tint = palette.textPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = moreMenuOpen,
                        onDismissRequest = { moreMenuOpen = false },
                        shape = RoundedCornerShape(24.dp),
                        containerColor = palette.surface,
                        modifier = Modifier.width(232.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            PopoverItemRow(
                                icon = Icons.Rounded.DataUsage,
                                label = s.usageAndLimits,
                                selected = false,
                                trailingText = if (usage.items.isNotEmpty()) "${weeklyUsedPct}%" else null,
                                onClick = {
                                    moreMenuOpen = false
                                    repo.refreshStatus(forceUsage = true)
                                    showUsageSheet = true
                                },
                            )

                            HorizontalDivider(
                                color = palette.border.copy(alpha = 0.65f),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )

                            PopoverItemRow(
                                icon = Icons.Rounded.FilterList,
                                label = s.activeFilter,
                                selected = viewFilter == SessionViewFilter.ACTIVE,
                                onClick = {
                                    viewFilter = SessionViewFilter.ACTIVE
                                    moreMenuOpen = false
                                },
                            )
                            PopoverItemRow(
                                icon = Icons.Rounded.Archive,
                                label = s.archivedFilter,
                                selected = viewFilter == SessionViewFilter.ARCHIVED,
                                onClick = {
                                    viewFilter = SessionViewFilter.ARCHIVED
                                    moreMenuOpen = false
                                },
                            )
                            PopoverItemRow(
                                icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                                label = s.allSessionsFilter,
                                selected = viewFilter == SessionViewFilter.ALL,
                                onClick = {
                                    viewFilter = SessionViewFilter.ALL
                                    moreMenuOpen = false
                                },
                            )

                            HorizontalDivider(
                                color = palette.border.copy(alpha = 0.65f),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )

                            Text(
                                text = s.groupBy,
                                fontSize = 12.5.sp,
                                color = palette.textMuted,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            )

                            PopoverItemRow(
                                icon = Icons.Rounded.CalendarToday,
                                label = s.groupDate,
                                selected = groupBy == SessionGroupBy.DATE,
                                onClick = {
                                    groupBy = SessionGroupBy.DATE
                                    moreMenuOpen = false
                                },
                            )
                            PopoverItemRow(
                                icon = Icons.Rounded.Checklist,
                                label = s.groupStatus,
                                selected = groupBy == SessionGroupBy.STATUS,
                                onClick = {
                                    groupBy = SessionGroupBy.STATUS
                                    moreMenuOpen = false
                                },
                            )
                            PopoverItemRow(
                                icon = Icons.Rounded.Folder,
                                label = s.groupFolder,
                                selected = groupBy == SessionGroupBy.FOLDER,
                                onClick = {
                                    groupBy = SessionGroupBy.FOLDER
                                    moreMenuOpen = false
                                },
                            )
                            PopoverItemRow(
                                icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                                label = s.groupNone,
                                selected = groupBy == SessionGroupBy.NONE,
                                onClick = {
                                    groupBy = SessionGroupBy.NONE
                                    moreMenuOpen = false
                                },
                            )
                        }
                    }
                }
            }

            // Headline + Grawd's live playground to the right of "Code"
            homeError?.let { message ->
                ErrorBanner(
                    message = message,
                    onDismiss = { repo.reportHomeError(null) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = s.codeTitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
                if (showGrawd) {
                    GrawdPlayground(
                        hasRunningSession = activeSessions.any { it.status == "running" },
                        isVisible = isVisible,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (viewFilter != SessionViewFilter.ACTIVE || groupBy != SessionGroupBy.NONE) {
                    val grpLabel = when (groupBy) {
                        SessionGroupBy.DATE -> s.groupDate
                        SessionGroupBy.STATUS -> s.groupStatus
                        SessionGroupBy.FOLDER -> s.groupFolder
                        SessionGroupBy.NONE -> ""
                    }
                    val badge = buildList {
                        if (viewFilter == SessionViewFilter.ARCHIVED) add(s.archivedFilter)
                        else if (viewFilter == SessionViewFilter.ALL) add(s.allShort)
                        if (groupBy != SessionGroupBy.NONE) add(s.groupedByBadge(grpLabel))
                    }.joinToString(" · ")
                    Text(
                        text = badge,
                        fontSize = 12.5.sp,
                        color = palette.accent,
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.accentSoft)
                            .clickable {
                                viewFilter = SessionViewFilter.ACTIVE
                                groupBy = SessionGroupBy.NONE
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            AnimatedVisibility(visible = searchOpen) {
                SessionSearchField(query = { searchQuery }, onQueryChange = { searchQuery = it })
            }

            // Single continuous calm rounded content sheet
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .background(palette.canvas),
            ) {
                PullToRefreshBox(
                    isRefreshing = isRefreshing,
                    onRefresh = {
                        repo.refreshSessions(showIndicator = true)
                        repo.refreshStatus(forceUsage = true)
                        repo.refreshWorkspaces()
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val visiblePrimary = remember(sessions, activeSessions, archivedSessions, viewFilter, isSearching) {
                        when {
                            isSearching -> sessions
                            viewFilter == SessionViewFilter.ACTIVE -> activeSessions
                            viewFilter == SessionViewFilter.ARCHIVED -> archivedSessions
                            else -> sessions
                        }
                    }
                    val groupedSessions = remember(visiblePrimary, groupBy, today, s) {
                        groupSessions(visiblePrimary, groupBy, today, s)
                    }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 20.dp, bottom = 160.dp),
                    ) {
                        if (!isSearching && viewFilter != SessionViewFilter.ARCHIVED) {
                            // Devices section
                            item(key = "devices-section") {
                                Text(
                                    text = s.devices,
                                    fontSize = 14.sp,
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                )
                                DeviceRow(
                                    connection = connection,
                                    pairedName = pairing.machineName,
                                    onClick = {
                                        if (connection is ConnectionState.Disconnected) repo.connect()
                                        else onOpenSettings()
                                    },
                                )
                                Spacer(Modifier.height(18.dp))
                            }
                        }

                        val sectionTitle = when {
                            isSearching -> s.resultsCount(allCount)
                            viewFilter == SessionViewFilter.ACTIVE -> s.activeSessions
                            viewFilter == SessionViewFilter.ARCHIVED -> s.archivedCount(archivedCount)
                            else -> s.allSessionsCount(allCount)
                        }

                        if (groupBy == SessionGroupBy.NONE) {
                            item(key = "primary-header") {
                                Text(
                                    text = sectionTitle,
                                    fontSize = 14.sp,
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                )
                            }
                        }

                        if (visiblePrimary.isEmpty() && !isRefreshing && (areSessionsLoaded || connection !is ConnectionState.Connected)) {
                            item(key = "empty-primary") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 18.dp),
                                ) {
                                    Text(
                                        text = when {
                                            isSearching -> s.noMatchingConversations
                                            connection !is ConnectionState.Connected -> s.connectingToWorkstation
                                            viewFilter == SessionViewFilter.ARCHIVED -> s.noArchivedSessions
                                            else -> s.noActiveSessions
                                        },
                                        color = palette.textMuted,
                                        fontSize = 15.sp,
                                    )
                                    if (connection is ConnectionState.Disconnected) {
                                        Spacer(Modifier.height(6.dp))
                                        TextButton(onClick = { repo.connect() }) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(s.reconnect)
                                        }
                                    }
                                }
                            }
                        } else if (groupBy == SessionGroupBy.NONE) {
                            items(visiblePrimary, key = { it.id }) { session ->
                                CleanSessionRow(
                                    session = session,
                                    now = now,
                                    isUnread = session.id in unreadSessionIds,
                                    onClick = { onOpenSession(session) },
                                    onRename = askForName,
                                    onDelete = { deleteCandidate = it },
                                )
                            }
                        } else {
                            groupedSessions.forEach { (groupLabel, groupItems) ->
                                item(key = "grp-$groupLabel") {
                                    Text(
                                        text = "$groupLabel (${groupItems.size})",
                                        fontSize = 13.5.sp,
                                        color = palette.textSecondary,
                                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                                    )
                                }
                                items(groupItems, key = { "${groupLabel}-${it.id}" }) { session ->
                                    CleanSessionRow(
                                        session = session,
                                        now = now,
                                        isUnread = session.id in unreadSessionIds,
                                        onClick = { onOpenSession(session) },
                                        onRename = askForName,
                                        onDelete = { deleteCandidate = it },
                                    )
                                }
                            }
                        }

                        // Collapsible Archive row at bottom when in default Active view
                        if (!isSearching && viewFilter == SessionViewFilter.ACTIVE && archivedSessions.isNotEmpty()) {
                            item(key = "archive-toggle") {
                                Spacer(Modifier.height(14.dp))
                                HorizontalDivider(
                                    color = palette.border.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { archiveExpanded = !archiveExpanded }
                                        .padding(horizontal = 20.dp, vertical = 15.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Archive,
                                        contentDescription = null,
                                        tint = palette.textSecondary,
                                        modifier = Modifier.size(19.dp),
                                    )
                                    Text(
                                        text = s.archive,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textSecondary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = archivedCount,
                                        fontSize = 13.sp,
                                        color = palette.textMuted,
                                    )
                                    Icon(
                                        imageVector = if (archiveExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = if (archiveExpanded) s.collapseArchive else s.expandArchive,
                                        tint = palette.textMuted,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            if (archiveExpanded) {
                                items(archivedSessions, key = { "arch-${it.id}" }) { session ->
                                    CleanSessionRow(
                                        session = session,
                                        now = now,
                                        isUnread = session.id in unreadSessionIds,
                                        onClick = { onOpenSession(session) },
                                        onRename = askForName,
                                        onDelete = { deleteCandidate = it },
                                    )
                                }
                            }
                        }

                        if (isListCut && !isSearching && (viewFilter != SessionViewFilter.ACTIVE || archiveExpanded)) {
                            item(key = "older-hint") {
                                Text(
                                    text = s.olderSessionsNotListed,
                                    fontSize = 13.sp,
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                )
                            }
                        }
                    }
                }

                HomeComposer(
                    draft = draft,
                    isConnected = connection is ConnectionState.Connected,
                    isStarting = startingSession,
                    modeId = selectedMode,
                    modeLabel = selectedModeLabel,
                    folderLabel = selectedWsLabel,
                    modelLabel = selectedModelLabel,
                    onPickMode = { showModePicker = true },
                    onPickFolder = { showWorkspacePicker = true },
                    onPickModel = { showModelPicker = true },
                    onMoreOptions = { showNewOptionsSheet = true },
                    onDictate = {
                        try {
                            voiceLauncher.launch(speechIntent(repo.settings.language.value))
                        } catch (_: ActivityNotFoundException) {
                            repo.reportHomeError(s.noSpeechApp)
                        }
                    },
                    onStart = { startQuickSession() },
                )
            }
        }
    }

    if (showUsageSheet) {
        UsageBottomSheet(
            usage = usage,
            isRefreshing = isRefreshingUsage,
            onRefresh = { repo.refreshStatus(forceUsage = true) },
            onDismiss = { showUsageSheet = false },
        )
    }

    if (showModelPicker) {
        ModelEffortPickerSheet(
            models = models,
            selectedModelId = selectedModel,
            onSelectModel = { selectedModel = it },
            onDismiss = { showModelPicker = false },
        )
    }

    if (showModePicker) {
        LaunchedEffect(repo) { repo.refreshStatus(forceUsage = false) }
        ModePickerSheet(
            modes = GrawdRepository.DEFAULT_MODES,
            selectedModeId = selectedMode,
            alwaysProceed = alwaysProceed,
            onSelectMode = {
                selectedMode = it
                showModePicker = false
            },
            onDismiss = { showModePicker = false },
        )
    }

    if (showWorkspacePicker) {
        FolderPickerSheet(
            repo = repo,
            workspaces = workspaces,
            selectedCwd = selectedCwd,
            onSelectCwd = {
                selectedCwd = it
                showWorkspacePicker = false
            },
            onDismiss = { showWorkspacePicker = false },
        )
    }

    if (showNewOptionsSheet) {
        NewSessionSheet(
            repo = repo,
            workspaces = workspaces,
            models = models,
            selectedCwd = selectedCwd,
            selectedModel = selectedModel,
            selectedMode = selectedMode,
            prompt = draft.prompt.trim(),
            canStart = connection is ConnectionState.Connected && !startingSession,
            onSelectCwd = { selectedCwd = it },
            onSelectModel = { selectedModel = it },
            onSelectMode = { selectedMode = it },
            onStart = {
                showNewOptionsSheet = false
                startQuickSession()
            },
            onDismiss = { showNewOptionsSheet = false },
        )
    }

    renameCandidate?.let { target ->
        RenameDialog(
            title = target.title,
            rename = { repo.renameSession(target.id, it) },
            onDismiss = { renameCandidate = null },
        )
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            containerColor = palette.surface,
            title = { Text(s.deleteSessionTitle, color = palette.textPrimary) },
            text = { Text(s.deleteSessionBody(target.title), color = palette.textSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    repo.deleteSession(target.id)
                    deleteCandidate = null
                }) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = palette.rose, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(s.delete, color = palette.rose)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(s.cancel, color = palette.textSecondary)
                }
            },
        )
    }
}

/** Reads the query itself, so that typing does not recompose the list below it. */
@Composable
private fun SessionSearchField(query: () -> String, onQueryChange: (String) -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120)
        runCatching { searchFocus.requestFocus() }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(palette.pill)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query().isEmpty()) {
                Text(s.searchPlaceholder, color = palette.textMuted, fontSize = 15.sp)
            }
            BasicTextField(
                value = query(),
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = palette.textPrimary, fontSize = 15.sp),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(searchFocus),
            )
        }
        if (query().isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = s.clear,
                tint = palette.textMuted,
                modifier = Modifier
                    .size(18.dp)
                    .clickable { onQueryChange("") },
            )
        }
    }
}

/** The prompt for a new session. Only [HomeComposer] reads it, so that typing does not recompose the list behind it. */
@Stable
private class HomeDraft(initialPrompt: String = "") {
    var prompt by mutableStateOf(initialPrompt)
    var isFocused by mutableStateOf(false)
    val isExpanded by derivedStateOf { isFocused || prompt.isNotBlank() }
}

private val HomeDraftSaver = Saver<HomeDraft, String>(
    save = { draft -> draft.prompt.takeIf { it.length <= MAX_SAVED_DRAFT_CHARS } },
    restore = { HomeDraft(it) },
)

/** Inline expandable composer */
@Composable
private fun BoxScope.HomeComposer(
    draft: HomeDraft,
    isConnected: Boolean,
    isStarting: Boolean,
    modeId: String,
    modeLabel: String,
    folderLabel: String,
    modelLabel: String,
    onPickMode: () -> Unit,
    onPickFolder: () -> Unit,
    onPickModel: () -> Unit,
    onMoreOptions: () -> Unit,
    onDictate: () -> Unit,
    onStart: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val focusManager = LocalFocusManager.current
    val inputFocus = remember { FocusRequester() }
    val isExpanded = draft.isExpanded
    val canSend = isConnected && !isStarting && draft.prompt.isNotBlank()

    // Soft tap-to-dismiss dim scrim when Home composer is expanded so list text never bleeds behind pills
    androidx.compose.animation.AnimatedVisibility(
        visible = isExpanded,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.matchParentSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas.copy(alpha = 0.72f))
                .clickable(
                    indication = null,
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                ) {
                    focusManager.clearFocus()
                    draft.isFocused = false
                },
        )
    }

    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, palette.canvas.copy(alpha = 0.96f), palette.canvas),
                )
            )
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Floating context pills appear cleanly above composer when expanded
        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ComposerContextPill(
                    icon = modeIcon(modeId),
                    label = modeLabel,
                    tint = if (modeId == BYPASS_MODE) palette.amber else palette.textPrimary,
                    onClick = onPickMode,
                )
                ComposerContextPill(
                    icon = Icons.Rounded.FolderOpen,
                    label = folderLabel,
                    tint = palette.textPrimary,
                    onClick = onPickFolder,
                )
            }
        }

        // Composer capsule — single persistent BasicTextField so focus never drops on expand
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(if (isExpanded) 24.dp else 28.dp))
                .background(palette.composerBg)
                .border(
                    width = 1.dp,
                    color = if (isExpanded) palette.border.copy(alpha = 0.9f) else palette.border,
                    shape = RoundedCornerShape(if (isExpanded) 24.dp else 28.dp),
                )
                .padding(
                    horizontal = if (isExpanded) 14.dp else 8.dp,
                    vertical = if (isExpanded) 12.dp else 7.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!isExpanded) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(palette.pill)
                            .clickable(onClick = onMoreOptions),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = s.workspaceAndOptions, tint = palette.textPrimary, modifier = Modifier.size(21.dp))
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clickable {
                            draft.isFocused = true
                            runCatching { inputFocus.requestFocus() }
                        }
                        .padding(horizontal = if (isExpanded) 2.dp else 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.prompt.isEmpty()) {
                        Text(
                            text = s.startCodingSession,
                            color = palette.textMuted,
                            fontSize = if (isExpanded) 16.sp else 15.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = draft.prompt,
                        onValueChange = { draft.prompt = it },
                        maxLines = if (isExpanded) 4 else 1,
                        textStyle = TextStyle(
                            color = palette.textPrimary,
                            fontSize = if (isExpanded) 16.sp else 15.5.sp,
                            lineHeight = 22.sp,
                        ),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .focusRequester(inputFocus)
                            .onFocusChanged { draft.isFocused = it.isFocused }
                            .semantics { if (draft.prompt.isEmpty()) contentDescription = s.startCodingSession },
                    )
                }

                if (!isExpanded) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(palette.pill)
                            .clickable(onClick = onDictate),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Mic, contentDescription = s.voiceInput, tint = palette.textSecondary, modifier = Modifier.size(19.dp))
                    }

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(palette.pill)
                            .clickable(enabled = isConnected && !isStarting, onClick = onMoreOptions),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowUpward,
                            contentDescription = s.newSession,
                            tint = palette.textMuted,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Expanded bottom action row: [ + ] [ Model pill ]   [ Mic ] [ ↑ ]
            AnimatedVisibility(
                visible = isExpanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(palette.pill)
                            .clickable(onClick = onMoreOptions),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = s.moreOptions, tint = palette.textPrimary, modifier = Modifier.size(20.dp))
                    }

                    // It only gets what the buttons leave over, or a long name would push Start out
                    Box(modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .height(38.dp)
                                .clip(RoundedCornerShape(19.dp))
                                .background(palette.pill)
                                .clickable(onClick = onPickModel)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = modelLabel,
                                fontSize = 13.5.sp,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(palette.pill)
                            .clickable(onClick = onDictate),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Mic, contentDescription = s.voiceInput, tint = palette.textSecondary, modifier = Modifier.size(19.dp))
                    }

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (canSend) palette.textPrimary else palette.pill)
                            .clickable(enabled = isConnected && !isStarting) {
                                if (draft.prompt.isNotBlank()) onStart()
                                else onMoreOptions()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isStarting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.accent)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = s.startSession,
                                tint = if (canSend) palette.chrome else palette.textMuted,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PopoverItemRow(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    trailingText: String? = null,
    onClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) palette.accentSoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) palette.accent else palette.textPrimary,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = label,
            fontSize = 15.sp,
            color = if (selected) palette.accent else palette.textPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailingText != null) {
            Text(
                text = trailingText,
                fontSize = 12.5.sp,
                color = palette.textMuted,
            )
        } else if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ComposerContextPill(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(22.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            fontSize = 13.5.sp,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun groupSessions(
    list: List<SessionSummary>,
    groupBy: SessionGroupBy,
    today: LocalDate,
    s: AppStrings,
): List<Pair<String, List<SessionSummary>>> {
    if (groupBy == SessionGroupBy.NONE) return listOf("" to list)
    return when (groupBy) {
        SessionGroupBy.FOLDER -> {
            list.groupBy { it.workspaceName.ifBlank { s.noFolder } }
                .entries
                .sortedByDescending { it.value.size }
                .map { it.key to it.value }
        }
        SessionGroupBy.STATUS -> {
            val order = listOf(s.needsApproval, s.running, s.terminalLive, s.active, s.idle)
            val grouped = list.groupBy { item ->
                when {
                    item.status == "waiting_approval" -> s.needsApproval
                    item.status == "running" -> s.running
                    item.terminalState == "synced" -> s.terminalLive
                    item.isActive -> s.active
                    else -> s.idle
                }
            }
            order.mapNotNull { label -> grouped[label]?.let { label to it } }
        }
        SessionGroupBy.DATE -> {
            val order = listOf(s.today, s.yesterday, s.thisWeek, s.older)
            val zone = ZoneId.systemDefault()
            val grouped = list.groupBy { item ->
                val d = parseInstant(item.updatedAt)?.atZone(zone)?.toLocalDate()
                when {
                    d == null -> s.older
                    d == today -> s.today
                    d == today.minusDays(1) -> s.yesterday
                    d.isAfter(today.minusDays(7)) -> s.thisWeek
                    else -> s.older
                }
            }
            order.mapNotNull { label -> grouped[label]?.let { label to it } }
        }
        SessionGroupBy.NONE -> listOf("" to list)
    }
}

private val SessionSummary.needsAttention get() = status == "waiting_approval" || hasPendingPermission || hasPendingQuestion

@Composable
private fun DeviceRow(
    connection: ConnectionState,
    pairedName: String,
    onClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val (title, subtitle, dotColor) = when (connection) {
        is ConnectionState.Connected -> Triple(connection.machineName, s.connectedVia(connection.transport), palette.emerald)
        ConnectionState.Connecting -> Triple(pairedName.ifBlank { s.workstation }, "${s.connecting}...", palette.amber)
        is ConnectionState.Disconnected -> Triple(pairedName.ifBlank { s.workstation }, "${s.disconnectReason(connection.cause)} · ${s.tapToRetry}", palette.rose)
        ConnectionState.Unpaired -> Triple(s.addDevice, s.pairYourPc, palette.textMuted)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Computer,
            contentDescription = null,
            tint = palette.textPrimary,
            modifier = Modifier.size(21.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Text(subtitle, fontSize = 13.5.sp, color = palette.textSecondary)
        }
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
    }
}

@Composable
private fun CleanSessionRow(
    session: SessionSummary,
    /** Read by the row itself, so that nothing else is composed again every minute. */
    now: State<Instant>,
    isUnread: Boolean = false,
    onClick: () -> Unit,
    onRename: ((SessionSummary) -> Unit)?,
    onDelete: (SessionSummary) -> Unit,
) {
    var isMenuOpen by remember { mutableStateOf(false) }
    Box {
        SessionRowContent(session, now, isUnread, onClick = onClick, onLongClick = { isMenuOpen = true })
        // Below the row and not over its title, which tells what the menu is about
        Box(modifier = Modifier.align(Alignment.BottomStart).padding(start = 20.dp)) {
            SessionMenu(
                isOpen = isMenuOpen,
                onRename = onRename?.let { { it(session) } },
                onDelete = { onDelete(session) },
                onDismiss = { isMenuOpen = false },
            )
        }
    }
}

@Composable
private fun SessionMenu(isOpen: Boolean, onRename: (() -> Unit)?, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    DropdownMenu(expanded = isOpen, onDismissRequest = onDismiss, containerColor = palette.surface, shape = RoundedCornerShape(18.dp)) {
        if (onRename != null) {
            DropdownMenuItem(
                text = { Text(s.rename, color = palette.textPrimary) },
                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = palette.textSecondary) },
                onClick = {
                    onDismiss()
                    onRename()
                },
            )
        }
        DropdownMenuItem(
            text = { Text(s.delete, color = palette.rose) },
            leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = palette.rose) },
            onClick = {
                onDismiss()
                onDelete()
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionRowContent(
    session: SessionSummary,
    now: State<Instant>,
    isUnread: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val needsAttention = session.needsAttention
    val isRunning = session.status == "running"

    val subtitleParts = buildList {
        if (session.workspaceName.isNotBlank()) add(session.workspaceName)
        when {
            session.status == "waiting_approval" || session.hasPendingPermission -> add(s.needsApproval)
            session.hasPendingQuestion -> add(s.waitingForYourAnswer)
            session.hasError -> add(if (s.isTurkish) "Hata" else "Error")
            isRunning -> add(s.running)
            session.terminalState == "synced" -> add(s.terminalLive)
            session.terminalState == "unbridged" -> add(s.reopenTab)
        }
        val rel = formatRelativeTime(session.updatedAt, now.value, s)
        if (rel.isNotBlank()) add(rel)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClickLabel = s.sessionActions, onLongClick = onLongClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = session.title,
                fontSize = 16.sp,
                fontWeight = if (isUnread || needsAttention || session.hasError) FontWeight.SemiBold else FontWeight.Normal,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitleParts.isNotEmpty()) {
                Text(
                    text = subtitleParts.joinToString(" · "),
                    fontSize = 13.5.sp,
                    color = when {
                        needsAttention -> palette.amber
                        session.hasError -> palette.rose
                        else -> palette.textSecondary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Single unified right-side status dot (static, no pulse):
        // Orange (solid) = approval or question answer needed
        // Red (solid)    = error in session
        // Green (solid)  = unread message
        // Empty circle   = all other calm states
        when {
            needsAttention -> {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(palette.amber),
                )
            }
            session.hasError -> {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(palette.rose),
                )
            }
            isUnread -> {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(palette.emerald),
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .border(1.5.dp, palette.textMuted, CircleShape),
                )
            }
        }
    }
}

/** Nothing for a session in which nothing has happened yet. */
internal fun formatRelativeTime(raw: String, now: Instant, s: AppStrings): String {
    val instant = parseInstant(raw) ?: return raw.take(10).takeUnless { it < "2000" }.orEmpty()
    val mins = ChronoUnit.MINUTES.between(instant, now).coerceAtLeast(0)
    return s.relativeTime(mins)
}
