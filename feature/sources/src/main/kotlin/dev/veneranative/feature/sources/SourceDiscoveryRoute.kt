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
    LaunchedEffect(screenPreferences) { screenPreferences?.let(viewModel::attachScreenPreferences) }
    // An install/toggle may have happened on another route while this instance stayed alive.
    LaunchedEffect(Unit) { viewModel.onAction(SourcesAction.RefreshInstalled) }
    LaunchedEffect(catalogLocation) {
        if (!catalogLocation.isNullOrBlank() &&
            catalogLocation.trim() != viewModel.state.value.catalogLocation.trim()
        ) {
            viewModel.onAction(SourcesAction.CatalogLocationChanged(catalogLocation))
            viewModel.onAction(SourcesAction.RefreshCatalog)
        }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()

    SourceDiscoveryScreen(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}
