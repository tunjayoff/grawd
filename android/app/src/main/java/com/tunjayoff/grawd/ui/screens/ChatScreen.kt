package com.tunjayoff.grawd.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tunjayoff.grawd.data.ActiveChatState
import com.tunjayoff.grawd.data.ApiClient
import com.tunjayoff.grawd.data.ChatMessage
import com.tunjayoff.grawd.data.EarlierMessages
import com.tunjayoff.grawd.data.ForkedFrom
import com.tunjayoff.grawd.data.GitSummary
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.LOCAL_ID_PREFIX
import com.tunjayoff.grawd.data.RenameResponse
import com.tunjayoff.grawd.data.RewindScope
import com.tunjayoff.grawd.data.SlashCommandInfo
import com.tunjayoff.grawd.data.TerminalPanel
import com.tunjayoff.grawd.data.ToolCallItem
import com.tunjayoff.grawd.data.WorkspaceFile
import com.tunjayoff.grawd.ui.components.ActivityImageStrip
import com.tunjayoff.grawd.ui.components.ActivityInspectorSheet
import com.tunjayoff.grawd.ui.components.ChatComposer
import com.tunjayoff.grawd.ui.components.ChatDrafts
import com.tunjayoff.grawd.ui.components.ChatSearch
import com.tunjayoff.grawd.ui.components.ChatSearchBar
import com.tunjayoff.grawd.ui.components.CircleIconPill
import com.tunjayoff.grawd.ui.components.CodeLines
import com.tunjayoff.grawd.ui.components.ErrorBanner
import com.tunjayoff.grawd.ui.components.FilePreviewSheet
import com.tunjayoff.grawd.ui.components.MarkdownCache
import com.tunjayoff.grawd.ui.components.MarkdownView
import com.tunjayoff.grawd.ui.components.ModePickerSheet
import com.tunjayoff.grawd.ui.components.ModelEffortPickerSheet
import com.tunjayoff.grawd.ui.components.OverviewTab
import com.tunjayoff.grawd.ui.components.PermissionDockPanel
import com.tunjayoff.grawd.ui.components.QuestionDockPanel
import com.tunjayoff.grawd.ui.components.RenameDialog
import com.tunjayoff.grawd.ui.components.RewindSheet
import com.tunjayoff.grawd.ui.components.SessionOverviewSheet
import com.tunjayoff.grawd.ui.components.TerminalAttachmentsPill
import com.tunjayoff.grawd.ui.components.TerminalMovedBanner
import com.tunjayoff.grawd.ui.components.TerminalPanelBanner
import com.tunjayoff.grawd.ui.components.TerminalScreenSheet
import com.tunjayoff.grawd.ui.components.SheetCommand
import com.tunjayoff.grawd.ui.components.StreamingMarkdownView
import com.tunjayoff.grawd.ui.components.UsageBottomSheet
import com.tunjayoff.grawd.ui.components.ContextRingButton
import com.tunjayoff.grawd.ui.components.contextPercent
import com.tunjayoff.grawd.ui.components.codeLines
import com.tunjayoff.grawd.ui.components.extractActivityImages
import com.tunjayoff.grawd.ui.components.rememberCodePanel
import com.tunjayoff.grawd.ui.components.rememberDictation
import com.tunjayoff.grawd.ui.components.rememberPhotoAttacher
import com.tunjayoff.grawd.ui.theme.AppStrings
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.pathName
import com.tunjayoff.grawd.util.showNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.IOException

@Immutable
private sealed interface DisplayItem {
    val key: String

    data class User(
        override val key: String,
        /** What the workstation calls the message; [key] may differ from it. */
        val messageId: String,
        val text: String,
        val imageCount: Int,
        val attachments: List<String>,
    ) : DisplayItem
    data class SystemNote(override val key: String, val text: String) : DisplayItem
    data class ActivityGroup(
        override val key: String,
        val messageIds: List<String>,
        val toolCalls: List<ToolCallItem>,
        val thoughts: List<String>,
    ) : DisplayItem
    data class AnsweredQuestions(
        override val key: String,
        val pairs: List<com.tunjayoff.grawd.data.QaPairItem>,
    ) : DisplayItem
    data class AssistantReply(override val key: String, val messageId: String, val text: String) : DisplayItem

    /** Whether this shows the text of the message. */
    fun shows(messageId: String): Boolean = when (this) {
        is User -> this.messageId == messageId
        is AssistantReply -> this.messageId == messageId
        else -> false
    }
}

private fun activityKey(firstMessageId: String) = "act-$firstMessageId"

