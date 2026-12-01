package dev.veneranative.feature.sources

import dev.veneranative.core.model.SourceId
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.comic.CatalogComicMatch

/** Intents of the sources screen. */
sealed interface SourcesAction {
    data class InstallLocationChanged(val value: String) : SourcesAction

    data object Install : SourcesAction

    data class SetEnabled(val sourceId: SourceId, val enabled: Boolean) : SourcesAction

    data class ReorderSources(val sourceIds: List<SourceId>) : SourcesAction

    data class Uninstall(val sourceId: SourceId) : SourcesAction

    data object Retry : SourcesAction

    /** Reloads the installed list when a page becomes visible again, without flashing a loader. */
    data object RefreshInstalled : SourcesAction

    /**
     * Reloads the catalog list saved elsewhere, so update detection and the comic scan follow
     * catalogs added or removed in another route. Ignored once this ViewModel edits its own list.
     */
    data object SyncCatalog : SourcesAction

    data object DismissMessage : SourcesAction

    /** Adds a catalog and starts loading it; an existing location is refreshed instead. */
    data class AddCatalog(val location: String) : SourcesAction

    /** Removes a catalog from discovery. Installed sources are not touched. */
    data class RemoveCatalog(val location: String) : SourcesAction

    /** Reloads one catalog while keeping its last good entries visible. */
    data class RefreshCatalogLocation(val location: String) : SourcesAction

    /** Reloads every added catalog. */
    data object RefreshCatalog : SourcesAction

    data class InstallCatalogEntry(val entry: SourceCatalogEntry) : SourcesAction
    data class DismissCatalogInstallError(val scriptUrl: String) : SourcesAction
    data object UpdateAllOutdated : SourcesAction
    data class UpdateSource(val sourceId: SourceId) : SourcesAction
    data class DismissSourceError(val sourceId: SourceId) : SourcesAction

    data class ComicQueryChanged(val query: String) : SourcesAction
    data class ComicAliasesChanged(val aliases: String) : SourcesAction
    data object SearchCatalogForComic : SourcesAction
    data object EditCatalogComicSearch : SourcesAction
    data object CancelCatalogComicSearch : SourcesAction
    data class InstallComicMatch(val match: CatalogComicMatch) : SourcesAction

    data class OpenConfiguration(val sourceId: SourceId) : SourcesAction
    data object CloseConfiguration : SourcesAction

    /**
     * One setting changed. The screen never batches values into an explicit "save": every edit is
     * applied on its own, and the ViewModel coalesces rapid changes into a single write.
     */
    data class SetSettingValue(val sourceId: SourceId, val key: String, val json: String) : SourcesAction
    data class InvokeSettingCallback(val sourceId: SourceId, val key: String) : SourcesAction
    data class Login(val sourceId: SourceId, val account: String, val password: String) : SourcesAction
    data class Relogin(val sourceId: SourceId) : SourcesAction
    data class CheckLogin(val sourceId: SourceId) : SourcesAction
    data class Logout(val sourceId: SourceId) : SourcesAction
}
