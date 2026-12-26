package com.tunjayoff.grawd.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonTransformingSerializer

/** Agents may describe a tool call with any JSON. What is not an object is shown under a name of its own. */
internal object ArgumentsSerializer :
    JsonTransformingSerializer<Map<String, JsonElement>>(MapSerializer(String.serializer(), JsonElement.serializer())) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        element as? JsonObject ?: JsonObject(mapOf("input" to element))
}

@Serializable
data class SessionSummary(
    val id: String = "",
    val title: String = "Untitled session",
    val preview: String = "",
    val cwd: String = "",
    val workspaceName: String = "",
    val stepCount: Int = 0,
    val status: String = "idle",
    val updatedAt: String = "",
    val hasPendingPermission: Boolean = false,
    val hasPendingQuestion: Boolean = false,
    val hasError: Boolean = false,
    val lastError: String = "",
    val model: String = "",
    val mode: String = "",
    val terminalState: String = "none",
    val terminalFocused: Boolean = false,
    val terminalReadAt: Long = 0L,
    val isActive: Boolean = false,
)

@Serializable
data class ToolDiff(
    val path: String = "",
    val oldText: String = "",
    val newText: String = "",
)

@Serializable
data class QaPairItem(
    val question: String = "",
    val answer: String = "",
)

@Serializable
data class ToolCallItem(
    val id: String = "",
    val name: String = "tool",
    val kind: String = "tool",
    val title: String = "",
    val status: String = "completed",
    @Serializable(with = ArgumentsSerializer::class)
    val args: Map<String, JsonElement> = emptyMap(),
    val output: String = "",
    val exitCode: Int? = null,
    val diff: ToolDiff? = null,
    val qaPairs: List<QaPairItem> = emptyList(),
)

@Serializable
data class TokenUsage(
    val inputTokens: Int = 0,
    val cacheReadTokens: Int = 0,
    val outputTokens: Int = 0,
)

@Serializable
data class ChatMessage(
    val id: String = "",
    val role: String = "assistant",
    val text: String = "",
    val thinking: String = "",
    val model: String = "",
    val createdAt: String = "",
    val toolCalls: List<ToolCallItem> = emptyList(),
    val usage: TokenUsage? = null,
    val imageCount: Int = 0,
    val attachments: List<String> = emptyList(),
)

@Serializable
data class PermissionOption(
    val optionId: String = "",
    val name: String = "",
    val kind: String = "allow_once",
)

@Serializable
data class PermissionRequest(
    val requestId: String = "",
    val sessionId: String = "",
    val title: String = "Permission required",
    val kind: String = "execute",
    @Serializable(with = ArgumentsSerializer::class)
    val rawInput: Map<String, JsonElement> = emptyMap(),
    val options: List<PermissionOption> = emptyList(),
    val createdAt: String = "",
    /** False when the workstation could not tell for certain what a terminal asks: then it can only be denied here. */
    val isVerified: Boolean = true,
)

@Serializable
data class ModelInfo(
    val modelId: String = "",
    val name: String = "",
)

@Serializable
data class ModeInfo(
    val id: String = "",
    val name: String = "",
    val description: String = "",
)

@Serializable
data class ConfigOptionChoice(
    val value: String = "",
    val name: String = "",
    val description: String = "",
)

@Serializable
data class ConfigOption(
    val id: String = "",
    val name: String = "",
    val category: String = "",
    val currentValue: String = "",
    val options: List<ConfigOptionChoice> = emptyList(),
)

@Serializable
data class SlashCommandInfo(
    val name: String = "",
    val description: String = "",
)

/** A file or folder in the working folder of a session. [path] is relative to it and uses "/"; that of a folder ends with one. */
@Serializable
data class WorkspaceFile(
    val path: String = "",
    val kind: String = "file",
) {
    val isDirectory: Boolean get() = kind == "directory"
    val name: String get() = path.trimEnd('/').substringAfterLast('/')
    val parent: String get() = path.trimEnd('/').substringBeforeLast('/', "")
}

@Serializable
data class WorkspaceFilesResponse(
    val files: List<WorkspaceFile> = emptyList(),
    val truncated: Boolean = false,
)

@Serializable
data class PlanEntry(
    val content: String = "",
    val status: String = "pending",
    val priority: String = "",
)

@Serializable
data class SessionUsage(
    val used: Int = 0,
    val size: Int = 0,
)

@Serializable
data class StreamingBuffer(
    val text: String = "",
    val thinking: String = "",
    val toolCalls: List<ToolCallItem> = emptyList(),
    val startedAt: String = "",
)