private fun buildDisplayItems(messages: List<ChatMessage>): List<DisplayItem> {
    val out = mutableListOf<DisplayItem>()
    val pendingTools = mutableListOf<ToolCallItem>()
    val pendingThoughts = mutableListOf<String>()
    val groupIds = mutableListOf<String>()
    val usedKeys = HashMap<String, Int>()

    // Positions must not be part of a key: a long session loses its oldest messages, which moves all the others up
    fun unique(key: String): String {
        val count = usedKeys.merge(key, 1, Int::plus)
        return if (count == 1) key else "$key#$count"
    }

    fun flushActivity() {
        if (pendingTools.isNotEmpty() || pendingThoughts.isNotEmpty()) {
            out.add(
                DisplayItem.ActivityGroup(
                    key = unique(activityKey(groupIds.first())),
                    messageIds = groupIds.toList(),
                    toolCalls = pendingTools.toList(),
                    thoughts = pendingThoughts.toList(),
                )
            )
            pendingTools.clear()
            pendingThoughts.clear()
            groupIds.clear()
        }
    }

    for (msg in messages) {
        when (msg.role) {
            "user" -> {
                flushActivity()
                out.add(DisplayItem.User(unique(msg.id), msg.id, msg.text, msg.imageCount, msg.attachments))
            }
            "system" -> {
                flushActivity()
                out.add(DisplayItem.SystemNote(unique(msg.id), msg.text))
            }
            else -> {
                if (msg.thinking.isNotBlank()) {
                    groupIds.add(msg.id)
                    pendingThoughts.add(msg.thinking)
                }
                if (msg.toolCalls.isNotEmpty()) {
                    val answeredQa = msg.toolCalls.filter { it.name == "ask_question" && it.qaPairs.isNotEmpty() }
                    val regularTools = msg.toolCalls.filterNot { it.name == "ask_question" && it.qaPairs.isNotEmpty() }
                    if (regularTools.isNotEmpty()) {
                        if (groupIds.lastOrNull() != msg.id) groupIds.add(msg.id)
                        pendingTools.addAll(regularTools)
                    }
                    if (answeredQa.isNotEmpty()) {
                        flushActivity()
                        answeredQa.forEach { tc ->
                            out.add(DisplayItem.AnsweredQuestions(unique("qa-${msg.id}-${tc.id}"), tc.qaPairs))
                        }
                    }
                }
                if (msg.text.isNotBlank()) {
                    flushActivity()
                    out.add(DisplayItem.AssistantReply(unique("reply-${msg.id}"), msg.id, msg.text))
                }
            }
        }
    }
    flushActivity()
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    repo: GrawdRepository,
    deferMessageList: Boolean = false,
    onBack: () -> Unit,
    /** For a session that this one leads to: a subagent, a fork or the session it was forked from. */
    onOpenRelated: (String) -> Unit = {},
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val chat by repo.activeChat.collectAsState()
    val usage by repo.usage.collectAsState()
    val isRefreshingUsage by repo.isRefreshingUsage.collectAsState()
    val pendingPermissions by repo.pendingPermissions.collectAsState()
    val respondingPermissionIds by repo.respondingPermissionIds.collectAsState()
    val answeringQuestionIds by repo.answeringQuestionIds.collectAsState()
    val unsentDrafts by repo.unsentDrafts.collectAsState()
    val alwaysProceed by repo.alwaysProceed.collectAsState()
    val state = chat ?: return
    val permissions = remember(pendingPermissions, state.sessionId) {
        pendingPermissions.filter { it.sessionId == state.sessionId }
    }

    val dismissKeyboard = remember(focusManager, keyboardController) {
        {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            Unit
        }
    }

    val drafts = viewModel<ChatDrafts>()
    val draft = drafts.of(state.sessionId)
    LaunchedEffect(draft, unsentDrafts) {
        draft.putBack(repo.takeUnsentDrafts(state.sessionId))
    }
    val attachPhoto = rememberPhotoAttacher(draft)
    val dictate = rememberDictation(draft, repo.settings.language.collectAsState().value)

    val searchFiles: suspend (String) -> List<WorkspaceFile>? = remember(repo, state.sessionId) {
        { query -> repo.searchFiles(state.sessionId, query) }
    }

    var showModelSheet by remember { mutableStateOf(false) }
    var showModeSheet by remember { mutableStateOf(false) }
    var showUsageSheet by remember { mutableStateOf(false) }
    var showGitSheet by remember(state.sessionId) { mutableStateOf(false) }
    var overviewSheetTab by remember { mutableStateOf<OverviewTab?>(null) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showCloseTabConfirm by remember { mutableStateOf(false) }
    var renaming by remember(state.sessionId) { mutableStateOf<Renaming?>(null) }
    var inspectedActivity by remember { mutableStateOf<DisplayItem.ActivityGroup?>(null) }
    var previewFilePath by remember { mutableStateOf<String?>(null) }
    var showTerminal by remember(state.sessionId) { mutableStateOf(false) }
    var isClosingPanel by remember(state.sessionId) { mutableStateOf(false) }
    var rewindTarget by remember(state.sessionId) { mutableStateOf<DisplayItem.User?>(null) }

    // Never allow Android WindowFocus restoration to auto-reopen IME when closing any sheet/overlay
    val anyOverlayOpen = showModelSheet || showModeSheet || showUsageSheet || showGitSheet ||
        overviewSheetTab != null || showMoreMenu || renaming != null ||
        inspectedActivity != null || previewFilePath != null || showTerminal || rewindTarget != null
    LaunchedEffect(anyOverlayOpen) {
        dismissKeyboard()
    }

    // Always the same instance: messages that are given another one would have to be composed again
    val openLink: (String) -> Unit = remember(context, dismissKeyboard) {
        { target: String ->
            dismissKeyboard()
            if (target.startsWith("http://") || target.startsWith("https://")) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, target.toUri())) }
            } else {
                previewFilePath = target
            }
        }
    }

    val displayItems = remember(state.earlier.messages, state.messages) {
        buildDisplayItems(state.earlier.messages + state.messages)
    }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (displayItems.size).coerceAtLeast(0),
    )
    val tail = remember(state.sessionId) { Tail() }
    val nearBottomPx = with(LocalDensity.current) { NEAR_BOTTOM.toPx() }
    val isAwayFromEnd by remember(tail, nearBottomPx) {
        derivedStateOf { !tail.isCatchingUp && !listState.layoutInfo.isNearEnd(nearBottomPx) }
    }

    // Uses the time until the chat has slid in to format the messages it is going to show first
    var isPrepared by remember(state.sessionId) { mutableStateOf(false) }
    LaunchedEffect(state.sessionId, state.isLoading, displayItems.isEmpty(), palette) {
        if (state.isLoading && displayItems.isEmpty()) return@LaunchedEffect
        val latestReplies = displayItems.takeLast(PREPARED_ITEMS).filterIsInstance<DisplayItem.AssistantReply>()
        MarkdownCache.warmUp(latestReplies.map { it.text }, palette)
        isPrepared = true
    }
    val showsList = isPrepared && !deferMessageList

    val search = rememberSaveable(state.sessionId, saver = ChatSearch.Saver) { ChatSearch() }
    BackHandler(enabled = search.isOpen) { search.close() }

    // Something else may take its place at the bottom
    val showsComposer = permissions.isEmpty() && !state.isArchived && state.pendingQuestion == null && !search.isOpen

    var didInitialScroll by remember(state.sessionId) { mutableStateOf(false) }
    LaunchedEffect(state.sessionId, state.isLoading, displayItems.size, showsList) {
        if (showsList && !didInitialScroll && !state.isLoading) {
            if (displayItems.isNotEmpty()) {
                if (listState.layoutInfo.totalItemsCount == 0) {
                    withFrameNanos {}
                }
                val total = listState.layoutInfo.totalItemsCount.coerceAtLeast(displayItems.size)
                if (total > 0) listState.scrollToItem(total - 1)
            }
            didInitialScroll = true
        }
    }

    val firstIndex = (if (state.forkedFrom != null) 1 else 0) + (if (state.hasMoreEarlier) 1 else 0)
    HoldPlace(listState, displayItems, firstIndex)
    val foundMessageId = ShowMatch(search, repo, state.sessionId, listState, displayItems, firstIndex, isListReady = didInitialScroll)
    if (didInitialScroll && state.hasMoreEarlier && state.earlier.status == EarlierMessages.Status.IDLE) {
        LaunchedEffect(state.sessionId) {
            withFrameNanos {} // Until then the list still looks like before the page that has just arrived
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == EARLIER_KEY } }.first { it }
            repo.loadEarlierMessages()
        }
    }
    if (didInitialScroll && !search.isOpen) FollowTail(listState, tail, isRunning = state.isRunning, isStreaming = state.isStreaming)
    val listAlpha by animateFloatAsState(
        targetValue = if (didInitialScroll) 1f else 0f,
        animationSpec = if (didInitialScroll) tween(120) else snap(),
        label = "chatListFade",
    )

    val forkingMessageIds by repo.forkingMessageIds.collectAsState()
    val openRelated by rememberUpdatedState(onOpenRelated)
    // Always the same instance, like [openLink]
    val fork: (DisplayItem.User) -> Unit = remember(repo, drafts, state.sessionId, context, s) {
        { message ->
            scope.launch {
                try {
                    val (session, text) = repo.forkSession(state.sessionId, message.messageId) ?: return@launch
                    drafts.of(session.sessionId).reuse(text)
                    context.showNote(s.forkSharesFolder)
                    openRelated(session.sessionId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    repo.showError(state.sessionId, e)
                }
            }
        }
    }

    val rewind: (DisplayItem.User) -> Unit = remember(state.sessionId) { { rewindTarget = it } }
    suspend fun rewindTo(message: DisplayItem.User, scope: RewindScope) {
        val result = repo.rewindSession(state.sessionId, message.messageId, scope)
        draft.reuse(result.text)
        tail.jumps++ // The message was somewhere above, and the end is another one now
        when {
            result.startsNewSession -> context.showNote(if (result.isBoxClear) s.rewoundToStart else s.rewoundToStartBoxNotClear)
            !result.isBoxClear -> context.showNote(s.rewindBoxNotClear)
        }
        rewindTarget = null // Last, because this runs for as long as the sheet is open
    }
    state.terminalMovedTo?.let { next ->
        LaunchedEffect(state.sessionId, next) {
            if (!repo.takeOwnMove(state.sessionId)) return@LaunchedEffect
            // What has been written since the prompt that began the other session is meant for that one, too
            draft.moveTo(drafts.of(next))
            repo.openSession(next)
        }
    }

    val rename: suspend (String) -> RenameResponse = { repo.renameSession(state.sessionId, it) }
    /** Without a dialog, which only opens to say what went wrong. Then the name is still there. */
    fun renameTo(title: String) {
        scope.launch {
            try {
                if (rename(title).isOnlyInGrawd) context.showNote(s.renamedOnlyInGrawd)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                renaming = Renaming(title, s.errorText(e))
            }
        }
    }

    fun closePanel(panel: TerminalPanel) {
        if (isClosingPanel) return
        isClosingPanel = true
        scope.launch {
            try {
                repo.closeTerminalPanel(state.sessionId, panel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                repo.showError(state.sessionId, e)
            } finally {
                isClosingPanel = false
            }
        }
    }

    /** Goes on when the chat is left meanwhile: otherwise the images would be on the PC and still here. */
    fun stageImages() {
        val sessionId = state.sessionId
        scope.launch {
            withContext(NonCancellable) { draft.stageImages { repo.stageAttachments(sessionId, it) } }
        }
    }

    val globalCommands by repo.commands.collectAsState()
    val commands = remember(state.availableCommands, globalCommands, state.actions, s) {
        val offered = state.availableCommands.ifEmpty { globalCommands }
        // Older apps would send it as a prompt, so the workstation does not list it
        if (offered.isEmpty() || !state.actions.canRename) offered else offered + SlashCommandInfo("rename", s.renameCommandHint)
    }
    val contextPct = remember(state.usage, displayItems) {
        contextPercent(state.usage, hasReply = displayItems.any { it is DisplayItem.AssistantReply })
    }

    val statusStrip = remember(state.backgroundTasks, state.subagents, state.plan, state.artifacts, s) { statusStripOf(state, s) }

    val (modelShort, effortShort) = remember(state.currentModelId, state.availableModels) {
        splitModelLabel(
            state.availableModels.firstOrNull { it.modelId == state.currentModelId }?.name
                ?: state.currentModelId.ifBlank { "Neon (High)" }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.chrome)
            .statusBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar — tactile circular buttons + usage ring
            if (search.isOpen) {
                ChatSearchBar(search, onClose = search::close, modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp))
            } else Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures(onTap = { dismissKeyboard() }) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircleIconPill(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = s.back,
                    onClick = onBack,
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .then(
                            if (!state.actions.canRename) Modifier else Modifier.combinedClickable(
                                interactionSource = null,
                                indication = null,
                                onClick = dismissKeyboard,
                                onLongClickLabel = s.renameSession,
                                onLongClick = { renaming = Renaming(state.title) },
                            )
                        ),
                ) {
                    Text(
                        text = state.title.ifBlank { if (state.isLoading) s.loading else s.session },
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val metaParts = buildList {
                        if (state.workspaceName.isNotBlank()) add(state.workspaceName)
                        if (state.git.isRepo && state.git.branch.isNotBlank()) add(state.git.branch)
                        if (state.terminalState == "synced") add(s.terminalLive)
                        else if (state.terminalState == "unbridged") add(s.reopenTab)
                    }
                    if (metaParts.isNotEmpty()) {
                        Text(
                            text = metaParts.joinToString(" · "),
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ContextRingButton(
                        percent = contextPct,
                        width = 48.dp,
                        shape = RoundedCornerShape(
                            topStart = 22.dp,
                            bottomStart = 22.dp,
                            topEnd = 6.dp,
                            bottomEnd = 6.dp,
                        ),
                        onClick = {
                            repo.refreshStatus(forceUsage = true)
                            showUsageSheet = true
                        },
                    )

                    Box {
                        CircleIconPill(
                            icon = Icons.Rounded.MoreVert,
                            contentDescription = s.moreOptions,
                            width = 44.dp,
                            shape = RoundedCornerShape(
                                topStart = 6.dp,
                                bottomStart = 6.dp,
                                topEnd = 22.dp,
                                bottomEnd = 22.dp,
                            ),
                            onClick = { showMoreMenu = true },
                        )
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                        containerColor = palette.surface,
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        if (state.plan.isNotEmpty()) {
                            val doneCount = state.plan.count { it.status == "completed" || it.status == "done" }
                            DropdownMenuItem(
                                text = { Text("${s.plan} ($doneCount/${state.plan.size})", color = palette.textPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = palette.textSecondary) },
                                onClick = {
                                    showMoreMenu = false
                                    overviewSheetTab = OverviewTab.PLAN
                                },
                            )
                        }
                        if (state.backgroundTasks.isNotEmpty()) {
                            val runningBg = state.backgroundTasks.count { it.status == "running" }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = s.tasksCount(runningBg, state.backgroundTasks.size),
                                        color = palette.textPrimary,
                                    )
                                },
                                leadingIcon = { Icon(Icons.Rounded.Terminal, contentDescription = null, tint = if (runningBg > 0) palette.amber else palette.textSecondary) },
                                onClick = {
                                    showMoreMenu = false
                                    overviewSheetTab = OverviewTab.TASKS
                                },
                            )
                        }
                        if (state.subagents.isNotEmpty()) {
                            val runningSubCount = state.subagents.count { it.isAtWork }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = s.agentsCount(runningSubCount, state.subagents.size),
                                        color = palette.textPrimary,
                                    )
                                },
                                leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = palette.textSecondary) },
                                onClick = {
                                    showMoreMenu = false
                                    overviewSheetTab = OverviewTab.AGENTS
                                },
                            )
                        }
                        if (state.artifacts.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text(s.filesCount(state.artifacts.size), color = palette.textPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.Difference, contentDescription = null, tint = palette.textSecondary) },
                                onClick = {
                                    showMoreMenu = false
                                    overviewSheetTab = OverviewTab.FILES
                                },
                            )
                        }
                        if (state.git.isRepo) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (state.git.changedCount > 0) "${s.gitDiff} (${state.git.changedCount})" else s.gitDiff,
                                        color = palette.textPrimary,
                                    )
                                },
                                leadingIcon = { Icon(Icons.Rounded.AccountTree, contentDescription = null, tint = palette.textSecondary) },
                                onClick = {
                                    showMoreMenu = false
                                    showGitSheet = true
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(s.searchInChat, color = palette.textPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textSecondary) },
                            onClick = {
                                showMoreMenu = false
                                search.open()
                            },
                        )
                        if (state.actions.canRename) {
                            DropdownMenuItem(
                                text = { Text(s.rename, color = palette.textPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = palette.textSecondary) },
                                onClick = {
                                    showMoreMenu = false
                                    renaming = Renaming(state.title)
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(s.refreshTranscript, color = palette.textPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null, tint = palette.textSecondary) },
                            onClick = {
                                showMoreMenu = false
                                repo.reloadActiveSession(state.sessionId)
                            },
                        )
                        if (!state.isArchived && state.terminalState != "none") {
                            DropdownMenuItem(
                                text = { Text(s.closeTabAndArchive, color = palette.rose) },
                                leadingIcon = { Icon(Icons.Rounded.Archive, contentDescription = null, tint = palette.rose) },
                                onClick = {
                                    showMoreMenu = false
                                    showCloseTabConfirm = true
                                },
                            )
                        } else if (!state.isArchived && state.terminalState == "none" && !state.isRunning) {
                            DropdownMenuItem(
                                text = { Text(s.archiveSession, color = palette.textPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.Archive, contentDescription = null, tint = palette.textSecondary) },
                                onClick = {
                                    showMoreMenu = false
                                    repo.archiveActiveSession(closeTerminal = false)
                                },
                            )
                        }
                    }
                    }
                }
            }

            // Continuous calm rounded conversation canvas — messages and bottom dock never overlap
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                    .background(palette.canvas),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { dismissKeyboard() })
                        },
                ) {
                    if (!deferMessageList && state.isLoading && displayItems.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp)
                        }
                    } else if (showsList) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = listAlpha }
                                .pointerInput(Unit) {
                                    detectTapGestures(onTap = { dismissKeyboard() })
                                },
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            state.forkedFrom?.let { parent ->
                                item(key = FORK_KEY) {
                                    ForkDivider(parent, onOpen = { onOpenRelated(parent.id) })
                                }
                            }
                            if (state.hasMoreEarlier) {
                                item(key = EARLIER_KEY) {
                                    EarlierMessagesRow(state.earlier.status, onRetry = repo::loadEarlierMessages)
                                }
                            }
                            items(displayItems, key = { it.key }) { item ->
                                when (item) {
                                    is DisplayItem.User -> SearchHighlight(isFound = item.shows(foundMessageId)) {
                                        UserBubble(
                                            message = item,
                                            onOpenAttachment = openLink,
                                            onTap = dismissKeyboard,
                                            onReuse = if (showsComposer) draft::reuse else null,
                                            // The workstation does not know the message yet, so it could not find it
                                            onFork = if (state.actions.fork && !item.messageId.startsWith(LOCAL_ID_PREFIX)) fork else null,
                                            isForking = item.messageId in forkingMessageIds,
                                            onRewind = if (state.canRewindTo(item)) rewind else null,
                                        )
                                    }
                                    is DisplayItem.SystemNote -> SystemDividerNote(item.text)
                                    is DisplayItem.ActivityGroup -> CompactActivityRow(
                                        group = item,
                                        api = repo.api,
                                        cwd = state.cwd,
                                        showSpinner = !state.isRunning,
                                        onClick = {
                                            dismissKeyboard()
                                            inspectedActivity = item
                                        },
                                        onOpenImage = openLink,
                                    )
                                    is DisplayItem.AnsweredQuestions -> AnsweredQuestionsBlock(pairs = item.pairs)
                                    is DisplayItem.AssistantReply -> SearchHighlight(isFound = item.shows(foundMessageId)) {
                                        AssistantProseBlock(text = item.text, onLinkClick = openLink)
                                    }
                                }
                            }

                            if (statusStrip != null) {
                                item(key = "session-status-strip") {
                                    StatusStripPill(
                                        strip = statusStrip,
                                        onClick = {
                                            dismissKeyboard()
                                            overviewSheetTab = statusStrip.tab
                                        },
                                    )
                                }
                            }

                            if (state.isRunning || state.isStreaming) {
                                item(key = "streaming-turn") {
                                    StreamingTurnBlock(state = state, streamingText = repo.streamingText, onLinkClick = openLink)
                                }
                            }

                            // Pending queued messages rendered cleanly as subtle translucent right-aligned bubbles inside the chat stream
                            if (state.queuedMessages.isNotEmpty()) {
                                item(key = "queued-stream-group") {
                                    QueuedMessagesStreamBlock(
                                        queuedMessages = state.queuedMessages,
                                        onSendNow = { repo.sendQueuedNow() },
                                        onEdit = repo::editQueuedMessage,
                                        onCancel = repo::cancelQueuedMessage,
                                    )
                                }
                            }

                            state.error?.let { err ->
                                item(key = "error-banner") {
                                    ErrorBanner(message = err, onDismiss = { repo.clearError() })
                                }
                            }

                            // 1dp sentinel anchor so scrollToItem(lastIndex) always pins the exact bottom pixel flush
                            item(key = "bottom-anchor") {
                                Spacer(Modifier.height(1.dp))
                            }
                        }
                    }

                    // Soft top edge fade so scrolled prose never clips abruptly against the rounded corner
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(14.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(palette.canvas, Color.Transparent),
                                )
                            ),
                    )

                    // Centered scroll-to-bottom circular pill above the composer dock
                    if (didInitialScroll && isAwayFromEnd && displayItems.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 10.dp)
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(palette.surface)
                                .border(1.dp, palette.border, CircleShape)
                                .clickable {
                                    scope.launch {
                                        val total = listState.layoutInfo.totalItemsCount
                                        if (total > 0) listState.animateScrollToItem(total - 1)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.ArrowDownward, contentDescription = s.scrollToBottom, tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                state.terminalMovedTo?.let { next ->
                    if (!search.isOpen) TerminalMovedBanner(onOpen = { onOpenRelated(next) })
                }

                // Bottom dock: approval, archived banner, interactive question panel, OR live solid composer
                val permission = permissions.firstOrNull()
                if (permission != null) {
                    PermissionDockPanel(
                        permission = permission,
                        waitingCount = permissions.size,
                        isResponding = permission.requestId in respondingPermissionIds,
                        onSelect = { optionId ->
                            dismissKeyboard()
                            repo.respondToPermission(permission, optionId)
                        },
                        onCancel = {
                            dismissKeyboard()
                            repo.respondToPermission(permission, null, cancelled = true)
                        },
                    )
                } else if (state.isArchived && !search.isOpen) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                            .background(palette.surface)
                            .border(
                                width = 1.dp,
                                color = palette.border,
                                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                            )
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = s.sessionArchivedBanner,
                            fontSize = 14.5.sp,
                            color = palette.textSecondary,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(22.dp))
                                .background(palette.surfaceSubtle)
                                .clickable { repo.unarchiveActiveSession() }
                                .padding(horizontal = 24.dp, vertical = 11.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = s.unarchive,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary,
                            )
                        }
                    }
                } else if (state.pendingQuestion != null) {
                    val pq = state.pendingQuestion
                    QuestionDockPanel(
                        pending = pq,
                        onSubmit = { answers ->
                            dismissKeyboard()
                            repo.submitQuestionAnswers(pq.requestId, answers)
                        },
                        onSkipAll = {
                            dismissKeyboard()
                            repo.dismissQuestion(pq.requestId)
                        },
                        isAnswering = pq.requestId in answeringQuestionIds,
                    )
                } else if (search.isOpen) {
                    // What is found must not be behind the keyboard
                    Spacer(Modifier.navigationBarsPadding().imePadding())
                } else {
                    state.terminalPanel?.let { panel ->
                        TerminalPanelBanner(
                            panel = panel,
                            isClosing = isClosingPanel,
                            onClose = { closePanel(panel) },
                            onShow = { showTerminal = true },
                        )
                    }
                    state.terminalAttachments?.takeIf { it.count > 0 }?.let { TerminalAttachmentsPill(it) }
                    ChatComposer(
                        draft = draft,
                        commands = commands,
                        isRunning = state.isRunning,
                        modeId = state.currentModeId,
                        modelLabel = modelShort,
                        effortLabel = effortShort,
                        onAttach = attachPhoto,
                        onDictate = dictate,
                        onPickMode = { showModeSheet = true },
                        onPickModel = { showModelSheet = true },
                        onStop = { repo.cancelActiveTurn() },
                        onSend = { text, images, clientId ->
                            repo.sendPrompt(text, images, clientId)
                            tail.jumps++
                        },
                        searchFiles = searchFiles,
                        onOpenSheet = { sheet ->
                            when (sheet) {
                                SheetCommand.MODEL -> showModelSheet = true
                                SheetCommand.MODE -> showModeSheet = true
                                SheetCommand.USAGE -> {
                                    repo.refreshStatus(forceUsage = true)
                                    showUsageSheet = true
                                }
                                SheetCommand.DIFF -> showGitSheet = true
                                SheetCommand.TASKS -> overviewSheetTab = OverviewTab.TASKS
                                SheetCommand.AGENTS -> overviewSheetTab = OverviewTab.AGENTS
                                SheetCommand.ARTIFACT -> overviewSheetTab = OverviewTab.FILES
                                // An older workstation explains itself why it cannot do that
                                SheetCommand.RENAME ->
                                    if (state.actions.canRename) renaming = Renaming(state.title) else repo.sendPrompt(sheet.command)
                            }
                        },
                        onRename = if (state.actions.canRename) ::renameTo else null,
                        isSendingBlocked = state.terminalPanel != null,
                        onStageImages = if (state.canStageAttachments) ::stageImages else null,
                    )
                }
            }
        }
    }

    if (showUsageSheet) {
        UsageBottomSheet(
            usage = usage,
            sessionUsage = state.usage,
            isRefreshing = isRefreshingUsage,
            onRefresh = { repo.refreshStatus(forceUsage = true) },
            onDismiss = { showUsageSheet = false },
        )
    }

    if (showModelSheet) {
        ModelEffortPickerSheet(
            models = state.availableModels,
            selectedModelId = state.currentModelId,
            onSelectModel = { repo.updateActiveConfig(modelId = it) },
            onDismiss = { showModelSheet = false },
        )
    }

    if (showModeSheet) {
        LaunchedEffect(repo) { repo.refreshStatus(forceUsage = false) }
        ModePickerSheet(
            modes = state.availableModes,
            selectedModeId = state.currentModeId,
            alwaysProceed = alwaysProceed,
            onSelectMode = {
                repo.updateActiveConfig(modeId = it)
                showModeSheet = false
            },
            onDismiss = { showModeSheet = false },
        )
    }

    if (showGitSheet) {
        GitDiffBottomSheet(
            git = state.git,
            onDismiss = { showGitSheet = false },
            loadDiff = { file -> repo.loadGitDiff(state.sessionId, file).diff },
        )
    }

    inspectedActivity?.let { group ->
        ActivityInspectorSheet(
            toolCalls = group.toolCalls,
            thoughts = group.thoughts,
            api = repo.api,
            cwd = state.cwd,
            onOpenFile = { path ->
                inspectedActivity = null
                openLink(path)
            },
            onDismiss = { inspectedActivity = null },
        )
    }

    previewFilePath?.let { path ->
        FilePreviewSheet(
            repo = repo,
            filePath = path,
            cwd = state.cwd,
            onDismiss = { previewFilePath = null },
        )
    }

    overviewSheetTab?.let { tab ->
        SessionOverviewSheet(
            repo = repo,
            cwd = state.cwd,
            backgroundTasks = state.backgroundTasks,
            plan = state.plan,
            subagents = state.subagents,
            artifacts = state.artifacts,
            initialTab = tab,
            onOpenSubagent = { subId ->
                overviewSheetTab = null
                onOpenRelated(subId)
            },
            onOpenArtifact = { path ->
                overviewSheetTab = null
                openLink(path)
            },
            onDismiss = { overviewSheetTab = null },
            actions = state.actions,
            isRunning = state.isRunning,
            stop = { repo.stopTasks(state.sessionId, it) },
        )
    }

    if (showTerminal) {
        TerminalScreenSheet(
            load = { repo.loadTerminalScreen(state.sessionId) },
            close = { repo.closeTerminalPanel(state.sessionId, it) },
            onDismiss = { showTerminal = false },
        )
    }

    rewindTarget?.let { message ->
        RewindSheet(
            text = message.text,
            cwd = state.cwd,
            load = { repo.loadRewindPreview(state.sessionId, message.messageId) },
            rewind = { rewindTo(message, it) },
            onDismiss = { rewindTarget = null },
        )
    }

    renaming?.let { (title, error) ->
        RenameDialog(title = title, error = error, rename = rename, onDismiss = { renaming = null })
    }

    if (showCloseTabConfirm) {
        AlertDialog(
            onDismissRequest = { showCloseTabConfirm = false },
            containerColor = palette.surface,
            title = { Text(s.closeTabTitle, color = palette.textPrimary) },
            text = {
                Text(
                    text = s.closeTabBody(state.title),
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showCloseTabConfirm = false
                    repo.archiveActiveSession(closeTerminal = true)
                }) {
                    Text(s.closeAndArchiveBtn, color = palette.rose, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCloseTabConfirm = false }) {
                    Text(s.cancel, color = palette.textSecondary)
                }
            },
        )
    }
}


