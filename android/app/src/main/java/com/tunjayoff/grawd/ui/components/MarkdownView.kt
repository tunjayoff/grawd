package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.ui.theme.GrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import com.tunjayoff.grawd.util.WeightedLruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal val FILE_PATH_REGEX = Regex(
    """(?:file://[^\s)\]>]+|(?:(?:~|/|[A-Za-z]:/)?(?:[A-Za-z0-9._-]+/)+|(?:[A-Za-z]:|~)?\\?(?:[A-Za-z0-9._-]+\\)+)[A-Za-z0-9._-]+\.(?:wav|mp3|ogg|flac|m4a|mp4|webm|mov|mkv|png|jpg|jpeg|webp|gif|md|json|txt|py|rs|kt|kts|js|ts|sh|toml|yaml|yml|pdf)(?:#L\d+(?:-L\d+)?)?)"""
)

private val WEB_URL_REGEX = Regex("""https?://[^\s)\]>]+""")

private val SHORT_FILE_NAME_REGEX = Regex(
    """^[A-Za-z0-9._-]+\.(?:wav|mp3|ogg|flac|m4a|mp4|webm|mov|mkv|png|jpg|jpeg|webp|md|json|py|rs|kt)$"""
)

internal enum class TableAlign { LEFT, CENTER, RIGHT }

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val text: String, val marker: String, val depth: Int = 0) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class Table(
        val headers: List<String>,
        val alignments: List<TableAlign>,
        val rows: List<List<String>>,
    ) : MdBlock
    data object Divider : MdBlock
}

private val TABLE_SEP_CELL_REGEX = Regex("^:?-{1,}:?$")

private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")

private val ORDERED_ITEM_REGEX = Regex("""^(\d+\.)\s+(.*)$""")

internal fun splitTableRow(line: String): List<String> {
    val trimmed = line.trim()
    val start = if (trimmed.startsWith('|')) 1 else 0
    val end = if (trimmed.length > start && trimmed.endsWith('|') && !isEscapedPipe(trimmed, trimmed.lastIndex)) {
        trimmed.length - 1
    } else {
        trimmed.length
    }
    val cells = mutableListOf<String>()
    val buf = StringBuilder()
    var inCode = false
    var i = start
    while (i < end) {
        val ch = trimmed[i]
        if (ch == '\\' && i + 1 < end && trimmed[i + 1] == '|') {
            buf.append('|')
            i += 2
            continue
        }
        if (ch == '`') {
            inCode = !inCode
            buf.append(ch)
            i++
            continue
        }
        if (ch == '|' && !inCode) {
            cells.add(buf.toString().trim())
            buf.clear()
            i++
            continue
        }
        buf.append(ch)
        i++
    }
    cells.add(buf.toString().trim())
    return cells
}

private fun isEscapedPipe(s: String, index: Int): Boolean {
    var backslashes = 0
    var i = index - 1
    while (i >= 0 && s[i] == '\\') {
        backslashes++
        i--
    }
    return backslashes % 2 == 1
}

private fun parseTableSeparator(line: String): List<TableAlign>? {
    val trimmed = line.trim()
    if (!trimmed.contains('|') || !trimmed.contains('-')) return null
    val cells = splitTableRow(trimmed)
    if (cells.isEmpty()) return null
    val alignments = ArrayList<TableAlign>(cells.size)
    for (cell in cells) {
        if (!TABLE_SEP_CELL_REGEX.matches(cell)) return null
        val left = cell.startsWith(':')
        val right = cell.endsWith(':')
        alignments.add(
            when {
                left && right -> TableAlign.CENTER
                right -> TableAlign.RIGHT
                else -> TableAlign.LEFT
            }
        )
    }
    return alignments
}

