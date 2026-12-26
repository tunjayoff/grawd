package com.tunjayoff.grawd.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdateTest {
    private fun message(id: String, text: String = id) = ChatMessage(id = id, text = text)

    @Test
    fun `the envelope is found wherever it is, but not inside the payload`() {
        assertEquals(SocketEnvelope("a", "s"), peekEnvelope("""{"type":"a","sessionId":"s","messages":[{"""))
        assertEquals(
            SocketEnvelope("a", "s"),
            peekEnvelope(""" { "rev" : 5, "payload":{"type":"x","t":["}",{"sessionId":"y"}]}, "ok":true, "sessionId" : "s", "type":"a" }"""),
        )
        assertEquals(SocketEnvelope("a", null), peekEnvelope("""{"text":"\"sessionId\":\"no\"","type":"a","n":null}"""))
        assertEquals(SocketEnvelope("a", null), peekEnvelope("""{"type":"a","sessionId":null}"""))
    }

    @Test
    fun `what cannot be read is left to the decoder`() {
        listOf("", "[]", "{}", "{", """{"type":"a""", """{"type":"a\u0062"}""", """{"no":1}""", """{"type" "a"}""")
            .forEach { assertNull(it, peekEnvelope(it)) }
    }

    @Test
    fun `a delta is applied in the order it names`() {
        val base = listOf(message("1"), message("2"), message("3"))
        val next = applyDelta(base, listOf(message("2", "new"), message("4")), listOf("4", "3", "2"))!!
        assertEquals(listOf("4", "3", "new"), next.map { it.text })
        assertSame(base[2], next[1])
        assertNull("unknown message", applyDelta(base, emptyList(), listOf("1", "5")))
        assertNull("ambiguous base", applyDelta(base + message("1"), emptyList(), listOf("1")))
    }

    @Test
    fun `a full update keeps the instances of unchanged messages`() {
        val known = listOf(message("1"), message("2"))
        val next = listOf(message("1"), message("2", "new")).reusing(known)
        assertSame(known[0], next[0])
        assertEquals("new", next[1].text)
    }

    @Test
    fun `a panel of the terminal stays until it is said to be gone`() {
        val json = ApiClient().json
        val panel = TerminalPanel("panel", "Tasks", listOf("escape"))
        val open = json.decodeFromString<TranscriptUpdate>(
            """{"terminalPanel":{"kind":"panel","title":"Tasks","keys":["escape"]},"actions":{"stopTasks":"each"}}""",
        )
        var chat = ActiveChatState("s").withTranscript(open, 1, emptyList())
        assertEquals(panel, chat.terminalPanel)
        assertTrue(chat.actions.canStopEach)
        chat = chat.withTranscript(json.decodeFromString("{}"), 2, emptyList())
        assertEquals("not mentioned", panel, chat.terminalPanel)
        assertEquals(panel, ActiveChatState("s").withTranscriptOf(chat).terminalPanel)
        chat = chat.withTranscript(json.decodeFromString("""{"terminalPanel":null}"""), 3, emptyList())
        assertNull(chat.terminalPanel)
        val other = json.decodeFromString<TerminalPanel>("""{"kind":"unknown","title":"","keys":[]}""")
        assertFalse(other.isKnown || other.canClose)
        assertEquals(SessionActions(), json.decodeFromString<SessionActions>("{}"))
        assertFalse(SessionActions().canStopEach || SessionActions().canStopAll)
    }

    @Test
    fun `what is attached on the PC stays until it is said to be gone, and older workstations say nothing`() {
        val json = ApiClient().json
        val attached = TerminalAttachments(2, "95 KB, image/png; 10 KB, image/png")
        var chat = ActiveChatState("s").withTranscript(
            json.decodeFromString("""{"terminalAttachments":{"count":2,"summary":"95 KB, image/png; 10 KB, image/png"}}"""), 1, emptyList(),
        )
        assertEquals(attached, chat.terminalAttachments)
        chat = chat.withTranscript(json.decodeFromString("{}"), 2, emptyList())
        assertEquals("not mentioned", attached, chat.terminalAttachments)
        assertEquals(attached, ActiveChatState("s").withTranscriptOf(chat).terminalAttachments)
        chat = chat.withTranscript(json.decodeFromString("""{"terminalAttachments":null}"""), 3, emptyList())
        assertNull(chat.terminalAttachments)

        val old = json.decodeFromString<SubagentSummary>("""{"id":"a","title":"Runner","status":"running"}""")
        assertEquals("" to 0, old.parentId to old.depth)
        val ready = ActiveChatState("s", terminalState = "synced", actions = SessionActions(stageAttachments = true))
        assertTrue(ready.canStageAttachments)
        assertFalse(ready.copy(isRunning = true).canStageAttachments || ready.copy(terminalState = "none").canStageAttachments)
        assertFalse(ready.copy(actions = SessionActions()).canStageAttachments)
    }

    private fun window(vararg ids: String) = ids.map { message(it) }
    private fun ActiveChatState.ids() = (earlier.messages + messages).map { it.id }

    @Test
    fun `messages that leave the window are kept in front of it`() {
        val running = message("1").copy(toolCalls = listOf(ToolCallItem(id = "c", status = "in_progress")))
        var chat = ActiveChatState("s", messages = listOf(running) + window("2", "3"))
        val update = TranscriptUpdate(hasEarlierMessages = true)
        chat = chat.withTranscript(update, 2, window("2", "3", "4"))
        assertEquals(listOf("1", "2", "3", "4"), chat.ids())
        assertEquals("nobody would report its end", "completed", chat.earlier.messages.single().toolCalls.single().status)
        assertFalse("the conversation is known from its beginning", chat.hasMoreEarlier)

        chat = chat.withTranscript(update, 3, window("8", "9"))
        assertEquals("there may be others in between", listOf("8", "9"), chat.ids())
        assertTrue(chat.hasMoreEarlier)
    }

    @Test
    fun `a page goes in front of the message it was requested for`() {
        val chat = ActiveChatState("s", messages = window("5", "6"), hasEarlierMessages = true)
            .withEarlierStatus(EarlierMessages.Status.LOADING)
        val page = EarlierMessagesResponse(window("3", "4"), hasEarlierMessages = true)
        val moved = chat.withTranscript(TranscriptUpdate(), 2, window("6", "7")).withEarlierPage("5", page)
        assertEquals(listOf("3", "4", "5", "6", "7"), moved.ids())
        assertTrue(moved.hasMoreEarlier)
        assertEquals("arrived twice", moved, moved.withEarlierPage("5", page))
        val complete = moved.withEarlierPage("3", EarlierMessagesResponse())
        assertFalse(complete.hasMoreEarlier)
        assertFalse(complete.withTranscript(TranscriptUpdate(hasEarlierMessages = true), 3, window("7")).hasMoreEarlier)
    }

    @Test
    fun `a page that reaches back to a match joins what is there`() {
        val chat = ActiveChatState("s", messages = window("8", "9"), hasEarlierMessages = true)
            .withEarlierPage("8", EarlierMessagesResponse(window("6", "7"), hasEarlierMessages = true))
        assertTrue(listOf("6", "9").all(chat::contains))
        assertFalse(chat.contains("2"))
        val part = chat.withEarlierPage("6", EarlierMessagesResponse(window("4", "5"), hasEarlierMessages = true, truncated = true))
        val whole = part.withEarlierPage("4", EarlierMessagesResponse(window("1", "2", "3")))
        assertEquals((1..9).map { "$it" }, whole.ids())
        assertTrue(whole.contains("2"))
        assertFalse(whole.hasMoreEarlier)
    }

    @Test
    fun `where a fork comes from and what can be done survive updates that do not mention them`() {
        val json = ApiClient().json
        val parent = ForkedFrom("p", "Parent", exists = true)
        val chat = ActiveChatState("s", forkedFrom = parent, actions = SessionActions(fork = true, rename = "grawd"))
        for (update in listOf("{}", """{"forkedFrom":null,"actions":null}""")) {
            val next = chat.withTranscript(json.decodeFromString(update), 2, window("1"))
            assertEquals(update, parent to chat.actions, next.forkedFrom to next.actions)
        }
        // A terminal has been opened meanwhile
        val opened = json.decodeFromString<TranscriptUpdate>("""{"actions":{"fork":true,"rename":"agy","rewind":"terminal"}}""")
        assertEquals("agy", chat.withTranscript(opened, 2, window("1")).actions.rename)
        assertEquals(parent, SessionDetailResponse(meta = SessionSummary()).withTranscriptOf(chat).forkedFrom)
    }

    @Test
    fun `an older workstation offers nothing new, a newer one may say more`() {
        val json = ApiClient().json
        val old = json.decodeFromString<SessionDetailResponse>("""{"meta":{"id":"s"}}""")
        assertEquals(SessionActions() to null, old.actions to old.forkedFrom)
        assertFalse(old.actions.canRename)
        assertTrue(json.decodeFromString<StatusResponse>("""{"ok":true}""").capabilities.isEmpty())
        assertFalse(json.decodeFromString<SessionActions>("""{"fork":true,"rename":"none"}""").canRename)
        assertFalse(json.decodeFromString<SessionActions>("""{"rename":"somewhere else"}""").canRename)
    }

    @Test
    fun `messages that a rewind has taken back are gone`() {
        val update = TranscriptUpdate(hasEarlierMessages = true)
        val chat = ActiveChatState("s", messages = window("4", "5", "6", "7"), hasEarlierMessages = true)
            .withEarlierPage("4", EarlierMessagesResponse(window("1", "2", "3"), hasEarlierMessages = true))
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7"), chat.ids())

        val shorter = chat.withTranscript(update, 2, applyDelta(chat.messages, emptyList(), listOf("4", "5"))!!)
        assertEquals("what was loaded before stays", listOf("1", "2", "3", "4", "5"), shorter.ids())
        val goesOn = shorter.withTranscript(update, 3, applyDelta(shorter.messages, window("6b"), listOf("4", "5", "6b"))!!)
        assertEquals(listOf("1", "2", "3", "4", "5", "6b"), goesOn.ids())

        // Further back than the window: what was loaded before may be gone as well
        val deeper = goesOn.withTranscript(update, 4, window("2b"))
        assertEquals(listOf("2b"), deeper.ids())
        assertTrue("the rest is loaded again", deeper.hasMoreEarlier)
        assertEquals(listOf("1", "2b"), deeper.withEarlierPage("2b", EarlierMessagesResponse(window("1"))).ids())
        val withoutPrompt = goesOn.withTranscript(TranscriptUpdate(hasEarlierMessages = false), 4, window("1", "2"))
        assertEquals(listOf("1", "2"), withoutPrompt.ids())
        assertFalse(withoutPrompt.hasMoreEarlier)
    }

    @Test
    fun `a prompt that mentions a file is not shown twice`() {
        fun prompt(id: String, text: String) = ChatMessage(id = id, role = "user", text = text)
        for (typed in listOf("look at @src/a.txt.", "look at @[src/a.txt].")) {
            val chat = ActiveChatState("s", messages = listOf(prompt("local-1", typed)), isRunning = true)
            for (recorded in listOf("look at @src/a.txt.", "look at @[src/a.txt].")) {
                assertEquals("$typed as $recorded", emptyList<ChatMessage>(), chat.promptsMissingIn(listOf(prompt("7", recorded)), true) { true })
            }
            assertEquals(1, chat.promptsMissingIn(listOf(prompt("7", "look at @src/b.txt.")), true) { true }.size)
        }
        assertEquals("a@[b] @[c](d) @e", "a@[b] @[c](d) @[e]".withPlainMentions())
    }

    @Test
    fun `an answered question is told apart from one that is not mentioned`() {
        val json = Json { ignoreUnknownKeys = true }
        val open = PendingQuestion(requestId = "q")
        assertEquals(open, json.decodeFromString<TranscriptUpdate>("{}").questionOr(open))
        assertNull(json.decodeFromString<TranscriptUpdate>("""{"pendingQuestion":null}""").questionOr(open))
    }

    @Test
    fun `streamed text is complete but published only now and then`() {
        val scope = CoroutineScope(Dispatchers.Default)
        val streamed = StreamingText(scope, intervalMs = 150)
        streamed.append("a")
        assertEquals("the first word appears at once", "a", streamed.text.value)
        repeat(500) { streamed.append("b") }
        assertEquals("a", streamed.text.value)
        eventuallyTrue("rest") { streamed.text.value == "a" + "b".repeat(500) }

        streamed.catchUpWith("ab")
        assertEquals("an older snapshot", 501, streamed.text.value.length)
        streamed.append("c")
        streamed.clear()
        Thread.sleep(300)
        assertEquals("nothing arrives after the end", "", streamed.text.value)
        scope.cancel()
    }

    @Test
    fun `a snapshot is continued by what was streamed while it was on its way`() {
        val scope = CoroutineScope(Dispatchers.Default)
        fun caughtUp(received: String, snapshot: String, shown: String = "") = StreamingText(scope).run {
            append(shown)
            markGap()
            append(received)
            catchUpWith(snapshot)
            text.value
        }
        assertEquals("opened in the middle", "one two three four", caughtUp("two three four", "one two three"))
        assertEquals("nothing streamed before the snapshot", "one two", caughtUp(" two", "one"))
        assertEquals("the snapshot was faster", "one two three", caughtUp("two", "one two three"))
        assertEquals("nothing streamed at all", "one", caughtUp("", "one"))
        assertEquals("lost while disconnected", "one two three four", caughtUp(" four", "one two three", shown = "one"))
        assertEquals("a snapshot from before", "one two", StreamingText(scope).run { append("one two"); catchUpWith("one"); text.value })
        scope.cancel()
    }

    @Test
    fun `a request described by anything but an object is still shown`() {
        val json = ApiClient().json
        for (input in listOf("\"ls\"", "[\"ls\"]")) {
            val permission = json.decodeFromString<PermissionRequest>("""{"requestId":"p","rawInput":$input}""")
            assertEquals(input, permission.rawInput.values.single().toString())
            assertEquals(input, json.decodeFromString<ToolCallItem>("""{"id":"t","args":$input}""").args.values.single().toString())
        }
        assertTrue(json.decodeFromString<PermissionRequest>("""{"rawInput":null}""").rawInput.isEmpty())
        assertEquals("1", json.decodeFromString<PermissionRequest>("""{"rawInput":{"a":1}}""").rawInput["a"].toString())
    }

    @Test
    fun `waits longer after every failure and most in the background`() {
        val backoff = ReconnectBackoff()
        assertEquals(listOf(1_500L, 3_000L, 6_000L, 12_000L, 24_000L, 30_000L, 30_000L), List(7) { backoff.nextDelayMs(true) })
        assertEquals(5 * 60_000L, backoff.nextDelayMs(isForeground = false))
        repeat(100) { assertEquals(30_000L, backoff.nextDelayMs(true)) }
        backoff.reset()
        assertEquals(15_000L, backoff.nextDelayMs(isForeground = false))
    }

    @Test
    fun `only another network or transport counts as a change`() {
        val filter = NetworkChangeFilter()
        assertTrue(filter.isRelevant(1, setOf(1)))
        assertFalse("signal strength", filter.isRelevant(1, setOf(1)))
        assertTrue("vpn", filter.isRelevant(1, setOf(1, 4)))
        assertTrue("other network", filter.isRelevant(2, setOf(1, 4)))
        filter.onLost()
        assertTrue("same network again", filter.isRelevant(2, setOf(1, 4)))
    }
}