/** The messages that fit on the first screen, whatever they consist of. */
private const val PREPARED_ITEMS = 16

private const val EARLIER_KEY = "earlier"
private const val FORK_KEY = "forked-from"

/** What stands above the messages. */
private val HEADER_KEYS = setOf(EARLIER_KEY, FORK_KEY)

/** The name that the dialog begins with, and why it was refused if that has been tried. */
private data class Renaming(val title: String, val error: String? = null)

/** Not while the agent works, and not to a message that the workstation does not know yet. */
private fun ActiveChatState.canRewindTo(message: DisplayItem.User) =
    actions.canRewind && !isRunning && !message.messageId.startsWith(LOCAL_ID_PREFIX)

/** Stands above a fork, the history of which began in another session. */
@Composable
private fun ForkDivider(parent: ForkedFrom, onOpen: () -> Unit) {
    val palette = LocalGrawdPalette.current
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text = LocalStrings.current.forkedFrom(parent.title),
            fontSize = 12.5.sp,
            color = if (parent.exists) palette.textSecondary else palette.textMuted,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .then(if (parent.exists) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * Runs the search of a chat and goes to the match that is chosen, loading the chat back to there if necessary. Returns the
 * id of the message to point out for a moment, or "".
 */
@Composable
private fun ShowMatch(
    search: ChatSearch,
    repo: GrawdRepository,
    sessionId: String,
    listState: LazyListState,
    items: List<DisplayItem>,
    firstIndex: Int,
    isListReady: Boolean,
): String {
    LaunchedEffect(search, search.query) { search.run { repo.searchMessages(sessionId, it) } }

    var wantedId by remember(search) { mutableStateOf("") } // Loaded, but not on the screen yet
    var foundId by remember(search) { mutableStateOf("") }
    val current = search.current
    LaunchedEffect(search, current) {
        wantedId = ""
        foundId = ""
        if (current == null) return@LaunchedEffect
        try {
            if (repo.loadMessagesUntil(sessionId, current.messageId)) wantedId = current.messageId
        } catch (e: IOException) {
            search.fail(e)
        } catch (e: SerializationException) {
            search.fail(e)
        }
    }
    LaunchedEffect(wantedId, items, isListReady) {
        val position = if (wantedId.isEmpty() || !isListReady) -1 else items.indexOfFirst { it.shows(wantedId) }
        if (position < 0) return@LaunchedEffect
        val target = wantedId
        try {
            listState.scrollToItem(firstIndex + position)
            foundId = target
        } finally {
            wantedId = "" // If the user has scrolled meanwhile, nothing may jump there later
        }
    }
    LaunchedEffect(foundId) {
        if (foundId.isEmpty()) return@LaunchedEffect
        delay(HIGHLIGHT_MS)
        foundId = ""
    }
    return foundId
}

private const val HIGHLIGHT_MS = 1600L

/** Points out the message that a search has led to. */
@Composable
private fun SearchHighlight(isFound: Boolean, content: @Composable () -> Unit) {
    val color = LocalGrawdPalette.current.accent
    val strength by animateFloatAsState(if (isFound) 0.16f else 0f, tween(if (isFound) 120 else 600), label = "searchHighlight")
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                if (strength == 0f) return@drawBehind
                val margin = 8.dp.toPx()
                drawRoundRect(
                    color = color.copy(alpha = strength),
                    topLeft = Offset(-margin, -margin),
                    size = Size(size.width + 2 * margin, size.height + 2 * margin),
                    cornerRadius = CornerRadius(16.dp.toPx()),
                )
            }
            .then(if (isFound) Modifier.semantics { selected = true } else Modifier),
    ) { content() }
}

