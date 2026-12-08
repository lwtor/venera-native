package dev.veneranative.feature.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.veneranative.core.image.tiling.DecodeStrategy
import kotlin.math.abs
import kotlin.math.roundToInt

/** Half order choices offered by the split panel, as (right half first, label). */
private val SPLIT_ORDER_OPTIONS = listOf(
    false to "先左后右",
    true to "先右后左",
)

private val DIRECTION_OPTIONS = listOf(
    ReadingDirection.Vertical to "纵向",
    ReadingDirection.LeftToRight to "左→右",
    ReadingDirection.RightToLeft to "右→左",
)

/**
 * The long-press toolbar: a compact primary bar that stays on screen while the controls are
 * visible, plus one expandable panel for page splitting.
 *
 * The previous layout spread every setting out at once, so opening the split controls covered most
 * of the page and the result of a split was hidden behind them. Now the bar is three short rows and
 * only grows while the split panel is open.
 */
@Composable
internal fun ReaderToolOverlay(
    state: ReaderUiState,
    bottomClearance: Dp,
    sliderPage: Float,
    onSliderPageChange: (Float) -> Unit,
    onSeek: (Int) -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onRetryNextChapter: () -> Unit,
    onRetryPreviousChapter: () -> Unit,
    strategy: DecodeStrategy?,
    onDirectionChange: (ReadingDirection) -> Unit,
    onStrategyChange: (DecodeStrategy) -> Unit,
    onSplitChange: () -> Unit,
    onSplitOverlapChange: (Float) -> Unit,
    onSplitOrderChange: (Boolean) -> Unit,
    onInteraction: () -> Unit,
) {
    // Whether the split panel is open is view state: it says nothing about the reader and must not
    // become part of the UI state. It does survive recomposition and config changes, so rotating
    // with the panel open does not snap it shut.
    var splitPanelOpen by rememberSaveable { mutableStateOf(false) }
    Box(
        modifier = Modifier.fillMaxSize().padding(bottom = bottomClearance),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("reader-tool-overlay"),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 4.dp,
            shadowElevation = 8.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
                ChapterLoadNotice(
                    state = state,
                    onRetryNextChapter = onRetryNextChapter,
                    onRetryPreviousChapter = onRetryPreviousChapter,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onPreviousChapter,
                        enabled = state.previousChapter != null && !state.isLoadingPreviousChapter,
                        modifier = Modifier.semantics { contentDescription = "上一话" },
                    ) { ChapterStepIcon(previous = true) }
                    ReaderPageSeekBar(
                        currentPage = sliderPage.roundToInt().coerceIn(1, state.currentChapterPageCount.coerceAtLeast(1)),
                        pageCount = state.currentChapterPageCount,
                        onPagePreview = { onSliderPageChange(it.toFloat()) },
                        onPageSelected = onSeek,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    IconButton(
                        onClick = onNextChapter,
                        enabled = state.nextChapter != null && !state.isLoadingNextChapter,
                        modifier = Modifier.semantics { contentDescription = "下一话" },
                    ) { ChapterStepIcon(previous = false) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${sliderPage.roundToInt().coerceAtLeast(1)} / ${state.currentChapterPageCount} 页",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.testTag("reader-page-indicator"),
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    // Decoding is a diagnostic switch with no visible effect for most readers, so
                    // it is a small tappable label beside the page number instead of its own row.
                    if (strategy != null) {
                        StrategyCycleLabel(strategy = strategy, onStrategyChange = onStrategyChange)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DirectionSelector(
                        direction = state.direction,
                        onDirectionChange = {
                            onInteraction()
                            onDirectionChange(it)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    SplitPanelToggle(
                        expanded = splitPanelOpen,
                        splitEnabled = state.splitEnabled,
                        onClick = {
                            onInteraction()
                            splitPanelOpen = !splitPanelOpen
                        },
                    )
                }
                AnimatedVisibility(
                    visible = splitPanelOpen,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    SplitPanel(
                        state = state,
                        onSplitChange = onSplitChange,
                        onSplitOverlapChange = onSplitOverlapChange,
                        onSplitOrderChange = onSplitOrderChange,
                        onInteraction = onInteraction,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/** Loading and failure rows for the neighbouring chapter, shown only while there is something to say. */
@Composable
private fun ChapterLoadNotice(
    state: ReaderUiState,
    onRetryNextChapter: () -> Unit,
    onRetryPreviousChapter: () -> Unit,
) {
    if (state.isLoadingNextChapter || state.isLoadingPreviousChapter) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("正在加载章节…", modifier = Modifier.padding(start = 8.dp))
        }
    } else if (state.nextChapterLoadFailed || state.previousChapterLoadFailed) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("章节加载失败", modifier = Modifier.weight(1f))
            if (state.nextChapterLoadFailed) TextButton(onClick = onRetryNextChapter) { Text("重试") }
            else TextButton(onClick = onRetryPreviousChapter) { Text("重试") }
        }
    }
}

/** Three-way reading direction as one segmented control. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DirectionSelector(
    direction: ReadingDirection,
    onDirectionChange: (ReadingDirection) -> Unit,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier.testTag("reader-direction-selector")) {
        DIRECTION_OPTIONS.forEachIndexed { index, (candidate, label) ->
            SegmentedButton(
                selected = candidate == direction,
                onClick = { onDirectionChange(candidate) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = DIRECTION_OPTIONS.size),
                label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) },
            )
        }
    }
}

/** The decode strategy as a tappable label; each tap moves to the next strategy. */
@Composable
private fun StrategyCycleLabel(
    strategy: DecodeStrategy,
    onStrategyChange: (DecodeStrategy) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Text(
        text = "解码: ${strategy.label()}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .testTag("reader-strategy-cycle")
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = "切换图片解码方式",
            ) {
                val entries = DecodeStrategy.entries
                onStrategyChange(entries[(strategy.ordinal + 1) % entries.size])
            }
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

/** The entry point of the split panel; its label states whether splitting is on. */
@Composable
private fun SplitPanelToggle(
    expanded: Boolean,
    splitEnabled: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = splitEnabled,
        onClick = onClick,
        label = {
            Text(
                text = if (splitEnabled) "跨页已拆分" else "跨页拆分",
                maxLines = 1,
                style = MaterialTheme.typography.labelMedium,
            )
        },
        trailingIcon = { ChevronIcon(up = expanded) },
        modifier = Modifier
            .testTag("reader-split-toggle")
            .semantics {
                contentDescription = if (expanded) "收起跨页拆分设置" else "展开跨页拆分设置"
            },
    )
}

/**
 * The expandable part of the toolbar: one switch, one line saying what the switch did, and the
 * rarely used tuning folded away underneath.
 */
@Composable
private fun SplitPanel(
    state: ReaderUiState,
    onSplitChange: () -> Unit,
    onSplitOverlapChange: (Float) -> Unit,
    onSplitOrderChange: (Boolean) -> Unit,
    onInteraction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tuningOpen by rememberSaveable { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("自动拆分跨页", style = MaterialTheme.typography.bodyMedium)
                SplitOutcomeLine(state = state)
            }
            Switch(
                checked = state.splitEnabled,
                onCheckedChange = {
                    onInteraction()
                    onSplitChange()
                },
                modifier = Modifier
                    .testTag("reader-split-switch")
                    .semantics { contentDescription = "自动拆分跨页" },
            )
        }
        TextButton(
            onClick = {
                onInteraction()
                tuningOpen = !tuningOpen
            },
            contentPadding = PaddingValuesZero,
            modifier = Modifier
                .testTag("reader-split-tuning-toggle")
                .semantics {
                    contentDescription = if (tuningOpen) "收起拆分微调" else "展开拆分微调"
                },
        ) {
            Text(
                text = if (tuningOpen) "收起微调" else "微调",
                style = MaterialTheme.typography.labelMedium,
            )
            Spacer(modifier = Modifier.size(4.dp))
            ChevronIcon(up = tuningOpen)
        }
        AnimatedVisibility(
            visible = tuningOpen,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            SplitTuning(
                splitOverlap = state.splitOverlapFraction,
                splitRightToLeft = state.splitRightToLeft,
                onSplitOverlapChange = onSplitOverlapChange,
                onSplitOrderChange = onSplitOrderChange,
                onInteraction = onInteraction,
            )
        }
        Text(
            text = "工具栏显示时，长按画面上的某一页可单独设置该页是否拆分",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
        )
    }
}

/** Says out loud what switching split on did, which is the part that used to be missing. */
@Composable
private fun SplitOutcomeLine(state: ReaderUiState) {
    val (text, busy) = when (
        splitOutcome(state.splitEnabled, state.splitResolving, state.splitResolveFailed, state.splitPageCount)
    ) {
        SplitOutcome.Resolving -> "正在识别跨页…" to true
        SplitOutcome.Applied -> "本章已拆分 ${state.splitPageCount} 张跨页" to false
        SplitOutcome.NoDoublePages -> "本章没有跨页" to false
        SplitOutcome.Failed -> "识别跨页失败，请关闭后重试" to false
        null -> return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
            Spacer(modifier = Modifier.size(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("reader-split-outcome"),
        )
    }
}

/** Gutter overlap and half order; folded away because most comics never need them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SplitTuning(
    splitOverlap: Float,
    splitRightToLeft: Boolean,
    onSplitOverlapChange: (Float) -> Unit,
    onSplitOrderChange: (Boolean) -> Unit,
    onInteraction: () -> Unit,
) {
    // The slider is a local draft while dragging and only commits on release: pushing every pixel of
    // movement into the ViewModel would rebuild the page list and restart bitmap decodes dozens of
    // times per drag.
    val overlapDraft = remember { mutableFloatStateOf(splitOverlap) }
    val overlapInteraction = remember { MutableInteractionSource() }
    LaunchedEffect(splitOverlap) {
        if (abs(overlapDraft.floatValue - splitOverlap) > 0.0005f) overlapDraft.floatValue = splitOverlap
    }
    Column(modifier = Modifier.testTag("reader-split-tuning")) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "中缝重叠",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${(overlapDraft.floatValue * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = overlapDraft.floatValue,
            onValueChange = {
                onInteraction()
                overlapDraft.floatValue = it
            },
            onValueChangeFinished = {
                onInteraction()
                onSplitOverlapChange(overlapDraft.floatValue)
            },
            valueRange = 0f..0.2f,
            // 1% per notch: 20 intervals across 0..20% leaves 19 intermediate steps.
            steps = 19,
            interactionSource = overlapInteraction,
            // The Material3 default thumb in this BOM is a 4x44dp vertical bar; a small dot reads as
            // a slider and leaves the track legible. The horizontal padding keeps the dot from being
            // clipped at either end of the track.
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            thumb = {
                SliderDefaults.Thumb(
                    interactionSource = overlapInteraction,
                    colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary),
                    thumbSize = DpSize(14.dp, 14.dp),
                )
            },
            track = { sliderState ->
                val activeColor = MaterialTheme.colorScheme.primary
                val inactiveColor = MaterialTheme.colorScheme.surfaceVariant
                Canvas(modifier = Modifier.fillMaxWidth().height(4.dp)) {
                    val centerY = size.height / 2f
                    drawLine(
                        color = inactiveColor,
                        start = Offset(0f, centerY),
                        end = Offset(size.width, centerY),
                        strokeWidth = size.height,
                        cap = StrokeCap.Round,
                    )
                    val activeEnd = size.width * sliderState.coercedValueAsFraction
                    if (activeEnd > 0f) {
                        drawLine(
                            color = activeColor,
                            start = Offset(0f, centerY),
                            end = Offset(activeEnd, centerY),
                            strokeWidth = size.height,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            },
        )
        Text("拆分顺序", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SPLIT_ORDER_OPTIONS.forEach { (rightToLeft, label) ->
                FilterChip(
                    selected = rightToLeft == splitRightToLeft,
                    onClick = {
                        onInteraction()
                        onSplitOrderChange(rightToLeft)
                    },
                    label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** A plain chevron that points up when [up] is true and down otherwise. */
@Composable
private fun ChevronIcon(up: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(16.dp)) {
        val strokeWidth = 2.dp.toPx()
        val path = Path().apply {
            if (up) {
                moveTo(size.width * 0.22f, size.height * 0.62f)
                lineTo(size.width * 0.5f, size.height * 0.34f)
                lineTo(size.width * 0.78f, size.height * 0.62f)
            } else {
                moveTo(size.width * 0.22f, size.height * 0.38f)
                lineTo(size.width * 0.5f, size.height * 0.66f)
                lineTo(size.width * 0.78f, size.height * 0.38f)
            }
        }
        drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = strokeWidth, cap = StrokeCap.Round))
    }
}

private val PaddingValuesZero = androidx.compose.foundation.layout.PaddingValues(0.dp)
