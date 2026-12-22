package com.tunjayoff.grawd.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.MainActivity
import com.tunjayoff.grawd.R
import com.tunjayoff.grawd.data.AppNotificationEvent
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.DisconnectCause
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.ui.theme.AppStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class NotificationCoordinator(
    private val context: Context,
    private val repo: GrawdRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var outage: Job? = null
    private var outageCause = DisconnectCause.UNREACHABLE
    private var lastAudibleOutageAt: Long? = null

    fun start() {
        runCatching { nm.cancel(LEGACY_STATUS_NOTIFICATION_ID) }
        repo.onNotificationsFound(
            nm.activeNotifications.mapNotNull { shown ->
                shown.tag?.takeIf { it.startsWith(SESSION_TAG_PREFIX) }?.removePrefix(SESSION_TAG_PREFIX)
            },
        )

        scope.launch {
            repo.notifications.collect { event ->
                when (event) {
                    is AppNotificationEvent.ClearSession -> {
                        clearSessionNotifications(event.sessionId)
                    }

                    is AppNotificationEvent.TurnCompleted -> showTurnEnd(event.sessionId, event.title, event.preview)

                    is AppNotificationEvent.TurnFailed -> {
                        val s = AppStrings.resolve(repo.settings.language.value)
                        showTurnEnd(event.sessionId, event.title, "${s.turnFailedNotif}: ${event.error}")
                    }

                    is AppNotificationEvent.PermissionNeeded -> {
                        if (!repo.settings.keepAlive.value) return@collect
                        val s = AppStrings.resolve(repo.settings.language.value)
                        val perm = event.permission
                        if (isOnScreen(perm.sessionId)) return@collect
                        // One per session: Android would bundle several, and a tap on the bundle only opens the app
                        val waiting = repo.pendingPermissions.value.filter { it.sessionId == perm.sessionId }
                        val notifId = "approval".hashCode()
                        val n = NotificationCompat.Builder(context, GrawdApp.CHANNEL_ALERTS)
                            .setSmallIcon(R.drawable.ic_stat_grawd)
                            .setContentTitle(if (waiting.size > 1) s.approvalsWaiting(waiting.size) else s.approvalNeededNotif)
                            .setContentText((waiting.firstOrNull() ?: perm).title)
                            .setAutoCancel(true)
                            .setContentIntent(buildOpenSessionIntent(perm.sessionId, "approval-${perm.sessionId}".hashCode()))
                            .setPriority(NotificationCompat.PRIORITY_HIGH)
                            .build()
                        nm.notify(sessionTag(perm.sessionId), notifId, n)
                    }

                    is AppNotificationEvent.QuestionNeeded -> {
                        if (!repo.settings.keepAlive.value) return@collect
                        val s = AppStrings.resolve(repo.settings.language.value)
                        val q = event.question
                        if (isOnScreen(q.sessionId)) return@collect
                        val firstQ = stripMarkdownForNotification(q.questions.firstOrNull()?.question.orEmpty(), 140)
                        val body = s.questionsNotifBody(q.questions.size, firstQ)
                        val notifId = ("q-${q.requestId}").hashCode()
                        val n = NotificationCompat.Builder(context, GrawdApp.CHANNEL_ALERTS)
                            .setSmallIcon(R.drawable.ic_stat_grawd)
                            .setContentTitle(event.sessionTitle.ifBlank { s.question })
                            .setContentText(body)
                            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                            .setAutoCancel(true)
                            .setContentIntent(buildOpenSessionIntent(q.sessionId, notifId))
                            .setPriority(NotificationCompat.PRIORITY_HIGH)
                            .build()
                        nm.notify(sessionTag(q.sessionId), notifId, n)
                    }
                }
            }
        }

        scope.launch {
            combine(repo.connectionState, repo.settings.keepAlive) { state, enabled -> state to enabled }
                .collect { (state, enabled) -> trackOutage(state, enabled) }
        }
    }

    private fun isOnScreen(sessionId: String) = repo.isForeground && repo.activeChat.value?.sessionId == sessionId

    private fun showTurnEnd(sessionId: String, title: String, text: String) {
        if (!repo.settings.keepAlive.value) return
        if (isOnScreen(sessionId)) return
        val cleanText = stripMarkdownForNotification(text)
        val n = NotificationCompat.Builder(context, GrawdApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_grawd)
            .setContentTitle(stripMarkdownForNotification(title, 80))
            .setContentText(cleanText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(cleanText))
            .setAutoCancel(true)
            .setContentIntent(buildOpenSessionIntent(sessionId, sessionId.hashCode()))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(sessionTag(sessionId), sessionId.hashCode(), n)
    }

    /** An outage lasts until the connection is back. However often reconnecting fails, it is reported once. */
    private fun trackOutage(state: ConnectionState, enabled: Boolean) {
        if (!enabled || state is ConnectionState.Connected || state is ConnectionState.Unpaired) {
            outage?.cancel()
            outage = null
            nm.cancel(TAG_CONNECTION_ERROR, CONNECTION_ERROR_NOTIF_ID)
            return
        }
        if (state !is ConnectionState.Disconnected) return
        outageCause = state.cause
        if (outage != null) return
        outage = scope.launch {
            delay(OUTAGE_GRACE_MS)
            showOutage()
        }
    }

    private fun showOutage() {
        val now = SystemClock.elapsedRealtime()
        // A connection that keeps coming and going would otherwise ring every time
        val isAudible = lastAudibleOutageAt?.let { now - it >= OUTAGE_QUIET_MS } ?: true
        if (isAudible) lastAudibleOutageAt = now
        val s = AppStrings.resolve(repo.settings.language.value)
        val openApp = PendingIntent.getActivity(
            context,
            CONNECTION_ERROR_NOTIF_ID,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, GrawdApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_grawd)
            .setContentTitle(s.connectionLostNotif)
            .setContentText(s.disconnectReason(outageCause))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(!isAudible)
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        nm.notify(TAG_CONNECTION_ERROR, CONNECTION_ERROR_NOTIF_ID, notification)
    }

    private fun clearSessionNotifications(sessionId: String) {
        if (sessionId.isBlank()) return
        val targetTag = sessionTag(sessionId)
        runCatching {
            nm.activeNotifications
                .filter { it.tag == targetTag }
                .forEach { nm.cancel(it.tag, it.id) }
        }
        // Also cancel any legacy untagged notification for this session
        runCatching { nm.cancel(sessionId.hashCode()) }
    }

    private fun buildOpenSessionIntent(sessionId: String, requestCode: Int): PendingIntent {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(GrawdBackgroundService.EXTRA_SESSION_ID, sessionId)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val LEGACY_STATUS_NOTIFICATION_ID = 1001
        private const val CONNECTION_ERROR_NOTIF_ID = 1002
        private const val TAG_CONNECTION_ERROR = "connection-error"
        private const val SESSION_TAG_PREFIX = "session-"

        /** Most interruptions are over by then. */
        private const val OUTAGE_GRACE_MS = 4_500L
        private const val OUTAGE_QUIET_MS = 10 * 60_000L

        private val MD_LINK_RE = Regex("""!?\[([^\]]+)\]\([^)]+\)""")
        private val MD_FENCE_RE = Regex("""(?m)^\s*```[^\n]*$""")
        private val MD_INLINE_CODE_RE = Regex("""`+([^`]+)`+""")
        private val MD_BOLD_ITALIC_RE = Regex("""(\*\*|__|~~)""")
        private val MD_ITALIC_RE = Regex("""(?<!\w)\*([^*\n]+)\*(?!\w)""")
        private val MD_LINE_PREFIX_RE = Regex("""(?m)^\s*(?:#{1,6}\s+|>\s*|[-*+]\s+|\d+\.\s+)""")
        private val MD_HR_RE = Regex("""(?m)^\s*[-*_]{3,}\s*$""")
        private val MULTI_SPACE_RE = Regex("""\s+""")

        private fun stripMarkdownForNotification(raw: String, maxChars: Int = 200): String {
            if (raw.isBlank()) return ""
            var text = raw
                .replace(MD_LINK_RE, "$1")
                .replace(MD_FENCE_RE, "")
                .replace(MD_INLINE_CODE_RE, "$1")
                .replace("`", "")
                .replace(MD_HR_RE, " ")
                .replace(MD_LINE_PREFIX_RE, "")
                .replace(MD_BOLD_ITALIC_RE, "")
                .replace(MD_ITALIC_RE, "$1")
                .replace(MULTI_SPACE_RE, " ")
                .trim()
            if (text.length > maxChars) {
                val cut = text.take(maxChars)
                val lastSpace = cut.lastIndexOf(' ')
                text = (if (lastSpace > maxChars * 0.6) cut.substring(0, lastSpace) else cut).trimEnd('.', ',', ';', ':', ' ') + "…"
            }
            return text
        }

        private fun sessionTag(sessionId: String): String = SESSION_TAG_PREFIX + sessionId
    }
}
