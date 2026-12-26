package com.tunjayoff.grawd.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * The daemon answered, but refused the request. [code] names the reason, unless it is a general one or the daemon
 * is too old to say, and [details] has what a translation of the message needs to mention.
 */
class ApiException(
    val statusCode: Int,
    message: String,
    val code: String? = null,
    val details: JsonObject? = null,
) : IOException(message)

sealed interface Discovery {
    data class Found(val endpoint: String, val status: StatusResponse) : Discovery
    data object SignedOut : Discovery
    data object Untrusted : Discovery
    data object Unreachable : Discovery
}

/** A session as the workstation reported it, with the tag that asks whether it has changed since. */
data class SessionSnapshot(val detail: SessionDetailResponse, val etag: String?)

/** The part of a file to load. */
sealed interface ByteRange {
    data class From(val start: Long, val length: Long) : ByteRange
    data class Last(val length: Long) : ByteRange
}

private const val HTTP_NOT_MODIFIED = 304
private const val HTTP_UNAUTHORIZED = 401
internal const val HTTP_NOT_FOUND = 404
private const val HTTP_PARTIAL_CONTENT = 206
private const val HTTP_RANGE_NOT_SATISFIABLE = 416
internal const val HTTP_SERVER_ERROR = 500
private const val RETRY_DELAY_MS = 450L

/** How many sessions the phone lists, besides older ones that are still active. */
internal const val SESSION_LIST_LIMIT = 80
private const val COPY_BLOCK_BYTES = 64 * 1024L

class ApiClient {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /** One pool and one set of threads for everything; connections are still only shared between equal pins. */
    private val baseClient = OkHttpClient.Builder()
        .retryOnConnectionFailure(true)
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
        .build()

    private class PinnedClients(val pin: String, baseClient: OkHttpClient) {
        private val base = baseClient.newBuilder().pinnedTo(pin).build()

        val probe = base.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .build()

        val http = base.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        // OkHttp would repeat a request whose answer got lost, and with it the prompt that is already running
        val once = http.newBuilder().retryOnConnectionFailure(false).build()

        // No read timeout: a busy PC must not look like a dead connection, the pings detect those
        val webSocket = base.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build()
    }

    /** The token and the clients that may carry it; replaced as a whole so they can never be mixed up. */
    private class Link(val token: String, val clients: PinnedClients) {
        fun request(url: String): Request.Builder =
            Request.Builder().url(url).header("Authorization", "Bearer $token")
    }

    @Volatile
    private var link: Link? = null

    @Volatile
    var activeEndpoint: String? = null
        private set

    @Synchronized
    fun configure(pairing: PairingConfig) {
        val current = link
        if (current?.token == pairing.token && current.clients.pin == pairing.pin) return
        // A renewed token travels over the connections that are already open
        val clients = current?.clients?.takeIf { it.pin == pairing.pin }
        if (clients == null) activeEndpoint = null
        link = Link(pairing.token, clients ?: PinnedClients(pairing.pin, baseClient))
    }

    private fun requireLink(): Link = link ?: throw IOException("Not paired")

    private fun requireEndpoint(): String = activeEndpoint ?: throw IOException("Not connected")

    fun classifyTransport(endpoint: String): String = when {
        endpoint.contains("127.0.0.1") || endpoint.contains("localhost") -> "USB"
        endpoint.contains("://100.") || endpoint.contains(".ts.net") -> "Tailscale"
        else -> "Wi-Fi"
    }

    suspend fun probeHealth(endpoint: String): Boolean = try {
        requireLink().clients.probe.newCall(healthRequest(endpoint)).await { it.isSuccessful }
    } catch (_: IOException) {
        false
    }

    private fun healthRequest(endpoint: String) = Request.Builder().url("$endpoint/healthz").build()

