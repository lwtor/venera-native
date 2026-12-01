package dev.veneranative.feature.sources

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.veneranative.core.model.SourceId
import dev.veneranative.data.source.SourceCatalogRepository
import dev.veneranative.data.source.SourceRepository
import dev.veneranative.data.settings.ScreenPreferenceRepository
import dev.veneranative.data.comic.ComicCatalog

/**
 * Owns the second level of source management: parameters and maintenance of one source.
 *
 * The ViewModel is scoped to this source id rather than shared with the source list: leaving the
 * page must not drop a pending edit on the list's state, and opening another source must not show
 * the previous source's configuration while the new one loads. Leaving flushes a pending debounced
 * write and releases the loaded configuration.
 */
@Composable
fun SourceSettingsRoute(
    sourceId: SourceId?,
    repository: SourceRepository,
    catalogRepository: SourceCatalogRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    screenPreferences: ScreenPreferenceRepository? = null,
    comicCatalog: ComicCatalog? = null,
) {
    val viewModel: SourcesViewModel = viewModel(key = "source-settings-${sourceId?.value ?: "none"}") {
        SourcesViewModel(repository, catalogRepository, screenPreferences, comicCatalog)
    }
    LaunchedEffect(screenPreferences) { screenPreferences?.let(viewModel::attachScreenPreferences) }
    // The home list can toggle or remove a source while this page's ViewModel is still alive.
    // Re-read before showing it again, and follow a catalog switch made on the discovery route.
    LaunchedEffect(Unit) {
        viewModel.onAction(SourcesAction.RefreshInstalled)
        viewModel.onAction(SourcesAction.SyncCatalog)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()

    DisposableEffect(sourceId) {
        if (sourceId != null) viewModel.onAction(SourcesAction.OpenConfiguration(sourceId))
        onDispose { viewModel.onAction(SourcesAction.CloseConfiguration) }
    }

    SourceSettingsScreen(
        sourceId = sourceId,
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        modifier = modifier,
    )
}