private fun looksLikeTableRow(line: String): Boolean {
    val trimmed = line.trim()
    if (trimmed.isEmpty() || !trimmed.contains('|')) return false
    if (trimmed.startsWith("```") || HEADING_REGEX.matches(trimmed)) return false
    if (trimmed.startsWith("> ")) return false
    if (trimmed == "---" || trimmed == "***" || trimmed == "___") return false
    return true
}

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MdBlock>()
    val paraBuf = StringBuilder()
    var inCode = false
    var codeLang = ""
    val codeBuf = StringBuilder()
    val listIndents = ArrayDeque<Int>() // of the items that enclose the current line

    /** Items are nested by being indented further than the one before, whatever the width of a step. */
    fun addItem(indent: Int, text: String, marker: String) {
        while (listIndents.isNotEmpty() && listIndents.last() >= indent) listIndents.removeLast()
        blocks.add(MdBlock.Bullet(text, marker, depth = listIndents.size))
        listIndents.addLast(indent)
    }

    fun flushPara() {
        val text = paraBuf.toString().trim()
        if (text.isNotEmpty()) blocks.add(MdBlock.Paragraph(text))
        paraBuf.clear()
    }

    var idx = 0
    while (idx < lines.size) {
        val line = lines[idx]
        val trimmed = line.trimStart()
        val indent = line.length - trimmed.length
        val heading = if (trimmed.startsWith('#')) HEADING_REGEX.find(trimmed) else null
        val orderedItem = if (trimmed.firstOrNull()?.isDigit() == true) ORDERED_ITEM_REGEX.find(trimmed) else null
        if (trimmed.startsWith("```")) {
            if (!inCode) {
                flushPara()
                inCode = true
                codeLang = trimmed.removePrefix("```").trim()
                codeBuf.clear()
            } else {
                inCode = false
                blocks.add(MdBlock.CodeBlock(codeLang, codeBuf.toString().trimEnd('\n')))
                codeLang = ""
                codeBuf.clear()
            }
            idx++
            continue
        }
        if (inCode) {
            codeBuf.append(line).append('\n')
            idx++
            continue
        }
        if (idx + 1 < lines.size && looksLikeTableRow(line)) {
            val alignments = parseTableSeparator(lines[idx + 1])
            if (alignments != null) {
                val headers = splitTableRow(line)
                if (headers.size == alignments.size && headers.isNotEmpty()) {
                    flushPara()
                    val colCount = headers.size
                    val rows = mutableListOf<List<String>>()
                    idx += 2
                    while (idx < lines.size && looksLikeTableRow(lines[idx])) {
                        val rawCells = splitTableRow(lines[idx])
                        val normalized = List(colCount) { c -> rawCells.getOrElse(c) { "" } }
                        rows.add(normalized)
                        idx++
                    }
                    blocks.add(MdBlock.Table(headers = headers, alignments = alignments, rows = rows))
                    continue
                }
            }
        }
        val isItem = trimmed.startsWith("- ") || trimmed.startsWith("* ") || orderedItem != null
        if (indent == 0 && trimmed.isNotEmpty() && !isItem) listIndents.clear()
        when {
            trimmed.isEmpty() -> flushPara()
            trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                flushPara()
                blocks.add(MdBlock.Divider)
            }
            heading != null -> {
                flushPara()
                blocks.add(MdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim()))
            }
            trimmed.startsWith("> ") -> {
                flushPara()
                blocks.add(MdBlock.Quote(trimmed.removePrefix("> ").trim()))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                flushPara()
                addItem(indent, trimmed.drop(2).trim(), "•")
            }
            orderedItem != null -> {
                flushPara()
                addItem(indent, orderedItem.groupValues[2], orderedItem.groupValues[1])
            }
            else -> {
                if (paraBuf.isNotEmpty()) paraBuf.append('\n')
                paraBuf.append(line)
            }
        }
        idx++
    }
    if (inCode && codeBuf.isNotEmpty()) {
        blocks.add(MdBlock.CodeBlock(codeLang, codeBuf.toString().trimEnd('\n')))
    } else {
        flushPara()
    }
    return blocks
}

private fun looksLikeFilePath(s: String): Boolean {
    val trimmed = s.trim()
    return FILE_PATH_REGEX.matches(trimmed) ||
        SHORT_FILE_NAME_REGEX.matches(trimmed)
}

