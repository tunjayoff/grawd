package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.ui.text.TextRange
import com.tunjayoff.grawd.data.SlashCommandInfo
import com.tunjayoff.grawd.data.UnsentDraft
import com.tunjayoff.grawd.data.WorkspaceFile
import com.tunjayoff.grawd.ui.theme.DarkPalette
import com.tunjayoff.grawd.ui.theme.LightPalette
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is prepared before anything is drawn. */
class RenderingTest {
    private val palette = DarkPalette

    @Test
    fun `a message is rendered once per palette`() {
        val text = "# Title\n\nSome **bold** text"
        val blocks = MarkdownCache.getOrRender(text, palette)
        assertSame(blocks, MarkdownCache.getOrRender(String(text.toCharArray()), palette))
        assertNotSame(blocks, MarkdownCache.getOrRender(text, LightPalette))
    }

    @Test
    fun `the markdown cache is limited by the length of the texts`() = runBlocking {
        val texts = (1..15).map { "$it " + "word ".repeat(20_000) }
        MarkdownCache.warmUp(texts, palette)
        assertNull("oldest", MarkdownCache.get(texts.first(), palette))
        assertNotNull("latest", MarkdownCache.get(texts.last(), palette))
    }

    @Test
    fun `a growing reply is rendered like a finished one and keeps its finished blocks`() {
        val text = "Intro\n\n- one\n- two\n\n```kt\nval a = 1\n```\n\n| a | b |\n|---|---|\n| 1 | **2** |\n\nEnd"
        val growing = GrowingMarkdown(palette)
        for (length in 1..text.length) {
            val soFar = text.take(length)
            assertEquals(soFar, MarkdownCache.getOrRender(soFar, palette), growing.render(soFar))
        }
        val before = growing.render(text)
        val after = growing.render("$text of it")
        before.dropLast(1).zip(after).forEach { (old, new) -> assertSame(old, new) }
    }

    @Test
    fun `headings of every level and nested lists are recognised`() {
        val blocks = parseMarkdownBlocks("#### Deep\n####### seven\n#tag\n\n- a\n  - b\n    1. c\n  - d\n- e\n\ntext\n  - f")
        assertEquals(MdBlock.Heading(4, "Deep"), blocks[0])
        assertEquals(MdBlock.Paragraph("####### seven\n#tag"), blocks[1])
        val items = blocks.filterIsInstance<MdBlock.Bullet>()
        assertEquals(listOf("a" to 0, "b" to 1, "c" to 2, "d" to 1, "e" to 0, "f" to 0), items.map { it.text to it.depth })
    }

    @Test
    fun `a finished stream needs no rendering`() {
        val blocks = GrowingMarkdown(palette).render("streamed reply")
        MarkdownCache.replace("streamed rep", "streamed reply", palette, blocks)
        assertSame(blocks, MarkdownCache.getOrRender("streamed reply", palette))
        MarkdownCache.replace("streamed reply", "streamed reply.", palette, blocks)
        assertNull(MarkdownCache.get("streamed reply", palette))
    }

    @Test
    fun `code is cut into lines that are cheap to lay out`() {
        val code = CodeLines("+short\n\n" + "x".repeat(MAX_LINE_CHARS * 2 + 5))
        assertEquals(listOf(6, 0, MAX_LINE_CHARS, MAX_LINE_CHARS, 5), code.lines.map { it.length })
        assertEquals(MAX_LINE_CHARS, code.columns)
        assertEquals("wide characters take two columns", 6, CodeLines("ab漢字").columns)
        assertEquals(listOf(""), CodeLines("").lines)
    }

    @Test
    fun `commands are suggested only while their name is typed`() {
        val commands = listOf(
            SlashCommandInfo("explain", "Describe a plan"),
            SlashCommandInfo("replan", ""),
            SlashCommandInfo("plan", ""),
            SlashCommandInfo("goal", ""),
        )
        assertEquals(listOf("plan", "replan", "explain"), matchCommands(slashQuery("/PLAN")!!, commands).map { it.name })
        assertEquals(commands, matchCommands(slashQuery("/")!!, commands))
        listOf("", "plan", "/plan ", "/a\nb").forEach { assertNull(it, slashQuery(it)) }
    }

    @Test
    fun `only a command on its own opens a sheet`() {
        val expected = listOf("/model", "/mode", "/usage", "/diff", "/tasks", "/agents", "/artifact", "/rename")
        assertEquals(expected, SheetCommand.entries.map { it.command })
        for (sheet in SheetCommand.entries) assertEquals(sheet, sheetCommand(" ${sheet.command.uppercase(java.util.Locale.ROOT)}\n"))
        listOf("/model neon", "/models", "model", "/", "", "/compact", "/plan", "/diff\nplease").forEach { assertNull(it, sheetCommand(it)) }
    }