    /**
     * Races the cheap /healthz over every endpoint and then loads /api/status from the first one that answers.
     * The token is only part of the second step, after TLS has proven that the workstation is the paired one.
     * [onEndpointFound] can start further requests that do not depend on the status.
     */
    suspend fun discoverBestEndpoint(
        pairing: PairingConfig,
        onEndpointFound: () -> Unit = {},
    ): Discovery = coroutineScope {
        if (!pairing.isPaired) return@coroutineScope Discovery.Unreachable
        configure(pairing)
        val client = requireLink().clients.probe
        val winner = CompletableDeferred<String?>()
        val remaining = AtomicInteger(pairing.endpoints.size)
        val sawStranger = AtomicBoolean(false)
        val calls = pairing.endpoints.map { it to client.newCall(healthRequest(it)) }

        val jobs = calls.map { (endpoint, call) ->
            launch(Dispatchers.IO) {
                val healthy = try {
                    call.execute().use { it.isSuccessful }
                } catch (e: IOException) {
                    if (e.isUntrustedWorkstation()) sawStranger.set(true)
                    false
                }
                if (healthy) winner.complete(endpoint)
                if (remaining.decrementAndGet() == 0) winner.complete(null)
            }
        }
        val endpoint = try {
            winner.await()
        } finally {
            calls.forEach { (_, call) -> call.cancel() }
            jobs.forEach { it.cancel() }
        }
        if (endpoint == null) {
            return@coroutineScope if (sawStranger.get()) Discovery.Untrusted else Discovery.Unreachable
        }
        activeEndpoint = endpoint
        onEndpointFound()
        try {
            Discovery.Found(endpoint, getStatus(refresh = false))
        } catch (e: ApiException) {
            if (e.statusCode == HTTP_UNAUTHORIZED) Discovery.SignedOut else Discovery.Unreachable
        } catch (_: IOException) {
            Discovery.Unreachable
        } catch (_: SerializationException) {
            Discovery.Unreachable
        }
    }

    fun openWebSocket(endpoint: String, listener: WebSocketListener): WebSocket {
        val current = requireLink()
        return current.clients.webSocket.newWebSocket(current.request("$endpoint/ws").build(), listener)
    }

    /** Asks for a replacement token. The old one stays valid until the new one is used for the first time. */
    suspend fun rotateToken(): String =
        json.decodeFromString<RotatedToken>(postRaw("/api/auth/rotate", buildJsonObject {})).token

    suspend fun getStatus(refresh: Boolean = false): StatusResponse {
        val q = if (refresh) "?refresh=1" else ""
        return get("/api/status$q")
    }

    suspend fun listSessions(query: String = "", workspace: String = "", status: String = "", limit: Int = SESSION_LIST_LIMIT): SessionsListResponse {
        val params = buildList {
            add("limit=$limit")
            if (query.isNotBlank()) add("q=${encode(query)}")
            if (workspace.isNotBlank()) add("workspace=${encode(workspace)}")
            if (status.isNotBlank()) add("status=${encode(status)}")
        }.joinToString("&")
        return get("/api/sessions?$params")
    }

    suspend fun getSession(sessionId: String): SessionDetailResponse =
        get("/api/sessions/$sessionId")

    /** Returns null when the session is still exactly what the workstation sent together with [etag]. */
    suspend fun fetchSession(sessionId: String, etag: String?): SessionSnapshot? {
        val reply = getReply("/api/sessions/$sessionId") { if (etag != null) header("If-None-Match", etag) }
        if (reply.code == HTTP_NOT_MODIFIED) return null
        return SessionSnapshot(decode(reply.body), reply.etag)
    }

    /** The messages right before the one with the id [before], or all from [until] on. */
    suspend fun getEarlierMessages(sessionId: String, before: String, until: String? = null): EarlierMessagesResponse {
        val target = until?.let { "&until=${encode(it)}" }.orEmpty()
        return get("/api/sessions/$sessionId/earlier?before=${encode(before)}$target")
    }

    suspend fun searchMessages(sessionId: String, query: String): ChatMatchesResponse =
        get("/api/sessions/$sessionId/search?q=${encode(query)}&limit=100")

    suspend fun renameSession(sessionId: String, title: String): RenameResponse =
        post("/api/sessions/$sessionId/rename", buildJsonObject { put("title", title) })

    /** Opens a new session with everything before a message. However often it is sent with the same [clientId], it does so once. */
    suspend fun forkSession(sessionId: String, messageId: String, clientId: String): ForkResponse {
        val body = buildJsonObject {
            put("messageId", messageId)
            put("position", "before")
            put("clientId", clientId)
        }
        return post("/api/sessions/$sessionId/fork", body)
    }

    suspend fun getRewindPreview(sessionId: String, messageId: String): RewindPreview =
        get("/api/sessions/$sessionId/rewind-preview?messageId=${encode(messageId)}")