/** Stands above the oldest message that is shown while there are older ones. */
@Composable
private fun EarlierMessagesRow(status: EarlierMessages.Status, onRetry: () -> Unit) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    Box(modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
        when (status) {
            EarlierMessages.Status.IDLE, EarlierMessages.Status.LOADING ->
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.textMuted)
            EarlierMessages.Status.FAILED -> Text(
                text = "${s.earlierMessagesFailed} · ${s.tapToRetry}",
                fontSize = 13.sp,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            EarlierMessages.Status.UNSUPPORTED -> Text(
                text = s.earlierMessagesOnPc,
                fontSize = 13.sp,
                color = palette.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * What is being read stays where it is when older messages appear above it. The list does that by itself, but only
 * as long as its first visible item remains: not at the very top, and not for activity that an older one absorbs.
 * [firstIndex] is the position of the first of the [items] in the list.
 */
@Composable
private fun HoldPlace(listState: LazyListState, items: List<DisplayItem>, firstIndex: Int) {
    val oldestKey = items.firstOrNull()?.key
    val shownOldestKey = remember(listState) { arrayOf(oldestKey) }
    SideEffect {
        if (shownOldestKey[0] == oldestKey) return@SideEffect
        shownOldestKey[0] = oldestKey
        // Still the layout from before this change
        val visible = listState.layoutInfo.visibleItemsInfo
        val top = visible.firstOrNull() ?: return@SideEffect
        if (top.key !in HEADER_KEYS && items.any { it.key == top.key }) return@SideEffect
        val anchor = visible.firstOrNull { it.key !in HEADER_KEYS } ?: return@SideEffect
        val position = items.indexOfFirst { item ->
            item.key == anchor.key ||
                (item is DisplayItem.ActivityGroup && item.messageIds.any { activityKey(it) == anchor.key })
        }
        if (position >= 0) listState.requestScrollToItem(firstIndex + position, -anchor.offset)
    }
}

/** The end of a chat, as far as the list is on its way there. */
@Stable
private class Tail {
    /** Counts how often the user wanted to see the end, wherever they were reading: that is what sending a message means. */
    var jumps by mutableIntStateOf(0)

    /** Until it has arrived, there is no need for a button that does the same. */
    var isCatchingUp by mutableStateOf(false)
}

private val NEAR_BOTTOM = 120.dp

/** Whether less than [margin] pixels are hidden below. A reply can be many screens long, so items say little about that. */
private fun LazyListLayoutInfo.isNearEnd(margin: Float): Boolean {
    val last = visibleItemsInfo.lastOrNull() ?: return true
    // What follows the last message is a pixel high
    return last.index >= totalItemsCount - 2 && last.offset + last.size - (viewportEndOffset - afterContentPadding) <= margin
}

/**
 * Keeps the end of the chat in view while messages arrive, unless the user has scrolled away from it. A reply
 * that is being written is followed without animations: they would restart with every word.
 */
@Composable
private fun FollowTail(listState: LazyListState, tail: Tail, isRunning: Boolean, isStreaming: Boolean) {
    val running by rememberUpdatedState(isRunning)
    val streaming by rememberUpdatedState(isStreaming)
    LaunchedEffect(listState, tail) {
        var follows = !listState.canScrollForward // A search may have ended somewhere else
        var jumps = tail.jumps
        // Changes of the layout that are not caused by new messages, like an expanded table, must not scroll
        var settledCount = listState.layoutInfo.totalItemsCount
        var isSettled = true
        // Whoever wanted to see the end keeps it while the keyboard opens and the message box grows with its text
        var holdsEnd = false
        var settledHeight = listState.layoutInfo.viewportSize.height
        snapshotFlow { Triple(listState.isScrollInProgress, listState.layoutInfo, tail.jumps) }.collect { (isScrolling, layout, wanted) ->
            val last = layout.totalItemsCount - 1
            if (wanted != jumps) {
                jumps = wanted
                follows = true // Also to the message itself, which the list may not have yet
                holdsEnd = true
                isSettled = false
            } else if (isScrolling) {
                follows = false // Not by this function: it does not look at the list while it scrolls it
                holdsEnd = false
                return@collect
            }
            if (layout.visibleItemsInfo.lastOrNull()?.index == last) follows = true
            val isResized = holdsEnd && layout.viewportSize.height != settledHeight
            if (running || isResized || layout.totalItemsCount != settledCount) isSettled = false
            if (!listState.canScrollForward) {
                settledCount = layout.totalItemsCount
                settledHeight = layout.viewportSize.height
                isSettled = !running
            } else if (follows && last >= 0 && !isSettled) {
                tail.isCatchingUp = true
                try {
                    if (streaming) listState.scrollToItem(last) else listState.animateScrollToItem(last)
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    follows = false // The user took over
                    holdsEnd = false
                } finally {
                    tail.isCatchingUp = false
                }
            }
        }
    }
}

/** Live tasks, plan, agents and files in a single line. */
private data class StatusStrip(val summary: String, val tone: Tone, val tab: OverviewTab) {
    enum class Tone { TASKS, AGENTS, PLAN, QUIET }
}

private fun statusStripOf(state: ActiveChatState, s: AppStrings): StatusStrip? {
    val runningTasks = state.backgroundTasks.count { it.status == "running" }
    val runningAgents = state.subagents.count { it.isAtWork }
    val parts = buildList {
        if (runningTasks > 0) add(s.statusPillTasks(runningTasks))
        if (state.plan.isNotEmpty()) {
            val done = state.plan.count { it.status == "completed" || it.status == "done" }
            add("${s.plan} $done/${state.plan.size}")
        }
        if (runningAgents > 0) add(s.statusPillAgents(runningAgents))
        if (state.artifacts.isNotEmpty()) add(s.statusPillFiles(state.artifacts.size))
    }
    if (parts.isEmpty()) return null
    return StatusStrip(
        summary = parts.joinToString(" · "),
        tone = when {
            runningTasks > 0 -> StatusStrip.Tone.TASKS
            runningAgents > 0 -> StatusStrip.Tone.AGENTS
            state.plan.any { it.status == "in_progress" } -> StatusStrip.Tone.PLAN
            else -> StatusStrip.Tone.QUIET
        },
        tab = when {
            runningTasks > 0 -> OverviewTab.TASKS
            state.plan.isNotEmpty() -> OverviewTab.PLAN
            runningAgents > 0 -> OverviewTab.AGENTS
            else -> OverviewTab.FILES
        },
    )
}

@Composable
private fun StatusStripPill(strip: StatusStrip, onClick: () -> Unit) {
    val palette = LocalGrawdPalette.current
    val dotColor = when (strip.tone) {
        StatusStrip.Tone.TASKS -> palette.amber
        StatusStrip.Tone.AGENTS -> palette.emerald
        StatusStrip.Tone.PLAN -> palette.accent
        StatusStrip.Tone.QUIET -> palette.textMuted
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(palette.pill)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
        Text(
            text = strip.summary,
            fontSize = 13.sp,
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = LocalStrings.current.sessionOverview,
            tint = palette.textMuted,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun UserBubble(
    message: DisplayItem.User,
    onOpenAttachment: (String) -> Unit,
    onTap: () -> Unit,
    onReuse: ((String) -> Unit)?,
    onFork: ((DisplayItem.User) -> Unit)?,
    isForking: Boolean,
    onRewind: ((DisplayItem.User) -> Unit)?,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val (_, messageId, text, imageCount, attachments) = message
    // The menu leaves together with its message, for example when that is rewound on the PC
    var isMenuOpen by remember(messageId, text) { mutableStateOf(false) }
    val forkHere: (() -> Unit)? = if (onFork == null) null else ({ onFork(message) })
    val rewindHere: (() -> Unit)? = if (onRewind == null) null else ({ onRewind(message) })
    // Images alone have nothing to copy, to reuse or to write anew in a fork
    val openMenu: (() -> Unit)? = if (text.isBlank()) null else ({ isMenuOpen = true })
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                .background(palette.userBubble)
                .then(if (openMenu == null) Modifier else Modifier.messageActions(text, onTap, onReuse, forkHere, rewindHere, openMenu))
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (attachments.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    attachments.forEach { filePath ->
                        val name = filePath.pathName()
                        val isImg = name.lowercase().let {
                            it.endsWith(".png") || it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".webp") || it.endsWith(".gif")
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.pill)
                                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                                .combinedClickable(
                                    onClick = { onOpenAttachment(filePath) },
                                    onLongClickLabel = s.messageActions,
                                    onLongClick = openMenu,
                                )
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (isImg) Icons.Rounded.Image else Icons.Rounded.Difference,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (isImg) s.imageAttachment else name,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else if (imageCount > 0) {
                Text(s.imagesAttachedCount(imageCount), fontSize = 12.sp, color = palette.accent, fontWeight = FontWeight.Medium)
            }
            if (text.isNotBlank()) {
                Text(text = text, style = MaterialTheme.typography.bodyLarge, color = palette.textPrimary)
            }
            if (isForking) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = palette.accent)
                    Text(s.forking, fontSize = 12.5.sp, color = palette.textSecondary)
                }
            }
        }
        // The menu opens at the edge of what surrounds it, which is to be the end of the bubble
        Box(modifier = Modifier.align(Alignment.BottomEnd)) {
            MessageMenu(
                isOpen = isMenuOpen,
                text = text,
                hasAttachments = imageCount > 0 || attachments.isNotEmpty(),
                onReuse = onReuse,
                onFork = forkHere,
                onRewind = rewindHere,
                onDismiss = { isMenuOpen = false },
            )
        }
    }
}

/** Long press opens the menu; a screen reader offers its entries directly. A tap does what it does anywhere in the chat. */
@Composable
private fun Modifier.messageActions(
    text: String,
    onTap: () -> Unit,
    onReuse: ((String) -> Unit)?,
    onFork: (() -> Unit)?,
    onRewind: (() -> Unit)?,
    onOpenMenu: () -> Unit,
): Modifier {
    val s = LocalStrings.current
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val actions = buildList {
        add(CustomAccessibilityAction(s.copyMessage) {
            clipboard.setText(AnnotatedString(text))
            Toast.makeText(context, s.copied, Toast.LENGTH_SHORT).show()
            true
        })
        if (onReuse != null) add(CustomAccessibilityAction(s.reuseMessage) { onReuse(text); true })
        if (onFork != null) add(CustomAccessibilityAction(s.forkFromHere) { onFork(); true })
        if (onRewind != null) add(CustomAccessibilityAction(s.rewindHere) { onRewind(); true })
    }
    return this
        .semantics { customActions = actions }
        .combinedClickable(
            interactionSource = null,
            indication = null,
            onClick = onTap,
            onLongClickLabel = s.messageActions,
            onLongClick = onOpenMenu,
        )
}

@Composable
private fun MessageMenu(
    isOpen: Boolean,
    text: String,
    hasAttachments: Boolean,
    onReuse: ((String) -> Unit)?,
    onFork: (() -> Unit)?,
    onRewind: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_IN_MENU_MS)
            onDismiss()
            copied = false
        }
    }
    DropdownMenu(
        expanded = isOpen,
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        shape = RoundedCornerShape(18.dp),
    ) {
        DropdownMenuItem(
            text = { Text(if (copied) s.copied else s.copy, color = palette.textPrimary) },
            leadingIcon = {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) palette.emerald else palette.textSecondary,
                )
            },
            onClick = {
                clipboard.setText(AnnotatedString(text))
                copied = true
            },
        )
        if (onReuse != null) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text(s.reuseMessage, color = palette.textPrimary)
                        if (hasAttachments) Text(s.reuseTextOnly, fontSize = 12.sp, color = palette.textMuted)
                    }
                },
                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, tint = palette.textSecondary) },
                onClick = {
                    onDismiss()
                    onReuse(text)
                },
            )
        }
        if (onFork != null) {
            DropdownMenuItem(
                text = { Text(s.forkFromHere, color = palette.textPrimary) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.CallSplit, contentDescription = null, tint = palette.textSecondary) },
                onClick = {
                    onDismiss()
                    onFork()
                },
            )
        }
        if (onRewind != null) {
            DropdownMenuItem(
                text = { Text(s.rewindHere, color = palette.textPrimary) },
                leadingIcon = { Icon(Icons.Rounded.History, contentDescription = null, tint = palette.textSecondary) },
                onClick = {
                    onDismiss()
                    onRewind()
                },
            )
        }
    }
}

