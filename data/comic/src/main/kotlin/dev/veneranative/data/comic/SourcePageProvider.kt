package dev.veneranative.data.comic

import dev.veneranative.core.model.Chapter
import dev.veneranative.core.model.ChapterContent
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.ChapterRef
import dev.veneranative.core.model.ComicPage
import dev.veneranative.core.model.PageImageSizer
import dev.veneranative.core.model.PageProvider
import dev.veneranative.core.model.SourceId
import dev.veneranative.core.model.SourcePage
import dev.veneranative.source.api.SourceOutcome
import dev.veneranative.source.api.SourceRuntimeError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Loads chapter references immediately; dimensions and image bytes are resolved per visible page. */
class SourcePageProvider(
    private val catalog: ComicCatalog,
    private val sizer: PageImageSizer,
    /** Display title of a chapter; the remote id is used when the caller has nothing better. */
    private val chapterTitle: suspend (ChapterKey) -> String = { chapter -> chapter.remoteId.value },
    /** Application-owned scope keeps chapter warm-up alive when the current reader route leaves. */
    private val prefetchScope: CoroutineScope? = null,
    /**
     * Re-authenticates a source with credentials the user already saved.
     *
     * Returns true only when login succeeded. The callback belongs to the assembly layer because
     * only it can reach both the reader path and the source repository.
     */
    private val relogin: (suspend (SourceId) -> Boolean)? = null,
    private val reloginCooldownMillis: Long = DEFAULT_RELOGIN_COOLDOWN_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) : PageProvider {

    private val chapterLoadMutex = Mutex()
    private val reloginMutex = Mutex()
    private val lastReloginAttempts = mutableMapOf<SourceId, Long>()
    private var prefetchedChapter: Pair<ChapterRef.Remote, ChapterContent>? = null

    override suspend fun loadChapter(chapter: ChapterRef): ChapterContent {
        val ref = chapter as? ChapterRef.Remote ?: throw IllegalArgumentException("Source provider only accepts remote chapters")
        return chapterLoadMutex.withLock {
            prefetchedChapter?.takeIf { it.first == ref }?.second?.also { prefetchedChapter = null }
                ?: loadChapterFromSource(ref)
        }
    }

    override suspend fun prefetchChapter(chapter: ChapterRef) {
        val ref = chapter as? ChapterRef.Remote ?: return
        val scope = prefetchScope
        if (scope != null) {
            scope.launch { runCatching { prefetchChapterNow(ref) } }
            return
        }
        prefetchChapterNow(ref)
    }

    private suspend fun prefetchChapterNow(ref: ChapterRef.Remote) {
        val content = chapterLoadMutex.withLock {
            if (prefetchedChapter?.first == ref) return
            val loaded = withTimeoutOrNull(120_000L) { loadChapterFromSource(ref) } ?: return
            prefetchedChapter = ref to loaded
            loaded
        }
        // Image warm-up must not hold the chapter lock and delay a foreground next-chapter load.
        val firstPage = content.pages.firstOrNull() ?: return
        val warmed = try {
            withTimeoutOrNull(30_000L) {
                content.copy(pages = listOf(resolve(firstPage)) + content.pages.drop(1))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        chapterLoadMutex.withLock {
            if (prefetchedChapter?.first == ref && warmed != null) prefetchedChapter = ref to warmed
        }
    }

    private suspend fun loadChapterFromSource(ref: ChapterRef.Remote): ChapterContent {
        val key = ref.key
        val references = loadPageReferences(key)
        if (references.isEmpty()) throw IllegalStateException("Source returned no pages")
        val pages = references.mapIndexed { index, reference ->
            ComicPage(
                index = index,
                imageRef = reference.imageRef,
                widthPx = 1080,
                heightPx = 1440,
                sourceId = key.comicKey.sourceId,
                sizeState = dev.veneranative.core.model.PageSizeState.Pending,
                imageHeaders = reference.headers,
                reverseHorizontalBands = reference.reverseHorizontalBands,
            )
        }
        // Pages are the payload; comic metadata is a bonus. Some sources answer the page request
        // and the chapter-order request through different calls, and the order one is far more
        // fragile — copy_manga rebuilds its chapter list by re-fetching the comic plus every
        // chapter group, so its rate limiter rejects that call while single-chapter reads still
        // succeed. Escalating such a failure would throw away a chapter that already loaded.
        var neighborsResolved = true
        val detail = try {
            sourceValue { catalog.detail(key.comicKey) }
        } catch (_: SourceLoadException) {
            neighborsResolved = false
            null
        }
        val chapterList = detail?.chapters?.let { chapters ->
            ref.group?.let { selectedGroup -> chapters.filter { it.group == selectedGroup } } ?: chapters
        }.orEmpty()
        val chapterIndex = chapterList.indexOfFirst { it.key == key }
        // A detail call that answers but does not list this chapter (another version group, a
        // truncated list) says nothing about the neighbours either.
        if (detail != null && chapterIndex < 0) neighborsResolved = false
        return ChapterContent(
            title = chapterList.firstOrNull { it.key == key }?.title ?: chapterTitle(key),
            pages = pages, comicTitle = detail?.comic?.title, coverUrl = detail?.comic?.coverUrl,
            nextChapter = chapterList.getOrNull(chapterIndex + 1)?.takeIf { chapterIndex >= 0 }?.toChapterRef(),
            previousChapter = chapterList.getOrNull(chapterIndex - 1)?.takeIf { chapterIndex > 0 }?.toChapterRef(),
            neighborsResolved = neighborsResolved,
        )
    }

    /**
     * A source whose session expired answers the page call with "login required" instead of a
     * transport error. When the user previously saved credentials, the reader can recover without
     * sending them back through the settings screen: log in once and retry the same call.
     */
    private suspend fun loadPageReferences(key: ChapterKey): List<SourcePage> {
        return try {
            sourceValue { catalog.pages(key) }
        } catch (failure: SourceLoadException) {
            if (!failure.isLoginRequired() || !reloginWithSavedCredentials(key.comicKey.sourceId)) {
                throw failure
            }
            sourceValue { catalog.pages(key) }
        }
    }

    private suspend fun reloginWithSavedCredentials(sourceId: SourceId): Boolean {
        val relogin = relogin ?: return false
        return reloginMutex.withLock {
            val now = clock()
            val lastAttempt = lastReloginAttempts[sourceId]
            if (lastAttempt != null && now - lastAttempt < reloginCooldownMillis) return@withLock false
            lastReloginAttempts[sourceId] = now
            try {
                relogin(sourceId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }

    /** Source Core owns retries and recovery; this layer only maps the final outcome. */
    private suspend fun <T> sourceValue(call: suspend () -> SourceOutcome<T>): T {
        return when (val outcome = call()) {
            is SourceOutcome.Success -> outcome.value
            is SourceOutcome.Failure -> throw SourceLoadException(outcome.error)
        }
    }

    suspend fun loadChapter(chapter: ChapterKey): ChapterContent = loadChapter(ChapterRef.Remote(chapter))

    override suspend fun resolve(page: ComicPage): ComicPage {
        val sourceId = requireNotNull(page.sourceId)
        val size = sizer.sizeOf(page.imageRef, sourceId, page.imageHeaders)
            ?: throw java.io.IOException("Page image unavailable")
        return page.copy(widthPx = size.widthPx, heightPx = size.heightPx,
            sizeState = dev.veneranative.core.model.PageSizeState.Ready)
    }

    override suspend fun prefetch(page: ComicPage) { resolve(page) }

    private companion object {
        const val DEFAULT_RELOGIN_COOLDOWN_MILLIS = 30_000L
    }
}

/**
 * Source scripts signal this condition by throwing a localized string, so the reader has to
 * recognize the wording rather than a typed error. Only a thrown script message is matched;
 * transport and engine failures never trigger a login.
 */
private val LOGIN_REQUIRED_MARKERS = listOf(
    "需要登录", "需要登陆", "请先登录", "请先登陆", "请登录", "请登陆",
    "登录后阅读", "登录后查看", "未登录", "登录已失效", "登录已过期",
    "login required", "log in required", "login needed", "not logged in",
    "please log in", "please login", "session expired", "unauthorized",
)

private fun SourceLoadException.isLoginRequired(): Boolean {
    val message = (error as? SourceRuntimeError.ScriptExecution)?.message ?: return false
    return LOGIN_REQUIRED_MARKERS.any { marker -> message.contains(marker, ignoreCase = true) }
}

private fun Chapter.toChapterRef(): ChapterRef.Remote = ChapterRef.Remote(key, group)