    /** Returns once agy has done so. However often it is sent with the same [clientId], it is done once. */
    suspend fun rewindSession(sessionId: String, messageId: String, scope: RewindScope, clientId: String): RewindResponse {
        val body = buildJsonObject {
            put("messageId", messageId)
            put("scope", scope.id)
            put("clientId", clientId)
        }
        return post("/api/sessions/$sessionId/rewind", body)
    }

    /** Files and folders in the working folder of the session that fit what is being typed. */
    suspend fun searchFiles(sessionId: String, query: String): WorkspaceFilesResponse =
        get("/api/sessions/$sessionId/files?q=${encode(query)}&limit=30")

    suspend fun createSession(
        cwd: String,
        modelId: String? = null,
        modeId: String? = null,
        thoughtLevel: String? = null,
    ): LiveSessionState {
        val body = buildJsonObject {
            put("cwd", cwd)
            if (!modelId.isNullOrBlank()) put("modelId", modelId)
            if (!modeId.isNullOrBlank()) put("modeId", modeId)
            if (!thoughtLevel.isNullOrBlank()) put("thoughtLevel", thoughtLevel)
        }
        return post<CreateSessionResponse>("/api/sessions", body).session
    }

    /** However often a prompt is sent with the same [clientId], it runs once. */
    suspend fun sendPrompt(
        sessionId: String,
        cwd: String,
        text: String,
        clientId: String,
        images: List<ImageAttachmentPayload> = emptyList(),
        modelId: String? = null,
        modeId: String? = null,
        thoughtLevel: String? = null,
    ): PromptReceipt {
        val body = buildJsonObject {
            put("cwd", cwd)
            put("text", text)
            put("clientId", clientId)
            if (!modelId.isNullOrBlank()) put("modelId", modelId)
            if (!modeId.isNullOrBlank()) put("modeId", modeId)
            if (!thoughtLevel.isNullOrBlank()) put("thoughtLevel", thoughtLevel)
            if (images.isNotEmpty()) put("images", encodeImages(images))
        }
        return post("/api/sessions/$sessionId/prompt", body)
    }

    /**
     * Attaches images to the message that is being written in the terminal, and sends nothing. Returns once agy shows them.
     * However often it is sent with the same [clientId], they are attached once.
     */
    suspend fun stageAttachments(sessionId: String, images: List<ImageAttachmentPayload>, clientId: String): StageReceipt {
        val body = buildJsonObject {
            put("images", encodeImages(images))
            put("clientId", clientId)
        }
        return post("/api/sessions/$sessionId/stage-attachments", body)
    }

    private fun encodeImages(images: List<ImageAttachmentPayload>) = buildJsonArray {
        for (img in images) {
            add(buildJsonObject {
                put("data", img.data)
                put("mimeType", img.mimeType)
                if (img.name.isNotEmpty()) put("name", img.name)
            })
        }
    }

    suspend fun cancelTurn(sessionId: String) {
        postRaw("/api/sessions/$sessionId/cancel", buildJsonObject {})
    }

    /** Stops a background task or a subagent, or everything. Returns once agy has done so. */
    suspend fun stopTasks(sessionId: String, target: StopTarget) {
        val body = buildJsonObject {
            when (target) {
                is StopTarget.Task -> {
                    put("kind", "task")
                    put("id", target.id)
                }
                is StopTarget.Agent -> {
                    put("kind", "agent")
                    put("id", target.id)
                }
                StopTarget.Everything -> put("kind", "all")
            }
        }
        postRaw("/api/sessions/$sessionId/tasks-stop", body)
    }

    suspend fun getTerminalScreen(sessionId: String): TerminalScreen =
        get("/api/sessions/$sessionId/terminal")

    /** Presses a key by its name, if the terminal still shows what was seen as [screenId]. */
    suspend fun pressTerminalKey(sessionId: String, key: String, screenId: String): TerminalKeyReceipt {
        val body = buildJsonObject {
            put("key", key)
            put("screenId", screenId)
        }
        return post("/api/sessions/$sessionId/terminal", body)
    }

    suspend fun removeQueuedMessage(sessionId: String, msgId: String, text: String = "") {
        postRaw(
            "/api/sessions/$sessionId/queue-remove",
            buildJsonObject {
                put("id", msgId)
                if (text.isNotBlank()) put("text", text)
            },
        )
    }

    suspend fun sendQueuedNow(sessionId: String) {
        postRaw("/api/sessions/$sessionId/queue-send-now", buildJsonObject {})
    }

