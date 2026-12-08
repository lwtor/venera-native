package dev.veneranative.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.veneranative.core.image.decode.PageImageDecoder
import dev.veneranative.core.image.tiling.PageDecodeRequest
import dev.veneranative.core.image.tiling.PageRegion
import dev.veneranative.core.model.ComicPage
import kotlinx.coroutines.CancellationException

/** Widest a single preview half is decoded to; the sheet is small, so bigger would only cost memory. */
private const val PREVIEW_MAX_SLOT_WIDTH_PX = 480

/**
 * Bottom sheet for one source page, opened by long-pressing it.
 *
 * It replaces a text-only confirmation dialog with a preview of what splitting does to this page:
 * the two halves side by side in reading order when it is a double page, the whole page otherwise.
 * The sheet is independent of the chapter switch, so a page can be inspected and re-enabled even
 * while automatic splitting is off; in that case it says so instead of offering a dead button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderSplitPageSheet(
    sourcePageIndex: Int,
    sourcePage: ComicPage?,
    splitEnabled: Boolean,
    excluded: Boolean,
    overlapFraction: Float,
    rightToLeft: Boolean,
    decoder: PageImageDecoder?,
    bottomClearance: Dp,
    onSetSplit: (split: Boolean) -> Unit,
    onEnableAutoSplit: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        // The status pill owns the very bottom edge and is drawn under every sheet, so the sheet's
        // content stops above it instead of ending underneath.
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp + bottomClearance),
        ) {
            Text(
                text = "第 ${sourcePageIndex + 1} 页",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("reader-split-sheet-title"),
            )
            Spacer(modifier = Modifier.height(12.dp))
            SplitPagePreview(
                sourcePage = sourcePage,
                splitEnabled = splitEnabled,
                excluded = excluded,
                overlapFraction = overlapFraction,
                rightToLeft = rightToLeft,
                decoder = decoder,
            )
            Spacer(modifier = Modifier.height(12.dp))
            val verdict = sourcePage?.let { splitPageVerdict(it, splitEnabled, excluded) }
                ?: SplitPageVerdict.Unknown
            SplitPageExplanation(verdict = verdict, splitEnabled = splitEnabled)
            Spacer(modifier = Modifier.height(8.dp))
            SplitPageActions(
                verdict = verdict,
                splitEnabled = splitEnabled,
                onSetSplit = onSetSplit,
                onEnableAutoSplit = onEnableAutoSplit,
                onDismiss = onDismiss,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

/** The page, or its halves side by side, each decoded small so the sheet opens quickly. */
@Composable
private fun SplitPagePreview(
    sourcePage: ComicPage?,
    splitEnabled: Boolean,
    excluded: Boolean,
    overlapFraction: Float,
    rightToLeft: Boolean,
    decoder: PageImageDecoder?,
) {
    val page = sourcePage
    if (page == null || page.sizeState != dev.veneranative.core.model.PageSizeState.Ready) {
        PreviewPlaceholder(text = "尺寸未知", modifier = Modifier.fillMaxWidth().height(160.dp))
        return
    }
    val verdict = splitPageVerdict(page, splitEnabled, excluded)
    val slots = splitPreviewSlots(page, verdict, overlapFraction, rightToLeft)
    // Each slot keeps its own aspect ratio; a row of equal weights would stretch the halves.
    Row(
        modifier = Modifier.fillMaxWidth().height(180.dp).testTag("reader-split-sheet-preview"),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        slots.forEach { slot ->
            val slotWidth = splitPreviewTargetWidthPx(slot.widthPx, PREVIEW_MAX_SLOT_WIDTH_PX)
            val slotHeight = (slotWidth.toLong() * page.heightPx / slot.widthPx.coerceAtLeast(1)).toInt()
            SplitPreviewSlotImage(
                page = page,
                slot = slot,
                targetWidthPx = slotWidth,
                targetHeightPx = slotHeight,
                decoder = decoder,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .height(180.dp),
            )
        }
    }
}

