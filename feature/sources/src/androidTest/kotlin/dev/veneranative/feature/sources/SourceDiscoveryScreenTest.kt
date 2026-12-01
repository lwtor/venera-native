package dev.veneranative.feature.sources

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.veneranative.core.designsystem.VeneraNativeTheme
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.SourceId
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceCatalogFailure
import dev.veneranative.data.source.defaultVeneraSourceCatalogUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Discovery keeps installed sources untouched, so the tests focus on the actions that can rewrite
 * one — a confirmed install or switch, an update that needs no confirmation — plus catalog
 * management, which decides where updates come from.
 */
class SourceDiscoveryScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `search narrows the catalog to matching names`() {
        setContent(readyState())

        composeRule.onNodeWithText("Demo One").assertIsDisplayed()
        composeRule.onNodeWithText("Demo Two").assertIsDisplayed()

        composeRule.onNodeWithTag(DISCOVERY_SEARCH_TAG).performTextInput("Two")

        composeRule.onAllNodesWithText("Demo One").assertCountEquals(0)
        composeRule.onNodeWithText("Demo Two").assertIsDisplayed()
    }

    @Test
    fun `installing a new entry waits for confirmation`() {
        val actions = mutableListOf<SourcesAction>()
        setContent(readyState(), onAction = { actions += it })

        composeRule.onAllNodesWithTag(CATALOG_INSTALL_TAG).onFirst().performClick()
        composeRule.onNodeWithText("安装漫画源").assertIsDisplayed()
        assertTrue(actions.isEmpty())

        composeRule.onNodeWithTag(CATALOG_CONFIRM_TAG).performClick()
        assertEquals(listOf(SourcesAction.InstallCatalogEntry(ENTRIES.first())), actions)
    }

    @Test
    fun `updating an installed entry needs no confirmation`() {
        val actions = mutableListOf<SourcesAction>()
        setContent(
            readyState(
                sources = listOf(
                    InstalledSource(
                        sourceId = SourceId("one"),
                        name = "Demo One",
                        version = "1.0.0",
                        enabled = true,
                        origin = "https://cdn.example/one.js",
                        catalogLocation = CATALOG,
                    ),
                ),
            ),
            onAction = { actions += it },
        )

        composeRule.onNodeWithText("更新").assertIsDisplayed()
        composeRule.onAllNodesWithTag(CATALOG_INSTALL_TAG).onFirst().performClick()

        assertEquals(listOf(SourcesAction.InstallCatalogEntry(ENTRIES.first())), actions)
    }

    @Test
    fun `the same source in two catalogs is one card with one action per catalog`() {
        val secondCatalog = "https://mirror.example/index.json"
        val secondCopy = ENTRIES.first().copy(
            version = "3.0.0",
            scriptUrl = "https://cdn.example/mirror/one.js",
            catalogLocation = secondCatalog,
        )
        setContent(
            SourcesUiState(
                status = SourcesStatus.Ready,
                sources = listOf(
                    InstalledSource(
                        sourceId = SourceId("one"),
                        name = "Demo One",
                        version = "2.0.0",
                        enabled = true,
                        origin = "https://cdn.example/one.js",
                        catalogLocation = CATALOG,
                    ),
                ),
                catalogs = listOf(
                    SourceCatalogUiState(CATALOG, CatalogStatus.Ready, entries = listOf(ENTRIES.first())),
                    SourceCatalogUiState(secondCatalog, CatalogStatus.Ready, entries = listOf(secondCopy)),
                ),
                catalogListLoaded = true,
            ),
        )

        composeRule.onAllNodesWithText("Demo One").assertCountEquals(1)
        composeRule.onNodeWithText("已安装").assertIsDisplayed()
        composeRule.onNodeWithText("改用此目录").assertIsDisplayed()
        composeRule.onAllNodesWithTag(CATALOG_INSTALL_TAG).assertCountEquals(1)
    }

    @Test
    fun `a failed refresh keeps the last entries and explains the reason`() {
        setContent(
            SourcesUiState(
                status = SourcesStatus.Ready,
                catalogs = listOf(
                    SourceCatalogUiState(
                        CATALOG,
                        CatalogStatus.Failed,
                        failure = SourceCatalogFailure.Network,
                        entries = ENTRIES,
                    ),
                ),
                catalogListLoaded = true,
            ),
        )

        composeRule.onNodeWithText("Demo One").assertIsDisplayed()
        composeRule.onNodeWithText("无法连接来源目录", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(CATALOG_FAILURE_TAG).assertIsDisplayed()
    }

    @Test
    fun `a failed catalog can be retried from its banner`() {
        val actions = mutableListOf<SourcesAction>()
        setContent(
            SourcesUiState(
                status = SourcesStatus.Ready,
                catalogs = listOf(
                    SourceCatalogUiState(
                        CATALOG,
                        CatalogStatus.Failed,
                        failure = SourceCatalogFailure.Network,
                        entries = ENTRIES,
                    ),
                ),
                catalogListLoaded = true,
            ),
            onAction = { actions += it },
        )

        composeRule.onNodeWithText("重试").performClick()

        assertEquals(listOf(SourcesAction.RefreshCatalogLocation(CATALOG)), actions)
    }

    @Test
    fun `the manager lists every catalog and removes one after confirmation`() {
        val actions = mutableListOf<SourcesAction>()
        val secondCatalog = "https://mirror.example/index.json"
        setContent(
            SourcesUiState(
                status = SourcesStatus.Ready,
                catalogs = listOf(
                    SourceCatalogUiState(CATALOG, CatalogStatus.Ready),
                    SourceCatalogUiState(secondCatalog, CatalogStatus.Ready),
                ),
                catalogListLoaded = true,
            ),
            onAction = { actions += it },
        )

        composeRule.onNodeWithTag(DISCOVERY_CATALOG_ACTION_TAG).performClick()
        composeRule.onNodeWithText(secondCatalog).assertIsDisplayed()
        composeRule.onAllNodesWithTag(DISCOVERY_REMOVE_CATALOG_TAG).onFirst().performClick()
        composeRule.onNodeWithText("移除来源目录？").assertIsDisplayed()
        composeRule.onNodeWithTag(DISCOVERY_REMOVE_CONFIRM_TAG).performClick()

        assertEquals(listOf(SourcesAction.RemoveCatalog(CATALOG)), actions)
    }

    @Test
    fun `adding a catalog from the manager sends the typed address`() {
        val actions = mutableListOf<SourcesAction>()
        setContent(readyState(), onAction = { actions += it })

        composeRule.onNodeWithTag(DISCOVERY_CATALOG_ACTION_TAG).performClick()
        composeRule.onNodeWithTag(DISCOVERY_ADD_CATALOG_FIELD_TAG)
            .performTextInput("https://example.com/index.json")
        composeRule.onNodeWithTag(DISCOVERY_ADD_CATALOG_TAG).performClick()

        assertEquals(listOf(SourcesAction.AddCatalog("https://example.com/index.json")), actions)
    }

    private fun readyState(
        sources: List<InstalledSource> = emptyList(),
        entries: List<SourceCatalogEntry> = ENTRIES,
    ): SourcesUiState = SourcesUiState(
        status = SourcesStatus.Ready,
        sources = sources,
        catalogs = listOf(SourceCatalogUiState(CATALOG, CatalogStatus.Ready, entries = entries)),
        catalogListLoaded = true,
    )

    private fun setContent(state: SourcesUiState, onAction: (SourcesAction) -> Unit = {}) {
        composeRule.setContent {
            VeneraNativeTheme {
                SourceDiscoveryScreen(state = state, onAction = onAction, onBack = {})
            }
        }
    }

    private companion object {
        val CATALOG = defaultVeneraSourceCatalogUrl()
        val ENTRIES = listOf(
            SourceCatalogEntry(
                name = "Demo One",
                key = "one",
                version = "2.0.0",
                description = null,
                scriptUrl = "https://cdn.example/one.js",
                catalogLocation = CATALOG,
            ),
            SourceCatalogEntry(
                name = "Demo Two",
                key = "two",
                version = "1.0.0",
                description = null,
                scriptUrl = "https://cdn.example/two.js",
                catalogLocation = CATALOG,
            ),
        )
    }
}