private fun AnnotatedString.Builder.appendPlainWithAutoLinks(
    text: String,
    palette: GrawdPalette,
) {
    // O(1) fast path: skip regex scans completely when the segment cannot contain a URL or file path
    if (!text.contains('/') && !text.contains('\\') && !text.contains("http") && !text.contains("file:")) {
        append(text)
        return
    }
    val linkStyle = TextLinkStyles(
        style = SpanStyle(
            color = palette.accent,
            textDecoration = TextDecoration.Underline,
        )
    )
    var idx = 0
    var mFile = FILE_PATH_REGEX.find(text)
    var mWeb = WEB_URL_REGEX.find(text)
    while (idx < text.length) {
        // Each scan can reach the end of the text, so a match that still lies ahead is not searched for again
        if (mFile != null && mFile.range.first < idx) mFile = FILE_PATH_REGEX.find(text, idx)
        if (mWeb != null && mWeb.range.first < idx) mWeb = WEB_URL_REGEX.find(text, idx)
        val next = listOfNotNull(mFile, mWeb).minByOrNull { it.range.first }
        if (next == null) {
            append(text.substring(idx))
            break
        }
        if (next.range.first > idx) {
            append(text.substring(idx, next.range.first))
        }
        val target = next.value.trimEnd('.', ',', ';', ':')
        withLink(LinkAnnotation.Url(target, linkStyle)) {
            append(target)
        }
        val trailing = next.value.length - target.length
        if (trailing > 0) append(next.value.takeLast(trailing))
        idx = next.range.last + 1
    }
}

internal fun extractCodeSpan(text: String, start: Int): Pair<String, Int>? {
    if (start >= text.length || text[start] != '`') return null
    var tickCount = 0
    while (start + tickCount < text.length && text[start + tickCount] == '`') {
        tickCount++
    }
    var j = start + tickCount
    while (j < text.length) {
        if (text[j] == '`') {
            var run = 0
            while (j + run < text.length && text[j + run] == '`') {
                run++
            }
            if (run == tickCount) {
                val raw = text.substring(start + tickCount, j)
                val normalized = if (
                    raw.length >= 2 &&
                    raw.startsWith(' ') &&
                    raw.endsWith(' ') &&
                    raw.any { it != ' ' }
                ) {
                    raw.substring(1, raw.length - 1)
                } else {
                    raw
                }
                return normalized to (j + run)
            }
            j += run
        } else {
            j++
        }
    }
    return null
}

private fun AnnotatedString.Builder.appendFormattedInline(
    text: String,
    palette: GrawdPalette,
    bold: Boolean = false,
    codeFontSize: TextUnit = 13.5.sp,
) {
    val linkStyle = TextLinkStyles(
        style = SpanStyle(
            color = palette.accent,
            fontWeight = FontWeight.Medium,
            textDecoration = TextDecoration.Underline,
        )
    )
    val plainBuf = StringBuilder()

    fun flushPlain() {
        if (plainBuf.isNotEmpty()) {
            appendPlainWithAutoLinks(plainBuf.toString(), palette)
            plainBuf.clear()
        }
    }

    var i = 0
    while (i < text.length) {
        when {
            !bold && text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    flushPlain()
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = palette.textPrimary)) {
                        appendFormattedInline(text.substring(i + 2, end), palette, bold = true, codeFontSize = codeFontSize)
                    }
                    i = end + 2
                } else {
                    plainBuf.append("**")
                    i += 2
                }
            }
            text[i] == '`' -> {
                val span = extractCodeSpan(text, i)
                if (span != null && span.first.isNotEmpty()) {
                    flushPlain()
                    val codeText = span.first
                    val codeSpan = SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = codeFontSize,
                        background = palette.inlineCodeBg,
                        color = palette.inlineCodeFg,
                    )
                    if (looksLikeFilePath(codeText)) {
                        withLink(
                            LinkAnnotation.Url(
                                url = codeText,
                                styles = TextLinkStyles(style = codeSpan.copy(textDecoration = TextDecoration.Underline)),
                            )
                        ) {
                            append(codeText)
                        }
                    } else {
                        withStyle(codeSpan) { append(codeText) }
                    }
                    i = span.second
                } else {
                    var ticks = 0
                    while (i + ticks < text.length && text[i + ticks] == '`') {
                        plainBuf.append('`')
                        ticks++
                    }
                    i += ticks
                }
            }
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        flushPlain()
                        val label = text.substring(i + 1, closeBracket)
                        val target = text.substring(closeBracket + 2, closeParen).trim()
                        withLink(LinkAnnotation.Url(target, linkStyle)) {
                            append(label)
                        }
                        i = closeParen + 1
                    } else {
                        plainBuf.append('[')
                        i++
                    }
                } else {
                    plainBuf.append('[')
                    i++
                }
            }
            text[i] == '*' && (i + 1 < text.length && text[i + 1] != ' ') -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    flushPlain()
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        appendFormattedInline(text.substring(i + 1, end), palette, bold = bold, codeFontSize = codeFontSize)
                    }
                    i = end + 1
                } else {
                    plainBuf.append('*')
                    i++
                }
            }
            else -> {
                plainBuf.append(text[i])
                i++
            }
        }
    }
    flushPlain()
}

