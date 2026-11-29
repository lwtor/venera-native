package dev.veneranative.data.comic

import androidx.paging.PagingSource
import dev.veneranative.core.model.Chapter
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.Comic
import dev.veneranative.core.model.ComicDetail
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.FilterSelection
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.PageImageSizer
import dev.veneranative.core.model.SourceCapability
import dev.veneranative.core.model.SourceId
import dev.veneranative.core.model.SourcePage
import dev.veneranative.core.model.withListMetadata
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceRepository
import dev.veneranative.source.api.SearchRequest
import dev.veneranative.source.api.SourceCore
import dev.veneranative.source.api.SourceInstallResult
import dev.veneranative.source.api.SourceOutcome
import dev.veneranative.source.api.SourceScriptRuntime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Scans catalog and installed sources for a comic and proves availability in three steps:
 *
 * 1. every source is searched for the title; sources with no strong hit retry a couple of aliases,
 * 2. strong hits are opened through the source's detail/chapters/pages path and their first image is
 *    resolved through the same image pipeline the reader uses,
 * 3. sources still empty are searched again by the authors discovered during step 2, which is the
 *    only way to connect translations with no characters in common.
 *
 * The scan is explicitly budgeted: concurrent searches, a cap on verifications, and a global
 * deadline. A row is published as soon as its own search finishes; verification updates the same row
 * later, so a slow image download never hides the other sources.
 */
