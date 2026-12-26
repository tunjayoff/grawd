package com.tunjayoff.grawd.data

import android.content.Context
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

private const val REPOSITORY_PATH = "/tunjayoff/grawd/"
private const val LATEST_RELEASE_API = "https://api.github.com/repos/tunjayoff/grawd/releases/latest"
internal const val LATEST_RELEASE_PAGE = "https://github.com/tunjayoff/grawd/releases/latest"
private const val HTTP_NOT_MODIFIED = 304
private val CHECK_INTERVAL_MS = TimeUnit.HOURS.toMillis(6)

/** A published release. [htmlUrl] always leads to Grawd's own repository. */
@Serializable
data class Release(
    val tagName: String,
    val title: String = "",
    val body: String = "",
    val htmlUrl: String = LATEST_RELEASE_PAGE,
    val publishedAt: String = "",
)

data class UpdateState(val currentVersion: String, val release: Release? = null, val skippedReleaseTag: String = "") {
    /** The last known release, if it is newer than the installed app. */
    val newRelease: Release? = release?.takeIf { SemVer.isNewer(it.tagName, currentVersion) }
    val hasUpdate: Boolean get() = newRelease != null
    val isSkipped: Boolean get() = newRelease != null && newRelease.tagName == skippedReleaseTag
    val showBadge: Boolean get() = hasUpdate && !isSkipped
}

/** Asks GitHub for the latest release of the app, and remembers what the user has done about it. */
class ReleaseChecker(
    context: Context,
    currentVersion: String = installedVersion(context),
    private val apiUrl: String = LATEST_RELEASE_API,
    private val clock: () -> Long = System::currentTimeMillis,
    // Not the client of the workstation, which trusts nothing but its certificate
    http: OkHttpClient = OkHttpClient(),
) {
    @Serializable
    private data class Saved(
        val release: Release? = null,
        val etag: String = "",
        val checkedAtMs: Long = 0,
        val skippedReleaseTag: String = "",
        val notifiedReleaseTag: String = "",
    )

    @Serializable
    private data class Reply(
        @SerialName("tag_name") val tagName: String,
        val name: String? = null,
        val body: String? = null,
        @SerialName("html_url") val htmlUrl: String? = null,
        @SerialName("published_at") val publishedAt: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val http = http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    private val prefs = context.getSharedPreferences("grawd_releases", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checking = Mutex()

    private var saved = load()
    private val _state = MutableStateFlow(UpdateState(currentVersion, saved.release, saved.skippedReleaseTag))
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** For the start of the app and each return to it. Nobody hears of a failure: the next return tries again. */
    fun checkInBackground() {
        scope.launch { check() }
    }

    /** Does nothing within six hours of the last answer, unless it is [force]d. Returns false when GitHub could not be asked. */
    suspend fun check(force: Boolean = false): Boolean = checking.withLock {
        if (!force && !isDue()) return@withLock true
        withContext(Dispatchers.IO) {
            try {
                fetch()
                true
            } catch (_: IOException) {
                false
            } catch (_: SerializationException) {
                false
            }
        }
    }

    // A clock that was set back must not put off the check until it has caught up
    private fun isDue(): Boolean = clock() - current().checkedAtMs !in 0 until CHECK_INTERVAL_MS

    private fun fetch() {
        val known = current()
        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Grawd/${state.value.currentVersion}")
        if (known.release != null && known.etag.isNotEmpty()) request.header("If-None-Match", known.etag)
        http.newCall(request.build()).execute().use { response ->
            if (response.code == HTTP_NOT_MODIFIED) {
                update { it.copy(checkedAtMs = clock()) }
                return
            }
            if (!response.isSuccessful) throw IOException("GitHub answered ${response.code}")
            val reply = json.decodeFromString<Reply>(response.body?.string().orEmpty())
            val isUsable = !reply.draft && !reply.prerelease && SemVer.parse(reply.tagName) != null
            update {
                if (isUsable) {
                    it.copy(release = reply.toRelease(), etag = response.header("ETag").orEmpty(), checkedAtMs = clock())
                } else {
                    it.copy(checkedAtMs = clock())
                }
            }
        }
    }

    private fun Reply.toRelease() = Release(
        tagName = tagName,
        title = name.orEmpty().trim(),
        body = body.orEmpty().trim(),
        htmlUrl = safeReleaseUrl(htmlUrl),
        publishedAt = publishedAt.orEmpty(),
    )

    /** Leaves the new release alone from now on. A later one counts again. */
    fun skip(tagName: String) = update { it.copy(skippedReleaseTag = tagName) }

    /** The new release, if the user is still to be told about it. Each one is handed out once, also across restarts. */
    @Synchronized
    fun takeUnannounced(): Release? {
        val release = state.value.takeIf { it.showBadge }?.newRelease ?: return null
        if (release.tagName == saved.notifiedReleaseTag) return null
        update { it.copy(notifiedReleaseTag = release.tagName) }
        return release
    }

    @Synchronized
    private fun current(): Saved = saved

    @Synchronized
    private fun update(change: (Saved) -> Saved) {
        saved = change(saved)
        prefs.edit().putString(KEY_SAVED, json.encodeToString(saved)).apply()
        _state.value = _state.value.copy(release = saved.release, skippedReleaseTag = saved.skippedReleaseTag)
    }

    private fun load(): Saved = try {
        prefs.getString(KEY_SAVED, null)?.let { json.decodeFromString<Saved>(it) }
    } catch (_: SerializationException) {
        null
    } ?: Saved()

    companion object {
        private const val KEY_SAVED = "saved"

        private fun installedVersion(context: Context): String =
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

        /** The link of a release is opened in the browser, so it may lead nowhere but to Grawd's repository. */
        internal fun safeReleaseUrl(raw: String?): String {
            // Parsed first, which also resolves "..": the browser must not see another path than the one checked here
            val url = raw?.toHttpUrlOrNull() ?: return LATEST_RELEASE_PAGE
            val isOwn = url.isHttps && url.host == "github.com" && url.port == 443 &&
                url.username.isEmpty() && url.password.isEmpty() && url.encodedPath.startsWith(REPOSITORY_PATH)
            return if (isOwn) url.toString() else LATEST_RELEASE_PAGE
        }
    }
}
