package com.tunjayoff.grawd.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.RemoteInput
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.data.QuestionAnswerInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** What a button of a notification answers. For a [Kind.PROMPT], [requestId] keeps a repeated one from running twice. */
data class NotificationAnswer(
    val kind: Kind,
    val sessionId: String,
    val notificationId: Int,
    val requestId: String,
    val optionId: String? = null,
    val questionKey: String? = null,
    val optionIndex: Int? = null,
    val optionValue: String? = null,
) {
    enum class Kind { APPROVAL, QUESTION, PROMPT }

    fun toInput(text: String) = QuestionAnswerInput(
        key = questionKey.orEmpty(),
        selectedIndices = listOfNotNull(optionIndex),
        selectedValues = listOfNotNull(optionValue),
        customText = text,
    )
}

/** Allow, Deny and Reply in a notification. They work without opening the app, also after Android has ended it. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val answer = intent.toAnswer() ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString()?.trim().orEmpty()
        if (intent.getBooleanExtra(EXTRA_TAKES_TEXT, false) && text.isEmpty()) return
        val coordinator = (context.applicationContext as GrawdApp).notificationCoordinator
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                coordinator.deliver(answer, text)
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        const val KEY_TEXT = "text"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_SESSION_ID = "session_id"
        private const val EXTRA_NOTIFICATION_ID = "notification_id"
        private const val EXTRA_REQUEST_ID = "request_id"
        private const val EXTRA_OPTION_ID = "option_id"
        private const val EXTRA_QUESTION_KEY = "question_key"
        private const val EXTRA_OPTION_INDEX = "option_index"
        private const val EXTRA_OPTION_VALUE = "option_value"
        private const val EXTRA_TAKES_TEXT = "takes_text"

        fun intentFor(context: Context, answer: NotificationAnswer, takesText: Boolean = false): PendingIntent {
            val intent = Intent(context, NotificationActionReceiver::class.java).apply {
                // Extras do not tell two intents apart, the address does
                data = Uri.fromParts("grawd-answer", answer.requestId, "${answer.optionId ?: answer.optionIndex ?: "text"}")
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                putExtra(EXTRA_KIND, answer.kind.name)
                putExtra(EXTRA_SESSION_ID, answer.sessionId)
                putExtra(EXTRA_NOTIFICATION_ID, answer.notificationId)
                putExtra(EXTRA_REQUEST_ID, answer.requestId)
                putExtra(EXTRA_OPTION_ID, answer.optionId)
                putExtra(EXTRA_QUESTION_KEY, answer.questionKey)
                answer.optionIndex?.let { putExtra(EXTRA_OPTION_INDEX, it) }
                putExtra(EXTRA_OPTION_VALUE, answer.optionValue)
                putExtra(EXTRA_TAKES_TEXT, takesText)
            }
            // Android writes the typed text into the intent, which therefore must be mutable
            val mutability = when {
                !takesText -> PendingIntent.FLAG_IMMUTABLE
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> PendingIntent.FLAG_MUTABLE
                else -> 0
            }
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutability)
        }

        private fun Intent.toAnswer(): NotificationAnswer? {
            return NotificationAnswer(
                kind = NotificationAnswer.Kind.entries.firstOrNull { it.name == getStringExtra(EXTRA_KIND) } ?: return null,
                sessionId = getStringExtra(EXTRA_SESSION_ID) ?: return null,
                notificationId = getIntExtra(EXTRA_NOTIFICATION_ID, 0),
                requestId = getStringExtra(EXTRA_REQUEST_ID) ?: return null,
                optionId = getStringExtra(EXTRA_OPTION_ID),
                questionKey = getStringExtra(EXTRA_QUESTION_KEY),
                optionIndex = getIntExtra(EXTRA_OPTION_INDEX, -1).takeIf { it >= 0 },
                optionValue = getStringExtra(EXTRA_OPTION_VALUE),
            )
        }
    }
}
