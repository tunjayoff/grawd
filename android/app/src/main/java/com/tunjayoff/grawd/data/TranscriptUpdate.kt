package com.tunjayoff.grawd.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

/** Stand for "not mentioned", which is different from `null`: that means there is nothing of the kind any more. */
private val QUESTION_NOT_MENTIONED = PendingQuestion(requestId = "\u0000")
private val PANEL_NOT_MENTIONED = TerminalPanel(kind = "\u0000")
private val ATTACHMENTS_NOT_MENTIONED = TerminalAttachments(count = -1)

/** What the workstation reports about a transcript: all of its messages, or in a delta only the changed ones. */
@Serializable
data class TranscriptUpdate(
    val rev: Long? = null,
    val messages: List<ChatMessage> = emptyList(),
    val upserts: List<ChatMessage> = emptyList(),
    val messageOrder: List<String> = emptyList(),
    val hasEarlierMessages: Boolean? = null,
    val title: String? = null,
    val forkedFrom: ForkedFrom? = null,
    val actions: SessionActions? = null,
    val terminalState: String? = null,
    val terminalPanel: TerminalPanel? = PANEL_NOT_MENTIONED,
    val terminalAttachments: TerminalAttachments? = ATTACHMENTS_NOT_MENTIONED,
    val isRunning: Boolean? = null,
    val plan: List<PlanEntry>? = null,
    val liveActivity: String? = null,
    val usage: SessionUsage? = null,
    val subagents: List<SubagentSummary>? = null,
    val backgroundTasks: List<BackgroundTaskInfo>? = null,
    val artifacts: List<ArtifactInfo>? = null,
    val queuedMessages: List<QueuedMessageItem>? = null,
    val pendingQuestion: PendingQuestion? = QUESTION_NOT_MENTIONED,
) {
    fun questionOr(current: PendingQuestion?): PendingQuestion? =
        if (pendingQuestion == QUESTION_NOT_MENTIONED) current else pendingQuestion

    fun panelOr(current: TerminalPanel?): TerminalPanel? =
        if (terminalPanel == PANEL_NOT_MENTIONED) current else terminalPanel

    fun attachmentsOr(current: TerminalAttachments?): TerminalAttachments? =
        if (terminalAttachments == ATTACHMENTS_NOT_MENTIONED) current else terminalAttachments
}

/** The changes from [baseRev] to [rev]. They only make sense on top of exactly that revision. */
@Serializable
data class SessionDelta(
    val sessionId: String = "",
    val baseRev: Long? = null,
    val rev: Long? = null,
    val payload: TranscriptUpdate = TranscriptUpdate(),
)

/** Applies a delta to its base. Returns null when it names messages that neither of them contains. */
internal fun applyDelta(base: List<ChatMessage>, upserts: List<ChatMessage>, order: List<String>): List<ChatMessage>? {
    val byId = HashMap<String, ChatMessage>(base.size + upserts.size)
    for (message in base) {
        if (byId.put(message.id, message) != null) return null // Ambiguous ids cannot be ordered
    }
    for (message in upserts) byId[message.id] = message
    return order.map { byId[it] ?: return null }
}

/** Keeps the instances of unchanged messages, so that the UI recognises them without comparing their texts. */
internal fun List<ChatMessage>.reusing(known: List<ChatMessage>): List<ChatMessage> {
    if (known.isEmpty()) return this
    val byId = known.associateBy { it.id }
    return map { message -> byId[message.id]?.takeIf { it == message } ?: message }
}

internal fun ActiveChatState.withTranscript(update: TranscriptUpdate, rev: Long?, messages: List<ChatMessage>) = copy(
    rev = rev,
    messages = messages,
    earlier = earlierThan(messages),
    hasEarlierMessages = update.hasEarlierMessages ?: hasEarlierMessages,
    title = update.title?.ifBlank { null } ?: title,
    forkedFrom = update.forkedFrom ?: forkedFrom,
    actions = update.actions ?: actions,
    terminalState = update.terminalState?.ifBlank { null } ?: terminalState,
    terminalPanel = update.panelOr(terminalPanel),
    terminalAttachments = update.attachmentsOr(terminalAttachments),
    isRunning = update.isRunning ?: isRunning,
    plan = update.plan ?: plan,
    liveActivity = update.liveActivity ?: liveActivity,
    usage = update.usage ?: usage,
    subagents = update.subagents ?: subagents,
    backgroundTasks = update.backgroundTasks ?: backgroundTasks,
    artifacts = update.artifacts ?: artifacts,
    queuedMessages = update.queuedMessages ?: queuedMessages,
    pendingQuestion = update.questionOr(pendingQuestion),
)