@Serializable
data class QueuedMessageItem(
    val id: String = "",
    val text: String = "",
    val imageCount: Int = 0,
)

@Serializable
data class QuestionItem(
    val key: String = "",
    val question: String = "",
    val options: List<String> = emptyList(),
    val isMultiSelect: Boolean = false,
    val allowOther: Boolean = true,
)

@Serializable
data class PendingQuestion(
    val requestId: String = "",
    val sessionId: String = "",
    val source: String = "terminal",
    val questions: List<QuestionItem> = emptyList(),
    val createdAt: String = "",
)

data class QuestionAnswerInput(
    val key: String,
    val selectedIndices: List<Int> = emptyList(),
    val selectedValues: List<String> = emptyList(),
    val customText: String = "",
)

@Serializable
data class LiveSessionState(
    val sessionId: String = "",
    val cwd: String = "",
    val title: String = "",
    val running: Boolean = false,
    val currentModelId: String = "",
    val currentModeId: String = "default",
    val configOptions: List<ConfigOption> = emptyList(),
    val availableModels: List<ModelInfo> = emptyList(),
    val availableModes: List<ModeInfo> = emptyList(),
    val availableCommands: List<SlashCommandInfo> = emptyList(),
    val usage: SessionUsage? = null,
    val plan: List<PlanEntry> = emptyList(),
    val liveActivity: String = "",
    val pendingPermissions: List<PermissionRequest> = emptyList(),
    val pendingQuestion: PendingQuestion? = null,
    val streaming: StreamingBuffer? = null,
    val queuedMessages: List<QueuedMessageItem> = emptyList(),
)

/** What the daemon did with a prompt: started a turn, queued it under `id`, or dropped it because it was stopped first. */
@Serializable
data class PromptReceipt(
    val id: String = "",
    val queued: Boolean = false,
    val cancelled: Boolean = false,
)

@Serializable
data class RotatedToken(val token: String)

@Serializable
data class ErrorResponse(val error: String = "", val code: String? = null, val details: JsonObject? = null)

@Serializable
data class GitChangedFile(
    val status: String = "",
    val path: String = "",
)

@Serializable
data class GitSummary(
    val isRepo: Boolean = false,
    val branch: String = "",
    val dirty: Boolean = false,
    val changedCount: Int = 0,
    val files: List<GitChangedFile> = emptyList(),
    val diff: String = "",
)

@Serializable
data class SubagentSummary(
    val id: String = "",
    val title: String = "Subagent",
    val agentName: String = "subagent",
    val preview: String = "",
    val status: String = "idle",
    val stepCount: Int = 0,
    val updatedAt: String = "",
    val killed: Boolean = false,
    /** Whoever has started it: the session, or another one of its subagents. Older workstations only list those of the session. */
    val parentId: String = "",
    /** 0 for a subagent of the session itself, 1 for one that such a subagent has started, and so on. */
    val depth: Int = 0,
) {
    /** Also "active", which is a subagent that waits for a command of its own. */
    val isAtWork: Boolean get() = !killed && status in WORKING_STATUSES

    /** Before it was done. */
    val isStopped: Boolean get() = status == "stopped"

    private companion object {
        val WORKING_STATUSES = setOf("running", "active", "waiting_approval")
    }
}

@Serializable
data class BackgroundTaskInfo(
    val id: String = "",
    val shortId: String = "",
    val title: String = "",
    val command: String = "",
    val status: String = "running",
    val exitCode: Int? = null,
    val createdAt: String = "",
    val logPath: String = "",
) {
    val isRunning: Boolean get() = status == "running"

    /** Only commands can be stopped by themselves. A timer has none. */
    val isCommand: Boolean get() = command.isNotBlank()
}

@Serializable
data class ArtifactInfo(
    val name: String = "",
    val path: String = "",
    val size: Long = 0,
    val updatedAt: String = "",
)

@Serializable
data class SkillItem(
    val name: String = "",
    val path: String = "",
)

@Serializable
data class McpServerItem(
    val name: String = "",
    val disabled: Boolean = false,
    val transport: String = "stdio",
)

@Serializable
data class CustomizationsSummary(
    val skills: List<SkillItem> = emptyList(),
    val mcpServers: List<McpServerItem> = emptyList(),
)