/** Long enough to see that it worked. */
private const val COPIED_IN_MENU_MS = 600L

@Composable
private fun SystemDividerNote(text: String) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text = s.localizeSystemNote(text),
            fontSize = 12.5.sp,
            color = palette.textMuted,
        )
    }
}

@Composable
private fun CompactActivityRow(
    group: DisplayItem.ActivityGroup,
    api: ApiClient? = null,
    cwd: String = "",
    showSpinner: Boolean = true,
    onClick: () -> Unit,
    onOpenImage: (String) -> Unit = {},
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val summary = remember(group, s) { summarizeActivityGroup(group.toolCalls, group.thoughts.size, s) }
    val images = remember(group.toolCalls) { extractActivityImages(group.toolCalls) }
    val hasRunning = showSpinner && group.toolCalls.any { it.status == "in_progress" || it.status == "pending" }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (hasRunning) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = palette.amber)
            } else {
                Icon(
                    imageVector = if (group.toolCalls.isEmpty()) Icons.Rounded.Psychology else Icons.Rounded.Terminal,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = summary,
                fontSize = 14.sp,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = s.inspectActivity,
                tint = palette.textMuted,
                modifier = Modifier.size(16.dp),
            )
        }
        if (images.isNotEmpty()) {
            ActivityImageStrip(
                images = images,
                api = api,
                cwd = cwd,
                onOpenImage = onOpenImage,
            )
        }
    }
}