    @Test
    fun `a name after the command renames, on a single line`() {
        assertEquals("Yeni ad", renameCommand(" /rename  Yeni ad\n"))
        assertEquals("/x", renameCommand("/RENAME /x"))
        listOf("/rename", "/rename ", "/renamed x", "rename x", "/rename x\nand then do y", "/rename\nx").forEach { assertNull(it, renameCommand(it)) }
    }

    /** "|" stands for the cursor. */
    private fun mentionIn(marked: String, openFolder: String = ""): String? {
        val text = marked.replace("|", "")
        val match = mentionQuery(text, TextRange(marked.indexOf('|')), openFolder) ?: return null
        assertEquals('@', text[match.start])
        assertEquals(marked.indexOf('|'), match.end)
        return match.query
    }

    @Test
    fun `a file is mentioned after an @ that begins a word`() {
        val queries = mapOf(
            "@|" to "",
            "@src/al|" to "src/al",
            "see @al| please" to "al",
            "see @al|pha.txt" to "al",
            "line\n@çalış|" to "çalış",
            "@packages/@scope/x|" to "packages/@scope/x",
            "a@b.com @x|" to "x",
        )
        for ((marked, query) in queries) assertEquals(marked, query, mentionIn(marked))
        val none = listOf("|", "a@b.com|", "me@|", "(@x|", "|@src", "@src |", "@src now|", "@a\n|", "/plan|", "@" + "x".repeat(300) + "|")
        for (marked in none) assertNull(marked, mentionIn(marked))
        assertNull("something is selected", mentionQuery("@src", TextRange(1, 4)))
    }

    @Test
    fun `a chosen folder with a space in its name stays open`() {
        assertEquals("my docs/", mentionIn("see @my docs/|", "my docs/"))
        assertEquals("my docs/re", mentionIn("see @my docs/re|", "my docs/"))
        for (marked in listOf("see @my docs/re now|", "see @my| docs/", "a@my docs/|", "|")) {
            assertEquals(marked, mentionIn(marked), mentionIn(marked, "my docs/"))
        }
    }

    @Test
    fun `a chosen file replaces only what was typed of it`() {
        fun choose(marked: String, path: String): String {
            val state = TextFieldState(marked.replace("|", ""), TextRange(marked.indexOf('|')))
            val match = mentionQuery(state.text, state.selection)!!
            state.insertMention(match, WorkspaceFile(path, if (path.endsWith("/")) "directory" else "file"))
            return state.text.toString().replaceRange(state.selection.start, state.selection.end, "|")
        }
        assertEquals("@src/alpha.txt |", choose("@al|", "src/alpha.txt"))
        assertEquals("after the space that is there", "see @src/alpha.txt |and more", choose("see @al| and more", "src/alpha.txt"))
        assertEquals("see @src/| and more", choose("see @s| and more", "src/"))
        assertEquals("@a.txt @src/b.txt |\nnext", choose("@a.txt @b|\nnext", "src/b.txt"))
        assertEquals("the rest of the name is part of it", "@src/alpha.txt |", choose("@src/al|pha.txt", "src/alpha.txt"))
        assertEquals("a word that is not stays", "@src/alpha.txt |word", choose("@|word", "src/alpha.txt"))
        assertEquals("@my docs/a b.txt |", choose("@a|", "my docs/a b.txt"))
    }

    @Test
    fun `a file is shown by its name and its folder`() {
        val file = WorkspaceFile("src/main/a.txt", "file")
        val folder = WorkspaceFile("src/main/", "directory")
        assertEquals(listOf("a.txt", "src/main", false), listOf(file.name, file.parent, file.isDirectory))
        assertEquals(listOf("main", "src", true), listOf(folder.name, folder.parent, folder.isDirectory))
        assertEquals("" to "x", WorkspaceFile("x").let { it.parent to it.name })
    }

    @Test
    fun `a reused message is a new prompt after what has been typed`() {
        val draft = ChatDraft()
        draft.reuse("first\nline")
        assertEquals("first\nline", draft.text.text.toString())
        assertEquals(TextRange(10), draft.text.selection)
        assertTrue(draft.wantsFocus)
        draft.reuse("second")
        assertEquals("first\nline\nsecond", draft.text.text.toString())

        val blank = ChatDraft(" \n").apply { reuse("text") }
        assertEquals("text", blank.text.text.toString())
        val ended = ChatDraft("typed\n").apply { reuse("text") }
        assertEquals("typed\ntext", ended.text.text.toString())
    }

    @Test
    fun `a reused message never carries the id of a prompt that came back`() {
        // The daemon would take it for the same prompt and not run it
        val draft = ChatDraft().apply { putBack(listOf(UnsentDraft("s", "again", emptyList(), "c1"))) }
        assertEquals("c1", draft.clientIdFor("again", emptyList()))
        draft.text.clearText()
        draft.reuse("again")
        assertEquals("again", draft.text.text.toString())
        assertNull(draft.clientIdFor("again", emptyList()))
    }
}
