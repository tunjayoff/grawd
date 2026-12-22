package com.tunjayoff.grawd.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette

/** Minified files consist of a single line, which would be as expensive as the whole file. */
internal const val MAX_LINE_CHARS = 1_000

/** Text in pieces that are cheap to lay out, so a list only has to deal with the ones on screen. */
@Immutable
internal class CodeLines(text: String) {
    val lines: List<String> = text.lineSequence()
        .flatMap { line -> if (line.length <= MAX_LINE_CHARS) sequenceOf(line) else line.chunkedSequence(MAX_LINE_CHARS) }
        .toList()

    /** Width of the longest line in characters of a monospaced font. */
    val columns: Int = lines.maxOf { line -> line.length + line.count { it.code >= FIRST_WIDE_CHAR || it == '\t' } }

    private companion object {
        /** From here on (Hangul, CJK, surrogates of emoji) characters may take up two columns. */
        const val FIRST_WIDE_CHAR = 0x1100
    }
}

private val CODE_STYLE = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.5.sp)

/** Lines that scroll sideways together although each of them is an item of its own. */
@Stable
internal class CodePanel(val code: CodeLines, val scroll: ScrollState, val contentWidth: Dp)

@Composable
internal fun rememberCodePanel(code: CodeLines): CodePanel {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(CODE_STYLE)
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    return remember(code, style, density) {
        val sample = measurer.measure("0".repeat(SAMPLE_CHARS), style, softWrap = false).size.width
        CodePanel(code, scroll, with(density) { (sample.toFloat() / SAMPLE_CHARS * (code.columns + 1)).toDp() } + LINE_PADDING * 2)
    }
}

private const val SAMPLE_CHARS = 100
private val LINE_PADDING = 4.dp

/** [lineModifier] can frame the lines; it is told which one it is for. */
internal fun LazyListScope.codeLines(
    panel: CodePanel,
    key: String,
    isDiff: Boolean = false,
    lineModifier: Modifier.(index: Int) -> Modifier = { this },
) {
    items(count = panel.code.lines.size, key = { "$key-$it" }, contentType = { "code-line" }) { index ->
        val palette = LocalGrawdPalette.current
        val line = panel.code.lines[index]
        val isAdded = isDiff && line.startsWith("+") && !line.startsWith("+++")
        val isRemoved = isDiff && line.startsWith("-") && !line.startsWith("---")
        val background = when {
            isAdded -> palette.diffAddBg
            isRemoved -> palette.diffDelBg
            else -> Color.Transparent
        }
        val color = when {
            isAdded -> palette.emerald
            isRemoved -> palette.rose
            !isDiff -> palette.textPrimary
            line.startsWith("@@") -> palette.accent
            else -> palette.textSecondary
        }
        Text(
            text = line,
            style = CODE_STYLE,
            color = color,
            softWrap = false,
            modifier = Modifier
                .fillMaxWidth()
                .lineModifier(index)
                .background(background)
                .horizontalScroll(panel.scroll)
                .width(panel.contentWidth)
                .padding(horizontal = LINE_PADDING),
        )
    }
}

/** Text without sideways scrolling, for output that is read rather than compared. */
internal fun LazyListScope.wrappedLines(
    code: CodeLines,
    key: String,
    lineModifier: Modifier.(index: Int) -> Modifier = { this },
) {
    items(count = code.lines.size, key = { "$key-$it" }, contentType = { "wrapped-line" }) { index ->
        Text(
            text = code.lines[index],
            style = CODE_STYLE,
            color = LocalGrawdPalette.current.textSecondary,
            modifier = Modifier.fillMaxWidth().lineModifier(index),
        )
    }
}

/** Draws one slice of a rounded, bordered panel whose content is spread over the items of a list. */
internal fun Modifier.panelSlice(isFirst: Boolean, isLast: Boolean, background: Color, border: Color): Modifier =
    clipToBounds()
        .drawBehind {
            val radius = 12.dp.toPx()
            val stroke = 1.dp.toPx()
            // The panel continues beyond the edges it shares with other slices
            val top = if (isFirst) 0f else -2 * radius
            val bottom = size.height + if (isLast) 0f else 2 * radius
            drawRoundRect(background, Offset(0f, top), Size(size.width, bottom - top), CornerRadius(radius))
            drawRoundRect(
                color = border,
                topLeft = Offset(stroke / 2, top + stroke / 2),
                size = Size(size.width - stroke, bottom - top - stroke),
                cornerRadius = CornerRadius(radius - stroke / 2),
                style = Stroke(stroke),
            )
        }
        .padding(
            start = 10.dp,
            end = 10.dp,
            top = if (isFirst) 10.dp else 0.dp,
            bottom = if (isLast) 10.dp else 0.dp,
        )