/** One image of the preview row; shows a placeholder while it decodes or when decoding fails. */
@Composable
private fun SplitPreviewSlotImage(
    page: ComicPage,
    slot: SplitPreviewSlot,
    targetWidthPx: Int,
    targetHeightPx: Int,
    decoder: PageImageDecoder?,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    if (decoder == null) {
        PreviewPlaceholder(text = "第 ${slot.order + 1} 部分", modifier = modifier, shape = shape)
        return
    }
    val request = remember(page, slot, targetWidthPx, targetHeightPx) {
        PageDecodeRequest(
            path = page.imageRef,
            sourceId = page.sourceId,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            pageIndex = page.index,
            region = PageRegion(
                leftPx = slot.leftPx,
                topPx = 0,
                widthPx = slot.widthPx,
                heightPx = page.heightPx,
            ),
            headers = page.imageHeaders,
            reverseHorizontalBands = page.reverseHorizontalBands,
            sourceImageHeightPx = page.heightPx,
        )
    }
    val image by produceState<android.graphics.Bitmap?>(initialValue = null, request, decoder) {
        value = try {
            decoder.decode(request).bitmap
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            // A preview is optional; the sheet stays usable with its placeholders in place.
            null
        } catch (_: Exception) {
            null
        }
    }
    Box(modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)) {
        val bitmap = image
        if (bitmap == null) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp).align(Alignment.Center))
        } else {
            androidx.compose.foundation.Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = if (slot.order == 0 && slot.leftPx == 0 && slot.widthPx == page.widthPx) {
                    "整页预览"
                } else {
                    "第 ${slot.order + 1} 部分预览"
                },
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().height(180.dp),
            )
        }
    }
}

@Composable
private fun PreviewPlaceholder(
    text: String,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(8.dp),
) {
    Box(
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One sentence saying whether this page is split and why, in the reader's terms. */
@Composable
private fun SplitPageExplanation(verdict: SplitPageVerdict, splitEnabled: Boolean) {
    val text = when (verdict) {
        SplitPageVerdict.Split -> "此页是跨页，当前已拆成两半显示。"
        SplitPageVerdict.Excluded ->
            if (splitEnabled) "此页是跨页，已设为不拆分。" else "此页是跨页，但自动拆分已关闭，整页显示。"
        SplitPageVerdict.NotDoublePage -> "此页不是跨页，无需拆分。"
        SplitPageVerdict.Unknown -> "此页尺寸尚未读取，暂时无法判断是否为跨页。"
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("reader-split-sheet-explanation"),
    )
}

/**
 * Only actions that change something on screen are offered.
 *
 * While the chapter switch is off, excluding or restoring a single page has no visible effect, so
 * the sheet offers to turn automatic splitting on instead of a button that would do nothing.
 */
@Composable
private fun SplitPageActions(
    verdict: SplitPageVerdict,
    splitEnabled: Boolean,
    onSetSplit: (split: Boolean) -> Unit,
    onEnableAutoSplit: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onDismiss) { Text("取消") }
        when {
            verdict == SplitPageVerdict.NotDoublePage || verdict == SplitPageVerdict.Unknown -> Unit
            !splitEnabled -> Button(
                onClick = onEnableAutoSplit,
                modifier = Modifier
                    .testTag("reader-split-sheet-enable-auto")
                    .semantics { contentDescription = "开启自动拆分" },
            ) { Text("开启自动拆分") }
            verdict == SplitPageVerdict.Split -> Button(
                onClick = { onSetSplit(false) },
                modifier = Modifier
                    .testTag("reader-split-sheet-exclude")
                    .semantics { contentDescription = "本页不拆分" },
            ) { Text("本页不拆分") }
            else -> Button(
                onClick = { onSetSplit(true) },
                modifier = Modifier
                    .testTag("reader-split-sheet-restore")
                    .semantics { contentDescription = "恢复拆分" },
            ) { Text("恢复拆分") }
        }
    }
}
