package com.tunjayoff.grawd.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.MainActivity
import com.tunjayoff.grawd.R
import com.tunjayoff.grawd.data.AppNotificationEvent
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.DisconnectCause
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.PendingQuestion
import com.tunjayoff.grawd.data.PermissionOption
import com.tunjayoff.grawd.data.PermissionRequest
import com.tunjayoff.grawd.data.Release
import com.tunjayoff.grawd.data.ReleaseChecker
import com.tunjayoff.grawd.ui.components.permissionDetails
import com.tunjayoff.grawd.ui.theme.AppStrings
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class NotificationCoordinator(
    private val context: Context,
    private val repo: GrawdRepository,
    private val releases: ReleaseChecker,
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
                        val s = strings
                        showTurnEnd(event.sessionId, event.title, "${s.turnFailedNotif}: ${event.error}")
                    }

                    is AppNotificationEvent.PermissionNeeded -> showApproval(event.permission, event.isReminder)

                    is AppNotificationEvent.QuestionNeeded -> showQuestion(event.question, event.sessionTitle)
                }
            }
        }

        scope.launch {
            // Without the background link, Android cuts off an app that nobody looks at. That is no outage
            combine(repo.connectionState, repo.settings.keepAlive, repo.settings.backgroundLink) { state, alerts, link ->
                state to (alerts && link)
            }
                .collect { (state, enabled) -> trackOutage(state, enabled) }
        }

        scope.launch {
            releases.state.collect { update ->
                // Skipped, or installed in the meantime
                if (!update.showBadge) nm.cancel(TAG_UPDATE, UPDATE_NOTIF_ID)
                releases.takeUnannounced()?.let(::showUpdate)
            }
        }
    }

    private fun isOnScreen(sessionId: String) = repo.isForeground && repo.activeChat.value?.sessionId == sessionId

    private val strings: AppStrings get() = AppStrings.resolve(repo.settings.language.value)

    private fun alert(sessionId: String, title: String, text: String, requestCode: Int) =
        NotificationCompat.Builder(context, GrawdApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_grawd)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(requestCode) { putExtra(GrawdBackgroundService.EXTRA_SESSION_ID, sessionId) })
            .setPriority(NotificationCompat.PRIORITY_HIGH)

    private fun showApproval(announced: PermissionRequest, isReminder: Boolean) {
        if (!repo.settings.keepAlive.value) return
        val sessionId = announced.sessionId
        if (isOnScreen(sessionId)) return
        // One per session: Android would bundle several, and a tap on the bundle only opens the app
        val waiting = repo.pendingPermissions.value.filter { it.sessionId == sessionId }
        val permission = waiting.firstOrNull() ?: announced
        val s = strings
        val question = s.approvalTitle(permission.title)
        val details = permissionDetails(permission.rawInput).trim()
        val fits = details.length <= MAX_DETAIL_CHARS && details.lines().size <= MAX_DETAIL_LINES
        val shown = when {
            details.isEmpty() -> question
            fits -> "$question\n$details"
            else -> "$question\n${details.lines().take(MAX_DETAIL_LINES - 1).joinToString("\n").take(MAX_DETAIL_CHARS)}…\n${s.openToReview}"
        }
        val n = alert(
            sessionId,
            title = if (waiting.size > 1) s.approvalsWaiting(waiting.size) else s.approvalNeededNotif,
            text = shown,
            requestCode = "approval-$sessionId".hashCode(),
        )
            .setContentText(details.lineSequence().firstOrNull()?.ifBlank { null } ?: question)
            .setSubText(repo.titleOf(sessionId))
            .setSilent(isReminder)
        val allow = permission.options.singleOrNull { it.kind == "allow_once" }
        val deny = permission.options.singleOrNull { it.kind == "reject_once" }
        fun answer(option: PermissionOption) = NotificationAnswer(
            NotificationAnswer.Kind.APPROVAL, sessionId, APPROVAL_NOTIF_ID, permission.requestId, optionId = option.optionId,
        )
        deny?.let { n.addAction(action(s.deny, answer(it), needsUnlock = false)) }
        // What does not fit here has to be read first
        if (fits && permission.isVerified) allow?.let { n.addAction(action(s.allow, answer(it))) }
        nm.notify(sessionTag(sessionId), APPROVAL_NOTIF_ID, n.build())
    }

    private fun showQuestion(q: PendingQuestion, sessionTitle: String) {
        if (!repo.settings.keepAlive.value) return
        if (isOnScreen(q.sessionId)) return
        val s = strings
        val body = s.questionsNotifBody(q.questions.size, stripMarkdownForNotification(q.questions.firstOrNull()?.question.orEmpty(), 140))
        val notifId = ("q-${q.requestId}").hashCode()
        val n = alert(q.sessionId, sessionTitle.ifBlank { s.question }, body, notifId)
        val question = q.questions.singleOrNull()
        if (question != null && !question.isMultiSelect) {
            fun answer(index: Int? = null) = NotificationAnswer(
                NotificationAnswer.Kind.QUESTION, q.sessionId, notifId, q.requestId,
                questionKey = question.key.ifBlank { "q0" }, optionIndex = index, optionValue = index?.let { question.options[it] },
            )
            val options = question.options
            if (options.size <= MAX_ACTIONS && options.all { it.length <= MAX_ACTION_CHARS }) {
                options.forEachIndexed { index, option -> n.addAction(action(option, answer(index))) }
            }
            // Android shows three at most
            if (question.allowOther && (options.size > MAX_ACTIONS || options.size < MAX_ACTIONS)) n.addAction(replyAction(answer()))
        }
        nm.notify(sessionTag(q.sessionId), notifId, n.build())
    }

    private fun action(label: String, answer: NotificationAnswer, needsUnlock: Boolean = true) =
        NotificationCompat.Action.Builder(0, label, NotificationActionReceiver.intentFor(context, answer))
            // Whoever holds the locked phone may stop the agent, but not let it go on
            .setAuthenticationRequired(needsUnlock)
            .setAllowGeneratedReplies(false)
            .build()

    private fun replyAction(answer: NotificationAnswer) =
        NotificationCompat.Action.Builder(0, strings.replyAction, NotificationActionReceiver.intentFor(context, answer, takesText = true))
            .addRemoteInput(RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT).setLabel(strings.replyAction).build())
            .setAuthenticationRequired(true)
            .setAllowGeneratedReplies(false)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .build()

    /** Sends what was tapped or typed in a notification. The notification stays until the workstation has accepted it. */
    suspend fun deliver(answer: NotificationAnswer, text: String) {
        val s = strings
        val tag = sessionTag(answer.sessionId)
        val title = repo.titleOf(answer.sessionId)
        nm.notify(tag, answer.notificationId, alert(answer.sessionId, title, s.sendingNotif, answer.notificationId).setSilent(true).build())
        val error = withTimeoutOrNull(DELIVERY_TIMEOUT_MS) {
            repo.sendFromNotification { api ->
                when (answer.kind) {
                    NotificationAnswer.Kind.APPROVAL -> api.respondPermission(answer.requestId, answer.optionId)
                    NotificationAnswer.Kind.QUESTION -> api.answerQuestion(answer.sessionId, answer.requestId, listOf(answer.toInput(text)))
                    NotificationAnswer.Kind.PROMPT ->
                        api.sendPrompt(answer.sessionId, cwd = "", text = text, clientId = answer.requestId)
                }
            } ?: ""
        } ?: s.errorText(IOException())
        if (error.isEmpty()) {
            // The next approval of the session may have taken its place already
            val isStillThere = nm.activeNotifications.any {
                it.tag == tag && it.id == answer.notificationId &&
                    it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == s.sendingNotif
            }
            if (isStillThere) remove(tag, answer.notificationId)
        } else {
            nm.notify(tag, answer.notificationId, alert(answer.sessionId, s.notSentNotif, error, answer.notificationId).build())
        }
    }

    private fun showTurnEnd(sessionId: String, title: String, text: String) {
        if (!repo.settings.keepAlive.value) return
        if (isOnScreen(sessionId)) return
        val cleanText = stripMarkdownForNotification(text)
        val prompt = NotificationAnswer(NotificationAnswer.Kind.PROMPT, sessionId, sessionId.hashCode(), requestId = UUID.randomUUID().toString())
        val n = alert(sessionId, stripMarkdownForNotification(title, 80), cleanText, sessionId.hashCode())
            .addAction(replyAction(prompt))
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
        val notification = NotificationCompat.Builder(context, GrawdApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_grawd)
            .setContentTitle(s.connectionLostNotif)
            .setContentText(s.disconnectReason(outageCause))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(!isAudible)
            .setContentIntent(openApp(CONNECTION_ERROR_NOTIF_ID))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        nm.notify(TAG_CONNECTION_ERROR, CONNECTION_ERROR_NOTIF_ID, notification)
    }

    private fun showUpdate(release: Release) {
        if (!repo.settings.keepAlive.value) return
        val s = strings
        val notification = NotificationCompat.Builder(context, GrawdApp.CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_stat_grawd)
            .setContentTitle(s.updateNotifTitle(release.tagName))
            .setContentText(s.updateNotifBody)
            .setAutoCancel(true)
            .setContentIntent(openApp(UPDATE_NOTIF_ID) { putExtra(MainActivity.EXTRA_OPEN_RELEASE_NOTES, true) })
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        nm.notify(TAG_UPDATE, UPDATE_NOTIF_ID, notification)
    }

    /**
     * Since version 15, Android does not let an app cancel a notification that was replied to. It puts the notification
     * back with a flag instead, and only posting it anew takes that flag away.
     */
    private fun remove(tag: String, id: Int) {
        nm.cancel(tag, id)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        scope.launch {
            repeat(REMOVAL_CHECKS) {
                delay(REMOVAL_CHECK_MS)
                val kept = nm.activeNotifications.firstOrNull { it.tag == tag && it.id == id }?.notification ?: return@launch
                if (kept.flags and FLAG_KEPT_AFTER_REPLY != 0) {
                    val sessionId = tag.removePrefix(SESSION_TAG_PREFIX)
                    val text = kept.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                    val copy = alert(sessionId, repo.titleOf(sessionId), text, id)
                        .addExtras(Bundle().apply { putBoolean(EXTRA_IS_LEAVING, true) })
                        .setSilent(true)
                    nm.notify(tag, id, copy.build())
                } else if (kept.extras.getBoolean(EXTRA_IS_LEAVING)) {
                    nm.cancel(tag, id) // Not before it is posted: that would do nothing
                } else {
                    return@launch // Something newer has taken its place
                }
            }
        }
    }

    private fun clearSessionNotifications(sessionId: String) {
        if (sessionId.isBlank()) return
        val targetTag = sessionTag(sessionId)
        runCatching {
            nm.activeNotifications
                .filter { it.tag == targetTag }
                .forEach { remove(it.tag, it.id) }
        }
        // Also cancel any legacy untagged notification for this session
        runCatching { nm.cancel(sessionId.hashCode()) }
    }

    /** [requestCode] tells the intents apart: Android compares everything but the extras. */
    private fun openApp(requestCode: Int, addExtras: Intent.() -> Unit = {}): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            addExtras()
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val LEGACY_STATUS_NOTIFICATION_ID = 1001
        private const val CONNECTION_ERROR_NOTIF_ID = 1002
        private const val TAG_CONNECTION_ERROR = "connection-error"
        private const val UPDATE_NOTIF_ID = 1003
        private const val TAG_UPDATE = "app-update"
        private const val SESSION_TAG_PREFIX = "session-"
        private val APPROVAL_NOTIF_ID = "approval".hashCode()

        /** About what an opened notification shows. */
        private const val MAX_DETAIL_CHARS = 380
        private const val MAX_DETAIL_LINES = 7
        private const val MAX_ACTIONS = 3
        private const val MAX_ACTION_CHARS = 24

        /** Android gives a tap on a notification ten seconds. */
        private const val DELIVERY_TIMEOUT_MS = 9_000L
        private const val REMOVAL_CHECK_MS = 300L
        private const val REMOVAL_CHECKS = 6
        private const val EXTRA_IS_LEAVING = "grawd_is_leaving"

        /** `Notification.FLAG_LIFETIME_EXTENDED_BY_DIRECT_REPLY`, which older versions of the SDK do not name. */
        private const val FLAG_KEPT_AFTER_REPLY = 0x10000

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