/** What the workstation offers for a session. One that does not say so is too old for any of it. */
@Serializable
data class SessionActions(
    val fork: Boolean = false,
    /** Where a new name is kept: "agy", or only in "grawd". */
    val rename: String = "",
    /** What can be stopped of the background tasks and subagents: "each" by itself, only "all" together with the turn, or "none". */
    val stopTasks: String = "none",
    /** Where the conversation can be rewound: in its "terminal", or "none". */
    val rewind: String = "none",
    /** Whether images can be attached to the message in the terminal without sending it. */
    val stageAttachments: Boolean = false,
) {
    val canRename: Boolean get() = rename == "agy" || rename == "grawd"
    val canStopEach: Boolean get() = stopTasks == "each"
    val canStopAll: Boolean get() = stopTasks == "all"
    val canRewind: Boolean get() = rewind == "terminal"
}

/** What a rewind takes back, as the workstation calls it. */
enum class RewindScope(val id: String) {
    CHAT("conversation"),
    CHAT_AND_FILES("conversation_and_files"),
}

/**
 * What a rewind to a message would take back. [files] are those the agent has written since, with their full path. After one
 * to the first message, agy leaves the session as it is and begins another one: [startsNewSession].
 */
@Serializable
data class RewindPreview(
    val removedMessages: Int = 0,
    val files: List<String> = emptyList(),
    val startsNewSession: Boolean = false,
    /** Not for what a fork has inherited: agy cannot restore files from before it. */
    val canRestoreFiles: Boolean = true,
)

/** [text] is that of the message, to be written anew. Unless [isBoxClear], it is also still in the input box of the terminal. */
@Serializable
data class RewindResponse(
    val text: String = "",
    val startsNewSession: Boolean = false,
    val isBoxClear: Boolean = true,
)

/** What has the keyboard of the terminal instead of its message box: a "panel" of agy, or an "unknown" program such as an editor. */
@Serializable
data class TerminalPanel(
    val kind: String = "",
    val title: String = "",
    /** The keys that the workstation takes for it. It decides, and it only ever knows "escape". */
    val keys: List<String> = emptyList(),
) {
    val isKnown: Boolean get() = kind == "panel"
    val canClose: Boolean get() = TERMINAL_ESCAPE in keys
}

/** What is attached to the message that is being written in the terminal. [summary] says what, as far as agy shows it. */
@Serializable
data class TerminalAttachments(
    val count: Int = 0,
    val summary: String = "",
)

@Serializable
data class StageReceipt(val terminalAttachments: TerminalAttachments? = null)

/** The screen of a terminal at one moment, which [screenId] stands for when a key is pressed there. */
@Serializable
data class TerminalScreen(
    val kind: String = "",
    val title: String = "",
    val lines: List<String> = emptyList(),
    val cols: Int = 0,
    val screenId: String = "",
    val keys: List<String> = emptyList(),
) {
    val canClose: Boolean get() = TERMINAL_ESCAPE in keys
}

internal const val TERMINAL_ESCAPE = "escape"

/** [kind] is what the terminal shows after a key. */
@Serializable
data class TerminalKeyReceipt(val kind: String = "") {
    val isPanelGone: Boolean get() = kind == "composer"
}

/** What of a session is to be stopped. */
sealed interface StopTarget {
    data class Task(val id: String) : StopTarget
    data class Agent(val id: String) : StopTarget
    data object Everything : StopTarget
}

/** The session that another one was forked from. Its [title] is missing when it is gone, its [id] when nobody knows. */
@Serializable
data class ForkedFrom(
    val id: String = "",
    val title: String = "",
    val exists: Boolean = false,
)

@Serializable
data class RenameResponse(val title: String = "", val scope: String = "agy") {
    /** agy itself could not be asked to rename the session, so on the PC it still has its old name. */
    val isOnlyInGrawd: Boolean get() = scope == "grawd"
}

/** [text] is that of the message the session was forked before, to be written anew. */
@Serializable
data class ForkResponse(val session: LiveSessionState, val text: String = "")

/** A message that contains what was searched for in a chat. */
@Serializable
data class ChatMatch(
    val messageId: String = "",
    val role: String = "",
    val snippet: String = "",
    val createdAt: String = "",
)

/** The matches in the order of the chat. If they are [truncated], these are the latest ones. */
@Serializable
data class ChatMatchesResponse(
    val matches: List<ChatMatch> = emptyList(),
    val truncated: Boolean = false,
)

