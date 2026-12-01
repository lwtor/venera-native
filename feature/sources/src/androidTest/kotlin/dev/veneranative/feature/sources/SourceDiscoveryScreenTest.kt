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
 * Discovery keeps installed sources untouched, so the tests focus on the two actions that can
 * rewrite one: a confirmed install and an update that needs no confirmation.
 */
class SourceDiscoveryScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `search narrows the catalog to matching names`() {
        setContent(SourcesUiState(catalogStatus = CatalogStatus.Ready, catalogEntries = ENTRIES))

        composeRule.onNodeWithText("Demo One").assertIsDisplayed()
        composeRule.onNodeWithText("Demo Two").assertIsDisplayed()

        composeRule.onNodeWithTag(DISCOVERY_SEARCH_TAG).performTextInput("Two")

        composeRule.onAllNodesWithText("Demo One").assertCountEquals(0)
        composeRule.onNodeWithText("Demo Two").assertIsDisplayed()
    }

    @Test
    fun `installing a new entry waits for confirmation`() {
        val actions = mutableListOf<SourcesAction>()
        setContent(
            SourcesUiState(catalogStatus = CatalogStatus.Ready, catalogEntries = ENTRIES),
            onAction = { actions += it },
        )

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
            SourcesUiState(
                catalogStatus = CatalogStatus.Ready,
                catalogEntries = ENTRIES,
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
    fun `a failed refresh keeps the last entries and explains the reason`() {
        setContent(
            SourcesUiState(
                catalogStatus = CatalogStatus.Failed,
                catalogEntries = ENTRIES,
                catalogFailure = SourceCatalogFailure.Network,
            ),
        )

        composeRule.onNodeWithText("Demo One").assertIsDisplayed()
        composeRule.onNodeWithText("无法连接来源目录，请检查网络后重试。 以下仍是上次加载成功的目录。")
            .assertIsDisplayed()
    }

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
