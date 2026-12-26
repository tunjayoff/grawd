package com.tunjayoff.grawd.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ArtifactInfo
import com.tunjayoff.grawd.data.BackgroundTaskInfo
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.PlanEntry
import com.tunjayoff.grawd.data.SessionActions
import com.tunjayoff.grawd.data.StopTarget
import com.tunjayoff.grawd.data.SubagentSummary
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class OverviewTab(val label: String) {
    TASKS("Tasks"),
    PLAN("Plan"),
    AGENTS("Agents"),
    FILES("Files"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionOverviewSheet(
    repo: GrawdRepository,
    cwd: String,
    backgroundTasks: List<BackgroundTaskInfo>,
    plan: List<PlanEntry>,
    subagents: List<SubagentSummary>,
    artifacts: List<ArtifactInfo>,
    initialTab: OverviewTab? = null,
    onOpenSubagent: (String) -> Unit,
    onOpenArtifact: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Whether something is running that can be stopped, tells the session; how, its [actions]. */
    actions: SessionActions = SessionActions(),
    isRunning: Boolean = false,
    stop: suspend (StopTarget) -> Unit = {},
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    fun tabLabel(tab: OverviewTab): String = when (tab) {
        OverviewTab.TASKS -> s.tasks
        OverviewTab.PLAN -> s.plan
        OverviewTab.AGENTS -> s.agents
        OverviewTab.FILES -> s.files
    }

    // What the user has asked for is shown even if it is empty: another tab in its place would be confusing
    val availableTabs = remember(backgroundTasks, plan, subagents, artifacts, initialTab) {
        buildList {
            if (backgroundTasks.isNotEmpty() || initialTab == OverviewTab.TASKS) add(OverviewTab.TASKS)
            if (plan.isNotEmpty()) add(OverviewTab.PLAN)
            if (subagents.isNotEmpty() || initialTab == OverviewTab.AGENTS) add(OverviewTab.AGENTS)
            if (artifacts.isNotEmpty() || initialTab == OverviewTab.FILES) add(OverviewTab.FILES)
        }
    }

    val defaultTab = remember(availableTabs, initialTab, backgroundTasks, plan, subagents) {
        if (initialTab != null && initialTab in availableTabs) {
            initialTab
        } else {
            when {
                backgroundTasks.any { it.status == "running" } -> OverviewTab.TASKS
                plan.isNotEmpty() -> OverviewTab.PLAN
                subagents.any { !it.killed } -> OverviewTab.AGENTS
                availableTabs.isNotEmpty() -> availableTabs.first()
                else -> OverviewTab.TASKS
            }
        }
    }

    var selectedTab by remember(defaultTab) { mutableStateOf(defaultTab) }
    var inspectedTask by remember { mutableStateOf<BackgroundTaskInfo?>(null) }
    var stopRequest by remember { mutableStateOf<StopRequest?>(null) }
    val isAnythingAtWork = isRunning || backgroundTasks.any { it.isRunning } || subagents.any { it.isAtWork }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
        // The sheet would take Back for itself and close from the details as well
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        BackHandler {
            if (inspectedTask != null) inspectedTask = null
            else scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
        }
        val currentTask = inspectedTask
        if (currentTask != null) {
            // Live task detail drill-down (Command + Live stdout log + Refresh)
            val refreshed = backgroundTasks.firstOrNull { it.id == currentTask.id } ?: currentTask
            TaskDetailDrillView(
                repo = repo,
                cwd = cwd,
                task = refreshed,
                onBack = { inspectedTask = null },
                onStop = if (!actions.canStopEach || !refreshed.isRunning || !refreshed.isCommand) null else {
                    { stopRequest = StopRequest(StopTarget.Task(refreshed.id), refreshed.title.ifBlank { refreshed.shortId }) }
                },
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 26.dp),
            ) {
                // Clean segmented tab bar (only populated tabs shown; single tab shows clean title)
                if (availableTabs.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        availableTabs.forEach { tab ->
                            val active = tab == selectedTab
                            val badge = when (tab) {
                                OverviewTab.TASKS -> {
                                    val r = backgroundTasks.count { it.status == "running" }
                                    if (r > 0) "$r" else "${backgroundTasks.size}"
                                }
                                OverviewTab.PLAN -> {
                                    val d = plan.count { it.status == "completed" || it.status == "done" }
                                    "$d/${plan.size}"
                                }
                                OverviewTab.AGENTS -> {
                                    val r = subagents.count { it.isAtWork }
                                    if (r > 0) "$r" else "${subagents.size}"
                                }
                                OverviewTab.FILES -> "${artifacts.size}"
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (active) palette.textPrimary else palette.surface)
                                    .clickable { selectedTab = tab }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = tabLabel(tab),
                                    fontSize = 13.5.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) palette.chrome else palette.textPrimary,
                                )
                                Text(
                                    text = badge,
                                    fontSize = 12.sp,
                                    color = if (active) palette.chrome.copy(alpha = 0.72f) else palette.textMuted,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                } else {
                    Text(
                        text = availableTabs.firstOrNull()?.let { tabLabel(it) } ?: s.session,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                }

                when (selectedTab) {
                    OverviewTab.TASKS -> BackgroundTasksTabContent(
                        tasks = backgroundTasks,
                        onInspect = { inspectedTask = it },
                    )
                    OverviewTab.PLAN -> PlanTabContent(entries = plan)
                    OverviewTab.AGENTS -> AgentsTabContent(
                        subagents = subagents,
                        onOpenSubagent = onOpenSubagent,
                        onStop = if (!actions.canStopEach) null else {
                            { sub -> stopRequest = StopRequest(StopTarget.Agent(sub.id), sub.title) }
                        },
                    )
                    OverviewTab.FILES -> FilesTabContent(
                        artifacts = artifacts,
                        onOpenArtifact = onOpenArtifact,
                    )
                }

                val showsWork = selectedTab == OverviewTab.TASKS || selectedTab == OverviewTab.AGENTS
                if (actions.canStopAll && isAnythingAtWork && showsWork) {
                    StopAllFooter(onClick = { stopRequest = StopRequest(StopTarget.Everything) })
                }
            }
        }
    }

    stopRequest?.let { request ->
        StopDialog(request = request, stop = stop, onDismiss = { stopRequest = null })
    }
}

/** An agent of the phone can only stop everything together, so what that means stands right below. */
@Composable
private fun StopAllFooter(onClick: () -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        TextButton(onClick = onClick) {
            Text(s.stopAll, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.rose)
        }
        Text(
            text = s.stopAllBody,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = palette.textMuted,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

@Composable
private fun BackgroundTasksTabContent(
    tasks: List<BackgroundTaskInfo>,
    onInspect: (BackgroundTaskInfo) -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val runningTasks = remember(tasks) { tasks.filter { it.status == "running" } }
    val pastTasks = remember(tasks) { tasks.filter { it.status != "running" } }
    var pastExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (runningTasks.isNotEmpty()) {
            itemsIndexed(runningTasks, key = { _, t -> "run-${t.id}" }) { idx, task ->
                OverviewTaskRow(
                    task = task,
                    isFirst = idx == 0,
                    isLast = idx == runningTasks.lastIndex,
                    onClick = { onInspect(task) },
                )
            }
        } else {
            item(key = "bg-none") {
                Text(
                    text = s.noBackgroundTasks,
                    fontSize = 14.sp,
                    color = palette.textMuted,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                )
            }
        }

        if (pastTasks.isNotEmpty()) {
            item(key = "bg-past-toggle") {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { pastExpanded = !pastExpanded }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = s.completedCount(pastTasks.size),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textSecondary,
                    )
                    Icon(
                        imageVector = if (pastExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = palette.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (pastExpanded) {
                itemsIndexed(pastTasks, key = { _, t -> "past-${t.id}" }) { idx, task ->
                    OverviewTaskRow(
                        task = task,
                        isFirst = idx == 0,
                        isLast = idx == pastTasks.lastIndex,
                        onClick = { onInspect(task) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewTaskRow(
    task: BackgroundTaskInfo,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val running = task.status == "running"
    val failed = task.status == "failed"
    val topR = if (isFirst) 18.dp else 4.dp
    val botR = if (isLast) 18.dp else 4.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = topR, topEnd = topR, bottomStart = botR, bottomEnd = botR))
            .background(palette.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(
                    when {
                        running -> palette.amber
                        failed -> palette.rose
                        task.status == "completed" -> palette.emerald
                        else -> palette.textMuted
                    }
                ),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = task.title.ifBlank { task.shortId },
                fontSize = 15.sp,
                color = if (running) palette.textPrimary else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val statusText = when (task.status) {
                "running" -> s.running
                "completed" -> s.done
                "failed" -> s.exitCodeLabel(task.exitCode ?: 1)
                else -> s.stopped
            }
            Text(
                text = "${task.shortId} · $statusText",
                fontSize = 12.5.sp,
                color = if (running) palette.amber else palette.textMuted,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun TaskDetailDrillView(
    repo: GrawdRepository,
    cwd: String,
    task: BackgroundTaskInfo,
    onBack: () -> Unit,
    /** Null while there is nothing that could be stopped from here. */
    onStop: (() -> Unit)? = null,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var logText by remember(task.id) { mutableStateOf<String?>(null) }
    var logError by remember(task.id) { mutableStateOf<String?>(null) }
    var loading by remember(task.id) { mutableStateOf(true) }
    var reloadNonce by remember(task.id) { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1400)
            copied = false
        }
    }

    LaunchedEffect(task.id, task.logPath, reloadNonce) {
        loading = true
        if (task.logPath.isBlank()) {
            logText = ""
            loading = false
        } else {
            try {
                logText = decodeTail(repo.api.readFileTail(task.logPath, cwd, MAX_LOG_BYTES))
                logError = null
            } catch (e: IOException) {
                logError = s.errorText(e)
            }
            loading = false
        }
    }

    val logLines = remember(logText) { logText?.takeLast(MAX_LOG_CHARS)?.trimEnd()?.ifEmpty { null }?.let(::CodeLines) }

    val running = task.status == "running"
    val statusText = when (task.status) {
        "running" -> s.running
        "completed" -> s.done
        "failed" -> s.exitCodeLabel(task.exitCode ?: 1)
        else -> s.stopped
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 26.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = s.back, tint = palette.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.title.ifBlank { task.shortId },
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${task.shortId} · $statusText",
                    fontSize = 12.5.sp,
                    color = if (running) palette.amber else palette.textSecondary,
                )
            }
            IconButton(onClick = { reloadNonce++ }) {
                Icon(Icons.Rounded.Refresh, contentDescription = s.refreshLog, tint = palette.textSecondary, modifier = Modifier.size(19.dp))
            }
            if (task.command.isNotBlank() || !logText.isNullOrBlank()) {
                IconButton(onClick = {
                    val toCopy = if (!logText.isNullOrBlank()) logText!! else task.command
                    clipboard.setText(AnnotatedString(toCopy))
                    copied = true
                }) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = s.copy,
                        tint = if (copied) palette.emerald else palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = palette.border.copy(alpha = 0.5f))

        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        ) {
            if (task.command.isNotBlank()) item(key = "command") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 14.dp)) {
                    Text(s.command, fontSize = 12.5.sp, color = palette.textMuted)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.codeBg)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = task.command,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = palette.textPrimary,
                        )
                    }
                }
            }

            item(key = "output-label") {
                Text(s.output, fontSize = 12.5.sp, color = palette.textMuted, modifier = Modifier.padding(bottom = 6.dp))
            }
            when {
                loading -> item(key = "loading") {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = palette.accent)
                    }
                }
                logError != null -> item(key = "error") {
                    Text(logError.orEmpty(), fontSize = 13.5.sp, color = palette.rose)
                }
                logLines == null -> item(key = "empty") {
                    Text(
                        text = if (running) s.noStdoutWhileRunning else s.noCapturedOutput,
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = palette.textSecondary,
                    )
                }
                else -> wrappedLines(logLines, key = "log") { index ->
                    panelSlice(index == 0, index == logLines.lines.lastIndex, palette.codeBg, border = Color.Transparent)
                }
            }
        }

        if (onStop != null) {
            TextButton(onClick = onStop, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(s.stop, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.rose)
            }
        }
    }
}