private fun parseInlineSpans(
    text: String,
    palette: GrawdPalette,
    codeFontSize: TextUnit = 13.5.sp,
): AnnotatedString = buildAnnotatedString {
    appendFormattedInline(text, palette, codeFontSize = codeFontSize)
}

@Immutable
internal sealed interface RenderedMdBlock {
    data class Heading(val level: Int, val text: AnnotatedString) : RenderedMdBlock
    data class Paragraph(val text: AnnotatedString) : RenderedMdBlock
    data class Bullet(val text: AnnotatedString, val marker: String, val depth: Int) : RenderedMdBlock
    data class Quote(val text: AnnotatedString) : RenderedMdBlock
    data class CodeBlock(val language: String, val code: String) : RenderedMdBlock
    data class Table(
        val headers: List<AnnotatedString>,
        val alignments: List<TableAlign>,
        val rows: List<List<AnnotatedString>>,
    ) : RenderedMdBlock
    data object Divider : RenderedMdBlock
}

private fun MdBlock.render(palette: GrawdPalette): RenderedMdBlock = when (this) {
    is MdBlock.Heading -> RenderedMdBlock.Heading(level, parseInlineSpans(text, palette))
    is MdBlock.Paragraph -> RenderedMdBlock.Paragraph(parseInlineSpans(text, palette))
    is MdBlock.Bullet -> RenderedMdBlock.Bullet(parseInlineSpans(text, palette), marker, depth)
    is MdBlock.Quote -> RenderedMdBlock.Quote(parseInlineSpans(text, palette))
    is MdBlock.CodeBlock -> RenderedMdBlock.CodeBlock(language, code)
    is MdBlock.Table -> RenderedMdBlock.Table(
        headers = headers.map { parseInlineSpans(it, palette, codeFontSize = 12.sp) },
        alignments = alignments,
        rows = rows.map { row -> row.map { cell -> parseInlineSpans(cell, palette, codeFontSize = 12.sp) } },
    )
    MdBlock.Divider -> RenderedMdBlock.Divider
}

/** Rendered messages outlive their list items, so scrolling back or reopening a chat does not parse them again. */
internal object MarkdownCache {
    private data class Key(val text: String, val palette: GrawdPalette)

    private const val MAX_CHARS = 1_000_000L

    private val rendered = WeightedLruCache<Key, List<RenderedMdBlock>>(MAX_CHARS) { key, _ -> key.text.length + 64L }

    fun get(text: String, palette: GrawdPalette): List<RenderedMdBlock>? = rendered[Key(text, palette)]

    fun getOrRender(text: String, palette: GrawdPalette): List<RenderedMdBlock> =
        get(text, palette)
            ?: parseMarkdownBlocks(text).map { it.render(palette) }.also { rendered[Key(text, palette)] = it }

    /** Keeps the latest state of a reply that is being written, so that it need not be rendered again once finished. */
    fun replace(oldText: String, text: String, palette: GrawdPalette, blocks: List<RenderedMdBlock>) {
        rendered.remove(Key(oldText, palette))
        rendered[Key(text, palette)] = blocks
    }

    /** Prepares messages that are about to be shown, away from the main thread. */
    suspend fun warmUp(texts: List<String>, palette: GrawdPalette) = withContext(Dispatchers.Default) {
        for (text in texts) {
            ensureActive()
            getOrRender(text, palette)
        }
    }
}

/** Renders a text that keeps growing. Only its last blocks change, so all the others are kept as they are. */
internal class GrowingMarkdown(private val palette: GrawdPalette) {
    private var blocks: List<MdBlock> = emptyList()
    private var rendered: List<RenderedMdBlock> = emptyList()

