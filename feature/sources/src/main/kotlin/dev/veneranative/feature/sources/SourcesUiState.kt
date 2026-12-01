package dev.veneranative.feature.sources

import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.SourceId
import dev.veneranative.core.model.InstalledSourceConfiguration
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceCatalogFailure
import dev.veneranative.data.comic.ComicAvailabilityRow
import dev.veneranative.data.comic.ComicAvailabilityState
import dev.veneranative.data.comic.ComicScanPhase
import java.net.URI

/** One added catalog and everything the last load knows about it. */
data class SourceCatalogUiState(
    val location: String,
    val status: CatalogStatus = CatalogStatus.Idle,
    /** Why the last load failed; kept while stale entries remain readable. */
    val failure: SourceCatalogFailure? = null,
    val entries: List<SourceCatalogEntry> = emptyList(),
) {
    val displayName: String get() = catalogDisplayName(location)

    val isReady: Boolean get() = status == CatalogStatus.Ready
}

/** Everything the sources screen needs to render, including its own empty state. */
data class SourcesUiState(
    val status: SourcesStatus = SourcesStatus.Loading,
    val sources: List<InstalledSource> = emptyList(),
    /** Product copy for the last failure; never a lower layer's wording. */
    val message: String? = null,
    /** Location the user typed, kept in state so a failed install does not clear it. */
    val installLocation: String = "",
    val installing: Boolean = false,
    /** Sources with a pending enable/disable or uninstall. */
    val busySourceIds: Set<SourceId> = emptySet(),
    /** Sources whose catalog update is running. Kept apart from [installing] so one update never locks the page. */
    val updatingSourceIds: Set<SourceId> = emptySet(),
    val updatingAll: Boolean = false,
    /** Catalog entries whose install is running, keyed by script URL; only that row is busy. */
    val installingCatalogUrls: Set<String> = emptySet(),
    /** Catalog install failures, keyed by script URL, so the failing row can explain itself. */
    val catalogInstallErrors: Map<String, String> = emptyMap(),
    /** Per-row update/enable failures, shown under the source they belong to. */
    val sourceErrors: Map<SourceId, String> = emptyMap(),
    /** Added catalogs in display order; every entry comes from one of them. */
    val catalogs: List<SourceCatalogUiState> = emptyList(),
    /**
     * False until the saved catalog list has been read. An empty list before that point means
     * "not known yet", not "the user removed every catalog".
     */
    val catalogListLoaded: Boolean = false,
    val comicQuery: String = "",
    val comicAliases: String = "",
    /** True once the user touched the alias field, so remembered aliases are no longer merged. */
    val comicAliasesEdited: Boolean = false,
    /** Aliases stored for the current title; used when the user leaves the alias field untouched. */
    val comicAliasMemory: List<String> = emptyList(),
    val comicSearchRows: List<ComicAvailabilityRow> = emptyList(),
    val comicSearchLoading: Boolean = false,
    val comicSearchPerformed: Boolean = false,
    val comicScanPhase: ComicScanPhase? = null,
    val comicScanTimedOut: Boolean = false,
    val comicAuthorSearchIncomplete: Boolean = false,
    val comicScanAnchors: List<String> = emptyList(),
    val configuration: InstalledSourceConfiguration? = null,
    val configurationLoading: Boolean = false,
    val accountActionInProgress: Boolean = false,
    val loginCheckOutcome: dev.veneranative.data.source.SourceLoginCheckOutcome? = null,
    val loginCheckOutcomes: Map<SourceId, dev.veneranative.data.source.SourceLoginCheckOutcome> = emptyMap(),
    val loginCheckInProgressSourceIds: Set<SourceId> = emptySet(),
    val manualLoginCheckSourceIds: Set<SourceId> = emptySet(),
    val settingsSaving: Boolean = false,
    /** Copy for a settings write that failed, shown inside the source it belongs to. */
    val settingsMessage: String? = null,
) {
    val isEmpty: Boolean get() = status == SourcesStatus.Ready && sources.isEmpty()

    val canInstall: Boolean get() = installLocation.isNotBlank() && !installing

    /** Every entry from every catalog, in catalog order. */
    val catalogEntries: List<SourceCatalogEntry> get() = catalogs.flatMap { it.entries }

    val catalogEntryCount: Int get() = catalogs.sumOf { it.entries.size }

    val failedCatalogCount: Int get() = catalogs.count { it.status == CatalogStatus.Failed }

    val loadingCatalogCount: Int get() = catalogs.count { it.status == CatalogStatus.Loading }

    /**
     * Aggregate status used by screens that only need to know whether any catalog can answer.
     * A failed catalog never hides entries another catalog already loaded.
     */
    val catalogStatus: CatalogStatus
        get() = when {
            !catalogListLoaded -> CatalogStatus.Loading
            catalogs.any { it.status == CatalogStatus.Ready } -> CatalogStatus.Ready
            catalogs.any { it.status == CatalogStatus.Loading } -> CatalogStatus.Loading
            catalogs.isNotEmpty() -> CatalogStatus.Failed
            else -> CatalogStatus.Idle
        }

    fun installedSourceFor(entry: SourceCatalogEntry): InstalledSource? = sources.firstOrNull { source ->
        if (entry.key != null) entry.key == source.sourceId.value else entry.scriptUrl == source.origin
    }

    /**
     * A newer version in the catalog the source was installed from.
     *
     * Searching every loaded catalog is what keeps update detection working for sources that were
     * installed before the user added or removed another catalog. A newer copy in a *different*
     * catalog is not an update: it would change the source identity, so it is offered as a switch.
     */
    fun catalogUpdateFor(source: InstalledSource): SourceCatalogEntry? {
        val catalogLocation = source.catalogLocation ?: return null
        return catalogEntries.firstOrNull { entry ->
            entry.catalogLocation == catalogLocation &&
                entry.matches(source) &&
                entry.version != null && entry.version != source.version
        }
    }

    fun isFromDifferentCatalog(entry: SourceCatalogEntry): Boolean {
        val installedCatalog = installedSourceFor(entry)?.catalogLocation ?: return false
        return entry.catalogLocation != null && installedCatalog != entry.catalogLocation
    }

    val catalogUpdateCount: Int get() = sources.count { catalogUpdateFor(it) != null }

    val loginBrokenCount: Int get() = sources.count {
        val outcome = loginCheckOutcomes[it.sourceId]
        outcome == dev.veneranative.data.source.SourceLoginCheckOutcome.Invalid ||
            outcome == dev.veneranative.data.source.SourceLoginCheckOutcome.Failed
    }

    val enabledCount: Int get() = sources.count { it.enabled }

    fun isBusy(sourceId: SourceId): Boolean =
        sourceId in busySourceIds || sourceId in updatingSourceIds

    val comicReadableSourceCount: Int
        get() = comicSearchRows.count { it.readableCandidates.isNotEmpty() }

    val comicCompletedSourceCount: Int
        get() = comicSearchRows.count {
            it.state != ComicAvailabilityState.Searching &&
                it.state != ComicAvailabilityState.Verifying
        }
}