internal class ComicAvailabilityScanner(
    private val sources: SourceRepository,
    private val core: SourceCore,
    private val probeRuntime: SourceScriptRuntime?,
    private val pageImageSizer: PageImageSizer?,
    private val onProbeDisposed: (SourceId) -> Unit,
) {
    suspend fun scan(
        request: ComicAvailabilityRequest,
        onRow: (ComicAvailabilityRow) -> Unit,
        onPhase: (ComicScanPhase) -> Unit,
    ): ComicAvailabilityReport {
        val primary = request.title.trim()
        if (primary.isEmpty()) return ComicAvailabilityReport()
        val aliases = request.aliases
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinctBy(TitleRelevance::normalizeTitle)
            .take(MAX_COMIC_ALIASES)
        val targets = try {
            buildTargets(request.catalogEntries)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        if (targets.isEmpty()) {
            onPhase(ComicScanPhase.Complete)
            return ComicAvailabilityReport()
        }
        val store = RowStore(
            targets.map { target ->
                ComicAvailabilityRow(source = target.entry, installed = target.installed != null)
            },
            onRow,
        )
        store.emitAll()
        val probeIds = ConcurrentHashMap.newKeySet<SourceId>()
        try {
            onPhase(ComicScanPhase.Searching)
            val report = withTimeoutOrNull(SCAN_BUDGET_MILLIS) {
                runScan(primary, aliases, targets, store, probeIds, onPhase)
            }
            return report ?: run {
                store.markTimedOut()
                onPhase(ComicScanPhase.Complete)
                ComicAvailabilityReport(rows = store.snapshot(), timedOut = true)
            }
        } finally {
            // Probe cookies are only useful while the scan can still reuse the session; clearing at
            // the end also covers cancellation and timeout, where individual sessions were unloaded.
            withContext(NonCancellable) {
                probeIds.forEach { probeId ->
                    try {
                        onProbeDisposed(probeId)
                    } catch (_: Exception) {
                        // Cleanup is best-effort; one broken registry must not mask the scan result.
                    }
                }
            }
        }
    }

    private suspend fun runScan(
        primary: String,
        aliases: List<String>,
        targets: List<ScanTarget>,
        store: RowStore,
        probeIds: MutableSet<SourceId>,
        onPhase: (ComicScanPhase) -> Unit,
    ): ComicAvailabilityReport {
        val searchSemaphore = Semaphore(SEARCH_CONCURRENCY)
        coroutineScope {
            targets.map { target ->
                async {
                    searchSemaphore.withPermit { searchTarget(target, primary, aliases, store, probeIds) }
                }
            }.awaitAll()
        }

        val targetByKey = targets.associateBy { rowKey(it.entry) }
        val verificationTasks = selectVerificationTasks(store, targetByKey)
        if (verificationTasks.isNotEmpty()) {
            onPhase(ComicScanPhase.Verifying)
            markVerificationStarted(store, verificationTasks)
            verifyTasks(verificationTasks, store, probeIds)
        }

        val anchors = collectAnchors(store)
        var authorSearchIncomplete = false
        val remainingVerifications = (MAX_TOTAL_VERIFICATIONS - verificationTasks.size).coerceAtLeast(0)
        val authorTargets = if (anchors.isNotEmpty() && remainingVerifications > 0) {
            authorTargets(store, targetByKey)
        } else {
            emptyList()
        }
        if (authorTargets.isNotEmpty()) {
            onPhase(ComicScanPhase.AuthorMatching)
            val budget = AtomicInteger(minOf(remainingVerifications, MAX_AUTHOR_VERIFICATIONS))
            authorSearchIncomplete = withTimeoutOrNull(AUTHOR_PHASE_BUDGET_MILLIS) {
                authorSearch(primary, aliases, anchors, authorTargets, store, probeIds, budget)
            } == null
        }
        onPhase(ComicScanPhase.Complete)
        return ComicAvailabilityReport(
            rows = store.snapshot(),
            phase = ComicScanPhase.Complete,
            authorSearchIncomplete = authorSearchIncomplete,
            authorAnchors = anchors.map { it.author },
        )
    }

    // ---------------------------------------------------------------- source targets

    private data class ScanTarget(val entry: SourceCatalogEntry, val installed: InstalledSource?)

    private suspend fun buildTargets(entries: List<SourceCatalogEntry>): List<ScanTarget> {
        val installed = try {
            sources.installed()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        val catalogTargets = entries
            .distinctBy { it.key ?: it.scriptUrl }
            .map { entry ->
                ScanTarget(
                    entry = entry,
                    installed = installed.firstOrNull { source ->
                        source.sourceId.value == entry.key || source.origin == entry.scriptUrl
                    },
                )
            }
        val matchedSourceIds = catalogTargets.mapNotNull { it.installed?.sourceId }.toSet()
        val customTargets = mutableListOf<ScanTarget>()
        for (source in installed) {
            if (!source.enabled || source.sourceId in matchedSourceIds) continue
            if (!supportsSearch(source.sourceId)) continue
            customTargets += ScanTarget(
                entry = SourceCatalogEntry(
                    name = source.name,
                    key = source.sourceId.value,
                    version = source.version,
                    description = null,
                    scriptUrl = source.origin,
                    catalogLocation = source.catalogLocation,
                ),
                installed = source,
            )
        }
        return catalogTargets + customTargets
    }

    private suspend fun supportsSearch(sourceId: SourceId): Boolean = try {
        (core.capabilities(sourceId) as? SourceOutcome.Success)?.value?.supports(SourceCapability.SEARCH) == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    // ---------------------------------------------------------------- searching

    private data class FoundComic(
        val comic: Comic,
        val score: Double,
        val match: ComicTitleMatch,
        val matchedAlias: String?,
    )

    private data class KeywordResult(
        val comics: List<Comic> = emptyList(),
        val failure: CatalogProbeFailureStage? = null,
    )

    private data class SearchAllResult(
        val found: List<FoundComic>,
        val totalResults: Int,
    )

    private suspend fun searchTarget(
        target: ScanTarget,
        primary: String,
        aliases: List<String>,
        store: RowStore,
        probeIds: MutableSet<SourceId>,
    ) {
        val key = rowKey(target.entry)
        val session = try {
            withTimeoutOrNull(OPEN_SESSION_TIMEOUT_MILLIS) { openSession(target, probeIds) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ScanFailure) {
            store.fail(key, failure.stage)
            return
        } catch (_: Exception) {
            store.fail(key, CatalogProbeFailureStage.Search)
            return
        }
        if (session == null) {
            store.fail(key, CatalogProbeFailureStage.Timeout)
            return
        }
        try {
            val completed = withTimeoutOrNull(SEARCH_TARGET_TIMEOUT_MILLIS) {
                val result = searchAll(session, primary, aliases)
                store.set(key) { row -> buildRow(row, target, result) }
            }
            if (completed == null) store.fail(key, CatalogProbeFailureStage.Timeout)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ScanFailure) {
            store.fail(key, failure.stage)
        } catch (_: Exception) {
            store.fail(key, CatalogProbeFailureStage.Search)
        } finally {
            session.close()
        }
    }

    private suspend fun searchAll(
        session: Session,
        primary: String,
        aliases: List<String>,
    ): SearchAllResult {
        var found = emptyList<FoundComic>()
        var succeeded = false
        var firstFailure: CatalogProbeFailureStage? = null

        val primaryResult = searchKeyword(session, primary)
        if (primaryResult.failure == null) succeeded = true else firstFailure = primaryResult.failure
        found = mergeResults(found, primaryResult.comics, primary, aliases)

        if (found.none { it.match == ComicTitleMatch.Strong }) {
            for (alias in aliases.take(MAX_ALIAS_SEARCHES_PER_SOURCE)) {
                if (found.any { it.match == ComicTitleMatch.Strong }) break
                val aliasResult = searchKeyword(session, alias)
                if (aliasResult.failure == null) {
                    succeeded = true
                } else if (firstFailure == null) {
                    firstFailure = aliasResult.failure
                }
                found = mergeResults(found, aliasResult.comics, primary, aliases)
            }
        }
        if (!succeeded) throw ScanFailure(firstFailure ?: CatalogProbeFailureStage.Search)
        return SearchAllResult(found = found, totalResults = found.size)
    }

    private suspend fun searchKeyword(session: Session, keyword: String): KeywordResult {
        val paging = SearchPagingSource(
            core,
            SearchRequest(
                sourceId = session.searchSourceId,
                keyword = keyword,
                filters = FilterSelection.Empty,
            ),
        )
        val loaded = try {
            withTimeoutOrNull(SEARCH_CALL_TIMEOUT_MILLIS) {
                paging.load(
                    PagingSource.LoadParams.Refresh(
                        key = PageKey.Start,
                        loadSize = CATALOG_SEARCH_PREVIEW_SIZE,
                        placeholdersEnabled = false,
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return KeywordResult(failure = CatalogProbeFailureStage.Search)
        }
        return when (loaded) {
            null -> KeywordResult(failure = CatalogProbeFailureStage.Timeout)
            is PagingSource.LoadResult.Error -> KeywordResult(failure = CatalogProbeFailureStage.Search)
            is PagingSource.LoadResult.Invalid -> KeywordResult()
            is PagingSource.LoadResult.Page -> KeywordResult(
                comics = loaded.data.map { comic ->
                    comic.copy(key = comic.key.copy(sourceId = session.realSourceId))
                },
            )
        }
    }

    private fun mergeResults(
        existing: List<FoundComic>,
        incoming: List<Comic>,
        primary: String,
        aliases: List<String>,
    ): List<FoundComic> {
        val merged = LinkedHashMap<String, FoundComic>(existing.size + incoming.size)
        existing.forEach { merged[it.comic.key.remoteId.value] = it }
        incoming.forEach { comic ->
            val best = bestTitleMatch(primary, aliases, comic.title)
            val found = FoundComic(comic, best.score, best.match, best.alias)
            val previous = merged[comic.key.remoteId.value]
            if (previous == null || found.score > previous.score) {
                merged[comic.key.remoteId.value] = found
            } else if (found.score == previous.score && previous.comic.coverUrl == null && comic.coverUrl != null) {
                merged[comic.key.remoteId.value] = previous.copy(comic = comic)
            }
        }
        return merged.values.toList()
    }

    private data class BestTitleMatch(
        val score: Double,
        val match: ComicTitleMatch,
        val alias: String?,
    )

    private fun bestTitleMatch(primary: String, aliases: List<String>, title: String): BestTitleMatch {
        var score = TitleRelevance.score(primary, title)
        var alias: String? = null
        aliases.forEach { candidate ->
            val candidateScore = TitleRelevance.score(candidate, title)
            if (candidateScore > score) {
                score = candidateScore
                alias = candidate
            }
        }
        return BestTitleMatch(score, TitleRelevance.classify(score), alias)
    }

    private fun buildRow(
        row: ComicAvailabilityRow,
        target: ScanTarget,
        result: SearchAllResult,
    ): ComicAvailabilityRow {
        val relevant = result.found
            .filter { it.match != ComicTitleMatch.Unrelated }
            .sortedByDescending { it.score }
        val (quality, shown) = when {
            relevant.isNotEmpty() -> ComicResultQuality.Filtered to relevant.take(MAX_RELEVANT_CANDIDATES)
            result.found.isEmpty() -> ComicResultQuality.Filtered to emptyList()
            result.found.size <= SMALL_UNRELATED_LIMIT ->
                ComicResultQuality.SmallUnrelatedSet to result.found.take(MAX_UNRELATED_SAMPLES)
            else -> ComicResultQuality.KeywordIgnored to result.found.take(MAX_UNRELATED_SAMPLES)
        }
        return row.copy(
            source = target.entry,
            installed = target.installed != null,
            state = ComicAvailabilityState.Ready,
            candidates = shown.map { it.toCandidate() },
            totalResults = result.totalResults,
            hiddenResults = (result.totalResults - shown.size).coerceAtLeast(0),
            resultQuality = quality,
            failureStage = null,
        )
    }

    private fun FoundComic.toCandidate() = ComicAvailabilityCandidate(
        comic = comic,
        titleScore = score,
        match = match,
        matchedAlias = matchedAlias,
    )

    // ---------------------------------------------------------------- verification

    private data class VerificationTask(
        val target: ScanTarget,
        val sourceKey: String,
        val remoteId: String,
        val score: Double,
    )

    private fun selectVerificationTasks(
        store: RowStore,
        targetByKey: Map<String, ScanTarget>,
    ): List<VerificationTask> {
        val all = store.snapshot().flatMap { row ->
            val key = rowKey(row.source)
            val target = targetByKey[key] ?: return@flatMap emptyList()
            row.candidates
                .filter { it.match == ComicTitleMatch.Strong }
                .map { candidate ->
                    VerificationTask(target, key, candidate.comic.key.remoteId.value, candidate.titleScore)
                }
        }.sortedByDescending { it.score }

        val perSource = HashMap<String, Int>()
        val selected = mutableListOf<VerificationTask>()
        for (task in all) {
            if (selected.size >= MAX_TOTAL_VERIFICATIONS) break
            val count = perSource[task.sourceKey] ?: 0
            if (count >= MAX_VERIFICATIONS_PER_SOURCE) continue
            perSource[task.sourceKey] = count + 1
            selected += task
        }
        return selected
    }

    private fun markVerificationStarted(store: RowStore, tasks: List<VerificationTask>) {
        tasks.groupBy { it.sourceKey }.forEach { (key, sourceTasks) ->
            val ids = sourceTasks.map { it.remoteId }.toSet()
            store.update(key) { row ->
                row.copy(
                    state = ComicAvailabilityState.Verifying,
                    candidates = row.candidates.map { candidate ->
                        if (candidate.comic.key.remoteId.value in ids && candidate.chapterState == ComicVerificationState.NotChecked) {
                            candidate.copy(chapterState = ComicVerificationState.Checking)
                        } else {
                            candidate
                        }
                    },
                )
            }
        }
    }

    private suspend fun verifyTasks(
        tasks: List<VerificationTask>,
        store: RowStore,
        probeIds: MutableSet<SourceId>,
    ) {
        val semaphore = Semaphore(VERIFY_CONCURRENCY)
        coroutineScope {
            tasks.groupBy { it.sourceKey }.map { (key, sourceTasks) ->
                async {
                    semaphore.withPermit { verifyGroup(key, sourceTasks, store, probeIds) }
                }
            }.awaitAll()
        }
    }

    private suspend fun verifyGroup(
        sourceKey: String,
        tasks: List<VerificationTask>,
        store: RowStore,
        probeIds: MutableSet<SourceId>,
    ) {
        val target = tasks.first().target
        val selectedIds = tasks.map { it.remoteId }.toSet()
        val selected = store.snapshot()
            .firstOrNull { rowKey(it.source) == sourceKey }
            ?.candidates
            ?.filter { it.comic.key.remoteId.value in selectedIds }
            .orEmpty()
        if (selected.isEmpty()) return
        val session = try {
            withTimeoutOrNull(OPEN_SESSION_TIMEOUT_MILLIS) { openSession(target, probeIds) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (session == null) {
            store.update(sourceKey) { row ->
                row.copy(
                    state = ComicAvailabilityState.Ready,
                    candidates = row.candidates.map { candidate ->
                        if (candidate.comic.key.remoteId.value in selectedIds) {
                            candidate.copy(
                                chapterState = ComicVerificationState.Failed,
                                pageState = ComicVerificationState.Failed,
                                verificationFailure = ComicVerificationFailure.Source,
                            )
                        } else {
                            candidate
                        }
                    },
                )
            }
            return
        }
        try {
            selected.forEach { candidate ->
                val updated = verifyCandidate(session, candidate)
                store.update(sourceKey) { row ->
                    val candidates = row.candidates.map { current ->
                        if (current.comic.key.remoteId == updated.comic.key.remoteId) updated else current
                    }
                    row.copy(
                        candidates = candidates,
                        state = if (candidates.any { it.chapterState == ComicVerificationState.Checking }) {
                            ComicAvailabilityState.Verifying
                        } else {
                            ComicAvailabilityState.Ready
                        },
                    )
                }
            }
        } finally {
            session.close()
            store.update(sourceKey) { row ->
                row.copy(
                    state = ComicAvailabilityState.Ready,
                    candidates = row.candidates.map { candidate ->
                        if (candidate.comic.key.remoteId.value in selectedIds &&
                            candidate.chapterState == ComicVerificationState.Checking
                        ) {
                            candidate.copy(
                                chapterState = ComicVerificationState.Failed,
                                pageState = ComicVerificationState.Failed,
                                verificationFailure = ComicVerificationFailure.Source,
                            )
                        } else {
                            candidate
                        }
                    },
                )
            }
        }
    }

    private suspend fun verifyCandidate(
        session: Session,
        candidate: ComicAvailabilityCandidate,
        prefetchedDetail: ComicDetail? = null,
    ): ComicAvailabilityCandidate {
        return try {
            withTimeoutOrNull(VERIFY_CANDIDATE_TIMEOUT_MILLIS) {
                verifyCandidateBody(session, candidate, prefetchedDetail)
            } ?: candidate.copy(
                chapterState = ComicVerificationState.Failed,
                pageState = ComicVerificationState.Failed,
                verificationFailure = ComicVerificationFailure.Timeout,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            candidate.copy(
                chapterState = ComicVerificationState.Failed,
                pageState = ComicVerificationState.Failed,
                verificationFailure = ComicVerificationFailure.Detail,
            )
        }
    }

    private suspend fun verifyCandidateBody(
        session: Session,
        candidate: ComicAvailabilityCandidate,
        prefetchedDetail: ComicDetail?,
    ): ComicAvailabilityCandidate {
        val detail = prefetchedDetail ?: when (
            val outcome = core.detail(session.comicKey(candidate.comic.key))
        ) {
            is SourceOutcome.Success -> outcome.value
            is SourceOutcome.Failure -> return candidate.copy(
                chapterState = ComicVerificationState.Failed,
                pageState = ComicVerificationState.NotChecked,
                verificationFailure = ComicVerificationFailure.Detail,
            )
        }
        val detailComic = detail.comic.copy(
            key = detail.comic.key.copy(sourceId = session.realSourceId),
        )
        val comic = detailComic.withListMetadata(candidate.comic)
        val chapters = detail.chapters
        if (chapters.isEmpty()) {
            return candidate.copy(
                comic = comic,
                chapterState = ComicVerificationState.Failed,
                chapterCount = 0,
                pageState = ComicVerificationState.NotChecked,
                verificationFailure = ComicVerificationFailure.NoChapters,
            )
        }
        val summary = chapterSummary(chapters)
        val base = candidate.copy(
            comic = comic,
            chapterState = ComicVerificationState.Verified,
            chapterCount = summary.count,
            latestChapterTitle = summary.latestTitle,
        )
        val sizer = pageImageSizer ?: return base.copy(
            pageState = ComicVerificationState.Unavailable,
            verificationFailure = null,
        )

        var pagesSeen = false
        var imagesTried = false
        for (chapter in chapters.take(MAX_CHAPTER_ATTEMPTS)) {
            val pages = pagesFor(session, chapter) ?: continue
            if (pages.isEmpty()) continue
            pagesSeen = true
            for (page in pages.take(MAX_PAGE_ATTEMPTS)) {
                imagesTried = true
                if (imageResolves(sizer, page, session)) {
                    return base.copy(
                        pageState = ComicVerificationState.Verified,
                        verificationFailure = null,
                    )
                }
            }
        }
        val failure = when {
            !pagesSeen -> ComicVerificationFailure.Pages
            imagesTried -> ComicVerificationFailure.Image
            else -> ComicVerificationFailure.Pages
        }
        return base.copy(
            pageState = ComicVerificationState.Failed,
            verificationFailure = failure,
        )
    }

    private suspend fun pagesFor(session: Session, chapter: Chapter): List<SourcePage>? {
        val outcome = try {
            core.pages(session.chapterKey(chapter.key))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        return (outcome as? SourceOutcome.Success)?.value
    }

    private suspend fun imageResolves(
        sizer: PageImageSizer,
        page: SourcePage,
        session: Session,
    ): Boolean {
        val real = try {
            sizer.sizeOf(page.imageRef, session.realSourceId, page.headers)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (real != null) return true
        val probeId = session.probeId ?: return false
        if (probeId == session.realSourceId) return false
        return try {
            sizer.sizeOf(page.imageRef, probeId, page.headers) != null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------- author anchoring

    private data class Anchor(
        val author: String,
        val normalized: String,
    )

    private fun collectAnchors(store: RowStore): List<Anchor> {
        val strongest = store.snapshot()
            .flatMap { row -> row.candidates.filter { it.match == ComicTitleMatch.Strong } }
            .filter { it.chapterState == ComicVerificationState.Verified }
            .sortedByDescending { it.titleScore }
        val anchors = LinkedHashMap<String, Anchor>()
        for (candidate in strongest) {
            for (author in splitAuthors(candidate.comic.authors)) {
                val normalized = normalizePerson(author)
                if (normalized.length < 2 || anchors.containsKey(normalized)) continue
                anchors[normalized] = Anchor(author, normalized)
                if (anchors.size >= MAX_ANCHORS) return anchors.values.toList()
            }
        }
        return anchors.values.toList()
    }

    private fun authorTargets(
        store: RowStore,
        targetByKey: Map<String, ScanTarget>,
    ): List<ScanTarget> = store.snapshot()
        .asSequence()
        .filter { row ->
            row.state == ComicAvailabilityState.Ready &&
                row.failureStage == null &&
                row.candidates.none { it.match == ComicTitleMatch.Strong || it.authorAnchor != null }
        }
        .sortedWith(
            compareBy<ComicAvailabilityRow>(
                { it.candidates.isNotEmpty() },
                { it.totalResults },
            ),
        )
        .take(MAX_AUTHOR_TARGETS)
        .mapNotNull { targetByKey[rowKey(it.source)] }
        .toList()

    private suspend fun authorSearch(
        primary: String,
        aliases: List<String>,
        anchors: List<Anchor>,
        targets: List<ScanTarget>,
        store: RowStore,
        probeIds: MutableSet<SourceId>,
        budget: AtomicInteger,
    ) {
        val semaphore = Semaphore(AUTHOR_CONCURRENCY)
        coroutineScope {
            targets.map { target ->
                async {
                    semaphore.withPermit { matchByAuthor(target, primary, aliases, anchors, store, probeIds, budget) }
                }
            }.awaitAll()
        }
    }

    private suspend fun matchByAuthor(
        target: ScanTarget,
        primary: String,
        aliases: List<String>,
        anchors: List<Anchor>,
        store: RowStore,
        probeIds: MutableSet<SourceId>,
        budget: AtomicInteger,
    ) {
        if (budget.get() <= 0) return
        val key = rowKey(target.entry)
        val session = try {
            withTimeoutOrNull(OPEN_SESSION_TIMEOUT_MILLIS) { openSession(target, probeIds) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return
        try {
            for (anchor in anchors) {
                if (budget.get() <= 0) return
                val search = withTimeoutOrNull(AUTHOR_SEARCH_CALL_TIMEOUT_MILLIS) {
                    searchKeyword(session, anchor.author)
                } ?: continue
                if (search.failure != null || search.comics.isEmpty()) continue

                // An author's search results can contain several works. Prefer the one whose title
                // is closest to the requested title, then fall back to the source order; an exact
                // translation of the same work may share no characters, so order alone cannot decide.
                val ranked = search.comics
                    .map { comic -> comic to bestTitleMatch(primary, aliases, comic.title).score }
                    .sortedByDescending { it.second }
                for ((comic, _) in ranked) {
                    if (budget.get() <= 0) return
                    var detail: ComicDetail? = null
                    if (!hasAuthor(comic.authors, anchor)) {
                        detail = fetchDetail(session, comic.key) ?: continue
                        if (!hasAuthor(detail.comic.authors, anchor)) continue
                    }
                    if (budget.getAndUpdate { if (it > 0) it - 1 else 0 } <= 0) return

                    val best = bestTitleMatch(primary, aliases, comic.title)
                    val candidate = ComicAvailabilityCandidate(
                        comic = comic,
                        titleScore = best.score,
                        match = best.match,
                        matchedAlias = best.alias,
                        authorAnchor = anchor.author,
                    )
                    val verified = verifyCandidate(session, candidate, detail)
                    if (verified.chapterState != ComicVerificationState.Verified) continue
                    store.addAuthorCandidate(key, verified)
                    return
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Author matching is an optional widening of the result set; a source that rejects the
            // query simply keeps its earlier search outcome.
        } finally {
            session.close()
        }
    }

    private suspend fun fetchDetail(session: Session, comicKey: ComicKey): ComicDetail? = try {
        when (val outcome = core.detail(session.comicKey(comicKey))) {
            is SourceOutcome.Success -> outcome.value
            is SourceOutcome.Failure -> null
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun hasAuthor(authors: List<String>, anchor: Anchor): Boolean =
        splitAuthors(authors).any { author ->
            val normalized = normalizePerson(author)
            normalized == anchor.normalized || normalized.contains(anchor.normalized)
        }

    private fun splitAuthors(values: List<String>): List<String> = values
        .flatMap { it.split(*AUTHOR_SEPARATORS) }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()

    private fun normalizePerson(value: String): String = TitleRelevance.normalizeTitle(value)

    // ---------------------------------------------------------------- session

    private class ScanFailure(val stage: CatalogProbeFailureStage) : Exception(stage.name)

    private inner class Session(
        val searchSourceId: SourceId,
        val realSourceId: SourceId,
        val probeId: SourceId?,
        private val runtime: SourceScriptRuntime?,
    ) {
        fun comicKey(realKey: ComicKey): ComicKey =
            realKey.copy(sourceId = searchSourceId)

        fun chapterKey(realKey: ChapterKey): ChapterKey =
            realKey.copy(comicKey = realKey.comicKey.copy(sourceId = searchSourceId))

        suspend fun close() {
            val probe = probeId ?: return
            withContext(NonCancellable) {
                try {
                    runtime?.unload(probe)
                } catch (_: Exception) {
                    // A missing isolate is already the desired state.
                }
                try {
                    sources.clearProbeState(probe)
                } catch (_: Exception) {
                    // Best-effort: the cookie registry is cleared at the end of the scan anyway.
                }
            }
        }
    }

    private suspend fun openSession(
        target: ScanTarget,
        probeIds: MutableSet<SourceId>,
    ): Session {
        val installed = target.installed
        if (installed != null && installed.enabled) {
            return Session(installed.sourceId, installed.sourceId, null, null)
        }
        val runtime = probeRuntime ?: throw ScanFailure(CatalogProbeFailureStage.RuntimeUnavailable)
        if (!runtime.isSupported()) throw ScanFailure(CatalogProbeFailureStage.RuntimeUnavailable)
        val sourcePackage = sources.packageForProbe(target.entry.scriptUrl)
            ?: throw ScanFailure(CatalogProbeFailureStage.PrepareSource)
        val probeId = SourceId("catalog-probe-${UUID.randomUUID()}")
        val installedResult = runtime.install(
            sourcePackage.copy(sourceId = probeId, declaredSourceId = sourcePackage.sourceId),
        )
        if (installedResult !is SourceInstallResult.Installed) {
            throw ScanFailure(CatalogProbeFailureStage.InstallSource)
        }
        probeIds += probeId
        return Session(probeId, sourcePackage.sourceId, probeId, runtime)
    }

    // ---------------------------------------------------------------- rows

    private class RowStore(
        initial: List<ComicAvailabilityRow>,
        private val onRow: (ComicAvailabilityRow) -> Unit,
    ) {
        private val lock = Any()
        private val rows = LinkedHashMap<String, ComicAvailabilityRow>()

        init {
            initial.forEach { rows[rowKey(it.source)] = it }
        }

        fun emitAll() {
            synchronized(lock) {
                rows.values.toList().forEach(onRow)
            }
        }

        fun snapshot(): List<ComicAvailabilityRow> = synchronized(lock) { rows.values.toList() }

        fun set(key: String, transform: (ComicAvailabilityRow) -> ComicAvailabilityRow) {
            synchronized(lock) {
                val current = rows[key] ?: return
                val updated = transform(current)
                rows[key] = updated
                onRow(updated)
            }
        }

        fun update(key: String, transform: (ComicAvailabilityRow) -> ComicAvailabilityRow) = set(key, transform)

        fun fail(key: String, stage: CatalogProbeFailureStage) {
            set(key) { row ->
                row.copy(
                    state = ComicAvailabilityState.Failed,
                    failureStage = stage,
                )
            }
        }

        fun addAuthorCandidate(key: String, candidate: ComicAvailabilityCandidate) {
            set(key) { row ->
                val existing = row.candidates.firstOrNull {
                    it.comic.key.remoteId == candidate.comic.key.remoteId
                }
                val merged = if (existing == null) {
                    candidate
                } else {
                    candidate.copy(
                        titleScore = maxOf(existing.titleScore, candidate.titleScore),
                        matchedAlias = candidate.matchedAlias ?: existing.matchedAlias,
                    )
                }
                val candidates = (row.candidates.filterNot {
                    it.comic.key.remoteId == candidate.comic.key.remoteId
                } + merged).sortedByDescending { it.authorAnchor != null }
                row.copy(
                    state = ComicAvailabilityState.Ready,
                    candidates = candidates,
                    resultQuality = ComicResultQuality.AuthorMatched,
                    totalResults = maxOf(row.totalResults, candidates.size),
                    hiddenResults = (maxOf(row.totalResults, candidates.size) - candidates.size).coerceAtLeast(0),
                )
            }
        }

        fun markTimedOut() {
            synchronized(lock) {
                rows.entries.forEach { entry ->
                    val row = entry.value
                    if (row.state == ComicAvailabilityState.Searching ||
                        row.state == ComicAvailabilityState.Verifying
                    ) {
                        val updated = row.copy(state = ComicAvailabilityState.TimedOut)
                        entry.setValue(updated)
                        onRow(updated)
                    }
                }
            }
        }
    }

    private companion object {
        const val SCAN_BUDGET_MILLIS = 120_000L
        const val OPEN_SESSION_TIMEOUT_MILLIS = 40_000L
        const val SEARCH_CALL_TIMEOUT_MILLIS = 12_000L
        const val SEARCH_TARGET_TIMEOUT_MILLIS = 40_000L
        const val VERIFY_CANDIDATE_TIMEOUT_MILLIS = 25_000L
        const val AUTHOR_PHASE_BUDGET_MILLIS = 30_000L
        const val AUTHOR_SEARCH_CALL_TIMEOUT_MILLIS = 10_000L

        const val SEARCH_CONCURRENCY = 3
        const val VERIFY_CONCURRENCY = 3
        const val AUTHOR_CONCURRENCY = 2

        const val CATALOG_SEARCH_PREVIEW_SIZE = 8
        const val MAX_ALIAS_SEARCHES_PER_SOURCE = 2
        const val MAX_RELEVANT_CANDIDATES = 8
        const val MAX_UNRELATED_SAMPLES = 3
        const val SMALL_UNRELATED_LIMIT = 3
        const val MAX_CHAPTER_ATTEMPTS = 2
        const val MAX_PAGE_ATTEMPTS = 2

        const val MAX_TOTAL_VERIFICATIONS = 12
        const val MAX_VERIFICATIONS_PER_SOURCE = 2
        const val MAX_ANCHORS = 2
        const val MAX_AUTHOR_TARGETS = 12
        const val MAX_AUTHOR_VERIFICATIONS = 4

        val AUTHOR_SEPARATORS = charArrayOf('/', '／', ',', '，', '、', ';', '；', '&', '＆', '|', '｜')
    }
}

private fun rowKey(entry: SourceCatalogEntry): String =
    "${entry.catalogLocation.orEmpty()}\u0000${entry.scriptUrl}"
