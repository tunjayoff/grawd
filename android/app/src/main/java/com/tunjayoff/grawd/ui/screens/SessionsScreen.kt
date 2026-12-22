package com.tunjayoff.grawd.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.speech.RecognizerIntent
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Delete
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
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.DirectoryBrowseResponse
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.ModelInfo
import com.tunjayoff.grawd.data.SessionSummary
import com.tunjayoff.grawd.data.WorkspaceInfo
import com.tunjayoff.grawd.ui.components.CircleIconPill
import com.tunjayoff.grawd.ui.components.ErrorBanner
import com.tunjayoff.grawd.ui.components.GrawdPlayground
import com.tunjayoff.grawd.ui.components.MAX_SAVED_DRAFT_CHARS
import com.tunjayoff.grawd.ui.components.speechIntent
import com.tunjayoff.grawd.ui.components.ModelEffortPickerSheet
import com.tunjayoff.grawd.ui.components.UsageBottomSheet
import com.tunjayoff.grawd.ui.theme.AppStrings
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.buildPathBreadcrumbs
import com.tunjayoff.grawd.util.parseInstant
import com.tunjayoff.grawd.util.pathName
import com.tunjayoff.grawd.util.trimTrailingSeparators
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private enum class SessionViewFilter { ACTIVE, ARCHIVED, ALL }
private enum class SessionGroupBy { NONE, DATE, STATUS, FOLDER }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SessionsScreen(
    repo: GrawdRepository,
    isVisible: Boolean = true,
    onOpenSession: (SessionSummary) -> Unit,
    onOpenCreatedSession: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val connection by repo.connectionState.collectAsState()
    val sessions by repo.sessions.collectAsState()
    val areSessionsLoaded by repo.areSessionsLoaded.collectAsState()
    val isRefreshing by repo.isRefreshingSessions.collectAsState()
    val usage by repo.usage.collectAsState()
    val isRefreshingUsage by repo.isRefreshingUsage.collectAsState()
    val models by repo.models.collectAsState()
    val workspaces by repo.workspaces.collectAsState()
    val pendingPermissions by repo.pendingPermissions.collectAsState()
    val unreadSessionIds by repo.unreadSessionIds.collectAsState()
    val showGrawd by repo.settings.showGrawd.collectAsState()
    val homeError by repo.homeError.collectAsState()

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

    val isSearching by remember { derivedStateOf { searchQuery.isNotBlank() } }
    val activeSessions = remember(sessions) { sessions.filter { it.isActive } }
    val archivedSessions = remember(sessions) { sessions.filterNot { it.isActive } }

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
                CircleIconPill(
                    icon = Icons.Rounded.Menu,
                    contentDescription = s.settings,
                    onClick = onOpenSettings,
                )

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
                                .clickable {
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                },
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
                    val groupedSessions = remember(visiblePrimary, groupBy, s) {
                        groupSessions(visiblePrimary, groupBy, s)
                    }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 20.dp, bottom = 160.dp),
                    ) {
                        // Pending approvals alert if any
                        if (pendingPermissions.isNotEmpty()) {
                            item(key = "pending-perm") {
                                val first = pendingPermissions.first()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 4.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(palette.amber.copy(alpha = 0.14f))
                                        .clickable {
                                            val match = sessions.firstOrNull { it.id == first.sessionId }
                                                ?: SessionSummary(id = first.sessionId, title = s.approvalRequired)
                                            onOpenSession(match)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = palette.amber, modifier = Modifier.size(18.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(s.approvalsWaiting(pendingPermissions.size), color = palette.amber, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                                        Text(first.title, color = palette.textPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text(s.review, color = palette.amber, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                }
                                Spacer(Modifier.height(14.dp))
                            }
                        }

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
                            isSearching -> s.resultsCount(visiblePrimary.size)
                            viewFilter == SessionViewFilter.ACTIVE -> s.activeSessions
                            viewFilter == SessionViewFilter.ARCHIVED -> s.archivedCount(archivedSessions.size)
                            else -> s.allSessionsCount(sessions.size)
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
                                    isUnread = session.id in unreadSessionIds,
                                    onClick = { onOpenSession(session) },
                                    onLongClick = { deleteCandidate = session },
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
                                        isUnread = session.id in unreadSessionIds,
                                        onClick = { onOpenSession(session) },
                                        onLongClick = { deleteCandidate = session },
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
                                        text = "${archivedSessions.size}",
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
                                        isUnread = session.id in unreadSessionIds,
                                        onClick = { onOpenSession(session) },
                                        onLongClick = { deleteCandidate = session },
                                    )
                                }
                            }
                        }
                    }
                }

                HomeComposer(
                    draft = draft,
                    isConnected = connection is ConnectionState.Connected,
                    isStarting = startingSession,
                    isBypass = selectedMode == "bypass",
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
        HomePickerBottomSheet(
            title = s.executionMode,
            items = GrawdRepository.DEFAULT_MODES.map { Triple(it.id, s.modeName(it.id, it.name), s.modeDescription(it.id, it.description)) },
            selectedId = selectedMode,
            onSelect = {
                selectedMode = it
                showModePicker = false
            },
            onDismiss = { showModePicker = false },
        )
    }

    if (showWorkspacePicker) {
        SessionSetupBottomSheet(
            repo = repo,
            workspaces = workspaces,
            models = models,
            selectedCwd = selectedCwd,
            selectedModel = selectedModel,
            selectedMode = selectedMode,
            startInBrowser = true,
            onSelectCwd = {
                selectedCwd = it
                showWorkspacePicker = false
            },
            onSelectModel = { selectedModel = it },
            onSelectMode = { selectedMode = it },
            onStartEmpty = {
                showWorkspacePicker = false
                startQuickSession()
            },
            onDismiss = { showWorkspacePicker = false },
        )
    }

    if (showNewOptionsSheet) {
        SessionSetupBottomSheet(
            repo = repo,
            workspaces = workspaces,
            models = models,
            selectedCwd = selectedCwd,
            selectedModel = selectedModel,
            selectedMode = selectedMode,
            startInBrowser = false,
            onSelectCwd = { selectedCwd = it },
            onSelectModel = { selectedModel = it },
            onSelectMode = { selectedMode = it },
            onStartEmpty = {
                showNewOptionsSheet = false
                startQuickSession()
            },
            onDismiss = { showNewOptionsSheet = false },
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
    isBypass: Boolean,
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
                    icon = if (isBypass) Icons.Rounded.Shield else Icons.Rounded.Bolt,
                    label = modeLabel,
                    tint = if (isBypass) palette.amber else palette.textPrimary,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomePickerBottomSheet(
    title: String,
    items: List<Triple<String, String, String>>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.surface),
            ) {
                items.forEachIndexed { idx, (id, name, desc) ->
                    val selected = id == selectedId
                    val isBypass = id == "bypass"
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
                            .clickable { onSelect(id) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = name,
                                fontSize = 15.5.sp,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                color = if (isBypass && selected) palette.amber else palette.textPrimary,
                            )
                            if (desc.isNotBlank()) {
                                Text(text = desc, fontSize = 13.sp, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (selected) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = if (isBypass) palette.amber else palette.textPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun groupSessions(
    list: List<SessionSummary>,
    groupBy: SessionGroupBy,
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
            val today = Instant.now().atZone(zone).toLocalDate()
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CleanSessionRow(
    session: SessionSummary,
    isUnread: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val needsAttention = session.status == "waiting_approval" || session.hasPendingPermission || session.hasPendingQuestion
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
        val rel = formatRelativeTime(session.updatedAt, s)
        if (rel.isNotBlank()) add(rel)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionSetupBottomSheet(
    repo: GrawdRepository,
    workspaces: List<WorkspaceInfo>,
    models: List<ModelInfo>,
    selectedCwd: String,
    selectedModel: String,
    selectedMode: String,
    startInBrowser: Boolean = false,
    onSelectCwd: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectMode: (String) -> Unit,
    onStartEmpty: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var browsing by remember { mutableStateOf(startInBrowser) }
    var dirState by remember { mutableStateOf<DirectoryBrowseResponse?>(null) }
    var loadingDir by remember { mutableStateOf(true) }
    var openAttempt by remember { mutableIntStateOf(0) }

    var filterOpen by remember { mutableStateOf(false) }
    var filterQuery by remember { mutableStateOf("") }

    var creatingFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var newFolderGitInit by remember { mutableStateOf(false) }
    var creatingBusy by remember { mutableStateOf(false) }
    var folderError by remember { mutableStateOf<String?>(null) }

    fun navigateTo(path: String) {
        loadingDir = true
        folderError = null
        scope.launch {
            runCatching { repo.browseDirectories(path) }
                .onSuccess {
                    dirState = it
                    filterQuery = ""
                    loadingDir = false
                }
                .onFailure {
                    loadingDir = false
                    folderError = s.errorText(it)
                }
        }
    }

    fun submitNewFolder(useImmediately: Boolean) {
        val parent = dirState?.current ?: return
        val cleanName = newFolderName.trim()
        if (cleanName.isBlank() || creatingBusy) return
        creatingBusy = true
        folderError = null
        scope.launch {
            runCatching { repo.createDirectory(parent, cleanName, newFolderGitInit) }
                .onSuccess { created ->
                    creatingBusy = false
                    newFolderName = ""
                    creatingFolder = false
                    dirState = created.listing
                    if (useImmediately) {
                        onSelectCwd(created.path)
                        if (!startInBrowser) browsing = false
                    }
                }
                .onFailure { err ->
                    creatingBusy = false
                    folderError = s.errorText(err)
                }
        }
    }

    LaunchedEffect(browsing, openAttempt) {
        if (browsing && dirState == null) {
            loadingDir = true
            folderError = null
            runCatching { repo.browseDirectories(selectedCwd) }
                .onSuccess {
                    dirState = it
                    loadingDir = false
                }
                .onFailure {
                    runCatching { repo.browseDirectories("") }
                        .onSuccess { dirState = it }
                        .onFailure { folderError = s.errorText(it) }
                    loadingDir = false
                }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (browsing) {
                // Header: Back (when coming from setup) + Title + New folder & Filter pills
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!startInBrowser) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(palette.pill)
                                .clickable { browsing = false },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = s.back, tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                        }
                    }
                    Text(
                        text = s.chooseFolder,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (creatingFolder) palette.accentSoft else palette.pill)
                            .clickable {
                                creatingFolder = !creatingFolder
                                folderError = null
                                if (creatingFolder) filterOpen = false
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CreateNewFolder,
                            contentDescription = s.newFolder,
                            tint = if (creatingFolder) palette.accent else palette.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (filterOpen) palette.accentSoft else palette.pill)
                            .clickable {
                                filterOpen = !filterOpen
                                if (!filterOpen) filterQuery = ""
                                if (filterOpen) creatingFolder = false
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (filterOpen) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = s.filterFolders,
                            tint = if (filterOpen) palette.accent else palette.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Inline New Folder panel (create & optionally git init right on PC)
                AnimatedVisibility(visible = creatingFolder) {
                    val nameFocus = remember { FocusRequester() }
                    LaunchedEffect(Unit) {
                        delay(100)
                        runCatching { nameFocus.requestFocus() }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.surface)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = s.newFolderIn(dirState?.current?.pathName()?.ifBlank { "~" } ?: "~"),
                            fontSize = 12.5.sp,
                            color = palette.textSecondary,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.pill)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            if (newFolderName.isEmpty()) {
                                Text(s.folderNamePlaceholder, color = palette.textMuted, fontSize = 15.sp)
                            }
                            BasicTextField(
                                value = newFolderName,
                                onValueChange = {
                                    newFolderName = it
                                    folderError = null
                                },
                                singleLine = true,
                                textStyle = TextStyle(color = palette.textPrimary, fontSize = 15.sp),
                                cursorBrush = SolidColor(palette.accent),
                                modifier = Modifier.fillMaxWidth().focusRequester(nameFocus),
                            )
                        }
                        folderError?.let { err ->
                            Text(text = err, fontSize = 12.5.sp, color = palette.rose)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (newFolderGitInit) palette.emerald.copy(alpha = 0.16f) else palette.pill)
                                    .clickable { newFolderGitInit = !newFolderGitInit }
                                    .padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (newFolderGitInit) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = palette.emerald, modifier = Modifier.size(14.dp))
                                }
                                Text(
                                    text = "git init",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = if (newFolderGitInit) palette.emerald else palette.textSecondary,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            val canCreate = newFolderName.trim().isNotEmpty() && !creatingBusy
                            TextButton(
                                enabled = canCreate,
                                onClick = { submitNewFolder(useImmediately = false) },
                            ) {
                                Text(s.create, color = if (canCreate) palette.textSecondary else palette.textMuted)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (canCreate) palette.textPrimary else palette.pill)
                                    .clickable(enabled = canCreate) { submitNewFolder(useImmediately = true) }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                if (creatingBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.chrome)
                                } else {
                                    Text(
                                        text = s.createAndUse,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (canCreate) palette.chrome else palette.textMuted,
                                    )
                                }
                            }
                        }
                    }
                }

                // Inline quick filter bar
                AnimatedVisibility(visible = filterOpen) {
                    val filterFocus = remember { FocusRequester() }
                    LaunchedEffect(Unit) {
                        delay(100)
                        runCatching { filterFocus.requestFocus() }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.surface)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(17.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (filterQuery.isEmpty()) {
                                Text(s.filterSubfoldersPlaceholder, color = palette.textMuted, fontSize = 14.5.sp)
                            }
                            BasicTextField(
                                value = filterQuery,
                                onValueChange = { filterQuery = it },
                                singleLine = true,
                                textStyle = TextStyle(color = palette.textPrimary, fontSize = 14.5.sp),
                                cursorBrush = SolidColor(palette.accent),
                                modifier = Modifier.fillMaxWidth().focusRequester(filterFocus),
                            )
                        }
                    }
                }

                // Recent workspaces strip (deduplicated & navigates browser cleanly)
                val dedupedWorkspaces = remember(workspaces) {
                    workspaces.distinctBy { it.path.trimTrailingSeparators() }.take(7)
                }
                if (dedupedWorkspaces.isNotEmpty() && !creatingFolder) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        dedupedWorkspaces.forEach { ws ->
                            val isCurrent = dirState?.current?.trimTrailingSeparators() == ws.path.trimTrailingSeparators()
                            SetupPill(ws.name, isCurrent) { navigateTo(ws.path) }
                        }
                    }
                }

                if (!creatingFolder) {
                    folderError?.let { err ->
                        Text(text = err, fontSize = 13.5.sp, color = palette.rose, modifier = Modifier.padding(horizontal = 4.dp))
                    }
                }
                if (dirState == null) {
                    Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        if (loadingDir) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp).semantics { contentDescription = s.loading },
                                strokeWidth = 2.dp,
                                color = palette.accent,
                            )
                        } else {
                            TextButton(onClick = { openAttempt++ }) { Text(s.tapToRetry, color = palette.accent) }
                        }
                    }
                }

                // Interactive breadcrumb path bar (~ › Desktop › OwnProjects › animator)
                dirState?.let { ds ->
                    val crumbs = remember(ds.current, ds.home) {
                        buildPathBreadcrumbs(ds.current, ds.home)
                    }
                    val crumbScroll = rememberScrollState()
                    LaunchedEffect(ds.current) {
                        crumbScroll.animateScrollTo(crumbScroll.maxValue)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(crumbScroll)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        crumbs.forEachIndexed { idx, (label, path) ->
                            val isLast = idx == crumbs.lastIndex
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isLast) palette.textPrimary else palette.textSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !isLast) { navigateTo(path) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                            if (!isLast) {
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = palette.textMuted,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    // Expressive M3 grouped subfolder list (zero borders, 2dp gaps, 18dp outer / 4dp inner corners)
                    val filteredEntries = remember(ds.entries, filterQuery) {
                        val q = filterQuery.trim()
                        if (q.isEmpty()) ds.entries
                        else ds.entries.filter { it.name.contains(q, ignoreCase = true) }
                    }

                    Box(modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 320.dp)) {
                        when {
                            loadingDir -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.align(Alignment.Center).size(24.dp),
                                    strokeWidth = 2.dp,
                                    color = palette.accent,
                                )
                            }
                            filteredEntries.isEmpty() -> {
                                Text(
                                    text = if (filterQuery.isNotBlank()) s.noMatchingFolders else s.noSubfoldersHint,
                                    fontSize = 14.sp,
                                    color = palette.textMuted,
                                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 16.dp),
                                )
                            }
                            else -> {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    itemsIndexed(filteredEntries, key = { _, e -> e.path }) { idx, entry ->
                                        val topR = if (idx == 0) 18.dp else 4.dp
                                        val botR = if (idx == filteredEntries.lastIndex) 18.dp else 4.dp
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(topStart = topR, topEnd = topR, bottomStart = botR, bottomEnd = botR))
                                                .background(palette.surface)
                                                .clickable { navigateTo(entry.path) }
                                                .padding(horizontal = 16.dp, vertical = 13.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (entry.isGitRepo) Icons.Rounded.FolderOpen else Icons.Rounded.Folder,
                                                contentDescription = null,
                                                tint = if (entry.isGitRepo) palette.accent else palette.textSecondary,
                                                modifier = Modifier.size(19.dp),
                                            )
                                            Text(
                                                text = entry.name,
                                                color = palette.textPrimary,
                                                fontSize = 15.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (entry.isGitRepo) {
                                                Text(
                                                    text = "git",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp,
                                                    color = palette.emerald,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(palette.emerald.copy(alpha = 0.14f))
                                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                            Icon(
                                                imageVector = Icons.Rounded.ChevronRight,
                                                contentDescription = null,
                                                tint = palette.textMuted,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Calm high-contrast monochrome primary CTA (hidden while inline New Folder panel owns the action)
                    if (!creatingFolder) {
                        val folderLabel = remember(ds.current, ds.home) {
                            if (ds.home.isNotBlank() && ds.current.trimTrailingSeparators() == ds.home.trimTrailingSeparators()) "~"
                            else ds.current.pathName().ifBlank { "~" }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .clip(RoundedCornerShape(25.dp))
                                .background(palette.textPrimary)
                                .clickable {
                                    onSelectCwd(ds.current)
                                    if (!startInBrowser) browsing = false
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = s.useFolder(folderLabel),
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.chrome,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(s.newSession, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                    Text(
                        text = s.browsePc,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.accentSoft)
                            .clickable { browsing = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }

                Text(s.workspace, fontSize = 13.sp, color = palette.textSecondary, modifier = Modifier.padding(horizontal = 4.dp))
                // Coming back from the browser composes this anew; a tap in the row must not reorder it
                val chosenOnOpening = remember { selectedCwd }
                val shownWorkspaces = remember(workspaces) { setupWorkspaces(workspaces, chosenOnOpening) }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    shownWorkspaces.forEach { ws ->
                        SetupPill(ws.name, selectedCwd.trimTrailingSeparators() == ws.path.trimTrailingSeparators()) { onSelectCwd(ws.path) }
                    }
                }

                if (models.isNotEmpty()) {
                    Text(s.model, fontSize = 13.sp, color = palette.textSecondary, modifier = Modifier.padding(horizontal = 4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        models.forEach { m ->
                            SetupPill(m.name, selectedModel == m.modelId) { onSelectModel(m.modelId) }
                        }
                    }
                }

                Text(s.mode, fontSize = 13.sp, color = palette.textSecondary, modifier = Modifier.padding(horizontal = 4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GrawdRepository.DEFAULT_MODES.forEach { mode ->
                        SetupPill(s.modeName(mode.id, mode.name), selectedMode == mode.id) { onSelectMode(mode.id) }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(25.dp))
                        .background(palette.textPrimary)
                        .clickable(onClick = onStartEmpty),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = s.openSession,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.chrome,
                    )
                }
            }
        }
    }
}

/** The recent folders, led by [chosen]: it can be new, or used too long ago to be among them. */
private fun setupWorkspaces(recent: List<WorkspaceInfo>, chosen: String): List<WorkspaceInfo> {
    val folders = recent.distinctBy { it.path.trimTrailingSeparators() }
    if (chosen.isBlank()) return folders.take(MAX_SETUP_WORKSPACES)
    val first = folders.firstOrNull { it.path.trimTrailingSeparators() == chosen.trimTrailingSeparators() }
        ?: WorkspaceInfo(path = chosen, name = chosen.pathName())
    return (listOf(first) + (folders - first)).take(MAX_SETUP_WORKSPACES)
}

private const val MAX_SETUP_WORKSPACES = 8

@Composable
private fun SetupPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalGrawdPalette.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) palette.accentSoft else palette.pill)
            .selectable(selected = selected, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) palette.accent else palette.textPrimary,
        )
    }
}

private fun formatRelativeTime(raw: String, s: AppStrings): String {
    val instant = parseInstant(raw) ?: return raw.take(10)
    val mins = ChronoUnit.MINUTES.between(instant, Instant.now()).coerceAtLeast(0)
    return s.relativeTime(mins)
}
