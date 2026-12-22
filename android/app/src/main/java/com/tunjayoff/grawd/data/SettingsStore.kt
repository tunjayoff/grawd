package com.tunjayoff.grawd.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore(context: Context, private val secrets: SecretBox = KeystoreSecretBox()) {
    private val prefs = context.getSharedPreferences("grawd_prefs", Context.MODE_PRIVATE)

    init {
        // Pairings made before TLS stored a readable token and no fingerprint; they cannot connect any more
        if (prefs.contains(KEY_LEGACY_TOKEN)) {
            prefs.edit().remove(KEY_LEGACY_TOKEN).remove(KEY_ENDPOINTS).remove(KEY_MACHINE_NAME).apply()
        }
    }

    private val _pairing = MutableStateFlow(readPairing())
    val pairing: StateFlow<PairingConfig> = _pairing.asStateFlow()

    private val _themeMode = MutableStateFlow(ThemeMode.fromKey(prefs.getString(KEY_THEME, ThemeMode.DARK.key)))
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _language = MutableStateFlow(AppLanguage.fromKey(prefs.getString(KEY_LANGUAGE, AppLanguage.SYSTEM.key)))
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    /** Alerts for finished turns, questions, approvals and lost connections. */
    private val _keepAlive = MutableStateFlow(prefs.getBoolean(KEY_KEEP_ALIVE, true))
    val keepAlive: StateFlow<Boolean> = _keepAlive.asStateFlow()

    /** Opt-in, because Android shows a permanent notification for as long as the link is held in the background. */
    private val _backgroundLink = MutableStateFlow(prefs.getBoolean(KEY_BACKGROUND_LINK, false))
    val backgroundLink: StateFlow<Boolean> = _backgroundLink.asStateFlow()

    private val _showGrawd = MutableStateFlow(prefs.getBoolean(KEY_SHOW_GRAWD, true))
    val showGrawd: StateFlow<Boolean> = _showGrawd.asStateFlow()

    private val _unreadSessionIds = MutableStateFlow(readUnreadIds())
    val unreadSessionIds: StateFlow<Set<String>> = _unreadSessionIds.asStateFlow()

    /** In the order of their last change, because only the most recent ones are kept on disk. */
    private val seenStepCounts: LinkedHashMap<String, Int> = readSeenSteps()

    /** Requests that need no notification any more, oldest first. Kept on disk, because notifications outlive the process. */
    private val settledRequestIds = LinkedHashSet(prefs.getString(KEY_SETTLED_REQUESTS, "").orEmpty().lines())

    /** Returns whether the request was not settled until now. */
    @Synchronized
    fun settleRequest(requestId: String): Boolean {
        if (!settledRequestIds.add(requestId)) return false
        while (settledRequestIds.size > MAX_SETTLED_REQUESTS) settledRequestIds.remove(settledRequestIds.first())
        prefs.edit().putString(KEY_SETTLED_REQUESTS, settledRequestIds.joinToString("\n")).apply()
        return true
    }

    private fun readUnreadIds(): Set<String> =
        prefs.getStringSet(KEY_UNREAD_IDS, emptySet())?.toSet().orEmpty()

    private fun readSeenSteps(): LinkedHashMap<String, Int> {
        val raw = prefs.getString(KEY_SEEN_STEPS, "") ?: ""
        val out = LinkedHashMap<String, Int>()
        if (raw.isBlank()) return out
        for (entry in raw.split(",")) {
            val parts = entry.split(":")
            if (parts.size == 2) {
                val count = parts[1].toIntOrNull()
                if (parts[0].isNotBlank() && count != null) out[parts[0]] = count
            }
        }
        return out
    }

    @Synchronized
    fun isSeenStepsSeeded(): Boolean = seenStepCounts.isNotEmpty()

    @Synchronized
    fun getSeenStepCount(sessionId: String): Int? = seenStepCounts[sessionId]

    fun markUnread(sessionId: String) {
        updateReadState(unread = setOf(sessionId))
    }

    /** Returns whether the session was unread until now. */
    fun markRead(sessionId: String, stepCount: Int? = null): Boolean {
        val seen = if (stepCount != null) mapOf(sessionId to stepCount) else emptyMap()
        return sessionId in updateReadState(seenSteps = seen, read = setOf(sessionId))
    }

    /** Applies any number of changes with a single write. Returns the sessions that were unread until now. */
    @Synchronized
    fun updateReadState(
        seenSteps: Map<String, Int> = emptyMap(),
        read: Set<String> = emptySet(),
        unread: Set<String> = emptySet(),
    ): Set<String> {
        val before = _unreadSessionIds.value
        val after = before - read + unread.filter { it.isNotBlank() }
        val changedSteps = seenSteps.filter { (id, count) -> id.isNotBlank() && seenStepCounts[id] != count }
        if (after == before && changedSteps.isEmpty()) return emptySet()

        val editor = prefs.edit()
        if (after != before) {
            _unreadSessionIds.value = after
            editor.putStringSet(KEY_UNREAD_IDS, after)
        }
        if (changedSteps.isNotEmpty()) {
            for ((id, count) in changedSteps) {
                seenStepCounts.remove(id)
                seenStepCounts[id] = count
            }
            val latest = seenStepCounts.entries.toList().takeLast(MAX_SEEN_SESSIONS)
            editor.putString(KEY_SEEN_STEPS, latest.joinToString(",") { "${it.key}:${it.value}" })
        }
        editor.apply()
        return before intersect read
    }

    private fun readPairing(): PairingConfig = PairingConfig(
        machineName = prefs.getString(KEY_MACHINE_NAME, "").orEmpty(),
        token = prefs.getString(KEY_SEALED_TOKEN, null)?.let(secrets::open).orEmpty(),
        pin = prefs.getString(KEY_PIN, "").orEmpty(),
        endpoints = readEndpoints(KEY_ENDPOINTS),
        typedEndpoints = readEndpoints(KEY_TYPED_ENDPOINTS),
    )

    private fun readEndpoints(key: String) = normalizeEndpoints(prefs.getString(key, "").orEmpty().split(","))

    @Synchronized
    fun savePairing(pairing: PairingConfig) {
        prefs.edit()
            .putString(KEY_MACHINE_NAME, pairing.machineName)
            .putString(KEY_SEALED_TOKEN, secrets.seal(pairing.token))
            .putString(KEY_PIN, pairing.pin)
            .putString(KEY_ENDPOINTS, pairing.endpoints.joinToString(","))
            .putString(KEY_TYPED_ENDPOINTS, pairing.typedEndpoints.joinToString(","))
            .apply()
        _pairing.value = pairing
    }

    /** Refreshes what the workstation reports about itself without touching newer credentials. */
    @Synchronized
    fun updateWorkstation(pin: String, machineName: String, endpoints: List<String>) {
        val current = _pairing.value
        if (current.pin != pin) return
        val updated = current.copy(machineName = machineName, endpoints = endpoints)
        if (updated != current) savePairing(updated)
    }

    @Synchronized
    fun clearPairing() {
        prefs.edit()
            .remove(KEY_MACHINE_NAME)
            .remove(KEY_SEALED_TOKEN)
            .remove(KEY_PIN)
            .remove(KEY_ENDPOINTS)
            .remove(KEY_TYPED_ENDPOINTS)
            .apply()
        _pairing.value = PairingConfig()
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.key).apply()
        _themeMode.value = mode
    }

    fun setLanguage(lang: AppLanguage) {
        prefs.edit().putString(KEY_LANGUAGE, lang.key).apply()
        _language.value = lang
    }

    fun setKeepAlive(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_ALIVE, enabled).apply()
        _keepAlive.value = enabled
    }

    fun setBackgroundLink(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BACKGROUND_LINK, enabled).apply()
        _backgroundLink.value = enabled
    }

    fun setShowGrawd(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_GRAWD, enabled).apply()
        _showGrawd.value = enabled
    }

    companion object {
        private const val MAX_SEEN_SESSIONS = 200
        private const val MAX_SETTLED_REQUESTS = 200
        private const val KEY_MACHINE_NAME = "machine_name"
        private const val KEY_LEGACY_TOKEN = "auth_token"
        private const val KEY_SEALED_TOKEN = "sealed_token"
        private const val KEY_PIN = "pin"
        private const val KEY_ENDPOINTS = "endpoints"
        private const val KEY_TYPED_ENDPOINTS = "typed_endpoints"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_LANGUAGE = "app_language"
        private const val KEY_KEEP_ALIVE = "keep_alive"
        private const val KEY_BACKGROUND_LINK = "background_link"
        private const val KEY_SHOW_GRAWD = "show_grawd"
        private const val KEY_UNREAD_IDS = "unread_session_ids"
        private const val KEY_SEEN_STEPS = "seen_session_steps"
        private const val KEY_SETTLED_REQUESTS = "settled_requests"
    }
}