    suspend fun answerQuestion(
        sessionId: String,
        requestId: String,
        answers: List<QuestionAnswerInput> = emptyList(),
        cancelled: Boolean = false,
    ) {
        val body = buildJsonObject {
            put("requestId", requestId)
            put("cancelled", cancelled)
            if (!cancelled) {
                put("answers", buildJsonArray {
                    for (ans in answers) {
                        add(buildJsonObject {
                            put("key", ans.key)
                            put("selectedIndices", buildJsonArray {
                                for (i in ans.selectedIndices) add(kotlinx.serialization.json.JsonPrimitive(i))
                            })
                            put("selectedValues", buildJsonArray {
                                for (v in ans.selectedValues) add(kotlinx.serialization.json.JsonPrimitive(v))
                            })
                            if (ans.customText.isNotBlank()) put("customText", ans.customText)
                        })
                    }
                })
            }
        }
        postRaw("/api/sessions/$sessionId/question-answer", body)
    }

    suspend fun unarchiveSession(sessionId: String) {
        postRaw("/api/sessions/$sessionId/unarchive", buildJsonObject {})
    }

    suspend fun archiveSession(sessionId: String, closeTerminal: Boolean = false) {
        postRaw("/api/sessions/$sessionId/archive", buildJsonObject { put("closeTerminal", closeTerminal) })
    }

    suspend fun attachSession(sessionId: String, cwd: String): LiveSessionState? {
        val raw = postRaw("/api/sessions/$sessionId/attach", buildJsonObject { put("cwd", cwd) })
        val obj = json.decodeFromString<JsonObject>(raw)
        return obj["state"]?.let { json.decodeFromString<LiveSessionState>(it.toString()) }
    }

    suspend fun updateSessionConfig(
        sessionId: String,
        cwd: String,
        modelId: String? = null,
        modeId: String? = null,
        thoughtLevel: String? = null,
    ): LiveSessionState? {
        val body = buildJsonObject {
            put("cwd", cwd)
            if (!modelId.isNullOrBlank()) put("modelId", modelId)
            if (!modeId.isNullOrBlank()) put("modeId", modeId)
            if (!thoughtLevel.isNullOrBlank()) put("thoughtLevel", thoughtLevel)
        }
        val raw = postRaw("/api/sessions/$sessionId/config", body)
        val obj = json.decodeFromString<JsonObject>(raw)
        return obj["state"]?.let { json.decodeFromString<LiveSessionState>(it.toString()) }
    }

    suspend fun deleteSession(sessionId: String) {
        execute("/api/sessions/$sessionId") { delete() }
    }

    suspend fun getGit(sessionId: String, filePath: String = ""): GitSummary {
        val q = if (filePath.isNotBlank()) "?file=${encode(filePath)}" else ""
        return get("/api/sessions/$sessionId/git$q")
    }

    suspend fun respondPermission(requestId: String, optionId: String?, cancelled: Boolean = false) {
        val body = buildJsonObject {
            if (optionId != null) put("optionId", optionId)
            put("cancelled", cancelled)
        }
        postRaw("/api/permissions/$requestId", body)
    }

    suspend fun listWorkspaces(): List<WorkspaceInfo> =
        get<WorkspacesResponse>("/api/workspaces").workspaces

    suspend fun browseDirs(path: String = ""): DirectoryBrowseResponse {
        val q = if (path.isNotBlank()) "?path=${encode(path)}" else ""
        return get("/api/fs$q")
    }

    suspend fun createDir(parentPath: String, name: String, gitInit: Boolean = false): CreateDirectoryResponse {
        val payload = buildJsonObject {
            put("parentPath", parentPath)
            put("name", name)
            put("gitInit", gitInit)
        }
        return post("/api/fs/mkdir", payload)
    }

    suspend fun getFileMeta(path: String, cwd: String): FileMetaResponse {
        val q = "?path=${encode(path)}&cwd=${encode(cwd)}"
        return get("/api/file-meta$q")
    }

    /** The first [maxBytes] of a file. */
    suspend fun readFileBytes(path: String, cwd: String, maxBytes: Int): ByteArray =
        fileCall(path, cwd, ByteRange.From(0, maxBytes.toLong())).await(::readRange)

    /** The last [maxBytes] of a file; for logs, the end is the interesting part. */
    suspend fun readFileTail(path: String, cwd: String, maxBytes: Int): ByteArray =
        fileCall(path, cwd, ByteRange.Last(maxBytes.toLong())).await(::readRange)

