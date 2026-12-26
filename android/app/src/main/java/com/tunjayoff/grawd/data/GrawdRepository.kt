package com.tunjayoff.grawd.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.tunjayoff.grawd.util.WeightedLruCache
import com.tunjayoff.grawd.util.imagePromptText
import com.tunjayoff.grawd.util.parseInstant
import com.tunjayoff.grawd.util.pathName
import com.tunjayoff.grawd.ui.theme.AppStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ActiveChatState(
    val sessionId: String,
    /** The revision of the transcript, which the next delta must build on. Null when the workstation has none. */
    val rev: Long? = null,
    val title: String = "Session",
    val cwd: String = "",
    val workspaceName: String = "",
    val isLoading: Boolean = true,
    val isRunning: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    /** The text itself is in [GrawdRepository.streamingText], because it changes far more often than all of this. */
    val hasStreamingText: Boolean = false,
    val hasStreamingThinking: Boolean = false,
    val streamingToolCalls: List<ToolCallItem> = emptyList(),
    val plan: List<PlanEntry> = emptyList(),
    val liveActivity: String = "",
    val usage: SessionUsage? = null,
    val currentModelId: String = "",
    val currentModeId: String = "default",
    val availableModels: List<ModelInfo> = emptyList(),
    val availableModes: List<ModeInfo> = emptyList(),
    val configOptions: List<ConfigOption> = emptyList(),
    val availableCommands: List<SlashCommandInfo> = emptyList(),
    val git: GitSummary = GitSummary(),
    val subagents: List<SubagentSummary> = emptyList(),
    val backgroundTasks: List<BackgroundTaskInfo> = emptyList(),
    val artifacts: List<ArtifactInfo> = emptyList(),
    /** The workstation only sends the end of a long conversation: whether something comes before [messages]. */
    val hasEarlierMessages: Boolean = false,
    val earlier: EarlierMessages = EarlierMessages(),
    val queuedMessages: List<QueuedMessageItem> = emptyList(),
    val pendingQuestion: PendingQuestion? = null,
    val terminalState: String = "none",
    val forkedFrom: ForkedFrom? = null,
    val actions: SessionActions = SessionActions(),
    /** Set while typed text would not reach the message box of the terminal. */
    val terminalPanel: TerminalPanel? = null,
    /** What waits in the message box of the terminal, and goes along with the next message from either side. */
    val terminalAttachments: TerminalAttachments? = null,
    /** The session that the terminal of this one has gone on with since the chat was opened. */
    val terminalMovedTo: String? = null,
    val isArchived: Boolean = false,
    val error: String? = null,
) {
    /** A reply is arriving piece by piece; transcripts do not contain it until it is finished. */
    val isStreaming: Boolean
        get() = hasStreamingText || hasStreamingThinking || streamingToolCalls.isNotEmpty()

    /** Whether images can be left in the message box of the terminal right now. */
    val canStageAttachments: Boolean
        get() = terminalState == "synced" && actions.stageAttachments && !isRunning

    /** Whether the conversation began before everything that is known of it here. */
    val hasMoreEarlier: Boolean
        get() = earlier.hasMore ?: hasEarlierMessages
}

/**
 * A prompt that is not going to be sent as it is; the composer of its session gets it back. If the workstation
 * may have received it nevertheless, sending the same again with its [clientId] does not run it twice.
 */
data class UnsentDraft(
    val sessionId: String,
    val text: String,
    val images: List<ImageAttachmentPayload>,
    val clientId: String? = null,
)

sealed interface AppNotificationEvent {
    data class TurnCompleted(val sessionId: String, val title: String, val preview: String) : AppNotificationEvent
    data class TurnFailed(val sessionId: String, val title: String, val error: String) : AppNotificationEvent
    /** [isReminder]: it was announced before, but another one of the session came first. */
    data class PermissionNeeded(val permission: PermissionRequest, val isReminder: Boolean = false) : AppNotificationEvent
    data class QuestionNeeded(val question: PendingQuestion, val sessionTitle: String) : AppNotificationEvent
    data class ClearSession(val sessionId: String) : AppNotificationEvent
}

