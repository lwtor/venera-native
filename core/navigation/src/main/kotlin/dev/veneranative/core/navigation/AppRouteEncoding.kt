package dev.veneranative.core.navigation

import dev.veneranative.core.model.TagNavigation
import dev.veneranative.core.model.ChapterRef
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.LocalComicId
import dev.veneranative.core.model.LocalChapterId
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.RemoteChapterId
import dev.veneranative.core.model.RemoteComicId
import dev.veneranative.core.model.SourceId

/**
 * A route as one string, so the assembly layer can keep navigation state across process death.
 *
 * Deliberately plain functions rather than a Compose `Saver`: this module holds the routing contract
 * and stays free of UI dependencies, and the app wraps these in whatever saver it needs.
 *
 * Ids come from source scripts and can contain any character, so `:` and `%` are escaped instead of
 * trusting separators to be unambiguous.
 */
fun AppRoute.encode(): String = when (this) {
    AppRoute.Home -> "home"
    AppRoute.Sources -> "sources"
    is AppRoute.SourceDiscovery -> "source-discovery:${catalogLocation.escape()}"
    AppRoute.SourceComicSearch -> "source-comic-search"
    is AppRoute.SourceSettings -> "source-settings:${sourceId?.value.escape()}"
    AppRoute.Library -> "library"
    AppRoute.ReadingHistory -> "reading-history"
    AppRoute.Downloads -> "downloads"
    AppRoute.Backup -> "backup"
    AppRoute.Profile -> "profile"
    AppRoute.About -> "about"
    is AppRoute.Explore -> "explore:${sourceId.escape()}"
    is AppRoute.Search -> "search:${sourceId.escape()}"
    is AppRoute.AuthorWorks -> "author:${origin.sourceId.value.escape()}:${origin.remoteId.value.escape()}:${author.escape()}:" +
        (if (target is TagNavigation.Search) { if (target.authorId == null) "search" else "author-search" } else "category") +
        ":${target.keyword.escape()}:${when (target) { is TagNavigation.Search -> target.authorId; is TagNavigation.Category -> target.param }.escape()}:${returnOrigin.encode().escape()}" +
        target.options.joinToString(separator = "", transform = { ":${it.escape()}" })
    is AppRoute.ComicDetails ->
        "comic:${comicKey.sourceId.value.escape()}:${comicKey.remoteId.value.escape()}:${title.escape()}:" +
            (backTo?.encode()?.escape() ?: "")

    is AppRoute.SourceSwitch ->
        "switch:${comicKey.sourceId.value.escape()}:${comicKey.remoteId.value.escape()}:${title.escape()}:" +
            (backTo?.encode()?.escape() ?: "")

    is AppRoute.Reader -> when (val ref = chapter) {
        is ChapterRef.Remote -> "reader:${ref.key.comicKey.sourceId.value.escape()}:" +
            "${ref.key.comicKey.remoteId.value.escape()}:${ref.key.remoteId.value.escape()}:" +
            (ref.group?.escape() ?: "")
        is ChapterRef.Local -> "reader:@local:${ref.comicId.value.escape()}:${ref.chapterId.value.escape()}"
    }
}

