package com.tunjayoff.grawd.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.DirectoryBrowseResponse
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.ModelInfo
import com.tunjayoff.grawd.data.WorkspaceInfo
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.buildPathBreadcrumbs
import com.tunjayoff.grawd.util.pathName
import com.tunjayoff.grawd.util.shortenHome
import com.tunjayoff.grawd.util.trimTrailingSeparators
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class SetupPage { OVERVIEW, FOLDERS, BROWSER, MODEL, MODE }

/** Everything a new session needs, on one sheet: each choice opens in place and leads back to the overview. */
@Composable
fun NewSessionSheet(
    repo: GrawdRepository,
    workspaces: List<WorkspaceInfo>,
    models: List<ModelInfo>,
    selectedCwd: String,
    selectedModel: String,
    selectedMode: String,
    prompt: String,
    canStart: Boolean,
    onSelectCwd: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectMode: (String) -> Unit,
    onStart: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalStrings.current
    val alwaysProceed by repo.alwaysProceed.collectAsState()
    LaunchedEffect(repo) {
        repo.refreshWorkspaces()
        repo.refreshStatus(forceUsage = false)
    }
    // A tap on a folder must not reorder the list under the finger; one from the browser has to appear in it
    var leadingCwd by remember { mutableStateOf(selectedCwd) }

    PagedSheet(start = SetupPage.OVERVIEW, onDismiss = onDismiss) { page, goTo ->
        val goBack = { goTo(SetupPage.OVERVIEW) }
        when (page) {
            SetupPage.OVERVIEW, SetupPage.FOLDERS -> SheetPage {
                SheetHeader(s.newSession)
                SheetLabel(s.workspace)
                FolderGroup(
                    folders = remember(workspaces, leadingCwd) { recentFolders(workspaces, leadingCwd, FOLDERS_IN_OVERVIEW) },
                    selectedCwd = selectedCwd,
                    onSelect = onSelectCwd,
                    onBrowse = { goTo(SetupPage.BROWSER) },
                )
                SheetLabel(s.modelAndMode)
                SheetGroup {
                    val model = remember(models, selectedModel) { modelLabel(models, selectedModel) }
                    SheetRow(
                        icon = Icons.Rounded.AutoAwesome,
                        title = model.first.ifBlank { s.defaultModel },
                        trailing = s.effortLabel(model.second),
                        onClick = { goTo(SetupPage.MODEL) }.takeIf { models.isNotEmpty() },
                    )
                    SheetRowDivider()
                    val mode = GrawdRepository.DEFAULT_MODES.first { it.id == selectedMode }
                    SheetRow(
                        icon = modeIcon(mode.id),
                        title = s.modeName(mode.id, mode.name),
                        subtitle = s.modeDescription(mode.id, mode.description),
                        isWarning = mode.id == BYPASS_MODE,
                        onClick = { goTo(SetupPage.MODE) },
                    )
                }
                if (prompt.isNotBlank()) {
                    Text(
                        text = "“$prompt”",
                        fontSize = 14.sp,
                        color = LocalGrawdPalette.current.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                SheetButton(
                    text = if (prompt.isBlank()) s.openSession else s.startSession,
                    enabled = canStart && selectedCwd.isNotBlank(),
                    onClick = onStart,
                )
            }

            SetupPage.BROWSER -> FolderBrowser(
                repo = repo,
                startIn = selectedCwd,
                onBack = goBack,
                onUse = {
                    leadingCwd = it
                    onSelectCwd(it)
                    goBack()
                },
            )

            SetupPage.MODEL -> SheetPage {
                SheetHeader(s.model, onBack = goBack)
                ModelEffortList(models, selectedModel, onSelectModel, onDone = goBack)
            }

            SetupPage.MODE -> SheetPage {
                SheetHeader(s.executionMode, onBack = goBack)
                ModeList(GrawdRepository.DEFAULT_MODES, selectedMode, alwaysProceed) {
                    onSelectMode(it)
                    goBack()
                }
            }
        }
    }
}

/** Only the folder of a new session: the recent ones, or any other on the PC. */
@Composable
fun FolderPickerSheet(
    repo: GrawdRepository,
    workspaces: List<WorkspaceInfo>,
    selectedCwd: String,
    onSelectCwd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(repo) { repo.refreshWorkspaces() }
    PagedSheet(start = SetupPage.FOLDERS, onDismiss = onDismiss) { page, goTo ->
        if (page == SetupPage.BROWSER) {
            FolderBrowser(repo, startIn = selectedCwd, onBack = { goTo(SetupPage.FOLDERS) }, onUse = onSelectCwd)
        } else {
            SheetPage {
                SheetHeader(LocalStrings.current.chooseFolder)
                FolderGroup(
                    folders = remember(workspaces) { recentFolders(workspaces, selectedCwd, FOLDERS_IN_PICKER) },
                    selectedCwd = selectedCwd,
                    onSelect = onSelectCwd,
                    onBrowse = { goTo(SetupPage.BROWSER) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PagedSheet(
    start: SetupPage,
    onDismiss: () -> Unit,
    content: @Composable (page: SetupPage, goTo: (SetupPage) -> Unit) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(start) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalGrawdPalette.current.canvas,
        // The sheet would take Back for itself and close from every page
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        BackHandler {
            if (page != start) page = start
            else scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
        }
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val direction = if (targetState == start) -1 else 1
                (fadeIn(tween(180, delayMillis = 40)) + slideInHorizontally(tween(220)) { direction * it / 10 })
                    .togetherWith(fadeOut(tween(90)))
                    .using(SizeTransform(clip = false))
            },
            label = "page",
        ) { shown -> content(shown) { page = it } }
    }
}

@Composable
private fun SheetPage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun SheetLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        color = LocalGrawdPalette.current.textSecondary,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp).semantics { heading() },
    )
}

@Composable
private fun SheetButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalGrawdPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .height(50.dp)
            .clip(RoundedCornerShape(25.dp))
            .background(if (enabled) palette.textPrimary else palette.pill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) palette.chrome else palette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}

@Composable
private fun FolderGroup(
    folders: List<WorkspaceInfo>,
    selectedCwd: String,
    onSelect: (String) -> Unit,
    onBrowse: () -> Unit,
) {
    val s = LocalStrings.current
    SheetGroup {
        folders.forEach { folder ->
            val path = folder.path.shortenHome()
            SheetRow(
                icon = if (path == "~") Icons.Rounded.Home else Icons.Rounded.Folder,
                title = if (path == "~") s.homeFolder else folder.name.ifBlank { folder.path.pathName() },
                subtitle = path,
                subtitleOverflow = TextOverflow.StartEllipsis, // The end is what tells two paths apart
                isSelected = folder.path.trimTrailingSeparators() == selectedCwd.trimTrailingSeparators(),
                isChoice = true,
                onClick = { onSelect(folder.path) },
            )
            SheetRowDivider()
        }
        SheetRow(icon = Icons.Rounded.Search, title = s.browsePc, onClick = onBrowse)
    }
}

/** The recent folders, led by [chosen]: it can be new, or used too long ago to be among them. */
private fun recentFolders(recent: List<WorkspaceInfo>, chosen: String, count: Int): List<WorkspaceInfo> {
    val folders = recent.distinctBy { it.path.trimTrailingSeparators() }
    if (chosen.isBlank()) return folders.take(count)
    val first = folders.firstOrNull { it.path.trimTrailingSeparators() == chosen.trimTrailingSeparators() }
        ?: WorkspaceInfo(path = chosen, name = chosen.pathName())
    return (listOf(first) + (folders - first)).take(count)
}

private const val FOLDERS_IN_OVERVIEW = 4
private const val FOLDERS_IN_PICKER = 8

/** Walks through the folders of the PC, and creates new ones. */
@Composable
private fun FolderBrowser(repo: GrawdRepository, startIn: String, onBack: () -> Unit, onUse: (String) -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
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
                        onUse(created.path)
                    }
                }
                .onFailure { err ->
                    creatingBusy = false
                    folderError = s.errorText(err)
                }
        }
    }

    LaunchedEffect(openAttempt) {
        if (dirState == null) {
            loadingDir = true
            folderError = null
            runCatching { repo.browseDirectories(startIn) }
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

    SheetPage {
        SheetHeader(s.chooseFolder, onBack = onBack) {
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

            Box(modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 380.dp)) {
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
                            onUse(ds.current)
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
    }
}
