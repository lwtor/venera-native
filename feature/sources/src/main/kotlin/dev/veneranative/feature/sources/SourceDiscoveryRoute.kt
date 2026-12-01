package dev.veneranative.feature.sources

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.veneranative.data.source.SourceCatalogRepository
import dev.veneranative.data.source.SourceRepository
import dev.veneranative.data.settings.ScreenPreferenceRepository

/**
 * The discovery page owns its own ViewModel: browsing a catalog must not reset the source list's
 * sort mode or the comic search that is running in another route. A catalog address carried by the
 * route seeds this instance, so "add catalog" lands on the catalog it just added.
 */
@Composable
fun SourceDiscoveryRoute(
    repository: SourceRepository,
    catalogRepository: SourceCatalogRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    catalogLocation: String? = null,
    screenPreferences: ScreenPreferenceRepository? = null,
) {
    val viewModel: SourcesViewModel = viewModel(key = "source-discovery") {
        SourcesViewModel(repository, catalogRepository, screenPreferences)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(screenPreferences) { screenPreferences?.let(viewModel::attachScreenPreferences) }
    // Another route may have installed, toggled or added a catalog while this instance stayed alive.
    LaunchedEffect(Unit) {
        viewModel.onAction(SourcesAction.RefreshInstalled)
        viewModel.onAction(SourcesAction.SyncCatalog)
    }
    // Wait for the saved list before seeding: adding earlier would override the catalogs it holds.
    // A catalog already present is just refreshed by the action.
    LaunchedEffect(catalogLocation, state.catalogListLoaded) {
        if (state.catalogListLoaded && !catalogLocation.isNullOrBlank()) {
            viewModel.onAction(SourcesAction.AddCatalog(catalogLocation))
        }
    }

    SourceDiscoveryScreen(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}