/** The route [encoded] describes, or null when it is not a route this app version understands. */
fun decodeAppRoute(encoded: String): AppRoute? {
    val parts = encoded.split(':')
    return when (parts.firstOrNull()) {
        "home" -> AppRoute.Home
        "sources" -> AppRoute.Sources
        "source-discovery" -> AppRoute.SourceDiscovery(
            parts.getOrNull(1)?.unescapeOrNull()?.takeIf(String::isNotEmpty)
        )
        "source-comic-search" -> AppRoute.SourceComicSearch
        "source-settings" -> AppRoute.SourceSettings(
            parts.getOrNull(1)?.unescapeOrNull()?.takeIf(String::isNotEmpty)?.let(::SourceId)
        )
        "library" -> AppRoute.Library
        "reading-history" -> AppRoute.ReadingHistory
        "downloads" -> AppRoute.Downloads
        "backup" -> AppRoute.Backup
        "profile" -> AppRoute.Profile
        "about" -> AppRoute.About
        "explore" -> parts.getOrNull(1)?.let { AppRoute.Explore(it.unescapeOrNull()) } ?: AppRoute.Explore(null)
        "search" -> parts.getOrNull(1)?.let { AppRoute.Search(it.unescapeOrNull()) } ?: AppRoute.Search(null)
        "author" -> {
            val source = parts.getOrNull(1)?.unescapeOrNull() ?: return null
            val comic = parts.getOrNull(2)?.unescapeOrNull() ?: return null
            val author = parts.getOrNull(3)?.unescapeOrNull() ?: return null
            val keyword = parts.getOrNull(5)?.unescapeOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val returnOrigin = parts.getOrNull(7)?.unescapeOrNull()?.let(::decodeAppRoute) ?: return null
            val options = parts.drop(8).map { it.unescapeOrNull().orEmpty() }
            val target = when (parts.getOrNull(4)) {
                "search" -> TagNavigation.Search(keyword, options)
                "author-search" -> TagNavigation.Search(keyword, options, parts.getOrNull(6)?.unescapeOrNull() ?: return null)
                "category" -> TagNavigation.Category(keyword, parts.getOrNull(6)?.unescapeOrNull(), options)
                else -> return null
            }
            AppRoute.AuthorWorks(ComicKey(SourceId(source), RemoteComicId(comic)), author, target, returnOrigin)
        }

        "comic" -> {
            val sourceId = parts.getOrNull(1)?.unescapeOrNull()
            val comicId = parts.getOrNull(2)?.unescapeOrNull()
            if (sourceId.isNullOrEmpty() || comicId.isNullOrEmpty()) {
                null
            } else {
                AppRoute.ComicDetails(
                    ComicKey(SourceId(sourceId), RemoteComicId(comicId)),
                    parts.getOrNull(3)?.unescapeOrNull(),
                    // Absent in links written before details carried their own back target.
                    parts.getOrNull(4)?.unescapeOrNull()?.let(::decodeAppRoute),
                )
            }
        }

        "switch" -> {
            val sourceId = parts.getOrNull(1)?.unescapeOrNull()
            val comicId = parts.getOrNull(2)?.unescapeOrNull()
            if (sourceId.isNullOrEmpty() || comicId.isNullOrEmpty()) {
                null
            } else {
                AppRoute.SourceSwitch(
                    ComicKey(SourceId(sourceId), RemoteComicId(comicId)),
                    parts.getOrNull(3)?.unescapeOrNull(),
                    parts.getOrNull(4)?.unescapeOrNull()?.let(::decodeAppRoute),
                )
            }
        }

        "reader" -> {
            if (parts.getOrNull(1) == "@local") {
                val comicId = parts.getOrNull(2)?.unescapeOrNull()
                val chapterId = parts.getOrNull(3)?.unescapeOrNull()
                return if (comicId.isNullOrEmpty() || chapterId.isNullOrEmpty()) null
                else AppRoute.Reader(ChapterRef.Local(LocalComicId(comicId), LocalChapterId(chapterId)))
            }
            val sourceId = parts.getOrNull(1)?.unescapeOrNull()
            val comicId = parts.getOrNull(2)?.unescapeOrNull()
            val chapterId = parts.getOrNull(3)?.unescapeOrNull()
            if (sourceId.isNullOrEmpty() || comicId.isNullOrEmpty() || chapterId.isNullOrEmpty()) {
                null
            } else {
                AppRoute.Reader(
                    ChapterRef.Remote(ChapterKey(
                        comicKey = ComicKey(SourceId(sourceId), RemoteComicId(comicId)),
                        remoteId = RemoteChapterId(chapterId),
                    ), parts.getOrNull(4)?.unescapeOrNull()),
                )
            }
        }

        else -> null
    }
}

private fun String?.escape(): String = this.orEmpty()
    .replace("%", "%25")
    .replace(":", "%3A")

/** Null for an escaped segment that is empty, so "no source selected" stays distinguishable. */
private fun String.unescapeOrNull(): String? = takeIf(String::isNotEmpty)
    ?.replace("%3A", ":")
    ?.replace("%25", "%")
