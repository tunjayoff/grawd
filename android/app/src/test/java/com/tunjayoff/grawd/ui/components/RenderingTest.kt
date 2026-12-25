package com.tunjayoff.grawd.ui.components

import com.tunjayoff.grawd.data.SlashCommandInfo
import com.tunjayoff.grawd.ui.theme.DarkPalette
import com.tunjayoff.grawd.ui.theme.LightPalette
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
        val expected = listOf("/model", "/mode", "/usage", "/diff", "/tasks", "/agents", "/artifact")
        assertEquals(expected, SheetCommand.entries.map { it.command })
        for (sheet in SheetCommand.entries) assertEquals(sheet, sheetCommand(" ${sheet.command.uppercase(java.util.Locale.ROOT)}\n"))
        listOf("/model neon", "/models", "model", "/", "", "/compact", "/plan", "/diff\nplease").forEach { assertNull(it, sheetCommand(it)) }
    }
}