@Composable
private fun AnsweredQuestionsBlock(
    pairs: List<com.tunjayoff.grawd.data.QaPairItem>,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        pairs.forEach { qa ->
            val skipped = qa.answer.isBlank() || qa.answer.equals("User Skipped", ignoreCase = true)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .heightIn(min = 34.dp)
                        .padding(top = 3.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(palette.border),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = qa.question,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = palette.textMuted,
                    )
                    Text(
                        text = if (skipped) s.skipped else qa.answer,
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp,
                        fontWeight = if (skipped) FontWeight.Normal else FontWeight.Medium,
                        color = if (skipped) palette.textMuted else palette.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantProseBlock(
    text: String,
    onLinkClick: (String) -> Unit,
) {
    val palette = LocalGrawdPalette.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MarkdownView(text = text, modifier = Modifier.fillMaxWidth(), onLinkClick = onLinkClick)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(text))
                    copied = true
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = LocalStrings.current.copyMessage,
                    tint = if (copied) palette.emerald else palette.textMuted,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
private fun QueuedMessagesStreamBlock(
    queuedMessages: List<com.tunjayoff.grawd.data.QueuedMessageItem>,
    onSendNow: () -> Unit,
    onEdit: (com.tunjayoff.grawd.data.QueuedMessageItem) -> Unit,
    onCancel: (com.tunjayoff.grawd.data.QueuedMessageItem) -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        queuedMessages.forEachIndexed { idx, q ->
            val isLast = idx == queuedMessages.lastIndex
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                // Translucent pending user bubble — calm, unmistakably waiting in queue
                Column(
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                        .background(palette.userBubble.copy(alpha = 0.5f))
                        .border(1.dp, palette.border.copy(alpha = 0.8f), RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                        .clickable { onEdit(q) }
                        .padding(horizontal = 15.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (q.imageCount > 0) {
                        Text(
                            text = s.imagesShortCount(q.imageCount),
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                        )
                    }
                    if (q.text.isNotBlank()) {
                        Text(
                            text = q.text,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            color = palette.textPrimary.copy(alpha = 0.78f),
                        )
                    }
                }

                // Quiet micro-actions directly under the bubble (zero bulky toolbar)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(end = 4.dp),
                ) {
                    Text(
                        text = if (queuedMessages.size > 1) "${s.queued} · ${idx + 1}/${queuedMessages.size}" else s.queued,
                        fontSize = 12.sp,
                        color = palette.textMuted,
                    )
                    if (isLast) {
                        Text(
                            text = s.sendNow,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onSendNow)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = s.edit,
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onEdit(q) }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    Text(
                        text = s.cancel,
                        fontSize = 12.sp,
                        color = palette.textMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onCancel(q) }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamingTurnBlock(
    state: ActiveChatState,
    streamingText: StateFlow<String>,
    onLinkClick: (String) -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.streamingToolCalls.isNotEmpty() || state.hasStreamingThinking) {
            val activeTool = state.streamingToolCalls.lastOrNull { it.status == "in_progress" || it.status == "pending" }
            val liveLabel = when {
                activeTool != null -> s.localizeLiveActivity(
                    when (activeTool.kind) {
                        "execute" -> "Running command · ${activeTool.title.ifBlank { activeTool.name }}"
                        "read" -> "Reading ${activeTool.title.removePrefix("Read ").ifBlank { "file" }}..."
                        "edit" -> "Editing ${activeTool.title.removePrefix("Edit ").removePrefix("Write ").ifBlank { "file" }}..."
                        "search" -> "Searching..."
                        "agent" -> "Running subagent · ${activeTool.title}"
                        else -> "${activeTool.title.ifBlank { activeTool.name }}..."
                    }
                )
                state.isRunning -> s.thinking
                else -> summarizeActivityGroup(
                    state.streamingToolCalls,
                    if (state.hasStreamingThinking) 1 else 0,
                    s,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.isRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = palette.accent)
                }
                Text(
                    text = liveLabel,
                    fontSize = 14.sp,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (state.hasStreamingText) {
            StreamingMarkdownView(text = streamingText, modifier = Modifier.fillMaxWidth(), onLinkClick = onLinkClick)
        } else if (state.isRunning && state.streamingToolCalls.isEmpty() && !state.hasStreamingThinking) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = palette.accent)
                Text(
                    text = s.localizeLiveActivity(state.liveActivity),
                    fontSize = 14.sp,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GitDiffBottomSheet(
    git: GitSummary,
    onDismiss: () -> Unit,
    loadDiff: suspend (file: String) -> String,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedFile by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    // Null while loading. The session itself only knows which files have changed, not how
    var diff by remember(selectedFile, attempt) { mutableStateOf<String?>(null) }
    var error by remember(selectedFile, attempt) { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedFile, attempt) {
        runCatching { loadDiff(selectedFile) }
            .onSuccess { diff = it }
            .onFailure { e ->
                if (e is CancellationException) throw e
                error = s.errorText(e)
            }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = palette.canvas) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.AccountTree, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                Text(git.branch.ifBlank { s.repository }, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Spacer(Modifier.weight(1f))
                Text(s.changedCount(git.changedCount), fontSize = 13.sp, color = palette.textSecondary)
            }

            if (git.files.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (selectedFile.isEmpty()) palette.accentSoft else palette.pill)
                            .clickable { selectedFile = "" }
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                    ) {
                        Text(s.allFiles, fontSize = 12.5.sp, color = if (selectedFile.isEmpty()) palette.accent else palette.textPrimary)
                    }
                    git.files.forEach { f ->
                        val active = selectedFile == f.path
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (active) palette.accentSoft else palette.pill)
                                .clickable { selectedFile = f.path }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                        ) {
                            val label = f.path.pathName().ifBlank { f.path }
                            Text("${f.status} $label", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (active) palette.accent else palette.textPrimary)
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 420.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.codeBg)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(10.dp),
            ) {
                val loaded = diff
                when {
                    error != null -> Text(
                        text = "$error · ${s.tapToRetry}",
                        color = palette.rose,
                        fontSize = 13.5.sp,
                        modifier = Modifier.clickable { attempt++ },
                    )
                    loaded == null -> CircularProgressIndicator(
                        color = palette.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.align(Alignment.Center).size(24.dp).semantics { contentDescription = s.loading },
                    )
                    loaded.isBlank() -> Text(
                        text = if (git.dirty) s.untrackedOrBinaryOnly else s.workingTreeClean,
                        color = palette.textSecondary,
                        fontSize = 13.5.sp,
                    )
                    else -> {
                        val panel = rememberCodePanel(remember(loaded) { CodeLines(loaded.trimEnd('\n')) })
                        LazyColumn { codeLines(panel, key = "diff", isDiff = true) }
                    }
                }
            }
        }
    }
}

private fun summarizeActivityGroup(tools: List<ToolCallItem>, thoughtCount: Int, s: AppStrings): String {
    if (tools.isEmpty()) {
        return if (thoughtCount > 1) s.thoughtSteps(thoughtCount) else s.thoughtProcess
    }
    if (tools.size == 1) {
        return tools.first().title.ifBlank { tools.first().name }
    }
    val runs = tools.count { it.kind == "execute" }
    val reads = tools.count { it.kind == "read" }
    val edits = tools.count { it.kind == "edit" }
    val other = tools.size - runs - reads - edits
    return s.summarizeActivity(runs, reads, edits, other)
}

private val MODEL_EFFORT_REGEX = Regex("""^(.+?)\s*\(([^)]+)\)$""")

private fun splitModelLabel(raw: String): Pair<String, String> {
    val clean = raw.removePrefix("Gemini ").removePrefix("Claude ").trim()
    val match = MODEL_EFFORT_REGEX.find(clean)
    return if (match != null) {
        match.groupValues[1].trim() to match.groupValues[2].trim()
    } else {
        clean to ""
    }
}