/** Whether this is known to be more recent than what the workstation reported as [rev]. */
internal fun ActiveChatState.isNewerThan(rev: Long?): Boolean {
    val own = this.rev
    return own != null && rev != null && own > rev
}

/** The user's own prompt, shown before the workstation has recorded it. */
internal const val LOCAL_ID_PREFIX = "local-"
internal val ChatMessage.isLocal: Boolean get() = id.startsWith(LOCAL_ID_PREFIX)

private val MENTION = Regex("""(?<![\w@])@\[([^\]\n]+)](?!\()""")

/** The workstation reports a mentioned file as "@src/a.txt", also when it was typed as "@[src/a.txt]". Keep in sync with store.js */
internal fun String.withPlainMentions(): String = replace(MENTION, "@$1")

/**
 * The prompts of this chat that [reported] does not know of yet. One that the workstation has accepted, as
 * told by [isAccepted], can only be missing for as long as its turn is running.
 */
internal fun ActiveChatState.promptsMissingIn(
    reported: List<ChatMessage>,
    isRunning: Boolean,
    isAccepted: (id: String) -> Boolean,
): List<ChatMessage> {
    val local = messages.filter { it.isLocal && (isRunning || !isAccepted(it.id)) }
    if (local.isEmpty()) return local
    val knownIds = messages.mapTo(HashSet()) { it.id }
    val recorded = reported.filter { it.role == "user" && it.id !in knownIds }
    return local.filter { prompt -> recorded.none { prompt.text.withPlainMentions() in it.text.withPlainMentions() } }
}

/** For a response that was overtaken by an update: everything a transcript update contains is taken from [newer]. */
internal fun ActiveChatState.withTranscriptOf(newer: ActiveChatState) = copy(
    rev = newer.rev,
    messages = newer.messages,
    earlier = newer.earlier,
    hasEarlierMessages = newer.hasEarlierMessages,
    title = newer.title,
    forkedFrom = newer.forkedFrom,
    actions = newer.actions,
    terminalState = newer.terminalState,
    terminalPanel = newer.terminalPanel,
    terminalAttachments = newer.terminalAttachments,
    isRunning = newer.isRunning,
    plan = newer.plan,
    liveActivity = newer.liveActivity,
    usage = newer.usage,
    subagents = newer.subagents,
    backgroundTasks = newer.backgroundTasks,
    artifacts = newer.artifacts,
    queuedMessages = newer.queuedMessages,
    pendingQuestion = newer.pendingQuestion,
)

internal fun SessionDetailResponse.withTranscriptOf(chat: ActiveChatState) = copy(
    rev = chat.rev,
    messages = chat.messages.filterNot { it.isLocal },
    hasEarlierMessages = chat.hasEarlierMessages,
    forkedFrom = chat.forkedFrom,
    actions = chat.actions,
    terminalPanel = chat.terminalPanel,
    terminalAttachments = chat.terminalAttachments,
    meta = meta.copy(title = chat.title, terminalState = chat.terminalState),
    live = live?.copy(
        running = chat.isRunning,
        plan = chat.plan,
        liveActivity = chat.liveActivity,
        usage = chat.usage,
        queuedMessages = chat.queuedMessages,
        pendingQuestion = chat.pendingQuestion,
        streaming = null,
    ),
    subagents = chat.subagents,
    backgroundTasks = chat.backgroundTasks,
    artifacts = chat.artifacts,
)

/** Roughly how many characters the session keeps in memory. */
internal fun SessionDetailResponse.textLength(): Long {
    var length = git.diff.length.toLong()
    for (message in messages) {
        length += message.text.length + message.thinking.length
        for (call in message.toolCalls) {
            length += call.output.length + (call.diff?.let { it.oldText.length + it.newText.length } ?: 0)
            for (arg in call.args.values) length += (arg as? JsonPrimitive)?.content?.length ?: 0
        }
    }
    return length
}
