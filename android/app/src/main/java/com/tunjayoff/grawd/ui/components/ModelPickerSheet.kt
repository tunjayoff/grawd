package com.tunjayoff.grawd.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.ModelInfo
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val EFFORT_ORDER = listOf("Low", "Medium", "High", "XHigh")
private val EFFORT_SUFFIX_REGEX = Regex("^(.+?)\\s*\\((Low|Medium|High|XHigh)\\)$", RegexOption.IGNORE_CASE)

private data class ModelVariant(
    val effort: String,
    val modelId: String,
)

private data class ModelFamily(
    val familyName: String,
    val variants: List<ModelVariant>,
)

private fun groupModelsByFamily(models: List<ModelInfo>): List<ModelFamily> {
    val grouped = LinkedHashMap<String, MutableList<ModelVariant>>()
    for (m in models) {
        val match = EFFORT_SUFFIX_REGEX.find(m.name.trim())
        val base = if (match != null) match.groupValues[1].trim() else m.name.trim()
        val effort = if (match != null) {
            EFFORT_ORDER.firstOrNull { it.equals(match.groupValues[2].trim(), ignoreCase = true) }
                ?: match.groupValues[2].trim()
        } else {
            ""
        }
        val list = grouped.getOrPut(base) { mutableListOf() }
        if (list.none { it.modelId == m.modelId }) {
            list.add(ModelVariant(effort = effort, modelId = m.modelId))
        }
    }
    return grouped.map { (family, variants) ->
        val sorted = variants.sortedBy { v ->
            val idx = EFFORT_ORDER.indexOfFirst { it.equals(v.effort, ignoreCase = true) }
            if (idx >= 0) idx else 99
        }
        ModelFamily(familyName = family, variants = sorted)
    }
}

/** Family name and effort of a model, such as "Gemini Neon" and "High". */
internal fun modelLabel(models: List<ModelInfo>, modelId: String): Pair<String, String> {
    val name = models.firstOrNull { it.modelId == modelId }?.name?.trim() ?: return modelId to ""
    val match = EFFORT_SUFFIX_REGEX.find(name) ?: return name to ""
    return match.groupValues[1].trim() to match.groupValues[2].trim()
}

