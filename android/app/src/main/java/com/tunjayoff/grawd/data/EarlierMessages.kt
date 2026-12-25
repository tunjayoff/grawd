package com.tunjayoff.grawd.data

import kotlinx.serialization.Serializable

/**
 * The messages from before the end of the conversation that the workstation keeps sending. They no longer change:
 * the user loaded them by scrolling up, or they were on the screen when the conversation outgrew that end.
 */
data class EarlierMessages(
    val messages: List<ChatMessage> = emptyList(),
    /** Whether there are even older ones. Null while nothing but the workstation's own report tells. */
    val hasMore: Boolean? = null,
    val status: Status = Status.IDLE,
) {
    enum class Status {
        IDLE,
        LOADING,
        FAILED,

        /** The workstation runs a version that cannot send them. */
        UNSUPPORTED,
    }
}

@Serializable
data class EarlierMessagesResponse(
    val messages: List<ChatMessage> = emptyList(),
    val hasEarlierMessages: Boolean = false,
    /** The message that was asked for is so far away that this only leads a part of the way there. */
    val truncated: Boolean = false,
)

internal val ActiveChatState.oldestMessageId: String?
    get() = (earlier.messages.firstOrNull() ?: messages.firstOrNull { !it.isLocal })?.id

/**
 * What comes before [reported], the messages that are about to replace the current ones. Those that it no longer
 * contains are kept. If the two do not overlap, something may be missing in between, and all of it is forgotten.
 */
internal fun ActiveChatState.earlierThan(reported: List<ChatMessage>): EarlierMessages {
    val first = reported.firstOrNull { !it.isLocal } ?: return EarlierMessages()
    val passedCount = messages.indexOfFirst { it.id == first.id }
    return when {
        passedCount < 0 -> EarlierMessages()
        passedCount == 0 -> earlier
        else -> earlier.copy(
            messages = earlier.messages + messages.take(passedCount).filterNot { it.isLocal }.map { it.withFinishedCalls() },
            hasMore = hasMoreEarlier,
        )
    }
}

internal fun ActiveChatState.contains(messageId: String): Boolean =
    messages.any { it.id == messageId } || earlier.messages.any { it.id == messageId }

/** Puts a page in front of [before], the message it was requested for, unless the chat has changed meanwhile. */
internal fun ActiveChatState.withEarlierPage(before: String, page: EarlierMessagesResponse): ActiveChatState {
    if (oldestMessageId != before) return withEarlierStatus(EarlierMessages.Status.IDLE)
    return copy(earlier = EarlierMessages(page.messages + earlier.messages, hasMore = page.hasEarlierMessages))
}

internal fun ActiveChatState.withEarlierStatus(status: EarlierMessages.Status) = copy(earlier = earlier.copy(status = status))

/** Nobody reports the end of a call any more once its message has left the window. */
private fun ChatMessage.withFinishedCalls(): ChatMessage {
    if (toolCalls.none { it.status == "in_progress" }) return this
    return copy(toolCalls = toolCalls.map { if (it.status == "in_progress") it.copy(status = "completed") else it })
}