private const val MAX_LOG_CHARS = 12_000

/** Enough for [MAX_LOG_CHARS] of any text. */
private const val MAX_LOG_BYTES = 4 * MAX_LOG_CHARS

/** The cut may have gone through the middle of a character. */
private fun decodeTail(bytes: ByteArray): String {
    val start = bytes.indexOfFirst { it.toInt() and 0xC0 != 0x80 }.coerceAtLeast(0)
    return bytes.decodeToString(startIndex = start)
}

@Composable
private fun PlanTabContent(entries: List<PlanEntry>) {
    val palette = LocalGrawdPalette.current
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp),
        contentPadding = PaddingValues(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(entries) { step ->
            val done = step.status == "completed" || step.status == "done"
            val inProg = step.status == "in_progress"
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (inProg) {
                    Box(modifier = Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(palette.accent))
                    }
                } else {
                    Icon(
                        imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (done) palette.emerald else palette.textMuted,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Text(
                    text = step.content,
                    fontSize = 15.sp,
                    color = if (done) palette.textSecondary else palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun AgentsTabContent(
    subagents: List<SubagentSummary>,
    onOpenSubagent: (String) -> Unit,
    onStop: ((SubagentSummary) -> Unit)?,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val activeSubs = remember(subagents) { subagents.filter { it.isAtWork } }
    val pastSubs = remember(subagents) { subagents.filterNot { it.isAtWork } }
    var pastExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (activeSubs.isNotEmpty()) {
            itemsIndexed(activeSubs, key = { _, s -> "act-${s.id}" }) { idx, sub ->
                OverviewAgentRow(
                    sub = sub,
                    isFirst = idx == 0,
                    isLast = idx == activeSubs.lastIndex,
                    onClick = { onOpenSubagent(sub.id) },
                    onStop = onStop?.let { stop -> { stop(sub) } },
                )
            }
        } else {
            item(key = "ag-none") {
                Text(
                    text = s.noActiveSubagents,
                    fontSize = 14.sp,
                    color = palette.textMuted,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                )
            }
        }

        if (pastSubs.isNotEmpty()) {
            item(key = "ag-past-toggle") {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { pastExpanded = !pastExpanded }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = s.pastSubagentsCount(pastSubs.size),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textSecondary,
                    )
                    Icon(
                        imageVector = if (pastExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = palette.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (pastExpanded) {
                itemsIndexed(pastSubs, key = { _, s -> "past-${s.id}" }) { idx, sub ->
                    OverviewAgentRow(
                        sub = sub,
                        isFirst = idx == 0,
                        isLast = idx == pastSubs.lastIndex,
                        onClick = { onOpenSubagent(sub.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewAgentRow(
    sub: SubagentSummary,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
    onStop: (() -> Unit)? = null,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val running = sub.isAtWork
    val topR = if (isFirst) 18.dp else 4.dp
    val botR = if (isLast) 18.dp else 4.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = topR, topEnd = topR, bottomStart = botR, bottomEnd = botR))
            .background(palette.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (running) palette.emerald else palette.textMuted),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = sub.title,
                fontSize = 15.sp,
                color = if (running) palette.textPrimary else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val statusLabel = when {
                running -> s.running
                sub.isStopped -> s.stopped
                else -> s.done
            }
            Text(
                text = "${sub.agentName} · ${s.stepsCount(sub.stepCount)} · $statusLabel",
                fontSize = 12.5.sp,
                color = palette.textMuted,
            )
        }
        if (onStop != null) {
            IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.Stop, contentDescription = s.stopSubject(sub.title), tint = palette.rose, modifier = Modifier.size(19.dp))
            }
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun FilesTabContent(
    artifacts: List<ArtifactInfo>,
    onOpenArtifact: (String) -> Unit,
) {
    val palette = LocalGrawdPalette.current
    if (artifacts.isEmpty()) {
        Text(
            text = LocalStrings.current.noArtifacts,
            fontSize = 14.sp,
            color = palette.textMuted,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
        )
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        itemsIndexed(artifacts, key = { _, a -> a.path }) { idx, art ->
            val topR = if (idx == 0) 18.dp else 4.dp
            val botR = if (idx == artifacts.lastIndex) 18.dp else 4.dp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = topR, topEnd = topR, bottomStart = botR, bottomEnd = botR))
                    .background(palette.surface)
                    .clickable { onOpenArtifact(art.path) }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.Difference, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(art.name, fontSize = 15.sp, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${(art.size / 1024).coerceAtLeast(1)} KB", fontSize = 12.sp, color = palette.textMuted)
                }
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}
