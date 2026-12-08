package dev.veneranative.feature.reader

import dev.veneranative.core.model.ChapterContent
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.PageProvider
import dev.veneranative.core.model.ChapterRef
import dev.veneranative.core.model.ComicPage
import dev.veneranative.core.model.RemoteChapterId
import dev.veneranative.core.model.RemoteComicId
import dev.veneranative.core.model.SourceId
import dev.veneranative.core.model.SplitPreferenceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val chapterKey = ChapterKey(
        comicKey = ComicKey(SourceId("test-source"), RemoteComicId("comic-1")),
        remoteId = RemoteChapterId("chapter-1"),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `waits for async resume then records the initial visible page`() = runTest(dispatcher) {
        val saved = kotlinx.coroutines.CompletableDeferred<Int>()
        val recorded = mutableListOf<Int>()
        val progress = object : dev.veneranative.core.model.ReaderProgress {
            override suspend fun resumePage() = saved.await()
            override fun record(content: ChapterContent, pageIndex: Int) { recorded += pageIndex }
        }
        val model = ReaderViewModel(chapterKey, FakePageProvider(8), progress = progress)
        runCurrent()
        assertEquals(ReaderStatus.Loading, model.state.value.status)
        saved.complete(4)
        advanceUntilIdle()
        assertEquals(4, model.state.value.currentPageIndex)
        assertEquals(listOf(4), recorded)
    }

    @Test
    fun `reports ready state with the first page after loading`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(chapterKey, FakePageProvider(pageCount = 5))
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(ReaderStatus.Ready, state.status)
        assertEquals(5, state.pageCount)
        assertEquals(1, state.currentPageNumber)
        assertEquals(ReadingDirection.Vertical, state.direction)
    }

    @Test
    fun `exposes the next chapter supplied with chapter content`() = runTest(dispatcher) {
        val next = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-2")))
        val prefetchedChapters = mutableListOf<ChapterRef>()
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) =
                ChapterContent("Chapter 1", FakePageProvider(1).loadChapter(chapter).pages, nextChapter = next)
            override suspend fun prefetchChapter(chapter: ChapterRef) { prefetchedChapters += chapter }
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        assertEquals(next, viewModel.state.value.nextChapter)
        assertEquals(listOf(next), prefetchedChapters)
    }

    @Test
    fun `next chapter pages append to the current reader canvas`() = runTest(dispatcher) {
        val next = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-2")))
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent =
                if (chapter == ChapterRef.Remote(chapterKey)) {
                    ChapterContent("Chapter 1", listOf(ComicPage(0, "page-1", 100, 100)), nextChapter = next)
                } else {
                    ChapterContent("Chapter 2", listOf(ComicPage(0, "page-2", 100, 100)))
                }
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.LoadNextChapter)
        advanceUntilIdle()

        assertEquals(listOf("page-1", "page-2"), viewModel.state.value.pages.map { it.imageRef })
        assertEquals(listOf(0, 1), viewModel.state.value.pages.map { it.index })
        assertEquals(0, viewModel.state.value.currentPageIndex)
        assertEquals("Chapter 1", viewModel.state.value.chapterTitle)
        assertEquals(next, viewModel.state.value.nextChapter)
    }

    @Test
    fun `scroll progress does not create or overwrite an explicit page jump`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent =
                ChapterContent("Chapter", List(3) { ComicPage(it, "page-$it", 100, 100) })
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.PageShown(1))
        assertEquals(1, viewModel.state.value.currentPageIndex)
        assertEquals(null, viewModel.state.value.pageJump)

        viewModel.onAction(ReaderAction.SeekPage(2))
        val jump = viewModel.state.value.pageJump
        assertEquals(2, jump?.index)
        viewModel.onAction(ReaderAction.PageShown(1))
        assertEquals(jump, viewModel.state.value.pageJump)
    }

    @Test
    fun `page numbers stay chapter local after another chapter is appended`() = runTest(dispatcher) {
        val next = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-2")))
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent =
                if (chapter == ChapterRef.Remote(chapterKey)) {
                    ChapterContent(
                        "Chapter 1", listOf(ComicPage(0, "current-0", 100, 100), ComicPage(1, "current-1", 100, 100)),
                        nextChapter = next,
                    )
                } else {
                    ChapterContent(
                        "Chapter 2", listOf(ComicPage(0, "next-0", 100, 100), ComicPage(1, "next-1", 100, 100),
                            ComicPage(2, "next-2", 100, 100)),
                    )
                }
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.LoadNextChapter)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(listOf(0..1, 2..4), state.chapterPageRanges)
        assertEquals(1, state.pageNumber(0))
        assertEquals(2, state.pageNumber(1))
        assertEquals(1, state.pageNumber(2))
        assertEquals(3, state.pageNumber(4))
    }

    @Test
    fun `quick chapter navigation loads the previous chapter and keeps pages on one canvas`() = runTest(dispatcher) {
        val previous = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-0")))
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent = when (chapter) {
                ChapterRef.Remote(chapterKey) -> ChapterContent(
                    "Chapter 1", listOf(ComicPage(0, "current-0", 100, 100), ComicPage(1, "current-1", 100, 100)),
                    previousChapter = previous,
                )
                previous -> ChapterContent(
                    "Chapter 0", listOf(ComicPage(0, "previous-0", 100, 100), ComicPage(1, "previous-1", 100, 100),
                        ComicPage(2, "previous-2", 100, 100)),
                )
                else -> error("Unexpected chapter $chapter")
            }
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.LoadPreviousChapter)
        advanceUntilIdle()

        assertEquals(listOf("previous-0", "previous-1", "previous-2", "current-0", "current-1"),
            viewModel.state.value.pages.map { it.imageRef })
        assertEquals(2, viewModel.state.value.currentPageIndex)
        assertEquals("Chapter 0", viewModel.state.value.chapterTitle)
        assertEquals(3, viewModel.state.value.currentChapterPageCount)
        assertEquals(3, viewModel.state.value.nextChapterStartIndex)

        viewModel.onAction(ReaderAction.SeekPage(0))
        assertEquals(0, viewModel.state.value.currentPageIndex)
        viewModel.onAction(ReaderAction.NavigateNextChapter)
        assertEquals(3, viewModel.state.value.currentPageIndex)
        assertEquals("Chapter 1", viewModel.state.value.chapterTitle)
    }

    @Test
    fun `automatic previous chapter loading preserves the visible page`() = runTest(dispatcher) {
        val previous = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-0")))
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent =
                if (chapter == ChapterRef.Remote(chapterKey)) {
                    ChapterContent(
                        "Chapter 1",
                        listOf(ComicPage(0, "current-0", 100, 100), ComicPage(1, "current-1", 100, 100)),
                        previousChapter = previous,
                    )
                } else {
                    ChapterContent("Chapter 0", listOf(ComicPage(0, "previous-0", 100, 100)))
                }
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()
        viewModel.onAction(ReaderAction.PageShown(0))

        viewModel.onAction(ReaderAction.AutoLoadPreviousChapter)
        advanceUntilIdle()

        assertEquals(listOf("previous-0", "current-0", "current-1"), viewModel.state.value.pages.map { it.imageRef })
        assertEquals(1, viewModel.state.value.currentPageIndex)
        assertEquals(1, viewModel.state.value.currentChapterStartIndex)
        assertEquals("Chapter 1", viewModel.state.value.chapterTitle)
    }

    @Test
    fun `reaching the end without a following chapter exposes an end page state`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(chapterKey, FakePageProvider(pageCount = 2))
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.LoadNextChapter)

        assertEquals(true, viewModel.state.value.endOfChaptersReached)
        viewModel.onAction(ReaderAction.PageShown(0))
        assertEquals(false, viewModel.state.value.endOfChaptersReached)
    }

    @Test
    fun `an unresolved chapter order is never reported as the last chapter`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent = ChapterContent(
                title = "Chapter 1",
                pages = List(2) { index -> ComicPage(index, "fake://page/$index", 1080, 1440) },
                neighborsResolved = false,
            )
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.LoadNextChapter)

        // A source can answer the page request while its chapter-order request is rate limited
        // (copy_manga refetches the whole comic for that). Reporting "已到最后一话" here would
        // invent an ending the source never sent.
        assertFalse(viewModel.state.value.endOfChaptersReached)
        assertTrue(viewModel.state.value.nextChapterUnknown)
    }

    @Test
    fun `failed next chapter remains on the same canvas and retry appends it`() = runTest(dispatcher) {
        val next = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-2")))
        var nextAttempts = 0
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent =
                if (chapter == ChapterRef.Remote(chapterKey)) {
                    ChapterContent("Chapter 1", listOf(ComicPage(0, "page-1", 100, 100)), nextChapter = next)
                } else {
                    nextAttempts++
                    if (nextAttempts == 1) throw java.io.IOException("temporary source failure")
                    ChapterContent("Chapter 2", listOf(ComicPage(0, "page-2", 100, 100)))
                }
        }
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.LoadNextChapter)
        advanceUntilIdle()
        assertEquals(true, viewModel.state.value.nextChapterLoadFailed)
        assertEquals(listOf("page-1"), viewModel.state.value.pages.map { it.imageRef })

        viewModel.onAction(ReaderAction.RetryNextChapter)
        advanceUntilIdle()

        assertEquals(false, viewModel.state.value.nextChapterLoadFailed)
        assertEquals(listOf("page-1", "page-2"), viewModel.state.value.pages.map { it.imageRef })
        assertEquals("Chapter 1", viewModel.state.value.chapterTitle)
    }

    @Test
    fun `visible page updates the page number`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(chapterKey, FakePageProvider(pageCount = 5))
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.PageShown(3))

        assertEquals(4, viewModel.state.value.currentPageNumber)
    }

    @Test
    fun `page index is clamped to the loaded range`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(chapterKey, FakePageProvider(pageCount = 5))
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.PageShown(99))

        assertEquals(5, viewModel.state.value.currentPageNumber)
    }

    @Test
    fun `prefetches three pages on each side of the visible page`() = runTest(dispatcher) {
        val provider = FakePageProvider(pageCount = 7)
        val viewModel = ReaderViewModel(chapterKey, provider, startPageIndex = 3)
        advanceUntilIdle()

        assertEquals((0..6).toList(), provider.prefetchedPages)
    }

    @Test
    fun `never prefetches the same page twice`() = runTest(dispatcher) {
        val provider = FakePageProvider(pageCount = 5)
        val viewModel = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.PageShown(2))
        viewModel.onAction(ReaderAction.PageShown(2))
        advanceUntilIdle()

        val prefetched = provider.prefetchedPages
        assertEquals(prefetched.distinct(), prefetched)
    }

    @Test
    fun `revisiting a local page resolves it again after it leaves the visible window`() = runTest(dispatcher) {
        val resolved = mutableListOf<Int>()
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent("Local", List(3) {
                dev.veneranative.core.model.ComicPage(it, "local://$it", 1080, 1440,
                    sizeState = dev.veneranative.core.model.PageSizeState.Pending)
            })
            override suspend fun resolve(page: dev.veneranative.core.model.ComicPage): dev.veneranative.core.model.ComicPage {
                resolved += page.index
                return page.copy(sizeState = dev.veneranative.core.model.PageSizeState.Ready)
            }
        }
        val chapter = ChapterRef.Local(dev.veneranative.core.model.LocalComicId("comic"),
            dev.veneranative.core.model.LocalChapterId("chapter"))
        val viewModel = ReaderViewModel(chapter, provider, prefetchRadius = 0)
        advanceUntilIdle()
        viewModel.onAction(ReaderAction.PageShown(1))
        advanceUntilIdle()
        viewModel.onAction(ReaderAction.PageShown(0))
        advanceUntilIdle()

        assertEquals(listOf(0, 1, 0), resolved)
        assertEquals(dev.veneranative.core.model.PageSizeState.Ready, viewModel.state.value.pages[0].sizeState)
    }

    @Test
    fun `provider failure becomes a domain failure state`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(chapterKey, FailingPageProvider())
        advanceUntilIdle()

        assertEquals(ReaderStatus.Failed, viewModel.state.value.status)
    }

    @Test fun `hung chapter exits loading and manual retry recovers`() = runTest(dispatcher) {
        var hung = true
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent {
                if (hung) kotlinx.coroutines.awaitCancellation()
                return ChapterContent("Fixture", listOf(ComicPage(0, "fixture://page", 100, 100)))
            }
        }
        val model = ReaderViewModel(ChapterRef.Remote(chapterKey), provider, chapterLoadTimeoutMillis = 100)
        advanceUntilIdle()
        assertEquals(ReaderStatus.Failed, model.state.value.status)
        hung = false
        model.onAction(ReaderAction.Retry)
        advanceUntilIdle()
        assertEquals(ReaderStatus.Ready, model.state.value.status)
    }

    @Test fun `hung next chapter fails visibly while current pages remain readable`() = runTest(dispatcher) {
        val next = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("next")))
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent {
                if (chapter == next) kotlinx.coroutines.awaitCancellation()
                return ChapterContent("Fixture", listOf(ComicPage(0, "fixture://page", 100, 100)), nextChapter = next)
            }
        }
        val model = ReaderViewModel(ChapterRef.Remote(chapterKey), provider, chapterLoadTimeoutMillis = 100)
        advanceUntilIdle()
        model.onAction(ReaderAction.LoadNextChapter)
        advanceUntilIdle()
        assertEquals(ReaderStatus.Ready, model.state.value.status)
        assertEquals(false, model.state.value.isLoadingNextChapter)
        assertEquals(true, model.state.value.nextChapterLoadFailed)
        assertEquals(1, model.state.value.pages.size)
    }

    @Test fun `hung page resolution stops after three attempts and exposes page retry`() = runTest(dispatcher) {
        var attempts = 0
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent("Fixture", listOf(
                ComicPage(0, "fixture://page", 100, 100, sizeState = dev.veneranative.core.model.PageSizeState.Pending),
            ))
            override suspend fun resolve(page: ComicPage): ComicPage {
                attempts++
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val model = ReaderViewModel(ChapterRef.Remote(chapterKey), provider, pageLoadTimeoutMillis = 100)
        advanceUntilIdle()
        assertEquals(3, attempts)
        assertEquals(dev.veneranative.core.model.PageSizeState.Failed, model.state.value.pages.single().sizeState)
    }

    @Test
    fun `retry after a failure loads the chapter`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(chapterKey, FakePageProvider(pageCount = 2))
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.Retry)
        advanceUntilIdle()

        assertEquals(ReaderStatus.Ready, viewModel.state.value.status)
        assertEquals(2, viewModel.state.value.pageCount)
    }

    @Test
    fun `direction change is reflected in state`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(chapterKey, FakePageProvider(pageCount = 3))
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.ChangeDirection(ReadingDirection.RightToLeft))

        assertEquals(ReadingDirection.RightToLeft, viewModel.state.value.direction)
    }

    @Test
    fun `only the neighbourhood resolves and a failed page keeps its index until retry`() = runTest(dispatcher) {
        val resolved = mutableListOf<Int>()
        var fail = true
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent("Chapter", List(20) {
                dev.veneranative.core.model.ComicPage(it, "https://image/$it", 1080, 1440,
                    sizeState = dev.veneranative.core.model.PageSizeState.Pending)
            })
            override suspend fun resolve(page: dev.veneranative.core.model.ComicPage): dev.veneranative.core.model.ComicPage {
                resolved += page.index
                if (page.index == 1 && fail) throw java.io.IOException("offline")
                return page.copy(sizeState = dev.veneranative.core.model.PageSizeState.Ready)
            }
        }
        val vm = ReaderViewModel(chapterKey, provider)
        advanceUntilIdle()

        // The neighbourhood is three pages on each side (S3-00K1), so pages 0..3 resolve from page 0.
        // Page 1 fails, so it is attempted three times in total before it is given up on.
        assertEquals(listOf(0, 1, 2, 3, 1, 1), resolved)
        assertEquals(20, vm.state.value.pageCount)
        assertEquals(dev.veneranative.core.model.PageSizeState.Failed, vm.state.value.pages[1].sizeState)
        fail = false
        vm.onAction(ReaderAction.RetryPage(1))
        advanceUntilIdle()
        assertEquals(dev.veneranative.core.model.PageSizeState.Ready, vm.state.value.pages[1].sizeState)
        assertEquals((0 until 20).toList(), vm.state.value.pages.map { it.index })
    }

    private class FailingPageProvider : PageProvider {
        override suspend fun loadChapter(chapter: ChapterRef): ChapterContent =
            throw IllegalStateException("provider unavailable")
    }

    private class AlwaysSplitPreference : SplitPreferenceRepository {
        override suspend fun isSplitEnabled(chapterRef: ChapterRef) = true
        override suspend fun setSplitEnabled(chapterRef: ChapterRef, enabled: Boolean) = Unit
        override suspend fun isPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int) = false
        override suspend fun setPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int, excluded: Boolean) = Unit
    }

    @Test
    fun `split enabled splits wide pages and records progress by source index`() = runTest(dispatcher) {
        val recorded = mutableListOf<Int>()
        val progress = object : dev.veneranative.core.model.ReaderProgress {
            override suspend fun resumePage() = 0
            override fun record(content: ChapterContent, pageIndex: Int) { recorded += pageIndex }
        }
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent(
                "Split",
                listOf(
                    ComicPage(0, "wide", 2000, 1400),
                    ComicPage(1, "portrait", 1000, 1400),
                ),
            )
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider,
            progress = progress, splitPreference = AlwaysSplitPreference(),
        )
        advanceUntilIdle()

        val pages = viewModel.state.value.pages
        assertEquals(3, pages.size)
        assertNotNull(pages[0].crop)
        assertNotNull(pages[1].crop)
        assertNull(pages[2].crop)
        assertEquals(listOf(0, 0, 1), pages.map { it.sourceIndex })
        assertEquals(listOf(0, 1, 2), pages.map { it.index })
        // Progress records the source index, not the doubled display index.
        assertEquals(listOf(0), recorded)
    }

    @Test
    fun `excluding a page can be undone and splits it again`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent(
                "Split", listOf(ComicPage(0, "wide", 2000, 1400), ComicPage(1, "wide-2", 2000, 1400)),
            )
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = perComicSplit(),
        )
        advanceUntilIdle()
        assertEquals(ReaderStatus.Ready, viewModel.state.value.status)
        assertEquals(4, viewModel.state.value.pages.size)

        viewModel.onAction(ReaderAction.SetPageSplit(0, split = false))
        advanceUntilIdle()

        // Excluding re-splits in place: the page collapses to one display page, still readable.
        assertEquals(ReaderStatus.Ready, viewModel.state.value.status)
        assertEquals(3, viewModel.state.value.pages.size)
        assertNull(viewModel.state.value.pages[0].crop)

        viewModel.onAction(ReaderAction.SetPageSplit(0, split = true))
        advanceUntilIdle()

        // The exclusion must round-trip: restoring the page splits it again instead of being a no-op.
        assertEquals(ReaderStatus.Ready, viewModel.state.value.status)
        assertEquals(4, viewModel.state.value.pages.size)
        assertNotNull(viewModel.state.value.pages[0].crop)
    }

    @Test
    fun `split intent is idempotent`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent(
                "Split", listOf(ComicPage(0, "wide", 2000, 1400), ComicPage(1, "wide-2", 2000, 1400)),
            )
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = perComicSplit(),
        )
        advanceUntilIdle()
        assertEquals(4, viewModel.state.value.pages.size)

        viewModel.onAction(ReaderAction.SetPageSplit(0, split = false))
        advanceUntilIdle()
        assertEquals(3, viewModel.state.value.pages.size)
        assertEquals(setOf(0), viewModel.state.value.excludedPages)

        // Repeating the same intent must not re-split or exclude the page twice.
        viewModel.onAction(ReaderAction.SetPageSplit(0, split = false))
        advanceUntilIdle()
        assertEquals(3, viewModel.state.value.pages.size)
        assertEquals(setOf(0), viewModel.state.value.excludedPages)
        assertNull(viewModel.state.value.pages[0].crop)

        viewModel.onAction(ReaderAction.SetPageSplit(0, split = true))
        advanceUntilIdle()
        assertEquals(4, viewModel.state.value.pages.size)
        assertEquals(emptySet<Int>(), viewModel.state.value.excludedPages)
        assertNotNull(viewModel.state.value.pages[0].crop)
    }

    @Test
    fun `split intent for a page outside the chapter is ignored`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent(
                "Split", listOf(ComicPage(0, "wide", 2000, 1400), ComicPage(1, "wide-2", 2000, 1400)),
            )
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = perComicSplit(),
        )
        advanceUntilIdle()
        val before = viewModel.state.value.pages.map { it.sourceIndex to it.crop }
        assertEquals(4, before.size)

        viewModel.onAction(ReaderAction.SetPageSplit(99, split = false))
        advanceUntilIdle()

        // An unknown source index is not part of this chapter, so nothing may change.
        assertEquals(before, viewModel.state.value.pages.map { it.sourceIndex to it.crop })
        assertEquals(emptySet<Int>(), viewModel.state.value.excludedPages)
    }

    @Test
    fun `excluded wide page stays unsplit`() = runTest(dispatcher) {
        val preference = object : SplitPreferenceRepository {
            override suspend fun isSplitEnabled(chapterRef: ChapterRef) = true
            override suspend fun setSplitEnabled(chapterRef: ChapterRef, enabled: Boolean) = Unit
            override suspend fun isPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int) = sourcePageIndex == 0
            override suspend fun setPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int, excluded: Boolean) = Unit
        }
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent(
                "Split", listOf(ComicPage(0, "wide", 2000, 1400), ComicPage(1, "wide-2", 2000, 1400)),
            )
        }
        val viewModel = ReaderViewModel(ChapterRef.Remote(chapterKey), provider, splitPreference = preference)
        advanceUntilIdle()

        val pages = viewModel.state.value.pages
        // Page 0 is excluded so stays one page; page 1 splits into two.
        assertEquals(3, pages.size)
        assertNull(pages[0].crop)
        assertNotNull(pages[1].crop)
        assertNotNull(pages[2].crop)
    }

    /** Splits the current test chapter only, so a prepended chapter keeps splitting off. */
    private fun currentChapterOnlySplit() = object : SplitPreferenceRepository {
        override suspend fun isSplitEnabled(chapterRef: ChapterRef) = chapterRef == ChapterRef.Remote(chapterKey)
        override suspend fun setSplitEnabled(chapterRef: ChapterRef, enabled: Boolean) = Unit
        override suspend fun isPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int) = false
        override suspend fun setPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int, excluded: Boolean) = Unit
    }

    @Test
    fun `preloading the previous chapter keeps the current chapter split`() = runTest(dispatcher) {
        val previous = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-0")))
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent = when (chapter) {
                ChapterRef.Remote(chapterKey) -> ChapterContent(
                    "Chapter 1",
                    listOf(ComicPage(0, "current-wide", 2000, 1400), ComicPage(1, "current-wide-2", 2000, 1400)),
                    previousChapter = previous,
                )
                else -> ChapterContent("Chapter 0", listOf(ComicPage(0, "previous-portrait", 1000, 1400)))
            }
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = currentChapterOnlySplit(),
        )
        advanceUntilIdle()
        assertEquals(4, viewModel.state.value.pages.size)

        viewModel.onAction(ReaderAction.PageShown(0))
        viewModel.onAction(ReaderAction.AutoLoadPreviousChapter)
        advanceUntilIdle()

        val state = viewModel.state.value
        // Scrolling to the top prepends the un-split previous chapter, but the four halves of the
        // current chapter must keep their crop so the split survives the prepend.
        assertEquals(
            listOf("previous-portrait", "current-wide", "current-wide", "current-wide-2", "current-wide-2"),
            state.pages.map { it.imageRef },
        )
        assertEquals(listOf(null, 0, 900, 0, 900), state.pages.map { it.crop?.leftPx })
        assertEquals(4, state.currentChapterPageCount)
        assertTrue(state.splitEnabled)
    }

    @Test
    fun `crossing chapters replays that chapter's split setting`() = runTest(dispatcher) {
        val previous = ChapterRef.Remote(chapterKey.copy(remoteId = RemoteChapterId("chapter-0")))
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent = when (chapter) {
                ChapterRef.Remote(chapterKey) -> ChapterContent(
                    "Chapter 1",
                    listOf(ComicPage(0, "current-wide", 2000, 1400)),
                    previousChapter = previous,
                )
                else -> ChapterContent("Chapter 0", listOf(ComicPage(0, "previous-portrait", 1000, 1400)))
            }
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = currentChapterOnlySplit(),
        )
        advanceUntilIdle()
        assertTrue(viewModel.state.value.splitEnabled)

        viewModel.onAction(ReaderAction.LoadPreviousChapter)
        advanceUntilIdle()
        // The previous chapter has splitting off, so the toggle has to follow the visible chapter.
        assertFalse(viewModel.state.value.splitEnabled)

        viewModel.onAction(ReaderAction.PageShown(1))
        assertTrue(viewModel.state.value.splitEnabled)
    }

    /** Split preference whose per-comic overlap and order are fixed by the test. */
    private fun perComicSplit(
        overlap: Float = dev.veneranative.core.model.PageSplit.DEFAULT_OVERLAP_FRACTION,
        rightToLeft: Boolean = false,
    ) = object : SplitPreferenceRepository {
        override suspend fun isSplitEnabled(chapterRef: ChapterRef) = true
        override suspend fun setSplitEnabled(chapterRef: ChapterRef, enabled: Boolean) = Unit
        override suspend fun isPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int) = false
        override suspend fun setPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int, excluded: Boolean) = Unit
        override suspend fun overlapFraction(comicRef: dev.veneranative.core.model.ComicRef) = overlap
        override suspend fun setOverlapFraction(comicRef: dev.veneranative.core.model.ComicRef, fraction: Float) = Unit
        override suspend fun isRightToLeft(comicRef: dev.veneranative.core.model.ComicRef) = rightToLeft
        override suspend fun setRightToLeft(comicRef: dev.veneranative.core.model.ComicRef, rightToLeft: Boolean) = Unit
    }

    /** Split preference that starts off, so a test can switch splitting on through the action. */
    private fun initiallyOffSplit() = object : SplitPreferenceRepository {
        var enabled = false
        override suspend fun isSplitEnabled(chapterRef: ChapterRef) = enabled
        override suspend fun setSplitEnabled(chapterRef: ChapterRef, enabled: Boolean) { this.enabled = enabled }
        override suspend fun isPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int) = false
        override suspend fun setPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int, excluded: Boolean) = Unit
    }

    /**
     * Chapter with two wide pages around a portrait one; sizes only become known on resolve.
     *
     * [resolveGate], when given, is awaited before any size is returned, so a test can look at the
     * state while the read is still in progress.
     */
    private fun sizedPagesProvider(
        failResolve: Boolean = false,
        resolveGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null,
    ) = object : PageProvider {
        override suspend fun loadChapter(chapterRef: ChapterRef) = ChapterContent(
            "Split",
            listOf(
                ComicPage(0, "wide", 1000, 1000, sizeState = dev.veneranative.core.model.PageSizeState.Pending),
                ComicPage(1, "portrait", 1000, 1000, sizeState = dev.veneranative.core.model.PageSizeState.Pending),
                ComicPage(2, "wide-2", 1000, 1000, sizeState = dev.veneranative.core.model.PageSizeState.Pending),
            ),
        )

        override suspend fun resolve(page: ComicPage): ComicPage {
            resolveGate?.await()
            return when {
                failResolve -> throw java.io.IOException("offline")
                page.index == 1 -> page.copy(widthPx = 1000, heightPx = 1400, sizeState = dev.veneranative.core.model.PageSizeState.Ready)
                else -> page.copy(widthPx = 2000, heightPx = 1400, sizeState = dev.veneranative.core.model.PageSizeState.Ready)
            }
        }
    }

    @Test
    fun `switching split on reports progress then counts the split pages`() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), sizedPagesProvider(resolveGate = gate), splitPreference = initiallyOffSplit(),
        )
        advanceUntilIdle()
        assertFalse(viewModel.state.value.splitEnabled)
        assertEquals(3, viewModel.state.value.pages.size)
        assertEquals(0, viewModel.state.value.splitPageCount)

        viewModel.onAction(ReaderAction.ToggleSplit)
        runCurrent()
        // The switch flips at once and the panel says dimensions are being read, instead of a
        // toggle that changes nothing on screen until the resolve finishes.
        assertTrue(viewModel.state.value.splitEnabled)
        assertTrue(viewModel.state.value.splitResolving)
        assertEquals(3, viewModel.state.value.pages.size)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.splitResolving)
        assertFalse(viewModel.state.value.splitResolveFailed)
        // Source pages 0 and 2 are double pages and each becomes two display pages.
        assertEquals(5, viewModel.state.value.pages.size)
        assertEquals(2, viewModel.state.value.splitPageCount)
    }

    @Test
    fun `splitting a chapter without double pages says so and keeps the pages`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapterRef: ChapterRef) = ChapterContent(
                "Portrait", List(3) { ComicPage(it, "p$it", 1000, 1400) },
            )
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = initiallyOffSplit(),
        )
        advanceUntilIdle()
        val before = viewModel.state.value.pages

        viewModel.onAction(ReaderAction.ToggleSplit)
        advanceUntilIdle()

        // This is the case that used to look like the toggle did nothing: the display list is
        // identical, so the count of zero is the only honest thing the panel can show.
        assertTrue(viewModel.state.value.splitEnabled)
        assertFalse(viewModel.state.value.splitResolving)
        assertEquals(0, viewModel.state.value.splitPageCount)
        assertEquals(before, viewModel.state.value.pages)
    }

    @Test
    fun `a failed size read ends resolving and keeps the pages un-split`() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey),
            sizedPagesProvider(failResolve = true, resolveGate = gate),
            splitPreference = initiallyOffSplit(),
        )
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.ToggleSplit)
        runCurrent()
        assertTrue(viewModel.state.value.splitResolving)

        gate.complete(Unit)
        advanceUntilIdle()
        // Every page keeps its placeholder size, so nothing qualifies as a double page. The busy
        // flag must still clear or the panel would show "identifying" forever.
        assertFalse(viewModel.state.value.splitResolving)
        assertEquals(3, viewModel.state.value.pages.size)
        assertEquals(0, viewModel.state.value.splitPageCount)
        assertEquals(3, viewModel.state.value.pages.map { it.sourceIndex }.distinct().size)
    }

    @Test
    fun `splitting lands on the first half in reading order`() = runTest(dispatcher) {
        // Left half first: after the rebuild the reader stands on the left half of source page 0.
        val leftFirst = ReaderViewModel(
            ChapterRef.Remote(chapterKey), sizedPagesProvider(), splitPreference = initiallyOffSplit(),
        )
        advanceUntilIdle()
        leftFirst.onAction(ReaderAction.ToggleSplit)
        advanceUntilIdle()
        val leftState = leftFirst.state.value
        assertEquals(0, leftState.currentPageIndex)
        assertEquals(0, leftState.pages[leftState.currentPageIndex].sourceIndex)
        assertEquals(0, leftState.pages[leftState.currentPageIndex].crop?.leftPx)
        assertEquals(listOf(0, 0, 1, 2, 2), leftState.pages.map { it.sourceIndex })
        assertEquals(2, leftState.splitPageCount)

        // Right half first: the anchor resolves to reading order, not to geometry, so the reader
        // stands on the right half even though it starts further along the source image.
        val rightFirst = ReaderViewModel(
            ChapterRef.Remote(chapterKey), sizedPagesProvider(), splitPreference = perComicSplit(rightToLeft = true),
        )
        advanceUntilIdle()
        val rightState = rightFirst.state.value
        assertEquals(0, rightState.currentPageIndex)
        assertEquals(0, rightState.pages[rightState.currentPageIndex].sourceIndex)
        assertEquals(900, rightState.pages[rightState.currentPageIndex].crop?.leftPx)
    }

    @Test
    fun `turning split off merges the halves back into one page`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), sizedPagesProvider(), splitPreference = initiallyOffSplit(),
        )
        advanceUntilIdle()
        viewModel.onAction(ReaderAction.ToggleSplit)
        advanceUntilIdle()
        assertEquals(5, viewModel.state.value.pages.size)
        // Stand on the second half of source page 0.
        viewModel.onAction(ReaderAction.PageShown(1))
        runCurrent()
        assertEquals(0, viewModel.state.value.pages[1].sourceIndex)
        val generationBefore = viewModel.state.value.pageJump?.generation

        viewModel.onAction(ReaderAction.ToggleSplit)
        runCurrent()

        val state = viewModel.state.value
        assertEquals(3, state.pages.size)
        assertFalse(state.splitEnabled)
        assertEquals(0, state.splitPageCount)
        // Both halves collapse into the single merged page, which the reader now stands on.
        assertEquals(0, state.currentPageIndex)
        assertEquals(0, state.pages[state.currentPageIndex].sourceIndex)
        assertEquals(emptyList<dev.veneranative.core.model.PageCrop>(), state.pages.map { it.crop }.filterNotNull())
        // A fresh jump re-anchors the viewport on the merged page.
        assertTrue((state.pageJump?.generation ?: 0L) > (generationBefore ?: 0L))
    }

    @Test
    fun `excluding and restoring one page moves the split count by one`() = runTest(dispatcher) {
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), sizedPagesProvider(), splitPreference = initiallyOffSplit(),
        )
        advanceUntilIdle()
        viewModel.onAction(ReaderAction.ToggleSplit)
        advanceUntilIdle()
        assertEquals(2, viewModel.state.value.splitPageCount)

        viewModel.onAction(ReaderAction.SetPageSplit(0, split = false))
        runCurrent()
        // Only source page 2 is still split, so the list is whole + portrait + two halves.
        assertEquals(1, viewModel.state.value.splitPageCount)
        assertEquals(setOf(0), viewModel.state.value.excludedPages)
        assertEquals(4, viewModel.state.value.pages.size)

        viewModel.onAction(ReaderAction.SetPageSplit(0, split = true))
        runCurrent()
        assertEquals(2, viewModel.state.value.splitPageCount)
        assertEquals(emptySet<Int>(), viewModel.state.value.excludedPages)
        assertEquals(5, viewModel.state.value.pages.size)
    }

    @Test
    fun `turning split off while sizes are still being read cancels the split`() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapterRef: ChapterRef) = ChapterContent(
                "Split", listOf(ComicPage(0, "wide", 1000, 1000, sizeState = dev.veneranative.core.model.PageSizeState.Pending)),
            )
            override suspend fun resolve(page: ComicPage): ComicPage {
                gate.await()
                return page.copy(widthPx = 2000, heightPx = 1400, sizeState = dev.veneranative.core.model.PageSizeState.Ready)
            }
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = initiallyOffSplit(),
        )
        advanceUntilIdle()

        viewModel.onAction(ReaderAction.ToggleSplit)
        runCurrent()
        assertTrue(viewModel.state.value.splitResolving)

        viewModel.onAction(ReaderAction.ToggleSplit)
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        // Without the cancel, the late resolve result would split pages the user asked to keep whole.
        assertFalse(viewModel.state.value.splitEnabled)
        assertFalse(viewModel.state.value.splitResolving)
        assertEquals(1, viewModel.state.value.pages.size)
        assertEquals(0, viewModel.state.value.splitPageCount)
    }

    @Test
    fun `right to left comic shows the right half first`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent(
                "Split", listOf(ComicPage(0, "wide", 2000, 1400)),
            )
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = perComicSplit(rightToLeft = true),
        )
        advanceUntilIdle()

        val state = viewModel.state.value
        // The right half starts at 45% of the width, so it is the page shown first.
        assertEquals(listOf(900, 0), state.pages.map { it.crop?.leftPx })
        assertTrue(state.splitRightToLeft)
    }

    @Test
    fun `saved overlap widens the shared gutter`() = runTest(dispatcher) {
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef) = ChapterContent(
                "Split", listOf(ComicPage(0, "wide", 2000, 1400)),
            )
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = perComicSplit(overlap = 0.1f),
        )
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(1200, state.pages[0].crop?.widthPx) // left half reaches 60%
        assertEquals(800, state.pages[1].crop?.leftPx) // right half starts at 40%
        assertEquals(0.1f, state.splitOverlapFraction, 1e-6f)
    }

    @Test
    fun `changing the gutter overlap resplits in place without reloading the chapter`() = runTest(dispatcher) {
        var loads = 0
        val savedOverlaps = mutableListOf<Float>()
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent {
                loads++
                return ChapterContent("Split", listOf(ComicPage(0, "wide", 2000, 1400)))
            }
        }
        val preference = object : SplitPreferenceRepository {
            override suspend fun isSplitEnabled(chapterRef: ChapterRef) = true
            override suspend fun setSplitEnabled(chapterRef: ChapterRef, enabled: Boolean) = Unit
            override suspend fun isPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int) = false
            override suspend fun setPageExcluded(chapterRef: ChapterRef, sourcePageIndex: Int, excluded: Boolean) = Unit
            override suspend fun setOverlapFraction(
                comicRef: dev.veneranative.core.model.ComicRef,
                fraction: Float,
            ) {
                savedOverlaps += fraction
            }
        }
        val viewModel = ReaderViewModel(ChapterRef.Remote(chapterKey), provider, splitPreference = preference)
        advanceUntilIdle()
        assertEquals(1, loads)
        assertEquals(listOf(0, 900), viewModel.state.value.pages.map { it.crop?.leftPx })

        viewModel.onAction(ReaderAction.SetSplitOverlap(0.1f))
        runCurrent()

        // Re-splitting is pure geometry over dimensions that are already known, so the reader must
        // never fall back to the loading screen and must never reload the chapter.
        assertEquals(ReaderStatus.Ready, viewModel.state.value.status)
        val pages = viewModel.state.value.pages
        assertEquals(1200, pages[0].crop?.widthPx)
        assertEquals(800, pages[1].crop?.leftPx)

        advanceUntilIdle()
        assertEquals(1, loads)
        assertEquals(listOf(0.1f), savedOverlaps)
    }

    @Test
    fun `changing the half order keeps the visible page without reloading`() = runTest(dispatcher) {
        var loads = 0
        val provider = object : PageProvider {
            override suspend fun loadChapter(chapter: ChapterRef): ChapterContent {
                loads++
                return ChapterContent(
                    "Split",
                    listOf(ComicPage(0, "wide", 2000, 1400), ComicPage(1, "wide-2", 2000, 1400)),
                )
            }
        }
        val viewModel = ReaderViewModel(
            ChapterRef.Remote(chapterKey), provider, splitPreference = perComicSplit(),
        )
        advanceUntilIdle()
        assertEquals(listOf(0, 900, 0, 900), viewModel.state.value.pages.map { it.crop?.leftPx })

        viewModel.onAction(ReaderAction.PageShown(2))
        viewModel.onAction(ReaderAction.SetSplitOrder(true))
        runCurrent()

        val state = viewModel.state.value
        assertEquals(ReaderStatus.Ready, state.status)
        assertEquals(listOf(900, 0, 900, 0), state.pages.map { it.crop?.leftPx })
        // The anchor follows the source page, so the reader stays on the same content.
        assertEquals(2, state.currentPageIndex)
        assertEquals(1, state.pages[state.currentPageIndex].sourceIndex)
        advanceUntilIdle()
        assertEquals(1, loads)
    }
}