    fun render(text: String): List<RenderedMdBlock> {
        val next = parseMarkdownBlocks(text)
        rendered = next.mapIndexed { i, block ->
            if (blocks.getOrNull(i) == block) rendered[i] else block.render(palette)
        }
        blocks = next
        return rendered
    }
}

/** Up to this length rendering takes less than a frame, and doing it at once avoids showing the raw text first. */
private const val MAX_IMMEDIATE_CHARS = 2_000

private fun plainText(text: String): List<RenderedMdBlock> = listOf(RenderedMdBlock.Paragraph(AnnotatedString(text)))

/** Not a state: it is only read while composing the message whose text has just changed. */
private class LastRendered {
    var text = ""
    var blocks: List<RenderedMdBlock>? = null
}

@Composable
private fun rememberMarkdown(text: String): List<RenderedMdBlock> {
    val palette = LocalGrawdPalette.current
    val last = remember(palette) { LastRendered() }
    var blocks by remember(text, palette) {
        val isShort = text.length <= MAX_IMMEDIATE_CHARS
        mutableStateOf(if (isShort) MarkdownCache.getOrRender(text, palette) else MarkdownCache.get(text, palette))
    }
    if (blocks == null) {
        LaunchedEffect(text, palette) {
            blocks = withContext(Dispatchers.Default) { MarkdownCache.getOrRender(text, palette) }
        }
    }
    val current = blocks
    SideEffect {
        if (current != null) {
            last.text = text
            last.blocks = current
        }
    }
    // A message that has grown keeps its formatting until the new one is ready
    return current ?: last.blocks?.takeIf { text.startsWith(last.text) } ?: remember(text) { plainText(text) }
}

@Composable
fun MarkdownView(
    text: String,
    modifier: Modifier = Modifier,
    onLinkClick: (String) -> Unit = {},
) {
    MarkdownBlocks(rememberMarkdown(text), modifier, onLinkClick)
}

/** Shows a reply while it is being written. Reads [text] itself, so that nothing around it recomposes. */
@Composable
internal fun StreamingMarkdownView(
    text: StateFlow<String>,
    modifier: Modifier = Modifier,
    onLinkClick: (String) -> Unit = {},
) {
    val palette = LocalGrawdPalette.current
    val markdown = remember(palette) { GrowingMarkdown(palette) }
    var blocks by remember(text, palette) {
        val soFar = text.value
        mutableStateOf(if (soFar.length <= MAX_IMMEDIATE_CHARS) markdown.render(soFar) else plainText(soFar))
    }
    LaunchedEffect(text, markdown) {
        var previous = ""
        text.collect { latest ->
            blocks = withContext(Dispatchers.Default) { markdown.render(latest) }
            if (latest.isNotEmpty()) MarkdownCache.replace(previous, latest, palette, blocks)
            previous = latest
        }
    }
    MarkdownBlocks(blocks, modifier, onLinkClick)
}

@Composable
private fun MarkdownBlocks(blocks: List<RenderedMdBlock>, modifier: Modifier, onLinkClick: (String) -> Unit) {
    MarkdownLinks(onLinkClick) {
        SelectionContainer(modifier = modifier) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                blocks.forEach { MarkdownBlock(it) }
            }
        }
    }
}

/** The rendered texts are shared and hold no callbacks; whoever shows them decides here what their links do. */
@Composable
internal fun MarkdownLinks(onLinkClick: (String) -> Unit, content: @Composable () -> Unit) {
    val currentOnLinkClick by rememberUpdatedState(onLinkClick)
    val handler = remember {
        object : UriHandler {
            override fun openUri(uri: String) = currentOnLinkClick(uri)
        }
    }
    CompositionLocalProvider(LocalUriHandler provides handler, content = content)
}

private val LIST_INDENT = 16.dp

/** Deeper lists are not indented any further: a phone has no room for it. */
private const val MAX_LIST_DEPTH = 4

