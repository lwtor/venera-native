package dev.veneranative.data.comic

import dev.veneranative.core.model.Comic
import dev.veneranative.data.source.SourceCatalogEntry

/** What to look for and which catalog entries to scan together with installed custom sources. */
data class ComicAvailabilityRequest(
    val title: String,
    val aliases: List<String> = emptyList(),
    val catalogEntries: List<SourceCatalogEntry> = emptyList(),
)

enum class ComicScanPhase { Searching, Verifying, AuthorMatching, Complete }

/**
 * Scan progress and the final per-source rows.
 *
 * [rows] is complete when [phase] is [ComicScanPhase.Complete]; while the scan is running the same
 * rows also arrive through the callback so the UI never has to wait for every source.
 */
data class ComicAvailabilityReport(
    val rows: List<ComicAvailabilityRow> = emptyList(),
    val phase: ComicScanPhase = ComicScanPhase.Complete,
    val timedOut: Boolean = false,
    /** Some sources were not re-searched by author because the phase ran out of time. */
    val authorSearchIncomplete: Boolean = false,
    val authorAnchors: List<String> = emptyList(),
)

enum class ComicAvailabilityState { Searching, Verifying, Ready, Failed, Cancelled, TimedOut }

/**
 * How much of a source's result set is worth showing.
 *
 * [KeywordIgnored] is not an error: some sources return a large generic list for any query, and the
 * user needs to know the rows below are samples rather than matches.
 */
enum class ComicResultQuality { Filtered, SmallUnrelatedSet, KeywordIgnored, AuthorMatched }

enum class ComicVerificationState { NotChecked, Checking, Verified, Failed, Unavailable }

enum class ComicVerificationFailure { Detail, NoChapters, Pages, Image, Timeout, Source }

data class ComicAvailabilityRow(
    val source: SourceCatalogEntry,
    /** An installed copy exists; [ScanTarget] still probes when that copy is disabled. */
    val installed: Boolean = false,
    val state: ComicAvailabilityState = ComicAvailabilityState.Searching,
    val candidates: List<ComicAvailabilityCandidate> = emptyList(),
    /** Results the source returned before relevance filtering. */
    val totalResults: Int = 0,
    /** Results hidden from [candidates] because they did not match the title or the display cap. */
    val hiddenResults: Int = 0,
    val resultQuality: ComicResultQuality = ComicResultQuality.Filtered,
    val failureStage: CatalogProbeFailureStage? = null,
) {
    val readableCandidates: List<ComicAvailabilityCandidate>
        get() = candidates.filter { it.pageState == ComicVerificationState.Verified }

    /** The candidate an add/update/switch button should act on. */
    val bestCandidate: ComicAvailabilityCandidate?
        get() = candidates.maxWithOrNull(
            compareBy<ComicAvailabilityCandidate>(
                { it.pageState == ComicVerificationState.Verified },
                { it.chapterState == ComicVerificationState.Verified },
                { it.authorAnchor != null },
                { it.titleScore },
            ),
        )
}

data class ComicAvailabilityCandidate(
    val comic: Comic,
    val titleScore: Double,
    val match: ComicTitleMatch,
    /** The alias that produced the best score, or null when the primary title matched. */
    val matchedAlias: String? = null,
    /** Set when this candidate was found by searching an author from another source. */
    val authorAnchor: String? = null,
    val chapterState: ComicVerificationState = ComicVerificationState.NotChecked,
    val chapterCount: Int? = null,
    val latestChapterTitle: String? = null,
    val pageState: ComicVerificationState = ComicVerificationState.NotChecked,
    val verificationFailure: ComicVerificationFailure? = null,
) {
    val verifiedReadable: Boolean get() = pageState == ComicVerificationState.Verified
}
