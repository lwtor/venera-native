package dev.veneranative.feature.sources

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.veneranative.data.source.SourceRepository
import dev.veneranative.data.source.SourceCatalogRepository
import dev.veneranative.data.settings.ScreenPreferenceRepository
import dev.veneranative.data.comic.ComicCatalog
import dev.veneranative.core.model.ComicKey

/**
 * Entry point of the sources screen: owns the ViewModel, collects state, forwards actions.
 *
 * The repository is passed in by the assembly layer so the feature never builds its own storage.
 */
@Composable
fun SourcesRoute(
    repository: SourceRepository,
    catalogRepository: SourceCatalogRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRequestScript: (((String) -> Unit) -> Unit) = {},
    screenPreferences: ScreenPreferenceRepository? = null,
    comicCatalog: ComicCatalog? = null,
    onOpenComic: (ComicKey) -> Unit = {},
    onOpenDiscovery: () -> Unit = {},
    onSearchByComic: () -> Unit = {},
    onOpenSettings: (dev.veneranative.core.model.SourceId) -> Unit = {},
    searchOnly: Boolean = false,
) {
    val viewModel: SourcesViewModel = viewModel(key = if (searchOnly) "source-comic-search" else "sources-home") {
        SourcesViewModel(repository, catalogRepository, screenPreferences, comicCatalog)
    }
    LaunchedEffect(screenPreferences) { screenPreferences?.let(viewModel::attachScreenPreferences) }
    // Installs happen on other routes; returning to the list must show what was installed without
    // flashing a loader or throwing away a readable list.
    LaunchedEffect(Unit) {
        viewModel.onAction(SourcesAction.RefreshInstalled)
        // Both routes read catalog entries. The scan page can stay alive across catalog edits made
        // on another route, so it syncs the list too instead of scanning a stale (or empty) one.
        viewModel.onAction(SourcesAction.SyncCatalog)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (searchOnly) {
        ComicSourceSearchScreen(
            state = state,
            onAction = viewModel::onAction,
            onBack = onBack,
            onOpenComic = onOpenComic,
            modifier = modifier,
        )
    } else {
        SourcesScreen(
            state = state,
            onAction = viewModel::onAction,
            onBack = onBack,
            onOpenDiscovery = onOpenDiscovery,
            onOpenComicSearch = onSearchByComic,
            onOpenSettings = onOpenSettings,
            onRequestScript = onRequestScript,
            modifier = modifier,
        )
    }
}