@Composable
internal fun MarkdownBlock(block: RenderedMdBlock) {
    val palette = LocalGrawdPalette.current
    when (block) {
        is RenderedMdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 19.sp
                2 -> 17.sp
                else -> 15.5.sp
            }
            Text(
                text = block.text,
                fontSize = size,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                lineHeight = (size.value + 6).sp,
            )
        }

        is RenderedMdBlock.Paragraph -> {
            Text(
                text = block.text,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.textPrimary,
            )
        }

        is RenderedMdBlock.Bullet -> {
            Row(modifier = Modifier.fillMaxWidth().padding(start = LIST_INDENT * min(block.depth, MAX_LIST_DEPTH))) {
                Text(
                    text = block.marker,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.accent,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.widthIn(min = 20.dp).padding(end = 4.dp),
                )
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        is RenderedMdBlock.Quote -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.surfaceSubtle)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                )
            }
        }

        is RenderedMdBlock.Divider -> {
            HorizontalDivider(color = palette.border, thickness = 1.dp)
        }

        is RenderedMdBlock.CodeBlock -> {
            CodeBlockCard(language = block.language, code = block.code)
        }

        is RenderedMdBlock.Table -> {
            MarkdownTableCard(table = block)
        }
    }
}

/** Every cell is measured with its table, so an unlimited one would block the screen when it scrolls into view. */
internal const val INITIAL_TABLE_ROWS = 30

@Composable
private fun MarkdownTableCard(table: RenderedMdBlock.Table) {
    var showsAll by rememberSaveable { mutableStateOf(false) }
    val isShortened = !showsAll && table.rows.size > INITIAL_TABLE_ROWS
    val shown = remember(table, isShortened) {
        if (isShortened) table.copy(rows = table.rows.take(INITIAL_TABLE_ROWS)) else table
    }
    Column {
        TableGrid(shown)
        if (isShortened) {
            TextButton(onClick = { showsAll = true }) {
                Text(LocalStrings.current.showAllRows(table.rows.size), color = LocalGrawdPalette.current.accent)
            }
        }
    }
}

private class TableGridMetrics {
    var headerHeight: Int = 0
    var rowBottoms: IntArray = IntArray(0)
    var colRights: IntArray = IntArray(0)
}

