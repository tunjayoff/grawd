package com.tunjayoff.grawd.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTableParserTest {

    @Test
    fun parsesTableImmediatelyAfterParagraphWithoutBlankLine() {
        val md = """
            Ana bulgu: uygulamadaki açılış sırası:
            | Aşama | Zaman (ms) | Eklenen Süre |
            |---|---|---|
            | Tıklama → iskelet çizimi | `0 → ~43` | ~36 ms |
            | HTTP/USB + JSON | `~7 → 75-103` | **70-95 ms** |
            Hızlı kazanımlar:
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MdBlock.Paragraph)
        val table = blocks[1] as MdBlock.Table
        assertEquals(listOf("Aşama", "Zaman (ms)", "Eklenen Süre"), table.headers)
        assertEquals(listOf(TableAlign.LEFT, TableAlign.LEFT, TableAlign.LEFT), table.alignments)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Tıklama → iskelet çizimi", "`0 → ~43`", "~36 ms"), table.rows[0])
        assertEquals(listOf("HTTP/USB + JSON", "`~7 → 75-103`", "**70-95 ms**"), table.rows[1])
        assertEquals(MdBlock.Paragraph("Hızlı kazanımlar:"), blocks[2])
    }

    @Test
    fun parsesAlignmentsAndEscapedOrCodePipes() {
        val md = """
            | Sol | Orta | Sağ |
            | :--- | :---: | ---: |
            | `a | b` | x \| y | 42 |
            | eksik | | |
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf(TableAlign.LEFT, TableAlign.CENTER, TableAlign.RIGHT), table.alignments)
        assertEquals(listOf("`a | b`", "x | y", "42"), table.rows[0])
        assertEquals(listOf("eksik", "", ""), table.rows[1])
    }

    @Test
    fun ignoresTableInsideCodeBlockAndPreservesDivider() {
        val md = """
            ---
            ```markdown
            | A | B |
            |---|---|
            | 1 | 2 |
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(2, blocks.size)
        assertEquals(MdBlock.Divider, blocks[0])
        assertTrue(blocks[1] is MdBlock.CodeBlock)
    }

    @Test
    fun parsesPipeTableWithoutOuterPipesAndPadsShortRows() {
        val md = """
            Key | Value
            ---|---:
            k1 |
            k2 | v2 | extra
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf("Key", "Value"), table.headers)
        assertEquals(listOf(TableAlign.LEFT, TableAlign.RIGHT), table.alignments)
        assertEquals(listOf(listOf("k1", ""), listOf("k2", "v2")), table.rows)
    }

    @Test
    fun extractsDoubleBacktickInlineCodeSpan() {
        val text = "kod içi `` `a | b` `` borularını"
        val start = text.indexOf('`')
        val result = extractCodeSpan(text, start)
        assertEquals("`a | b`" to (start + "`` `a | b` ``".length), result)
    }
}