enum class CatalogStatus { Idle, Loading, Ready, Failed }

enum class SourcesStatus {
    Loading,
    Ready,
    Failed,
}

/**
 * One source in one or more catalogs.
 *
 * Grouping by the source key is what lets two catalogs describe the same source without showing
 * two rows that both look installable.
 */
internal data class CatalogSourceGroup(
    val identity: String,
    val name: String,
    val description: String?,
    val entries: List<SourceCatalogEntry>,
)

internal val SourceCatalogEntry.groupIdentity: String
    get() = key?.takeIf(String::isNotBlank) ?: scriptUrl

private fun SourceCatalogEntry.matches(source: InstalledSource): Boolean =
    if (key != null) key == source.sourceId.value else scriptUrl == source.origin

internal enum class CatalogEntryAvailability {
    NotInstalled,
    Installed,
    UpdateAvailable,
    OtherCatalog,
}

/**
 * Aggregates entries by source identity, preserving catalog and catalog-entry order.
 *
 * [catalogLocation] limits the result to one catalog; null means every loaded catalog.
 */
internal fun SourcesUiState.catalogSourceGroups(catalogLocation: String? = null): List<CatalogSourceGroup> {
    val catalogOrder = catalogs.withIndex().associate { (index, catalog) -> catalog.location to index }
    val grouped = LinkedHashMap<String, MutableList<SourceCatalogEntry>>()
    catalogEntries
        .filter { catalogLocation == null || it.catalogLocation == catalogLocation }
        .forEach { entry -> grouped.getOrPut(entry.groupIdentity) { mutableListOf() } += entry }
    return grouped.map { (identity, unsorted) ->
        val entries = unsorted.sortedBy { catalogOrder[it.catalogLocation] ?: Int.MAX_VALUE }
        val installed = entries.firstNotNullOfOrNull { installedSourceFor(it) }
        CatalogSourceGroup(
            identity = identity,
            name = installed?.name ?: entries.first().name,
            description = entries.firstNotNullOfOrNull { it.description?.takeIf(String::isNotBlank) },
            entries = entries,
        )
    }
}

internal fun SourcesUiState.catalogEntryAvailability(entry: SourceCatalogEntry): CatalogEntryAvailability {
    val installed = installedSourceFor(entry) ?: return CatalogEntryAvailability.NotInstalled
    val sameCatalog = installed.catalogLocation != null && installed.catalogLocation == entry.catalogLocation
    if (!sameCatalog) return CatalogEntryAvailability.OtherCatalog
    return if (entry.version != null && entry.version != installed.version) {
        CatalogEntryAvailability.UpdateAvailable
    } else {
        CatalogEntryAvailability.Installed
    }
}

internal fun CatalogSourceGroup.hasUpdate(state: SourcesUiState): Boolean =
    entries.any { state.catalogEntryAvailability(it) == CatalogEntryAvailability.UpdateAvailable }

internal fun CatalogSourceGroup.isInstalled(state: SourcesUiState): Boolean =
    entries.any { state.installedSourceFor(it) != null }

/** Catalog addresses are remote indexes; anything else is rejected before it reaches storage. */
internal fun isHttpsCatalogLocation(value: String): Boolean = runCatching {
    URI(value.trim())
}.getOrNull()?.let { uri ->
    uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
} == true

/** The host is the only stable human-readable name a bare JSON index gives us. */
internal fun catalogDisplayName(location: String): String {
    val trimmed = location.trim()
    val host = trimmed.substringAfter("://", trimmed).substringBefore('/').substringBefore('?')
    return host.ifBlank { trimmed }.ifBlank { "未选择目录" }
}