@Composable
private fun TableGrid(
    table: RenderedMdBlock.Table,
    modifier: Modifier = Modifier,
) {
    val palette = LocalGrawdPalette.current
    val colCount = table.headers.size
    if (colCount == 0) return
    val rowCount = 1 + table.rows.size
    val shape = RoundedCornerShape(10.dp)
    val metrics = remember { TableGridMetrics() }
    val scrollState = rememberScrollState()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.codeBg)
            .border(1.dp, palette.border, shape),
    ) {
        val minTableWidthPx = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        val headerBg = palette.surface
        val headerDividerColor = palette.border
        val rowDividerColor = palette.border.copy(alpha = 0.65f)
        val colDividerColor = palette.border.copy(alpha = 0.45f)

        Layout(
            modifier = Modifier
                .horizontalScroll(scrollState)
                .drawBehind {
                    val strokePx = 1.dp.toPx()
                    if (metrics.headerHeight > 0) {
                        drawRect(
                            color = headerBg,
                            topLeft = Offset.Zero,
                            size = Size(size.width, metrics.headerHeight.toFloat()),
                        )
                    }
                    val bottoms = metrics.rowBottoms
                    for (r in 0 until bottoms.size - 1) {
                        val y = bottoms[r].toFloat() - strokePx / 2f
                        drawLine(
                            color = if (r == 0) headerDividerColor else rowDividerColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = strokePx,
                        )
                    }
                    val rights = metrics.colRights
                    for (c in 0 until rights.size - 1) {
                        val x = rights[c].toFloat() - strokePx / 2f
                        drawLine(
                            color = colDividerColor,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = strokePx,
                        )
                    }
                },
            content = {
                for (c in 0 until colCount) {
                    val align = table.alignments.getOrElse(c) { TableAlign.LEFT }
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        contentAlignment = when (align) {
                            TableAlign.LEFT -> Alignment.CenterStart
                            TableAlign.CENTER -> Alignment.Center
                            TableAlign.RIGHT -> Alignment.CenterEnd
                        },
                    ) {
                        Text(
                            text = table.headers[c],
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            textAlign = when (align) {
                                TableAlign.LEFT -> TextAlign.Start
                                TableAlign.CENTER -> TextAlign.Center
                                TableAlign.RIGHT -> TextAlign.End
                            },
                        )
                    }
                }
                for (row in table.rows) {
                    for (c in 0 until colCount) {
                        val align = table.alignments.getOrElse(c) { TableAlign.LEFT }
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            contentAlignment = when (align) {
                                TableAlign.LEFT -> Alignment.TopStart
                                TableAlign.CENTER -> Alignment.TopCenter
                                TableAlign.RIGHT -> Alignment.TopEnd
                            },
                        ) {
                            Text(
                                text = row.getOrElse(c) { AnnotatedString("") },
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = palette.textPrimary,
                                textAlign = when (align) {
                                    TableAlign.LEFT -> TextAlign.Start
                                    TableAlign.CENTER -> TextAlign.Center
                                    TableAlign.RIGHT -> TextAlign.End
                                },
                            )
                        }
                    }
                }
            },
        ) { measurables, _ ->
            val minColPx = 56.dp.roundToPx()
            val maxColPx = 220.dp.roundToPx()
            val colWidths = IntArray(colCount)
            for (c in 0 until colCount) {
                var maxW = minColPx
                for (r in 0 until rowCount) {
                    val m = measurables[r * colCount + c]
                    val intrinsic = m.maxIntrinsicWidth(Constraints.Infinity)
                    if (intrinsic > maxW) maxW = intrinsic
                }
                colWidths[c] = min(maxW, maxColPx)
            }

            var totalWidth = colWidths.sum()
            if (minTableWidthPx > 0 && totalWidth < minTableWidthPx) {
                val extra = minTableWidthPx - totalWidth
                val weightSum = max(1, totalWidth)
                var distributed = 0
                for (c in 0 until colCount) {
                    val share = if (c == colCount - 1) {
                        extra - distributed
                    } else {
                        ((extra.toLong() * colWidths[c]) / weightSum).toInt()
                    }
                    colWidths[c] += share
                    distributed += share
                }
                totalWidth = colWidths.sum()
            }

            val placeables = Array(rowCount) { r ->
                Array(colCount) { c ->
                    measurables[r * colCount + c].measure(
                        Constraints(
                            minWidth = colWidths[c],
                            maxWidth = colWidths[c],
                            minHeight = 0,
                            maxHeight = Constraints.Infinity,
                        )
                    )
                }
            }

            val rowHeights = IntArray(rowCount) { r ->
                var maxH = 0
                for (c in 0 until colCount) {
                    val h = placeables[r][c].height
                    if (h > maxH) maxH = h
                }
                maxH
            }

            val totalHeight = rowHeights.sum()

            val rowBottoms = IntArray(rowCount)
            var yAcc = 0
            for (r in 0 until rowCount) {
                yAcc += rowHeights[r]
                rowBottoms[r] = yAcc
            }
            val colRights = IntArray(colCount)
            var xAcc = 0
            for (c in 0 until colCount) {
                xAcc += colWidths[c]
                colRights[c] = xAcc
            }
            metrics.headerHeight = if (rowCount > 0) rowHeights[0] else 0
            metrics.rowBottoms = rowBottoms
            metrics.colRights = colRights

            layout(totalWidth, totalHeight) {
                var y = 0
                for (r in 0 until rowCount) {
                    val rh = rowHeights[r]
                    var x = 0
                    for (c in 0 until colCount) {
                        val p = placeables[r][c]
                        val yOffset = if (r == 0) ((rh - p.height) / 2f).roundToInt() else 0
                        p.placeRelative(x, y + yOffset)
                        x += colWidths[c]
                    }
                    y += rh
                }
            }
        }
    }
}

@Composable
fun CodeBlockCard(
    language: String,
    code: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalGrawdPalette.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.codeBg)
            .border(1.dp, palette.border, RoundedCornerShape(10.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surface)
                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = language.ifBlank { "code" },
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = palette.textSecondary,
            )
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(code))
                    copied = true
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = LocalStrings.current.copy,
                    tint = if (copied) palette.emerald else palette.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        HorizontalDivider(color = palette.border, thickness = 1.dp)
        Text(
            text = code,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            color = palette.textPrimary,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        )
    }
}
