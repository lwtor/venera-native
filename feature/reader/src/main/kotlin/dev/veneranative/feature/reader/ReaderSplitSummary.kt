package dev.veneranative.feature.reader

import dev.veneranative.core.model.ComicPage
import dev.veneranative.core.model.PageSizeState
import dev.veneranative.core.model.PageSplit

/**
 * How many source pages of a chapter are currently shown as two halves.
 *
 * Counted over the display list so the answer matches what is on screen: a page is split exactly
 * when its display page carries a crop, and every split source page contributes exactly one cropped
 * display page per half. An excluded double page and a page whose dimensions could not be read both
 * stay whole and are not counted, whatever their real shape.
 */
internal fun countSplitSourcePages(displayPages: List<ComicPage>): Int =
    displayPages.filter { it.crop != null }.distinctBy { it.sourceIndex }.size

/**
 * The one-line verdict the split panel shows after splitting was switched on, so the reader is told
 * why the page did or did not change instead of being left with a toggle that looks inert.
 */
internal enum class SplitOutcome {
    /** Page dimensions are still being read. */
    Resolving,
    /** Dimensions were read; [count] double pages are now split. */
    Applied,
    /** Dimensions were read, but no page of this chapter is wider than it is tall. */
    NoDoublePages,
    /** Dimensions could not be read, so nothing was split. */
    Failed,
}

internal fun splitOutcome(
    splitEnabled: Boolean,
    resolving: Boolean,
    resolveFailed: Boolean,
    splitPageCount: Int,
): SplitOutcome? = when {
    !splitEnabled -> null
    resolving -> SplitOutcome.Resolving
    resolveFailed -> SplitOutcome.Failed
    splitPageCount > 0 -> SplitOutcome.Applied
    else -> SplitOutcome.NoDoublePages
}

/** What the per-page split sheet should say about one source page. */
internal enum class SplitPageVerdict {
    /** The page is wider than it is tall and is currently shown as two halves. */
    Split,
    /** The page is wider than it is tall but the reader excluded it, so it is shown whole. */
    Excluded,
    /** The page is not a double page, so there is nothing to split. */
    NotDoublePage,
    /** The page's dimensions are unknown, so whether it can be split cannot be told yet. */
    Unknown,
}

/**
 * Decides how the per-page split sheet describes [sourcePage].
 *
 * [splitEnabled] is the chapter switch and [excluded] whether this page was turned off on its own.
 * A page is only shown split when both allow it, so the sheet must not offer to "restore" a page
 * while the chapter switch is off: the action would change the exclusion set but nothing on screen.
 */
internal fun splitPageVerdict(
    sourcePage: ComicPage,
    splitEnabled: Boolean,
    excluded: Boolean,
): SplitPageVerdict = when {
    sourcePage.sizeState != PageSizeState.Ready -> SplitPageVerdict.Unknown
    !PageSplit.isDoublePage(sourcePage.widthPx, sourcePage.heightPx) -> SplitPageVerdict.NotDoublePage
    !splitEnabled || excluded -> SplitPageVerdict.Excluded
    else -> SplitPageVerdict.Split
}

/** Horizontal preview slots for the sheet: the halves in reading order when split, else the page. */
internal data class SplitPreviewSlot(
    val leftPx: Int,
    val widthPx: Int,
    /** Reading order of this slot; 0 for an un-split page. */
    val order: Int,
)

internal fun splitPreviewSlots(
    sourcePage: ComicPage,
    verdict: SplitPageVerdict,
    overlapFraction: Float,
    rightToLeft: Boolean,
): List<SplitPreviewSlot> {
    if (verdict != SplitPageVerdict.Split && verdict != SplitPageVerdict.Excluded) {
        return listOf(SplitPreviewSlot(0, sourcePage.widthPx, 0))
    }
    // The preview shows what splitting would do even for an excluded page, so the reader can judge
    // whether to turn it back on.
    val halves = PageSplit.halves(sourcePage.widthPx, sourcePage.heightPx, overlapFraction, rightToLeft)
    return halves.mapIndexed { order, half -> SplitPreviewSlot(half.leftPx, half.widthPx, order) }
}

/** Target width of one preview slot so the whole row stays small and cheap to decode. */
internal fun splitPreviewTargetWidthPx(slotWidthPx: Int, maxWidthPx: Int): Int =
    slotWidthPx.coerceIn(1, maxWidthPx.coerceAtLeast(1))