/**
 * Tells the choice once the user has settled on it, at the latest when the sheet closes. Moving along the efforts passes
 * others, and each change of a running session is a command of its own on the PC.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelEffortPickerSheet(
    models: List<ModelInfo>,
    selectedModelId: String,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosen by remember(selectedModelId) { mutableStateOf(selectedModelId) }
    var told by remember(selectedModelId) { mutableStateOf(selectedModelId) }
    fun tell() {
        if (chosen == told) return
        told = chosen
        onSelectModel(chosen)
    }
    fun close() {
        tell()
        onDismiss()
    }
    LaunchedEffect(chosen) {
        delay(SETTLED_AFTER_MS)
        tell()
    }

    ModalBottomSheet(
        onDismissRequest = ::close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalGrawdPalette.current.canvas,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader(LocalStrings.current.model)
            ModelEffortList(models, chosen, onSelectModel = { chosen = it }, onDone = ::close)
        }
    }
}

private const val SETTLED_AFTER_MS = 900L

/** The models by family. A tap on the chosen one opens its efforts; [onDone] follows a choice that has none. */
@Composable
internal fun ModelEffortList(
    models: List<ModelInfo>,
    selectedModelId: String,
    onSelectModel: (String) -> Unit,
    onDone: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val families = remember(models) { groupModelsByFamily(models) }
    var activeModelId by remember(selectedModelId) { mutableStateOf(selectedModelId) }
    // Starts collapsed — effort track reveals only when the user taps a model
    var expandedFamily by remember { mutableStateOf<String?>(null) }

    val activeEffort = remember(activeModelId, families) {
        families.firstNotNullOfOrNull { f -> f.variants.firstOrNull { it.modelId == activeModelId }?.effort }.orEmpty()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 480.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(palette.surface),
    ) {
        itemsIndexed(families, key = { _, family -> family.familyName }) { index, family ->
            if (index > 0) SheetRowDivider()
            val isSelected = family.variants.any { it.modelId == activeModelId }
            val selectedVariant = family.variants.firstOrNull { it.modelId == activeModelId }
            val isExpanded = expandedFamily == family.familyName && family.variants.size > 1

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isSelected) palette.pill else Color.Transparent)
                    .animateContentSize(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = isSelected, role = Role.RadioButton) {
                            if (family.variants.size <= 1) {
                                val single = family.variants.first()
                                activeModelId = single.modelId
                                onSelectModel(single.modelId)
                                onDone()
                            } else {
                                if (!isSelected) {
                                    val chosen = family.variants.firstOrNull { it.effort.equals(activeEffort, ignoreCase = true) }
                                        ?: family.variants.firstOrNull { it.effort.equals("High", ignoreCase = true) }
                                        ?: family.variants.firstOrNull { it.effort.equals("Medium", ignoreCase = true) }
                                        ?: family.variants.first()
                                    activeModelId = chosen.modelId
                                    onSelectModel(chosen.modelId)
                                    expandedFamily = family.familyName
                                } else {
                                    expandedFamily = if (isExpanded) null else family.familyName
                                }
                            }
                        }
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = family.familyName,
                        fontSize = 15.5.sp,
                        fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    if (isSelected) {
                        if (!isExpanded && selectedVariant != null && selectedVariant.effort.isNotBlank()) {
                            Text(
                                text = s.effortLabel(selectedVariant.effort),
                                fontSize = 14.sp,
                                color = palette.textSecondary,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = palette.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Quiet slim effort scrubber — revealed only on tap, zero redundant labels
                AnimatedVisibility(visible = isExpanded) {
                    val variants = family.variants
                    val currentIdx = variants.indexOfFirst { it.modelId == activeModelId }.coerceAtLeast(0)
                    SlimEffortScrubber(
                        labels = variants.map { s.effortLabel(it.effort) },
                        selectedIndex = currentIdx,
                        onSelectIndex = { idx ->
                            val nextId = variants[idx].modelId
                            if (nextId != activeModelId) {
                                activeModelId = nextId
                                onSelectModel(nextId)
                            }
                        },
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SlimEffortScrubber(
    labels: List<String>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalGrawdPalette.current
    val count = labels.size.coerceAtLeast(2)
    var trackWidthPx by remember { mutableStateOf(1f) }

    fun indexForX(x: Float): Int {
        val ratio = (x / trackWidthPx).coerceIn(0f, 1f)
        return (ratio * (count - 1)).roundToInt().coerceIn(0, count - 1)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(count) {
                    detectTapGestures { offset -> onSelectIndex(indexForX(offset.x)) }
                }
                .pointerInput(count) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        onSelectIndex(indexForX(change.position.x))
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(28.dp)) {
                val pad = 8.dp.toPx()
                val startX = pad
                val endX = size.width - pad
                val usable = (endX - startX).coerceAtLeast(1f)
                val cy = size.height / 2f
                val activeX = startX + usable * (selectedIndex.toFloat() / (count - 1).toFloat())

                // Subtle hairline track
                drawLine(
                    color = palette.border,
                    start = Offset(startX, cy),
                    end = Offset(endX, cy),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                // Active segment
                drawLine(
                    color = palette.textPrimary,
                    start = Offset(startX, cy),
                    end = Offset(activeX, cy),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                // Quiet step dots
                for (i in 0 until count) {
                    val x = startX + usable * (i.toFloat() / (count - 1).toFloat())
                    drawCircle(
                        color = if (i <= selectedIndex) palette.textPrimary else palette.textMuted,
                        radius = 3.dp.toPx(),
                        center = Offset(x, cy),
                    )
                }
                // Crisp thumb
                drawCircle(
                    color = palette.textPrimary,
                    radius = 7.dp.toPx(),
                    center = Offset(activeX, cy),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            labels.forEachIndexed { idx, label ->
                val active = idx == selectedIndex
                Text(
                    text = label,
                    fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    color = if (active) palette.textPrimary else palette.textMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectIndex(idx) }
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                )
            }
        }
    }
}