    /** Blocking, because media players pull their data from their own threads. */
    fun fetchRange(path: String, cwd: String, range: ByteRange, onCall: (Call) -> Unit = {}): ByteArray =
        fileCall(path, cwd, range).also(onCall).execute().use(::readRange)

    private fun fileCall(path: String, cwd: String, range: ByteRange): Call {
        val current = requireLink()
        val query = "path=${encode(path)}&cwd=${encode(cwd)}"
        val header = when (range) {
            is ByteRange.From -> "bytes=${range.start}-${range.start + range.length - 1}"
            is ByteRange.Last -> "bytes=-${range.length}"
        }
        val request = current.request("${requireEndpoint()}/api/file?$query")
            .header("Range", header)
            .tag(ByteRange::class.java, range)
            .build()
        return current.clients.http.newCall(request)
    }

    private fun readRange(resp: Response): ByteArray {
        val range = checkNotNull(resp.request.tag(ByteRange::class.java))
        if (resp.code == HTTP_RANGE_NOT_SATISFIABLE) return ByteArray(0) // Nothing at that position
        val body = resp.body
        if (!resp.isSuccessful) throw refusal(resp.code, body?.string().orEmpty())
        val source = body?.source() ?: return ByteArray(0)
        return source.readRange(range, isWholeFile = resp.code != HTTP_PARTIAL_CONTENT)
    }

    private suspend inline fun <reified T> get(path: String): T = decode(getReply(path).body)

    /** Large answers would keep the network threads busy, or freeze the screen if they came back to the main thread. */
    private suspend inline fun <reified T> decode(body: String): T =
        withContext(Dispatchers.Default) { json.decodeFromString(body) }

    /** Tries once more after a hiccup. A refusal (4xx) does not get better by asking again. */
    private suspend fun getReply(path: String, configure: Request.Builder.() -> Unit = {}): Reply {
        try {
            return execute(path) { get().configure() }
        } catch (e: ApiException) {
            if (e.statusCode < HTTP_SERVER_ERROR) throw e
        } catch (_: IOException) {
            // No answer at all
        }
        delay(RETRY_DELAY_MS)
        return execute(path) { get().configure() }
    }

    private suspend inline fun <reified T> post(path: String, payload: JsonObject): T = decode(postRaw(path, payload))

    private suspend fun postRaw(path: String, payload: JsonObject): String =
        execute(path) { post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE)) }.body

    private class Reply(val code: Int, val body: String, val etag: String?)

    private suspend fun execute(path: String, configure: Request.Builder.() -> Unit): Reply {
        val current = requireLink()
        val request = current.request("${requireEndpoint()}$path").apply(configure).build()
        val client = if (request.method == "GET") current.clients.http else current.clients.once
        return client.newCall(request).await { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && resp.code != HTTP_NOT_MODIFIED) {
                throw refusal(resp.code, body)
            }
            Reply(resp.code, body, resp.header("ETag"))
        }
    }

    private fun refusal(statusCode: Int, body: String): ApiException {
        val reason = runCatching { json.decodeFromString<ErrorResponse>(body) }.getOrNull()
        return ApiException(statusCode, reason?.error?.ifBlank { null } ?: "HTTP $statusCode", reason?.code, reason?.details)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

/** Runs the call without blocking a thread, reads the answer on the network thread, and stops the transfer when cancelled. */
private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

        override fun onResponse(call: Call, response: Response) =
            continuation.resumeWith(runCatching { response.use(read) })
    })
}

/** Never holds more than the requested part in memory, even if the server ignored the range and sends the whole file. */
internal fun BufferedSource.readRange(range: ByteRange, isWholeFile: Boolean): ByteArray {
    val part = Buffer()
    when (range) {
        is ByteRange.From -> {
            if (isWholeFile && range.start > 0) {
                skipUpTo(range.start)
            }
            while (part.size < range.length) {
                if (read(part, minOf(COPY_BLOCK_BYTES, range.length - part.size)) == -1L) break
            }
        }
        is ByteRange.Last -> while (read(part, COPY_BLOCK_BYTES) != -1L) {
            if (part.size > range.length) part.skip(part.size - range.length)
        }
    }
    return part.readByteArray()
}

private fun BufferedSource.skipUpTo(count: Long) {
    var left = count
    val discarded = Buffer()
    while (left > 0) {
        val read = read(discarded, minOf(COPY_BLOCK_BYTES, left))
        if (read == -1L) return
        discarded.clear()
        left -= read
    }
}