@Serializable
data class SessionDetailResponse(
    val rev: Long? = null,
    val meta: SessionSummary,
    val live: LiveSessionState? = null,
    val git: GitSummary = GitSummary(),
    val subagents: List<SubagentSummary> = emptyList(),
    val backgroundTasks: List<BackgroundTaskInfo> = emptyList(),
    val artifacts: List<ArtifactInfo> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val hasEarlierMessages: Boolean = false,
    val forkedFrom: ForkedFrom? = null,
    val actions: SessionActions = SessionActions(),
    val terminalPanel: TerminalPanel? = null,
    val terminalAttachments: TerminalAttachments? = null,
)

@Serializable
data class SessionsListResponse(
    val sessions: List<SessionSummary> = emptyList(),
    val counts: SessionCounts? = null,
)

/** How many sessions there are on the workstation, however many of them the list has. */
@Serializable
data class SessionCounts(val all: Int = 0, val active: Int = 0)

@Serializable
data class CreateSessionResponse(
    val session: LiveSessionState,
)

@Serializable
data class UsageQuotaItem(
    val group: String = "",
    val window: String = "",
    val remainingPercent: Int = 0,
    val resetAt: String = "",
)

@Serializable
data class UsageResponse(
    val items: List<UsageQuotaItem> = emptyList(),
    val fetchedAt: String = "",
)

@Serializable
data class EndpointsInfo(
    val lan: String? = null,
    val tailscale: String? = null,
    val usb: String? = null,
    val ordered: List<String> = emptyList(),
)

@Serializable
data class StatusResponse(
    val ok: Boolean = false,
    val machineName: String = "",
    val endpoints: EndpointsInfo = EndpointsInfo(),
    val usage: UsageResponse = UsageResponse(),
    val models: List<ModelInfo> = emptyList(),
    val customizations: CustomizationsSummary = CustomizationsSummary(),
    /** agy asks for no approval, whatever the mode. Older workstations do not say so. */
    val alwaysProceed: Boolean = false,
    val commands: List<SlashCommandInfo> = emptyList(),
    val capabilities: List<String> = emptyList(),
    val pendingPermissions: List<PermissionRequest> = emptyList(),
)

@Serializable
data class WorkspaceInfo(
    val path: String = "",
    val name: String = "",
    val lastUsed: String = "",
    val sessionCount: Int = 0,
)

@Serializable
data class WorkspacesResponse(
    val workspaces: List<WorkspaceInfo> = emptyList(),
)

@Serializable
data class DirectoryEntry(
    val name: String = "",
    val path: String = "",
    val isGitRepo: Boolean = false,
)

@Serializable
data class DirectoryBrowseResponse(
    val home: String = "",
    val current: String = "",
    val parent: String? = null,
    val entries: List<DirectoryEntry> = emptyList(),
)

@Serializable
data class CreateDirectoryResponse(
    val path: String = "",
    val name: String = "",
    val isGitRepo: Boolean = false,
    val listing: DirectoryBrowseResponse = DirectoryBrowseResponse(),
)

@Serializable
data class ImageAttachmentPayload(
    val data: String,
    val mimeType: String,
    /** What the file is called on the phone, or "" when that is not known. */
    val name: String = "",
)

@Serializable
data class FileMetaResponse(
    val resolvedPath: String = "",
    val name: String = "",
    val ext: String = "",
    val size: Long = 0,
    val mimeType: String = "",
    val kind: String = "other",
    /** What is in a folder: only for the [kind] "directory". */
    val entries: List<DirectoryEntryInfo> = emptyList(),
    /** Whether the folder contains more than [entries]. */
    val truncated: Boolean = false,
)

@Serializable
data class DirectoryEntryInfo(
    val name: String = "",
    val path: String = "",
    val isDirectory: Boolean = false,
    val size: Long = 0,
    val ext: String = "",
    val kind: String = "other",
)

sealed interface ConnectionState {
    data object Unpaired : ConnectionState
    data object Connecting : ConnectionState
    data class Connected(
        val machineName: String,
        val endpoint: String,
        val transport: String,
    ) : ConnectionState
    data class Disconnected(val cause: DisconnectCause) : ConnectionState
}

enum class DisconnectCause {
    /** No known address answers, or the connection dropped. */
    UNREACHABLE,

    /** The token was renewed or revoked on the workstation. */
    SIGNED_OUT,

    /** Something else answers at the known addresses. */
    UNTRUSTED,
}

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "System"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: DARK
    }
}

enum class AppLanguage(val key: String) {
    SYSTEM("system"),
    TURKISH("tr"),
    ENGLISH("en");

    companion object {
        fun fromKey(key: String?): AppLanguage = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}