class GrawdRepository(
    context: Context,
    val settings: SettingsStore = SettingsStore(context.applicationContext),
    val api: ApiClient = ApiClient(),
) {
    private val appContext = context.applicationContext

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Unpaired)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionSummary>>(emptyList())
    val sessions: StateFlow<List<SessionSummary>> = _sessions.asStateFlow()

    /** Null while they are unknown, and with an older workstation. */
    private val _sessionCounts = MutableStateFlow<SessionCounts?>(null)
    val sessionCounts: StateFlow<SessionCounts?> = _sessionCounts.asStateFlow()

    /** False until the list is known, so that an empty one is not mistaken for a workstation without sessions. */
    private val _areSessionsLoaded = MutableStateFlow(false)
    val areSessionsLoaded: StateFlow<Boolean> = _areSessionsLoaded.asStateFlow()

    /** Only for refreshes the user asked for. */
    private val _isRefreshingSessions = MutableStateFlow(false)
    val isRefreshingSessions: StateFlow<Boolean> = _isRefreshingSessions.asStateFlow()

    private val _usage = MutableStateFlow(UsageResponse())
    val usage: StateFlow<UsageResponse> = _usage.asStateFlow()

    private val _isRefreshingUsage = MutableStateFlow(false)
    val isRefreshingUsage: StateFlow<Boolean> = _isRefreshingUsage.asStateFlow()

    private val _models = MutableStateFlow<List<ModelInfo>>(emptyList())
    val models: StateFlow<List<ModelInfo>> = _models.asStateFlow()

    private val _workspaces = MutableStateFlow<List<WorkspaceInfo>>(emptyList())
    val workspaces: StateFlow<List<WorkspaceInfo>> = _workspaces.asStateFlow()

    private val _customizations = MutableStateFlow(CustomizationsSummary())
    val customizations: StateFlow<CustomizationsSummary> = _customizations.asStateFlow()

    private val _commands = MutableStateFlow<List<SlashCommandInfo>>(emptyList())
    val commands: StateFlow<List<SlashCommandInfo>> = _commands.asStateFlow()

    /** What the workstation can do that older ones cannot. */
    private val _capabilities = MutableStateFlow<Set<String>>(emptySet())
    val capabilities: StateFlow<Set<String>> = _capabilities.asStateFlow()

    /** Whether agy is set to ask for no approval in any mode. */
    private val _alwaysProceed = MutableStateFlow(false)
    val alwaysProceed: StateFlow<Boolean> = _alwaysProceed.asStateFlow()

    /** The messages that sessions are being forked at. */
    private val _forkingMessageIds = MutableStateFlow<Set<String>>(emptySet())
    val forkingMessageIds: StateFlow<Set<String>> = _forkingMessageIds.asStateFlow()

    /** The ids of forks whose answer got lost: asked for again, they must not become second ones. */
    private val forkClientIds = ConcurrentHashMap<String, String>()
    private val rewindClientIds = ConcurrentHashMap<String, String>()

    private class Staging(val sessionId: String, val images: List<ImageAttachmentPayload>) {
        val clientId = UUID.randomUUID().toString()
    }

    /** The images whose way to the terminal nobody knows the end of: tried again, they must not be attached twice. */
    @Volatile
    private var unconfirmedStaging: Staging? = null

    /** Sessions that this phone has rewound to their first message: it goes along when their terminal begins another one. */
    private val rewoundToStart = ConcurrentHashMap.newKeySet<String>()

    private val _pendingPermissions = MutableStateFlow<List<PermissionRequest>>(emptyList())
    val pendingPermissions: StateFlow<List<PermissionRequest>> = _pendingPermissions.asStateFlow()

    private val _respondingPermissionIds = MutableStateFlow<Set<String>>(emptySet())
    val respondingPermissionIds: StateFlow<Set<String>> = _respondingPermissionIds.asStateFlow()

    private val _answeringQuestionIds = MutableStateFlow<Set<String>>(emptySet())
    val answeringQuestionIds: StateFlow<Set<String>> = _answeringQuestionIds.asStateFlow()

    /** A pairing opened from a link. It has no effect until the user confirms it. */
    private val _proposedPairing = MutableStateFlow<PairingConfig?>(null)
    val proposedPairing: StateFlow<PairingConfig?> = _proposedPairing.asStateFlow()

    private val _unsentDrafts = MutableStateFlow<List<UnsentDraft>>(emptyList())
    val unsentDrafts: StateFlow<List<UnsentDraft>> = _unsentDrafts.asStateFlow()

    /** Failures that have no open chat to appear in. */
    private val _homeError = MutableStateFlow<String?>(null)
    val homeError: StateFlow<String?> = _homeError.asStateFlow()

    private val _activeChat = MutableStateFlow<ActiveChatState?>(null)
    val activeChat: StateFlow<ActiveChatState?> = _activeChat.asStateFlow()

    private val streamed = StreamingText(scope)
    val streamingText: StateFlow<String> = streamed.text

    /** Unlimited, because a lost event is a blocked agent nobody knows of; one channel, to keep the events in order. */
    private val _notifications = Channel<AppNotificationEvent>(Channel.UNLIMITED)
    val notifications: Flow<AppNotificationEvent> = _notifications.receiveAsFlow()

    /** Sessions that may still have a notification in the status bar. */
    private val notifiedSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Sessions whose question arrived over the current connection, or was asked for since it exists. */
    private val questionSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Questions the workstation took back. If it asks one of them again, that is news. */
    private val withdrawnQuestions: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Local ids of the prompts that the workstation has not accepted yet. */
    private val promptsInFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    val unreadSessionIds: StateFlow<Set<String>> = settings.unreadSessionIds

    @Volatile
    var isForeground: Boolean = false

    @Volatile
    private var webSocket: WebSocket? = null
    private val socketGen = java.util.concurrent.atomic.AtomicLong(0)
    private var reconnectJob: Job? = null
    private var failoverJob: Job? = null
    private var networkCheckJob: Job? = null
    private val backoff = ReconnectBackoff()
    private val networkChanges = NetworkChangeFilter()

    /** Guards the filter, the job and the list it loads. */
    private val sessionsLock = Any()
    private var sessionFilter = SessionFilter()
    private var sessionsJob: Job? = null
    private val sessionListCache = SessionListCache(appContext, api.json)

    /** Guards the refreshes and what the socket watches, and with them what is written to [sessionCache]. */
    private val chatLock = Any()
    private val refreshes = HashMap<String, Refresh>()
    private var watchedSessionId: String? = null
    private val sessionCache = WeightedLruCache<String, CachedSession>(MAX_CACHED_CHARS) { _, it -> it.detail.textLength() }

    private data class SessionFilter(val query: String = "", val workspace: String = "", val status: String = "") {
        val isEmpty get() = query.isBlank() && workspace.isBlank() && status.isBlank()
    }

    /** [etag] is only known while [detail] is exactly what the workstation sent. */
    private class CachedSession(val detail: SessionDetailResponse, val etag: String?)

    private class Refresh(val job: Job, val error: String?)

    init {
        registerNetworkMonitor()
        if (settings.pairing.value.isPaired) {
            scope.launch { showSavedSessions() }
            connect()
        }
    }

    private fun showSavedSessions() {
        val pin = settings.pairing.value.pin
        val saved = sessionListCache.load(pin)
        if (saved.isEmpty()) return
        synchronized(sessionsLock) {
            if (_areSessionsLoaded.value || settings.pairing.value.pin != pin) return
            _sessions.value = saved
            _areSessionsLoaded.value = true
        }
    }

    private fun registerNetworkMonitor() {
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                // Always follows onAvailable, so a new network needs no callback of its own
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val transports = TRANSPORTS.filterTo(HashSet()) { caps.hasTransport(it) }
                    if (networkChanges.isRelevant(network.networkHandle, transports)) onNetworkChanged()
                }

                override fun onLost(network: Network) {
                    networkChanges.onLost()
                    onNetworkChanged()
                }
            })
        }
    }

    private fun onNetworkChanged() {
        if (!settings.pairing.value.isPaired) return
        networkCheckJob?.cancel()
        networkCheckJob = scope.launch {
            delay(700)
            when (val st = _connectionState.value) {
                is ConnectionState.Disconnected -> connect()
                is ConnectionState.Connected -> {
                    val stillReachable = api.probeHealth(st.endpoint)
                    if (!stillReachable) {
                        silentFailover(immediate = true)
                    }
                }
                else -> Unit
            }
        }
    }

    /**
     * The workstation reports one address per kind of network, and none for a network that is down right now. So
     * an address is dropped only when another one of its kind takes its place, and never if it is proven to work
     * or was typed in: the workstation cannot know the address of a VPN gateway or a port forwarding.
     */
    internal fun mergeEndpoints(fresh: List<String>, current: PairingConfig, connected: String): List<String> {
        if (fresh.isEmpty()) return current.endpoints
        val freshKinds = fresh.mapTo(HashSet(), api::classifyTransport)
        val kept = current.endpoints.filter { ep ->
            ep == connected || ep in current.typedEndpoints ||
                api.classifyTransport(ep) !in freshKinds || !PRIVATE_ADDRESS.containsMatchIn(ep)
        }
        return (fresh + kept).distinct()
    }

    /** Any app or web page can open a pairing link, so it only ever becomes a proposal. */
    fun proposePairing(link: String): Boolean {
        val proposal = parsePairingLink(link) ?: return false
        _proposedPairing.value = proposal
        return true
    }

    fun confirmProposedPairing() {
        val proposal = _proposedPairing.value ?: return
        _proposedPairing.value = null
        pair(proposal)
    }

    fun rejectProposedPairing() {
        _proposedPairing.value = null
    }

    /** Returns false when the entered details are incomplete. A blank token keeps the current one. */
    fun pairManually(machineName: String, token: String, pin: String, endpoints: List<String>): Boolean {
        val current = settings.pairing.value
        val entered = normalizeEndpoints(endpoints)
        val pairing = PairingConfig(
            machineName = machineName.trim(),
            token = token.trim().ifBlank { if (pin.trim() == current.pin) current.token else "" },
            pin = pin.trim(),
            endpoints = entered,
            // The form starts with the known addresses; those that were left as they are have not been typed
            typedEndpoints = entered.filter { it !in current.endpoints || it in current.typedEndpoints },
        )
        if (!pairing.isPaired) return false
        pair(pairing)
        return true
    }

    private fun pair(pairing: PairingConfig) {
        if (pairing.pin != settings.pairing.value.pin) clearWorkstationData()
        settings.savePairing(pairing)
        connect()
    }

    fun unpair() {
        reconnectJob?.cancel()
        failoverJob?.cancel()
        networkCheckJob?.cancel()
        closeSocket("unpaired")
        settings.clearPairing()
        clearWorkstationData()
        _connectionState.value = ConnectionState.Unpaired
    }

    private fun clearWorkstationData() {
        synchronized(chatLock) {
            refreshes.values.toList().forEach { it.job.cancel() }
            sessionCache.clear()
            _activeChat.value = null
            streamed.clear()
        }
        synchronized(sessionsLock) {
            sessionsJob?.cancel()
            _sessions.value = emptyList()
            _sessionCounts.value = null
            _areSessionsLoaded.value = false
            _isRefreshingSessions.value = false
        }
        sessionListCache.clear()
        notifiedSessionIds.clear()
        _workspaces.value = emptyList()
        _models.value = emptyList()
        _commands.value = emptyList()
        _capabilities.value = emptySet()
        _alwaysProceed.value = false
        forkClientIds.clear()
        rewindClientIds.clear()
        unconfirmedStaging = null
        rewoundToStart.clear()
        _customizations.value = CustomizationsSummary()
        _usage.value = UsageResponse()
        _pendingPermissions.value = emptyList()
        _unsentDrafts.value = emptyList()
        _homeError.value = null
    }

    /** Replaces this phone's token and signs out everything that still uses the old one. */
    suspend fun renewToken() {
        val renewed = settings.pairing.value.copy(token = api.rotateToken())
        // Saved before its first use: from then on the workstation accepts nothing else
        settings.savePairing(renewed)
        connect()
    }

    private fun closeSocket(reason: String) {
        socketGen.incrementAndGet()
        webSocket?.close(1000, reason)
        webSocket = null
    }

    private fun applyConnected(endpoint: String, status: StatusResponse, currentCfg: PairingConfig) {
        val transport = api.classifyTransport(endpoint)
        val machineName = status.machineName.ifBlank { currentCfg.machineName.ifBlank { "Workstation" } }

        val merged = mergeEndpoints(normalizeEndpoints(status.endpoints.ordered), currentCfg, endpoint)
        settings.updateWorkstation(currentCfg.pin, machineName, merged)

        _usage.value = status.usage
        if (status.models.isNotEmpty()) _models.value = status.models
        _customizations.value = status.customizations
        if (status.commands.isNotEmpty()) _commands.value = status.commands
        _capabilities.value = status.capabilities.toSet()
        _alwaysProceed.value = status.alwaysProceed
        _pendingPermissions.value = status.pendingPermissions
        _connectionState.value = ConnectionState.Connected(machineName, endpoint, transport)

        closeSocket("switched")
        openSocket(endpoint)
        _activeChat.value?.let { reloadActiveSession(it.sessionId) }
    }

    /** The lists do not depend on the status, so they need not wait for it. */
    private suspend fun discover(pairing: PairingConfig): Discovery = api.discoverBestEndpoint(pairing) {
        refreshSessions()
        refreshWorkspaces()
    }

    fun connect() {
        backoff.reset()
        startConnecting(waitFirst = false)
    }

    private fun startConnecting(waitFirst: Boolean) {
        val cfg = settings.pairing.value
        if (!cfg.isPaired) {
            _connectionState.value = ConnectionState.Unpaired
            return
        }
        reconnectJob?.cancel()
        failoverJob?.cancel()
        closeSocket("reconnect")

        reconnectJob = scope.launch {
            if (waitFirst) delay(backoff.nextDelayMs(isForeground))
            while (true) {
                val currentCfg = settings.pairing.value
                if (!currentCfg.isPaired) {
                    _connectionState.value = ConnectionState.Unpaired
                    return@launch
                }
                _connectionState.value = ConnectionState.Connecting
                val discovery = discover(currentCfg)
                if (discovery is Discovery.Found) {
                    applyConnected(discovery.endpoint, discovery.status, currentCfg)
                    return@launch
                }
                _connectionState.value = ConnectionState.Disconnected(disconnectCause(discovery))
                // Only a new pairing can help, so asking again would just drain the battery
                if (discovery == Discovery.SignedOut) return@launch
                delay(backoff.nextDelayMs(isForeground))
            }
        }
    }

    private var consecutiveWsFailures: Int = 0

    private fun silentFailover(immediate: Boolean = false) {
        if (!settings.pairing.value.isPaired) return
        if (failoverJob?.isActive == true || reconnectJob?.isActive == true) return
        failoverJob = scope.launch {
            if (!immediate) delay(450)
            val currentCfg = settings.pairing.value
            if (!currentCfg.isPaired) return@launch
            val discovery = discover(currentCfg)
            if (discovery is Discovery.Found) {
                applyConnected(discovery.endpoint, discovery.status, currentCfg)
            } else {
                _connectionState.value = ConnectionState.Disconnected(disconnectCause(discovery))
                if (discovery != Discovery.SignedOut) startConnecting(waitFirst = true)
            }
        }
    }

    private fun disconnectCause(discovery: Discovery): DisconnectCause = when (discovery) {
        Discovery.SignedOut -> DisconnectCause.SIGNED_OUT
        Discovery.Untrusted -> DisconnectCause.UNTRUSTED
        else -> DisconnectCause.UNREACHABLE
    }

    private fun openSocket(endpoint: String) {
        val gen = socketGen.incrementAndGet()
        synchronized(chatLock) { watchedSessionId = null }
        streamed.markGap()
        webSocket = api.openWebSocket(endpoint, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (socketGen.get() != gen) return
                consecutiveWsFailures = 0
                backoff.reset()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (socketGen.get() != gen) return
                handleSocketEvent(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // OkHttp reports onClosed only after both sides have said goodbye
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socketGen.get() != gen) return
                if (code != 1000) silentFailover(immediate = true)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socketGen.get() != gen) return
                consecutiveWsFailures++
                // Seamlessly fail over across USB / Wi-Fi / Tailscale (or absorb single hiccup) before showing Disconnected
                if (consecutiveWsFailures == 1 && _connectionState.value is ConnectionState.Connected) {
                    val fastSwitch = t is java.net.ConnectException || t is java.io.EOFException
                    silentFailover(immediate = fastSwitch)
                    return
                }
                _connectionState.value = ConnectionState.Disconnected(DisconnectCause.UNREACHABLE)
                startConnecting(waitFirst = true)
            }
        })
    }

    /** Does nothing when the list already shows the results for [query]. */
    fun searchSessions(query: String) {
        synchronized(sessionsLock) {
            if (sessionFilter.query == query) return
            sessionFilter = sessionFilter.copy(query = query)
        }
        refreshSessions()
    }

    /** Only the latest refresh counts; one that is still running is cancelled. */
    fun refreshSessions(showIndicator: Boolean = false) {
        synchronized(sessionsLock) {
            if (showIndicator) _isRefreshingSessions.value = true
            sessionsJob?.cancel()
            val filter = sessionFilter
            sessionsJob = scope.launch {
                val pin = settings.pairing.value.pin
                val page = try {
                    api.listSessions(filter.query, filter.workspace, filter.status)
                } catch (_: IOException) {
                    null // The list from before is still the best there is
                } catch (_: SerializationException) {
                    null
                }
                val list = page?.sessions
                synchronized(sessionsLock) {
                    ensureActive()
                    if (list != null) {
                        _sessions.value = list
                        _sessionCounts.value = page.counts
                    }
                    _areSessionsLoaded.value = true
                    _isRefreshingSessions.value = false
                }
                if (list == null || !filter.isEmpty) return@launch
                updateReadState(list)
                announceMissedQuestions(list)
                sessionListCache.save(pin, list) { settings.pairing.value.pin == pin }
            }
        }
    }

    /** Marks sessions as unread that went on while nobody was looking, and as read what was read in the terminal. */
    private fun updateReadState(list: List<SessionSummary>) {
        val alreadySeeded = settings.isSeenStepsSeeded()
        val openForegroundId = if (isForeground) _activeChat.value?.sessionId else null
        val seenSteps = HashMap<String, Int>()
        val read = HashSet<String>()
        val unread = HashSet<String>()
        for (item in list) {
            val updatedMs = parseInstant(item.updatedAt)?.toEpochMilli() ?: 0L
            // Having typed the prompt is not having seen what the agent asks since then
            val isAsking = item.hasPendingPermission || item.hasPendingQuestion || _pendingPermissions.value.any { it.sessionId == item.id }
            val readInTerminal = !isAsking && item.terminalReadAt > 0L &&
                (updatedMs <= 0L || item.terminalReadAt >= updatedMs - 1500L)
            val prevSeen = settings.getSeenStepCount(item.id)
            if (readInTerminal) {
                read += item.id
                seenSteps[item.id] = item.stepCount
            } else if (!alreadySeeded || prevSeen == null) {
                seenSteps[item.id] = item.stepCount
            } else if (item.stepCount > prevSeen) {
                seenSteps[item.id] = item.stepCount
                if (item.isActive && item.id != openForegroundId && item.status != "running") unread += item.id
            }
        }
        val wereUnread = settings.updateReadState(seenSteps, read, unread)
        for (sessionId in read) clearAlerts(sessionId, wasUnread = sessionId in wereUnread)
    }

    private fun markSessionRead(
        sessionId: String,
        stepCount: Int? = _sessions.value.firstOrNull { it.id == sessionId }?.stepCount,
    ) {
        if (sessionId.isBlank()) return
        clearAlerts(sessionId, wasUnread = settings.markRead(sessionId, stepCount))
    }

    fun titleOf(sessionId: String): String =
        _sessions.value.firstOrNull { it.id == sessionId }?.title?.ifBlank { null }
            ?: _activeChat.value?.takeIf { it.sessionId == sessionId }?.title
            ?: "Grawd"

    private fun markUnreadUnlessVisible(sessionId: String) {
        if (!(isForeground && _activeChat.value?.sessionId == sessionId)) settings.markUnread(sessionId)
    }

    /** Requests reach the phone more than once: when they are made and after every reconnect. */
    private fun announcePermission(permission: PermissionRequest) {
        if (!settings.settleRequest(requestKey(permission.sessionId, permission.requestId))) return
        markUnreadUnlessVisible(permission.sessionId)
        notify(permission.sessionId, AppNotificationEvent.PermissionNeeded(permission))
    }

    private fun announceQuestion(question: PendingQuestion, title: String, isAskedNow: Boolean) {
        val key = requestKey(question.sessionId, question.requestId)
        val isAskedAgain = isAskedNow && withdrawnQuestions.remove(key)
        if (!settings.settleRequest(key) && !isAskedAgain) return
        markUnreadUnlessVisible(question.sessionId)
        notify(question.sessionId, AppNotificationEvent.QuestionNeeded(question, title.ifBlank { titleOf(question.sessionId) }))
    }

    private fun requestKey(sessionId: String, requestId: String) = "$sessionId $requestId"

    /** The list only says that there is a question, so each session that has one is asked for it once per connection. */
    private fun announceMissedQuestions(list: List<SessionSummary>) {
        for (session in list) {
            if (!session.hasPendingQuestion || !questionSessionIds.add(session.id)) continue
            scope.launch {
                try {
                    api.getSession(session.id).live?.pendingQuestion?.let { announceQuestion(it, session.title, isAskedNow = false) }
                } catch (_: IOException) {
                    questionSessionIds -= session.id
                } catch (_: SerializationException) {
                    // Would fail the same way again
                }
            }
        }
    }

    private fun notify(sessionId: String, event: AppNotificationEvent) {
        notifiedSessionIds += sessionId
        _notifications.trySend(event)
    }

    /** Looking up the notifications of a session is not free, so it only happens when there can be any. */
    private fun clearAlerts(sessionId: String, wasUnread: Boolean = false) {
        if (notifiedSessionIds.remove(sessionId) || wasUnread) {
            _notifications.trySend(AppNotificationEvent.ClearSession(sessionId))
        }
    }

    /** Notifications outlive the process that showed them. */
    fun onNotificationsFound(sessionIds: Collection<String>) {
        notifiedSessionIds += sessionIds
    }

    /**
     * Applies a list of pending permissions that was requested when [known] was current. Requests that came
     * or were answered in the meantime are newer than the response: a dropped card would block the agent unseen.
     */
    private fun mergePermissions(
        known: List<PermissionRequest>,
        reported: List<PermissionRequest>,
        isCovered: (PermissionRequest) -> Boolean = { true },
    ) {
        val knownIds = known.mapTo(HashSet()) { it.requestId }
        val reportedIds = reported.mapTo(HashSet()) { it.requestId }
        _pendingPermissions.update { list ->
            val kept = list.filter { !isCovered(it) || it.requestId in reportedIds || it.requestId !in knownIds }
            val listedIds = list.mapTo(HashSet()) { it.requestId }
            kept + reported.filter { it.requestId !in listedIds && it.requestId !in knownIds }
        }
    }

    fun refreshStatus(forceUsage: Boolean = true) {
        val knownPermissions = _pendingPermissions.value
        scope.launch {
            val startedAt = System.currentTimeMillis()
            if (forceUsage) _isRefreshingUsage.value = true
            try {
                val status = api.getStatus(forceUsage)
                _usage.value = status.usage
                if (status.models.isNotEmpty()) _models.value = status.models
                _customizations.value = status.customizations
                if (status.commands.isNotEmpty()) _commands.value = status.commands
                _capabilities.value = status.capabilities.toSet()
                _alwaysProceed.value = status.alwaysProceed
                mergePermissions(knownPermissions, status.pendingPermissions)
            } catch (_: Exception) {
            } finally {
                if (forceUsage) {
                    val elapsed = System.currentTimeMillis() - startedAt
                    if (elapsed < 450L) delay(450L - elapsed)
                    _isRefreshingUsage.value = false
                }
            }
        }
    }

    fun refreshWorkspaces() {
        scope.launch {
            try {
                _workspaces.value = api.listWorkspaces()
            } catch (_: Exception) {
            }
        }
    }

    fun openSession(sessionId: String, summary: SessionSummary? = null) {
        if (summary != null) markSessionRead(sessionId, summary.stepCount) else markSessionRead(sessionId)
        val cached = sessionCache[sessionId]?.detail
        val live = cached?.live
        if (_activeChat.value?.sessionId != sessionId) {
            closeActiveSession()
            live?.streaming?.let { streamed.catchUpWith(it.text) }
            streamed.markGap()
        }
        _activeChat.value = if (cached != null) {
            ActiveChatState(
                sessionId = sessionId,
                rev = cached.rev,
                title = summary?.title?.ifBlank { cached.meta.title } ?: cached.meta.title.ifBlank { live?.title ?: "Session" },
                cwd = cached.meta.cwd.ifBlank { summary?.cwd.orEmpty() },
                workspaceName = cached.meta.workspaceName.ifBlank { summary?.workspaceName.orEmpty() },
                isLoading = false,
                isRunning = summary?.status == "running" || live?.running == true,
                messages = cached.messages,
                hasStreamingText = streamingText.value.isNotEmpty(),
                hasStreamingThinking = !live?.streaming?.thinking.isNullOrBlank(),
                streamingToolCalls = live?.streaming?.toolCalls.orEmpty(),
                plan = live?.plan.orEmpty(),
                liveActivity = live?.liveActivity.orEmpty(),
                usage = live?.usage,
                currentModelId = live?.currentModelId.orEmpty().ifBlank { _models.value.firstOrNull()?.modelId.orEmpty() },
                currentModeId = live?.currentModeId ?: "default",
                availableModels = live?.availableModels?.ifEmpty { _models.value } ?: _models.value,
                availableModes = mergeModes(live?.availableModes.orEmpty()),
                configOptions = live?.configOptions.orEmpty(),
                availableCommands = live?.availableCommands?.ifEmpty { _commands.value } ?: _commands.value,
                git = cached.git,
                subagents = cached.subagents,
                backgroundTasks = cached.backgroundTasks,
                artifacts = cached.artifacts,
                hasEarlierMessages = cached.hasEarlierMessages,
                earlier = _activeChat.value?.earlierThan(cached.messages) ?: EarlierMessages(),
                queuedMessages = live?.queuedMessages.orEmpty(),
                pendingQuestion = live?.pendingQuestion,
                terminalState = summary?.terminalState ?: cached.meta.terminalState,
                forkedFrom = cached.forkedFrom,
                actions = cached.actions,
                terminalPanel = cached.terminalPanel,
                terminalAttachments = cached.terminalAttachments,
                isArchived = summary?.let { !it.isActive } ?: (!cached.meta.isActive && live?.running != true),
            )
        } else {
            ActiveChatState(
                sessionId = sessionId,
                title = summary?.title.orEmpty(),
                cwd = summary?.cwd ?: "",
                workspaceName = summary?.workspaceName ?: "",
                isLoading = true,
                isRunning = summary?.status == "running",
                availableModels = _models.value,
                availableCommands = _commands.value,
                terminalState = summary?.terminalState ?: "none",
                isArchived = summary?.let { !it.isActive } ?: false,
            )
        }
        reloadActiveSession(sessionId)
    }

    fun onAppResumed() {
        isForeground = true
        if (!settings.pairing.value.isPaired) return
        when (val st = _connectionState.value) {
            is ConnectionState.Connected -> {
                _activeChat.value?.let { chat ->
                    markSessionRead(chat.sessionId)
                    reloadActiveSession(chat.sessionId)
                }
                refreshSessions()
                scope.launch {
                    if (!api.probeHealth(st.endpoint)) {
                        silentFailover(immediate = true)
                    }
                }
            }
            is ConnectionState.Disconnected -> connect()
            else -> Unit
        }
    }

    fun closeActiveSession() {
        synchronized(chatLock) {
            _activeChat.value?.let { refreshes[it.sessionId]?.job?.cancel() }
            _activeChat.value = null
            streamed.clear()
            watchedSessionId?.let { webSocket?.send("""{"type":"unwatch","sessionId":"$it"}""") }
            watchedSessionId = null
        }
    }

    /**
     * Subscribes to transcript updates that continue from the revision the chat already has. A workstation
     * without revisions answers every request with the whole transcript, so there one per connection is enough.
     */
    private fun watchActiveSession(sessionId: String) {
        synchronized(chatLock) {
            val chat = _activeChat.value?.takeIf { it.sessionId == sessionId } ?: return
            if (chat.rev == null && watchedSessionId == sessionId) return
            val rev = chat.rev?.let { ""","rev":$it""" }.orEmpty()
            val isSent = webSocket?.send("""{"type":"watch","sessionId":"$sessionId","delta":true$rev}""")
            if (isSent == true) watchedSessionId = sessionId
        }
    }

    /**
     * Loads the session again, replacing a reload that is still running. [error] stays visible afterwards, for
     * failures that are the reason for reloading.
     */
    fun reloadActiveSession(sessionId: String, error: String? = null) {
        synchronized(chatLock) {
            val previous = refreshes[sessionId]
            val reason = error ?: previous?.error
            val job = scope.launch(start = CoroutineStart.LAZY) { refreshSession(sessionId, reason) }
            refreshes[sessionId] = Refresh(job, reason)
            previous?.job?.cancel()
            job.invokeOnCompletion {
                synchronized(chatLock) { if (refreshes[sessionId]?.job === job) refreshes.remove(sessionId) }
            }
            job.start()
        }
    }

    /** For updates that cannot be applied. A reload that is already running makes up for them as well. */
    private fun resync(sessionId: String) {
        synchronized(chatLock) {
            val chat = _activeChat.value
            if (chat?.sessionId == sessionId && sessionId !in refreshes) reloadActiveSession(sessionId, chat.error)
        }
    }

    private suspend fun refreshSession(sessionId: String, error: String?) {
        val knownPermissions = _pendingPermissions.value
        val knownChat = _activeChat.value?.takeIf { it.sessionId == sessionId }
        val acceptedIds = knownChat?.messages.orEmpty().filter { it.isLocal }.mapTo(HashSet()) { it.id } - promptsInFlight
        val known = sessionCache[sessionId]
        try {
            val snapshot = api.fetchSession(sessionId, known?.etag)
            val detail = when {
                snapshot != null -> {
                    val knownMessages = _activeChat.value?.takeIf { it.sessionId == sessionId }?.messages
                        ?: known?.detail?.messages.orEmpty()
                    snapshot.detail.copy(messages = snapshot.detail.messages.reusing(knownMessages))
                }
                known != null -> known.detail
                else -> throw IOException("Unexpected answer") // "Unchanged" without having asked for it
            }
            val job = currentCoroutineContext()
            synchronized(chatLock) {
                job.ensureActive()
                if (snapshot != null) sessionCache[sessionId] = CachedSession(detail, snapshot.etag)
                showDetail(sessionId, detail, knownChat, acceptedIds, error)
            }
            mergePermissions(knownPermissions, detail.live?.pendingPermissions.orEmpty()) { it.sessionId == sessionId }
            if (isForeground && _activeChat.value?.sessionId == sessionId) {
                markSessionRead(sessionId, detail.meta.stepCount)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateChat(sessionId) { it.copy(isLoading = false, error = error ?: explain(e)) }
        }
        watchActiveSession(sessionId)
    }

    /** [knownChat] is the chat, and [acceptedIds] the prompts the workstation had accepted, when [detail] was requested. */
    private fun showDetail(
        sessionId: String,
        detail: SessionDetailResponse,
        knownChat: ActiveChatState?,
        acceptedIds: Set<String>,
        error: String?,
    ) {
        val live = detail.live
        val streaming = live?.streaming
        val isRunning = live?.running == true || detail.meta.status == "running"
        val missingPrompts = _activeChat.value?.takeIf { it.sessionId == sessionId }
            ?.promptsMissingIn(detail.messages, isRunning, acceptedIds::contains).orEmpty()
        // The answer dates from before the prompt, so it knows nothing of the turn either
        val isOutrun = missingPrompts.isNotEmpty() && !isRunning
        if (_activeChat.value?.sessionId == sessionId && !isOutrun) {
            if (streaming != null) streamed.catchUpWith(streaming.text) else streamed.clear()
        }
        updateChat(sessionId) { prev ->
            val earlier = prev.earlierThan(detail.messages)
            val knownCallIds = knownChat?.streamingToolCalls.orEmpty().mapTo(HashSet()) { it.id }
            streaming?.toolCalls?.mapTo(knownCallIds) { it.id }
            val newCalls = if (streaming != null) prev.streamingToolCalls.filter { it.id !in knownCallIds } else emptyList()
            val reported = ActiveChatState(
                sessionId = sessionId,
                rev = detail.rev,
                title = detail.meta.title.ifBlank { live?.title ?: "Session" },
                cwd = detail.meta.cwd.ifBlank { live?.cwd ?: "" },
                workspaceName = detail.meta.workspaceName,
                isLoading = false,
                isRunning = isRunning || isOutrun,
                messages = detail.messages + missingPrompts,
                hasStreamingText = streamingText.value.isNotEmpty(),
                hasStreamingThinking = if (isOutrun) prev.hasStreamingThinking else !streaming?.thinking.isNullOrBlank(),
                streamingToolCalls = if (isOutrun) prev.streamingToolCalls else streaming?.toolCalls.orEmpty() + newCalls,
                plan = live?.plan.orEmpty(),
                liveActivity = if (isOutrun) prev.liveActivity else live?.liveActivity.orEmpty(),
                usage = live?.usage,
                currentModelId = live?.currentModelId?.ifBlank { prev.currentModelId }
                    ?: prev.currentModelId.ifBlank { _models.value.firstOrNull()?.modelId.orEmpty() },
                currentModeId = live?.currentModeId ?: prev.currentModeId,
                availableModels = live?.availableModels?.ifEmpty { _models.value } ?: _models.value,
                availableModes = mergeModes(live?.availableModes.orEmpty()),
                configOptions = live?.configOptions.orEmpty(),
                availableCommands = live?.availableCommands?.ifEmpty { _commands.value } ?: _commands.value,
                git = detail.git,
                subagents = detail.subagents,
                backgroundTasks = detail.backgroundTasks,
                artifacts = detail.artifacts,
                hasEarlierMessages = detail.hasEarlierMessages,
                // Whatever kept them from loading may be over
                earlier = if (earlier.status == EarlierMessages.Status.FAILED) earlier.copy(status = EarlierMessages.Status.IDLE) else earlier,
                queuedMessages = live?.queuedMessages.orEmpty(),
                // An event that overtook this response is the newer information
                pendingQuestion = if (prev.pendingQuestion != knownChat?.pendingQuestion) prev.pendingQuestion else live?.pendingQuestion,
                terminalState = detail.meta.terminalState,
                forkedFrom = detail.forkedFrom,
                actions = detail.actions,
                terminalPanel = detail.terminalPanel,
                terminalAttachments = detail.terminalAttachments,
                terminalMovedTo = prev.terminalMovedTo,
                isArchived = !detail.meta.isActive && live?.running != true,
                error = error,
            )
            if (prev.isNewerThan(detail.rev)) reported.withTranscriptOf(prev) else reported
        }
    }

    /** Loads the messages before the oldest one that the open chat shows. */
    fun loadEarlierMessages() {
        val sessionId: String
        val before: String
        synchronized(chatLock) {
            val chat = _activeChat.value ?: return
            if (!chat.hasMoreEarlier || chat.earlier.status == EarlierMessages.Status.LOADING) return
            sessionId = chat.sessionId
            before = chat.oldestMessageId ?: return
            updateChat(sessionId) { it.withEarlierStatus(EarlierMessages.Status.LOADING) }
        }
        scope.launch {
            try {
                val page = api.getEarlierMessages(sessionId, before)
                updateChat(sessionId) { it.withEarlierPage(before, page) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val isUnsupported = (e as? ApiException)?.statusCode == HTTP_NOT_FOUND
                val status = if (isUnsupported) EarlierMessages.Status.UNSUPPORTED else EarlierMessages.Status.FAILED
                updateChat(sessionId) { it.withEarlierStatus(status) }
            }
        }
    }

    /**
     * Loads everything from the message [messageId] on, however far away it is. Returns whether the open chat contains
     * it then.
     */
    suspend fun loadMessagesUntil(sessionId: String, messageId: String): Boolean {
        repeat(MAX_JUMP_REQUESTS) {
            // A page that the user is scrolling to may be on its way
            val chat = activeChat.first { it?.sessionId != sessionId || it.earlier.status != EarlierMessages.Status.LOADING }
            if (chat == null || chat.sessionId != sessionId) return false
            if (chat.contains(messageId)) return true
            val before = chat.oldestMessageId ?: return false
            if (!chat.hasMoreEarlier) return false
            updateChat(sessionId) { it.withEarlierStatus(EarlierMessages.Status.LOADING) }
            var page: EarlierMessagesResponse? = null
            try {
                page = api.getEarlierMessages(sessionId, before, until = messageId)
            } finally {
                updateChat(sessionId) {
                    page?.let { loaded -> it.withEarlierPage(before, loaded) } ?: it.withEarlierStatus(EarlierMessages.Status.IDLE)
                }
            }
        }
        return activeChat.value?.takeIf { it.sessionId == sessionId }?.contains(messageId) == true
    }

    suspend fun searchMessages(sessionId: String, query: String): ChatMatchesResponse = api.searchMessages(sessionId, query)

    /** Gives the session another name, and shows it at once wherever the session is named. */
    suspend fun renameSession(sessionId: String, title: String): RenameResponse {
        val renamed = api.renameSession(sessionId, title)
        _sessions.update { list -> list.map { if (it.id == sessionId) it.copy(title = renamed.title) else it } }
        updateChat(sessionId) { it.copy(title = renamed.title) }
        synchronized(chatLock) {
            sessionCache.update(sessionId) { CachedSession(it.detail.copy(meta = it.detail.meta.copy(title = renamed.title)), etag = null) }
        }
        refreshSessions()
        return renamed
    }

    /** Opens nothing by itself: whoever asked for it may be somewhere else by now. Null while that is already going on. */
    suspend fun forkSession(sessionId: String, messageId: String): ForkResponse? {
        if (messageId in _forkingMessageIds.getAndUpdate { it + messageId }) return null
        val key = "$sessionId $messageId"
        val clientId = forkClientIds.getOrPut(key) { UUID.randomUUID().toString() }
        try {
            val fork = api.forkSession(sessionId, messageId, clientId)
            forkClientIds.remove(key)
            refreshSessions()
            return fork
        } catch (e: ApiException) {
            if (e.statusCode < HTTP_SERVER_ERROR) forkClientIds.remove(key)
            throw e
        } finally {
            _forkingMessageIds.update { it - messageId }
        }
    }

    suspend fun loadRewindPreview(sessionId: String, messageId: String): RewindPreview = api.getRewindPreview(sessionId, messageId)

    /**
     * Rewinds the conversation in its terminal to the point before a message. The chat is loaded again in any case: it also
     * has to show what has become of a rewind whose answer got lost, and what else was the reason for a refusal.
     */
    suspend fun rewindSession(sessionId: String, messageId: String, scope: RewindScope): RewindResponse {
        val key = "$sessionId $messageId ${scope.id}"
        val clientId = rewindClientIds.getOrPut(key) { UUID.randomUUID().toString() }
        try {
            val result = api.rewindSession(sessionId, messageId, scope, clientId)
            rewindClientIds.remove(key)
            if (result.startsNewSession) rewoundToStart += sessionId
            return result
        } catch (e: ApiException) {
            if (e.statusCode < HTTP_SERVER_ERROR) rewindClientIds.remove(key)
            throw e
        } finally {
            if (_activeChat.value?.sessionId == sessionId) reloadActiveSession(sessionId, _activeChat.value?.error)
        }
    }

    /** Whether the user has asked for the move of the terminal that [from] was left with, which is true once. */
    fun takeOwnMove(from: String): Boolean = rewoundToStart.remove(from)

    private fun onTerminalMoved(from: String, to: String) {
        updateChat(from) { it.copy(terminalMovedTo = to) }
        _activeChat.update { chat ->
            when {
                chat?.sessionId == to -> chat.copy(terminalMovedTo = null) // It is back
                chat?.terminalMovedTo == from -> chat.copy(terminalMovedTo = to)
                else -> chat
            }
        }
        // A prompt that was the reason for it runs in the other session, so nothing would end the turn that is shown here
        if (_activeChat.value?.sessionId == from) {
            endStream(from)
            reloadActiveSession(from)
        }
        refreshSessions()
    }

    /** Shows a stopped task as such only once the workstation says so, which it also does after a refusal. */
    suspend fun stopTasks(sessionId: String, target: StopTarget) {
        try {
            api.stopTasks(sessionId, target)
        } finally {
            if (_activeChat.value?.sessionId == sessionId) reloadActiveSession(sessionId, _activeChat.value?.error)
        }
    }

    /**
     * Moves images to the message that is being written in the terminal, without sending it. Returns whether they are there;
     * if not, the chat says why.
     */
    suspend fun stageAttachments(sessionId: String, images: List<ImageAttachmentPayload>): Boolean {
        val staging = unconfirmedStaging?.takeIf { it.sessionId == sessionId && it.images == images } ?: Staging(sessionId, images)
        unconfirmedStaging = staging
        var refusal: String? = null
        try {
            val receipt = api.stageAttachments(sessionId, images, staging.clientId)
            unconfirmedStaging = null
            updateChat(sessionId) { it.copy(terminalAttachments = receipt.terminalAttachments, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.statusCode < HTTP_SERVER_ERROR) unconfirmedStaging = null
            refusal = explain(e)
            updateChat(sessionId) { it.copy(error = refusal) }
        }
        if (_activeChat.value?.sessionId == sessionId) reloadActiveSession(sessionId, refusal)
        return refusal == null
    }

    suspend fun loadTerminalScreen(sessionId: String): TerminalScreen = api.getTerminalScreen(sessionId)

    /** Closes what [screen] shows. The workstation refuses if something else is open by now. */
    suspend fun closeTerminalPanel(sessionId: String, screen: TerminalScreen): TerminalKeyReceipt =
        api.pressTerminalKey(sessionId, TERMINAL_ESCAPE, screen.screenId)

    /** The same for a [panel] that is only known by its title. What it shows is looked at first. */
    suspend fun closeTerminalPanel(sessionId: String, panel: TerminalPanel) {
        try {
            val screen = loadTerminalScreen(sessionId)
            // Without it, there is nothing left to close, or something that only the person who asked can decide on
            if (screen.canClose && screen.title == panel.title) closeTerminalPanel(sessionId, screen)
        } finally {
            if (_activeChat.value?.sessionId == sessionId) reloadActiveSession(sessionId, _activeChat.value?.error)
        }
    }

    /** For what the screen has asked for itself. */
    fun showError(sessionId: String, e: Throwable) = updateChat(sessionId) { it.copy(error = explain(e)) }

    /** Applies [change] to the open chat and keeps what is cached for it up to date. */
    private fun updateTranscript(sessionId: String, change: (ActiveChatState) -> ActiveChatState) {
        synchronized(chatLock) {
            val before = _activeChat.value
            updateChat(sessionId, change)
            val after = _activeChat.value
            if (after == null || after === before || after.sessionId != sessionId) return
            sessionCache.update(sessionId) { CachedSession(it.detail.withTranscriptOf(after), etag = null) }
        }
    }

    private fun onTranscript(sessionId: String, raw: String) {
        val update = decodeOrNull<TranscriptUpdate>(raw) ?: return resync(sessionId)
        updateTranscript(sessionId) { chat ->
            if (chat.isStreaming || chat.isNewerThan(update.rev)) return@updateTranscript chat
            chat.withReported(update, update.rev, update.messages.reusing(chat.messages))
        }
    }

    private fun onDelta(sessionId: String, raw: String) {
        val delta = decodeOrNull<SessionDelta>(raw) ?: return resync(sessionId)
        var isInSync = true
        updateTranscript(sessionId) { chat ->
            isInSync = true
            if (chat.isStreaming || chat.rev == delta.rev || chat.isNewerThan(delta.rev)) return@updateTranscript chat
            val messages = if (delta.baseRev != null && delta.baseRev == chat.rev) {
                applyDelta(chat.messages, delta.payload.upserts, delta.payload.messageOrder)
            } else {
                null
            }
            isInSync = messages != null
            if (messages == null) chat else chat.withReported(delta.payload, delta.rev, messages)
        }
        if (!isInSync) resync(sessionId)
    }

    /** The workstation may report something else before it has got around to a prompt. */
    private fun ActiveChatState.withReported(update: TranscriptUpdate, rev: Long?, messages: List<ChatMessage>): ActiveChatState {
        val missing = promptsMissingIn(messages, isRunning = false) { it !in promptsInFlight }
        val updated = withTranscript(update, rev, messages + missing)
        return if (missing.isEmpty()) updated else updated.copy(isRunning = true, liveActivity = liveActivity)
    }

    private inline fun <reified T> decodeOrNull(raw: String): T? = try {
        api.json.decodeFromString<T>(raw)
    } catch (_: SerializationException) {
        null
    }

    suspend fun createAndOpenSession(
        cwd: String,
        modelId: String?,
        modeId: String?,
        thoughtLevel: String?,
        initialPrompt: String = "",
    ): String {
        val created = api.createSession(cwd, modelId, modeId, thoughtLevel)
        val workspaceName = cwd.pathName()
        closeActiveSession()
        _activeChat.value = ActiveChatState(
            sessionId = created.sessionId,
            title = created.title.ifBlank { workspaceName.ifBlank { "New session" } },
            cwd = created.cwd,
            workspaceName = workspaceName,
            isLoading = false,
            isRunning = false,
            currentModelId = created.currentModelId,
            currentModeId = created.currentModeId,
            availableModels = created.availableModels.ifEmpty { _models.value },
            availableModes = created.availableModes.ifEmpty { DEFAULT_MODES },
            configOptions = created.configOptions,
            availableCommands = created.availableCommands,
        )
        refreshSessions()
        if (initialPrompt.isNotBlank()) {
            sendPrompt(initialPrompt)
        }
        return created.sessionId
    }

    private inline fun updateChat(sessionId: String, change: (ActiveChatState) -> ActiveChatState) {
        _activeChat.update { chat -> if (chat?.sessionId == sessionId) change(chat) else chat }
    }

    /** [clientId] is that of the [UnsentDraft] if this is the same prompt once more. */
    fun sendPrompt(text: String, images: List<ImageAttachmentPayload> = emptyList(), clientId: String? = null) {
        val chat = _activeChat.value ?: return
        val cleanText = text.trim()
        if (cleanText.isEmpty() && images.isEmpty()) return
        // What the terminal is going to record, so that the message shown until then is recognised as the same one
        val sentText = if (cleanText.isEmpty() && chat.terminalState == "synced") imagePromptText(images.map { it.name }) else cleanText

        val sessionId = chat.sessionId
        val promptId = clientId ?: UUID.randomUUID().toString()
        val localId = LOCAL_ID_PREFIX + promptId
        promptsInFlight += localId
        // A reload that finishes at this moment must either see the prompt or be replaced by it
        synchronized(chatLock) {
            if (!chat.isRunning) streamed.clear()
            updateChat(sessionId) {
                if (it.isRunning) {
                    // Queue without replacing the turn that is still streaming
                    val queued = QueuedMessageItem(id = localId, text = sentText, imageCount = images.size)
                    it.copy(queuedMessages = it.queuedMessages + queued, error = null)
                } else {
                    val message = ChatMessage(id = localId, role = "user", text = sentText, imageCount = images.size)
                    it.copy(
                        messages = it.messages + message,
                        isRunning = true,
                        liveActivity = "Thinking...",
                        hasStreamingText = false,
                        hasStreamingThinking = false,
                        streamingToolCalls = emptyList(),
                        error = null,
                    )
                }
            }
        }

        fun giveBack(error: String?) {
            _unsentDrafts.update { it + UnsentDraft(sessionId, cleanText, images, promptId) }
            updateChat(sessionId) {
                it.withoutLocal(localId).copy(isRunning = chat.isRunning && it.isRunning, error = error ?: it.error)
            }
        }

        scope.launch {
            try {
                val receipt = api.sendPrompt(
                    sessionId = sessionId,
                    cwd = chat.cwd,
                    text = sentText,
                    clientId = promptId,
                    images = images,
                    modelId = chat.currentModelId.ifBlank { null },
                    modeId = chat.currentModeId.ifBlank { null },
                )
                if (receipt.cancelled) return@launch giveBack(error = null)
                if (receipt.queued) {
                    val item = QueuedMessageItem(id = receipt.id, text = sentText, imageCount = images.size)
                    updateChat(sessionId) { it.withoutLocal(localId).withQueued(item) }
                }
                promptsInFlight -= localId
                // It may have run long ago; then no event is going to end the turn that is shown now
                if (clientId != null && _activeChat.value?.sessionId == sessionId) reloadActiveSession(sessionId)
            } catch (e: Exception) {
                giveBack(explain(e))
            } finally {
                promptsInFlight -= localId
            }
        }
    }

    private fun ActiveChatState.withoutLocal(localId: String) = copy(
        messages = messages.filterNot { it.id == localId },
        queuedMessages = queuedMessages.filterNot { it.id == localId },
    )

    /** The queue event may arrive before the response that carries the same message. */
    private fun ActiveChatState.withQueued(item: QueuedMessageItem) =
        if (queuedMessages.any { it.id == item.id }) this else copy(queuedMessages = queuedMessages + item)

    /** Hands undelivered prompts back to the composer, each exactly once. */
    fun takeUnsentDrafts(sessionId: String): List<UnsentDraft> {
        val taken = _unsentDrafts.value.filter { it.sessionId == sessionId }
        if (taken.isNotEmpty()) _unsentDrafts.update { it - taken.toSet() }
        return taken
    }

    fun cancelQueuedMessage(message: QueuedMessageItem) = removeQueuedMessage(message)

    /** The text reaches the composer only once it is out of the queue; otherwise it would be sent twice. */
    fun editQueuedMessage(message: QueuedMessageItem) = removeQueuedMessage(message) { sessionId ->
        _unsentDrafts.update { it + UnsentDraft(sessionId, message.text, emptyList()) }
    }

    private fun removeQueuedMessage(message: QueuedMessageItem, onRemoved: (sessionId: String) -> Unit = {}) =
        runForActiveChat { sessionId ->
            api.removeQueuedMessage(sessionId, message.id, message.text)
            updateChat(sessionId) { chat ->
                chat.copy(queuedMessages = chat.queuedMessages.filterNot { it.id == message.id })
            }
            onRemoved(sessionId)
        }

    fun sendQueuedNow() = runForActiveChat { api.sendQueuedNow(it) }

    fun submitQuestionAnswers(requestId: String, answers: List<QuestionAnswerInput>) {
        updateQuestion(requestId) { it.copy(liveActivity = "Thinking...") }
        resolveQuestion(requestId) { api.answerQuestion(it, requestId, answers) }
    }

    fun dismissQuestion(requestId: String) = resolveQuestion(requestId) { api.answerQuestion(it, requestId, cancelled = true) }

    /** The question stays until the workstation has accepted the answer: if that fails, nothing has to be entered again. */
    private fun resolveQuestion(requestId: String, send: suspend (sessionId: String) -> Unit) = runForActiveChat { sessionId ->
        if (requestId in _answeringQuestionIds.getAndUpdate { it + requestId }) return@runForActiveChat
        try {
            send(sessionId)
            updateQuestion(requestId) { it.copy(pendingQuestion = null) }
        } finally {
            _answeringQuestionIds.update { it - requestId }
        }
    }

    private inline fun updateQuestion(requestId: String, change: (ActiveChatState) -> ActiveChatState) {
        _activeChat.update { chat -> if (chat?.pendingQuestion?.requestId == requestId) change(chat) else chat }
    }

    fun unarchiveActiveSession() {
        runForActiveChat { sessionId ->
            api.unarchiveSession(sessionId)
            updateChat(sessionId) { it.copy(isArchived = false) }
            refreshSessions()
        }
    }

    fun archiveActiveSession(closeTerminal: Boolean = false) {
        runForActiveChat { sessionId ->
            api.archiveSession(sessionId, closeTerminal)
            updateChat(sessionId) {
                it.copy(
                    isArchived = true,
                    terminalState = if (closeTerminal) "none" else it.terminalState,
                    isRunning = !closeTerminal && it.isRunning,
                )
            }
            refreshSessions()
        }
    }

    /** Runs an action on the open chat. If it fails, the chat shows why and returns to what the workstation reports. */
    private fun runForActiveChat(action: suspend (sessionId: String) -> Unit) {
        val sessionId = _activeChat.value?.sessionId ?: return
        scope.launch {
            try {
                action(sessionId)
            } catch (e: Exception) {
                reloadActiveSession(sessionId, error = explain(e))
            }
        }
    }

    /**
     * For an answer given in a notification, when the app may have just been started for it. Returns null when the
     * workstation has accepted it, else what went wrong.
     */
    suspend fun sendFromNotification(send: suspend (ApiClient) -> Unit): String? = try {
        if (connectionState.value !is ConnectionState.Connected) {
            connect()
            connectionState.first { it is ConnectionState.Connected || it is ConnectionState.Disconnected }
        }
        send(api)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        explain(e)
    }

    fun reportHomeError(message: String?) {
        _homeError.value = message
    }

    private val strings: AppStrings get() = AppStrings.resolve(settings.language.value)

    private fun explain(e: Throwable): String = strings.errorText(e)

    fun clearError() {
        _activeChat.update { it?.copy(error = null) }
    }

    fun cancelActiveTurn() = runForActiveChat { api.cancelTurn(it) }

    fun updateActiveConfig(modelId: String? = null, modeId: String? = null, thoughtLevel: String? = null) {
        val chat = _activeChat.value ?: return
        updateChat(chat.sessionId) {
            it.copy(
                currentModelId = modelId ?: it.currentModelId,
                currentModeId = modeId ?: it.currentModeId,
            )
        }
        scope.launch {
            try {
                val updated = api.updateSessionConfig(chat.sessionId, chat.cwd, modelId, modeId, thoughtLevel)
                if (updated != null) applyLiveConfig(chat.sessionId, updated, preserveMode = modeId == null)
            } catch (e: Exception) {
                // Showing a mode the agent is not in would hide that it may be running without approvals
                updateChat(chat.sessionId) {
                    it.copy(currentModelId = chat.currentModelId, currentModeId = chat.currentModeId, error = explain(e))
                }
                reloadActiveSession(chat.sessionId, error = explain(e))
            }
        }
    }

    /** The card stays until the workstation has accepted the answer; the agent is blocked for just as long. */
    fun respondToPermission(permission: PermissionRequest, optionId: String?, cancelled: Boolean = false) {
        val requestId = permission.requestId
        if (requestId in _respondingPermissionIds.value) return
        _respondingPermissionIds.update { it + requestId }
        scope.launch {
            try {
                api.respondPermission(requestId, optionId, cancelled)
                _pendingPermissions.update { list -> list.filterNot { it.requestId == requestId } }
            } catch (e: Exception) {
                // Reloading also drops the card if the request turns out to be answered elsewhere
                reloadActiveSession(permission.sessionId, error = explain(e))
            } finally {
                _respondingPermissionIds.update { it - requestId }
            }
        }
    }

    fun deleteSession(sessionId: String) {
        val deleted = _sessions.getAndUpdate { list -> list.filterNot { it.id == sessionId } }.firstOrNull { it.id == sessionId }
        if (deleted != null) _sessionCounts.update { it?.copy(all = it.all - 1, active = it.active - if (deleted.isActive) 1 else 0) }
        if (_activeChat.value?.sessionId == sessionId) closeActiveSession()
        synchronized(chatLock) {
            refreshes[sessionId]?.job?.cancel()
            sessionCache.remove(sessionId)
        }
        scope.launch {
            try {
                api.deleteSession(sessionId)
            } catch (e: Exception) {
                _homeError.value = explain(e)
            }
            refreshSessions()
        }
    }

    suspend fun loadGitDiff(sessionId: String, filePath: String = ""): GitSummary {
        val git = api.getGit(sessionId, filePath)
        _activeChat.update { if (it?.sessionId == sessionId) it.copy(git = git) else it }
        return git
    }

    /** The connection to a daemon that is too old to search files. An updated one comes with a new connection. */
    @Volatile
    private var connectionWithoutFileSearch: ConnectionState? = null

    /** Suggestions while a file is being named, or null when there are none to be had: that is no reason to disturb. */
    suspend fun searchFiles(sessionId: String, query: String): List<WorkspaceFile>? {
        val connection = connectionState.value
        if (connection === connectionWithoutFileSearch) return null
        return try {
            api.searchFiles(sessionId, query).files
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if ((e as? ApiException)?.statusCode == HTTP_NOT_FOUND) connectionWithoutFileSearch = connection
            null
        }
    }

    suspend fun browseDirectories(path: String = ""): DirectoryBrowseResponse = api.browseDirs(path)

    suspend fun createDirectory(parentPath: String, name: String, gitInit: Boolean = false): CreateDirectoryResponse =
        api.createDir(parentPath, name, gitInit)

    private fun handleSocketEvent(raw: String) {
        // Most events belong to other sessions. Telling that from the envelope saves decoding their transcripts
        val (type, envelopeSessionId) = peekEnvelope(raw) ?: return
        val sessionId = envelopeSessionId.orEmpty()
        if (type in OPEN_CHAT_EVENTS && sessionId != _activeChat.value?.sessionId) return
        when (type) {
            "transcript_updated", "session_update" -> return onTranscript(sessionId, raw)
            "session_delta" -> return onDelta(sessionId, raw)
        }
        val obj = decodeOrNull<JsonObject>(raw) ?: return

        when (type) {
            "hello" -> {
                val perms = obj["pendingPermissions"]?.jsonArray?.mapNotNull {
                    runCatching { api.json.decodeFromJsonElement<PermissionRequest>(it) }.getOrNull()
                }.orEmpty()
                _pendingPermissions.value = perms
                perms.forEach(::announcePermission)
                // The list that is loading may be older than this connection
                questionSessionIds.clear()
                val loading = synchronized(sessionsLock) { sessionsJob }
                scope.launch {
                    loading?.join()
                    refreshSessions()
                }
            }

            "turn_started" -> {
                markSessionRead(sessionId)
                updateChat(sessionId) { it.copy(isRunning = true, error = null) }
                refreshSessions()
            }

            "terminal_moved" -> {
                val (from, to) = listOf("fromSessionId", "toSessionId").map { obj[it]?.jsonPrimitive?.contentOrNull ?: return }
                onTerminalMoved(from, to)
            }

            "session_read" -> markSessionRead(sessionId)

            "sessions_changed" -> refreshSessions()

            "stream_text" -> {
                val delta = obj["delta"]?.jsonPrimitive?.contentOrNull ?: return
                streamed.append(delta)
                updateChat(sessionId) {
                    if (it.isRunning && it.hasStreamingText) it else it.copy(isRunning = true, hasStreamingText = true)
                }
            }

            "stream_thinking" -> {
                val delta = obj["delta"]?.jsonPrimitive?.contentOrNull ?: return
                updateChat(sessionId) {
                    it.copy(isRunning = true, hasStreamingThinking = it.hasStreamingThinking || delta.isNotBlank())
                }
            }

            "stream_tool_call" -> {
                val tcEl = obj["toolCall"] ?: return
                val tc = runCatching { api.json.decodeFromJsonElement<ToolCallItem>(tcEl) }.getOrNull() ?: return
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    val updated = chat.streamingToolCalls.toMutableList()
                    val idx = updated.indexOfFirst { it.id == tc.id }
                    if (idx >= 0) updated[idx] = tc else updated.add(tc)
                    chat.copy(streamingToolCalls = updated)
                }
            }

            "stream_tool_update" -> {
                val patchObj = obj["toolCall"]?.jsonObject ?: return
                val id = patchObj["id"]?.jsonPrimitive?.contentOrNull ?: return
                val status = patchObj["status"]?.jsonPrimitive?.contentOrNull
                val title = patchObj["title"]?.jsonPrimitive?.contentOrNull
                val output = patchObj["output"]?.jsonPrimitive?.contentOrNull
                val diff = patchObj["diff"]?.let {
                    runCatching { api.json.decodeFromJsonElement<ToolDiff>(it) }.getOrNull()
                }
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    val updated = chat.streamingToolCalls.map { tc ->
                        if (tc.id != id) tc else tc.copy(
                            status = status ?: tc.status,
                            title = title ?: tc.title,
                            output = if (!output.isNullOrEmpty()) output else tc.output,
                            diff = diff ?: tc.diff,
                        )
                    }
                    chat.copy(streamingToolCalls = updated)
                }
            }

            "stream_plan" -> {
                val entries = obj["entries"]?.jsonArray?.mapNotNull {
                    runCatching { api.json.decodeFromJsonElement<PlanEntry>(it) }.getOrNull()
                }.orEmpty()
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    chat.copy(plan = entries)
                }
            }

            "stream_overview" -> {
                val overview = decodeOrNull<TranscriptUpdate>(raw) ?: return
                updateChat(sessionId) { chat ->
                    chat.copy(
                        subagents = overview.subagents ?: chat.subagents,
                        backgroundTasks = overview.backgroundTasks ?: chat.backgroundTasks,
                        artifacts = overview.artifacts ?: chat.artifacts,
                    )
                }
            }

            "stream_usage" -> {
                val usageEl = obj["usage"] ?: return
                val usage = runCatching { api.json.decodeFromJsonElement<SessionUsage>(usageEl) }.getOrNull() ?: return
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    chat.copy(usage = usage)
                }
            }

            "session_info" -> {
                val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: return
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    chat.copy(title = title)
                }
                refreshSessions()
            }

            "session_config" -> {
                val stateEl = obj["state"] ?: return
                val live = runCatching { api.json.decodeFromJsonElement<LiveSessionState>(stateEl) }.getOrNull() ?: return
                applyLiveConfig(sessionId, live)
            }

            "session_commands" -> {
                val cmds = obj["commands"]?.jsonArray?.mapNotNull {
                    runCatching { api.json.decodeFromJsonElement<SlashCommandInfo>(it) }.getOrNull()
                }.orEmpty()
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    chat.copy(availableCommands = cmds)
                }
            }

            "permission_request" -> {
                val permEl = obj["permission"] ?: return
                val perm = runCatching { api.json.decodeFromJsonElement<PermissionRequest>(permEl) }.getOrNull() ?: return
                _pendingPermissions.update { list -> (list.filterNot { it.requestId == perm.requestId }) + perm }
                announcePermission(perm)
            }

            "permission_resolved" -> {
                val reqId = obj["requestId"]?.jsonPrimitive?.contentOrNull ?: return
                _pendingPermissions.update { list -> list.filterNot { it.requestId == reqId } }
                settings.settleRequest(requestKey(sessionId, reqId))
                clearAlerts(sessionId)
                _pendingPermissions.value.firstOrNull { it.sessionId == sessionId }
                    ?.let { notify(sessionId, AppNotificationEvent.PermissionNeeded(it, isReminder = true)) }
            }

            "question_request" -> {
                val qEl = obj["question"] ?: return
                val q = runCatching { api.json.decodeFromJsonElement<PendingQuestion>(qEl) }.getOrNull() ?: return
                val sessionTitle = obj["sessionTitle"]?.jsonPrimitive?.contentOrNull.orEmpty()
                _activeChat.update { chat ->
                    if (chat?.sessionId != q.sessionId) return@update chat
                    chat.copy(pendingQuestion = q, liveActivity = "Waiting for your answer...")
                }
                questionSessionIds += q.sessionId
                announceQuestion(q, sessionTitle, isAskedNow = true)
            }

            "question_resolved" -> {
                val reqId = obj["requestId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    if (reqId.isBlank() || chat.pendingQuestion?.requestId == reqId) {
                        chat.copy(pendingQuestion = null)
                    } else chat
                }
                if (reqId.isNotBlank()) {
                    settings.settleRequest(requestKey(sessionId, reqId))
                    withdrawnQuestions += requestKey(sessionId, reqId)
                }
                clearAlerts(sessionId)
            }

            "turn_completed" -> {
                val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val finalText = obj["finalText"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val isCancelled = obj["stopReason"]?.jsonPrimitive?.contentOrNull == "cancelled"
                endStream(sessionId)
                if (_activeChat.value?.sessionId == sessionId) reloadActiveSession(sessionId)
                if (!isCancelled) markUnreadUnlessVisible(sessionId)
                refreshSessions()
                refreshStatus(forceUsage = false)
                if (isCancelled) return // By the user, who need not be told
                notify(
                    sessionId,
                    AppNotificationEvent.TurnCompleted(
                        sessionId = sessionId,
                        title = title.ifBlank { titleOf(sessionId) },
                        preview = finalText.take(450).ifBlank { strings.taskCompletedNotif },
                    ),
                )
            }

            "turn_error" -> {
                val err = strings.errorText(
                    code = obj["code"]?.jsonPrimitive?.contentOrNull,
                    message = obj["error"]?.jsonPrimitive?.contentOrNull ?: strings.turnFailedNotif,
                )
                endStream(sessionId, error = err)
                if (_activeChat.value?.sessionId == sessionId) reloadActiveSession(sessionId, error = err)
                markUnreadUnlessVisible(sessionId)
                refreshSessions()
                notify(sessionId, AppNotificationEvent.TurnFailed(sessionId, titleOf(sessionId), err))
            }

            "queue_updated" -> {
                val queued = obj["queuedMessages"]?.jsonArray?.mapNotNull {
                    runCatching { api.json.decodeFromJsonElement<QueuedMessageItem>(it) }.getOrNull()
                }.orEmpty()
                _activeChat.update { chat ->
                    if (chat?.sessionId != sessionId) return@update chat
                    chat.copy(queuedMessages = queued)
                }
            }

        }
    }

    /** Left-over stream buffers would block every later transcript update. */
    private fun endStream(sessionId: String, error: String? = null) {
        if (_activeChat.value?.sessionId == sessionId) streamed.clear()
        updateChat(sessionId) {
            it.copy(
                isRunning = false,
                liveActivity = "",
                hasStreamingText = false,
                hasStreamingThinking = false,
                streamingToolCalls = emptyList(),
                error = error ?: it.error,
            )
        }
    }

    private fun applyLiveConfig(sessionId: String, live: LiveSessionState, preserveMode: Boolean = false) {
        _activeChat.update { chat ->
            if (chat?.sessionId != sessionId) return@update chat
            val nextMode = if (preserveMode && chat.currentModeId.isNotBlank()) {
                chat.currentModeId
            } else {
                live.currentModeId.ifBlank { chat.currentModeId }
            }
            chat.copy(
                currentModelId = live.currentModelId.ifBlank { chat.currentModelId },
                currentModeId = nextMode,
                availableModels = live.availableModels.ifEmpty { chat.availableModels },
                availableModes = mergeModes(live.availableModes.ifEmpty { chat.availableModes }),
                configOptions = live.configOptions.ifEmpty { chat.configOptions },
                availableCommands = live.availableCommands.ifEmpty { chat.availableCommands },
            )
        }
    }

    companion object {
        /** So far that nobody is going to read it all, and a workstation that sends nonsense cannot keep the phone busy. */
        private const val MAX_JUMP_REQUESTS = 24

        /** Two bytes each at most, so this is up to 32 MB of transcripts. */
        private const val MAX_CACHED_CHARS = 16L * 1024 * 1024

        /** Networks give these out anew. Names and public addresses stay what they are. */
        private val PRIVATE_ADDRESS = Regex("""://(192\.168\.|10\.|172\.|100\.|127\.0\.0\.1|localhost)""")

        /** The transports that can carry another address of the workstation: LAN or Tailscale. */
        private val TRANSPORTS = intArrayOf(
            NetworkCapabilities.TRANSPORT_CELLULAR,
            NetworkCapabilities.TRANSPORT_WIFI,
            NetworkCapabilities.TRANSPORT_BLUETOOTH,
            NetworkCapabilities.TRANSPORT_ETHERNET,
            NetworkCapabilities.TRANSPORT_VPN,
        )

        /** Events that change nothing but the chat on screen. */
        private val OPEN_CHAT_EVENTS = setOf(
            "session_update",
            "session_delta",
            "transcript_updated",
            "stream_text",
            "stream_thinking",
            "stream_tool_call",
            "stream_tool_update",
            "stream_plan",
            "stream_overview",
            "stream_usage",
            "session_config",
            "session_commands",
            "queue_updated",
        )

        val DEFAULT_MODES = listOf(
            ModeInfo("default", "Default", "Ask before edits and commands"),
            ModeInfo("accept-edits", "Accept edits", "Approve workspace edits automatically"),
            ModeInfo("auto", "Auto", "Approve edits and safe commands automatically"),
            ModeInfo("bypass", "Bypass permissions", "Skip all permission checks (--dangerously-skip-permissions)"),
            ModeInfo("plan", "Plan", "Plan carefully before executing"),
        )

        fun mergeModes(fromAcp: List<ModeInfo>): List<ModeInfo> {
            if (fromAcp.isEmpty()) return DEFAULT_MODES
            val hasBypass = fromAcp.any { it.id == "bypass" }
            return if (hasBypass) fromAcp else fromAcp + DEFAULT_MODES.first { it.id == "bypass" }
        }
    }
}
