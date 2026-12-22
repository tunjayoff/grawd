package com.tunjayoff.grawd.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.PendingQuestion
import com.tunjayoff.grawd.data.QuestionAnswerInput
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings

private const val RECOMMENDED_PREFIX = "(Recommended)"

private data class OptionLabel(val text: String, val isRecommended: Boolean)

private fun optionLabel(raw: String): OptionLabel {
    val isRecommended = raw.startsWith(RECOMMENDED_PREFIX, ignoreCase = true)
    return OptionLabel(if (isRecommended) raw.drop(RECOMMENDED_PREFIX.length).trim() else raw, isRecommended)
}

@Composable
fun QuestionDockPanel(
    pending: PendingQuestion,
    onSubmit: (List<QuestionAnswerInput>) -> Unit,
    onSkipAll: () -> Unit,
    modifier: Modifier = Modifier,
    isAnswering: Boolean = false,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val questions = pending.questions
    if (questions.isEmpty()) return

    var collapsed by remember(pending.requestId) { mutableStateOf(false) }
    var currentIndex by remember(pending.requestId) { mutableIntStateOf(0) }
    val selectedIndicesMap = remember(pending.requestId) { mutableStateMapOf<Int, Set<Int>>() }
    val otherEnabledMap = remember(pending.requestId) { mutableStateMapOf<Int, Boolean>() }
    val otherTextMap = remember(pending.requestId) { mutableStateMapOf<Int, String>() }

    val safeIndex = currentIndex.coerceIn(0, questions.lastIndex)
    val q = questions[safeIndex]
    val options = remember(q) { q.options.map(::optionLabel) }
    val selectedSet = selectedIndicesMap[safeIndex].orEmpty()
    val otherActive = otherEnabledMap[safeIndex] == true
    val otherText = otherTextMap[safeIndex].orEmpty()

    fun isQuestionAnswered(idx: Int): Boolean {
        val sel = selectedIndicesMap[idx].orEmpty()
        val txt = otherTextMap[idx].orEmpty().trim()
        return sel.isNotEmpty() || (otherEnabledMap[idx] == true && txt.isNotEmpty())
    }

    fun buildAllAnswers(): List<QuestionAnswerInput> = questions.mapIndexed { idx, item ->
        val sel = selectedIndicesMap[idx].orEmpty().sorted()
        val values = sel.mapNotNull { i -> item.options.getOrNull(i) }
        val custom = if (otherEnabledMap[idx] == true) otherTextMap[idx].orEmpty().trim() else ""
        QuestionAnswerInput(
            key = item.key.ifBlank { "q$idx" },
            selectedIndices = sel,
            selectedValues = values,
            customText = custom,
        )
    }

    val scrollState = rememberScrollState()
    LaunchedEffect(otherActive, safeIndex, otherText, scrollState.maxValue) {
        if (otherActive && scrollState.maxValue > 0) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    val topShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

    if (collapsed) {
        // Serene collapsed bar: lets user read chat above without cancelling/skipping the terminal question
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(topShape)
                .background(palette.surface)
                .border(1.dp, palette.border.copy(alpha = 0.7f), topShape)
                .clickable { collapsed = false }
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(palette.accent),
            )
            Text(
                text = if (questions.size > 1) s.questionsWaiting(questions.size) else s.waitingForYourAnswer,
                fontSize = 14.5.sp,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.textPrimary)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            ) {
                Text(
                    text = s.answerBtn,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.canvas,
                )
            }
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(topShape)
            .background(palette.surface)
            .border(1.dp, palette.border.copy(alpha = 0.65f), topShape)
            .imePadding()
            .navigationBarsPadding()
            .animateContentSize()
            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Minimal grab handle
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .height(3.5.dp)
                    .clip(CircleShape)
                    .background(palette.border),
            )
        }

        // Quiet header: progress label + collapse chevron (never destructive)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (questions.size > 1) {
                    s.questionOf(safeIndex + 1, questions.size)
                } else {
                    s.question
                },
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textMuted,
            )
            IconButton(
                onClick = { collapsed = true },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = s.collapseQuestionPanel,
                    tint = palette.textMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Question text + quiet multi-select hint
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = q.question,
                fontSize = 16.5.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
            )
            if (q.isMultiSelect) {
                Text(
                    text = s.selectAllThatApply,
                    fontSize = 12.5.sp,
                    color = palette.textMuted,
                )
            }
        }

        // Unified borderless grouped list (weighted so header & Next/Submit footer NEVER squish when keyboard opens)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 280.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surfaceSubtle)
                .verticalScroll(scrollState),
        ) {
            options.forEachIndexed { idx, (label, isRecommended) ->
                val isSelected = idx in selectedSet

                if (idx > 0) {
                    HorizontalDivider(
                        color = palette.border.copy(alpha = 0.45f),
                        thickness = 0.6.dp,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isSelected) palette.pill else Color.Transparent)
                        .clickable {
                            if (q.isMultiSelect) {
                                val next = selectedSet.toMutableSet()
                                if (idx in next) next.remove(idx) else next.add(idx)
                                selectedIndicesMap[safeIndex] = next
                            } else {
                                selectedIndicesMap[safeIndex] = setOf(idx)
                                otherEnabledMap[safeIndex] = false
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 14.5.sp,
                            lineHeight = 20.sp,
                            color = palette.textPrimary,
                            fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                        )
                        if (isRecommended) {
                            Text(
                                text = s.recommended,
                                fontSize = 11.5.sp,
                                color = palette.textMuted,
                            )
                        }
                    }

                    if (q.isMultiSelect) {
                        Icon(
                            imageVector = if (isSelected) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                            contentDescription = null,
                            tint = if (isSelected) palette.textPrimary else palette.textMuted,
                            modifier = Modifier.size(20.dp),
                        )
                    } else if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = s.selected,
                            tint = palette.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (q.allowOther) {
                if (q.options.isNotEmpty()) {
                    HorizontalDivider(
                        color = palette.border.copy(alpha = 0.45f),
                        thickness = 0.6.dp,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (otherActive) palette.pill else Color.Transparent)
                        .clickable {
                            if (q.isMultiSelect) {
                                otherEnabledMap[safeIndex] = !otherActive
                            } else {
                                selectedIndicesMap[safeIndex] = emptySet()
                                otherEnabledMap[safeIndex] = true
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = s.otherOption,
                            fontSize = 14.5.sp,
                            color = if (otherActive) palette.textPrimary else palette.textSecondary,
                            fontWeight = if (otherActive) FontWeight.Medium else FontWeight.Normal,
                        )
                        if (q.isMultiSelect) {
                            Icon(
                                imageVector = if (otherActive) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                                contentDescription = null,
                                tint = if (otherActive) palette.textPrimary else palette.textMuted,
                                modifier = Modifier.size(20.dp),
                            )
                        } else if (otherActive) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = s.selected,
                                tint = palette.textPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (otherActive) {
                        BasicTextField(
                            value = otherText,
                            onValueChange = { otherTextMap[safeIndex] = it },
                            textStyle = TextStyle(
                                color = palette.textPrimary,
                                fontSize = 14.5.sp,
                                lineHeight = 20.sp,
                            ),
                            cursorBrush = SolidColor(palette.textPrimary),
                            maxLines = 4,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.canvas.copy(alpha = 0.7f))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (otherText.isEmpty()) {
                                        Text(
                                            text = s.typeYourAnswer,
                                            fontSize = 14.5.sp,
                                            color = palette.textMuted,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                    }
                }
            }
        }

        // Calm monochrome footer bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = !isAnswering) {
                        if (safeIndex > 0) currentIndex = safeIndex - 1 else onSkipAll()
                    }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            ) {
                Text(
                    text = if (safeIndex > 0) s.back else s.skip,
                    fontSize = 14.sp,
                    color = palette.textMuted,
                )
            }

            val isLast = safeIndex == questions.lastIndex
            val canProceed = !isAnswering && (isQuestionAnswered(safeIndex) || q.isMultiSelect)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        if (canProceed) palette.textPrimary else palette.surfaceSubtle
                    )
                    .clickable(enabled = canProceed) {
                        if (isLast) {
                            onSubmit(buildAllAnswers())
                        } else {
                            currentIndex = safeIndex + 1
                        }
                    }
                    .padding(horizontal = 22.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (isLast) s.submit else s.next,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (canProceed) palette.canvas else palette.textMuted,
                )
            }
        }
    }
}
