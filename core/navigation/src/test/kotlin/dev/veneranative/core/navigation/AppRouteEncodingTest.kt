package dev.veneranative.core.navigation

import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.RemoteChapterId
import dev.veneranative.core.model.RemoteComicId
import dev.veneranative.core.model.SourceId
import dev.veneranative.core.model.ChapterRef
import dev.veneranative.core.model.LocalChapterId
import dev.veneranative.core.model.LocalComicId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Routes carry ids that come from source scripts, so the encoding has to survive the characters a
 * naive `split(':')` would break on.
 */
class AppRouteEncodingTest {

    private val routes = listOf(
        AppRoute.Home,
        AppRoute.Sources,
        AppRoute.SourceDiscovery(),
        AppRoute.SourceDiscovery("https://cdn.example/catalog/index.json"),
        AppRoute.SourceDiscovery("https://cdn.example/catalog/id:with:colons.json"),
        AppRoute.SourceComicSearch,
        AppRoute.SourceSettings(SourceId("demo")),
        AppRoute.SourceSettings(SourceId("id:with:colons")),
        AppRoute.SourceSettings(null),
        AppRoute.Library,
        AppRoute.ReadingHistory,
        AppRoute.Downloads,
        AppRoute.Profile,
        AppRoute.About,
        AppRoute.Backup,
        AppRoute.Explore(null),
        AppRoute.Search(null),
        AppRoute.Explore("manga_dex"),
        AppRoute.Search("manga_dex"),
        AppRoute.ComicDetails(comicKey("manga_dex", "a1b2c3")),
        AppRoute.ComicDetails(comicKey("manga_dex", "id:with:colons")),
        AppRoute.ComicDetails(comicKey("manga_dex", "100%25")),
        AppRoute.ComicDetails(comicKey("manga_dex", "a1b2c3"), title = "葬送的芙莉莲: 第1卷 100%"),
        AppRoute.SourceSwitch(comicKey("manga_dex", "a1b2c3")),
        AppRoute.SourceSwitch(comicKey("manga_dex", "id:with:colons"), title = "葬送的芙莉莲: 第1卷 100%"),
        AppRoute.ComicDetails(
            comicKey("copy_manga", "42"),
            title = "作品",
            backTo = AppRoute.SourceSwitch(comicKey("manga_dex", "a1b2c3"), title = "作品"),
        ),
        AppRoute.Reader(
            ChapterRef.Remote(ChapterKey(
                comicKey = comicKey("manga_dex", "a1b2c3"),
                remoteId = RemoteChapterId("chapter:1"),
            ), group = "版本:繁中"),
        ),
        AppRoute.Reader(
            ChapterRef.Local(LocalComicId("local-comic"), LocalChapterId("local-chapter")),
        ),
    )

    @Test
    fun `every route survives a round trip`() {
        routes.forEach { route ->
            assertEquals(route, decodeAppRoute(route.encode()))
        }
    }

    @Test
    fun `an unknown route decodes to nothing instead of guessing`() {
        assertNull(decodeAppRoute("comic:only-one-part"))
        assertNull(decodeAppRoute("reader:source:comic"))
        assertNull(decodeAppRoute("something-else"))
        assertNull(decodeAppRoute(""))
    }

    @Test
    fun `the library route encodes to its own string`() {
        assertEquals("library", AppRoute.Library.encode())
        assertEquals(AppRoute.Library, decodeAppRoute("library"))
        assertEquals("downloads", AppRoute.Downloads.encode())
        assertEquals(AppRoute.Downloads, decodeAppRoute("downloads"))
        assertEquals("reading-history", AppRoute.ReadingHistory.encode())
        assertEquals(AppRoute.ReadingHistory, decodeAppRoute("reading-history"))
    }

    @Test
    fun `no source selected stays distinguishable from a source named empty`() {
        assertEquals(AppRoute.Explore(null), decodeAppRoute("explore:"))
        assertEquals(AppRoute.SourceSettings(null), decodeAppRoute("source-settings:"))
        assertEquals(AppRoute.SourceDiscovery(), decodeAppRoute("source-discovery:"))
    }

    @Test
    fun `discovery keeps the catalog address it was opened with`() {
        val location = "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json"
        assertEquals(
            "source-discovery:https%3A//cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json",
            AppRoute.SourceDiscovery(location).encode(),
        )
        assertEquals(
            AppRoute.SourceDiscovery(location),
            decodeAppRoute(AppRoute.SourceDiscovery(location).encode()),
        )
    }

    @Test
    fun `a settings page carries the source id through the encoding`() {
        assertEquals("source-settings:manga_dex", AppRoute.SourceSettings(SourceId("manga_dex")).encode())
        assertEquals(
            AppRoute.SourceSettings(SourceId("id:with:colons")),
            decodeAppRoute(AppRoute.SourceSettings(SourceId("id:with:colons")).encode()),
        )
    }

    @Test
    fun `a details route without a title still decodes, so older links keep working`() {
        assertEquals(
            AppRoute.ComicDetails(comicKey("manga_dex", "a1b2c3")),
            decodeAppRoute("comic:manga_dex:a1b2c3"),
        )
    }

    @Test
    fun `a switch page decodes with the comic it is leaving and the page it returns to`() {
        assertEquals(
            AppRoute.SourceSwitch(comicKey("manga_dex", "a1b2c3"), title = "作品", backTo = AppRoute.Home),
            decodeAppRoute("switch:manga_dex:a1b2c3:作品:home"),
        )
        assertEquals(
            AppRoute.SourceSwitch(comicKey("manga_dex", "a1b2c3")),
            decodeAppRoute("switch:manga_dex:a1b2c3"),
        )
        assertNull(decodeAppRoute("switch:manga_dex"))
    }

    private fun comicKey(source: String, comic: String) =
        ComicKey(SourceId(source), RemoteComicId(comic))
}
