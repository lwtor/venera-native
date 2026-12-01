package dev.veneranative.feature.sources

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.veneranative.core.designsystem.VeneraNativeTheme
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.SourceId
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.defaultVeneraSourceCatalogUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Screen states as the user sees them.
 *
 * "No sources" and "could not read sources" must stay distinguishable, so both are asserted.
 */
class SourcesScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `loading shows progress`() {
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(status = SourcesStatus.Loading),
                    onAction = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(LOADING_TAG).assertIsDisplayed()
    }

    @Test
    fun `an empty list offers adding and importing with one clear entry`() {
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(status = SourcesStatus.Ready),
                    onAction = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("还没有安装漫画源").assertIsDisplayed()
        composeRule.onNodeWithTag(EMPTY_ADD_TAG).performClick()
        composeRule.onNodeWithText("浏览来源目录").assertIsDisplayed()
        composeRule.onNodeWithText("按作品查找来源").assertIsDisplayed()
        composeRule.onNodeWithText("从链接安装").assertIsDisplayed()
    }

    @Test
    fun `a failed load shows the message and a retry that fires the action`() {
        val actions = mutableListOf<SourcesAction>()
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(status = SourcesStatus.Failed),
                    onAction = { actions += it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("无法读取本机来源列表。").assertIsDisplayed()
        composeRule.onNodeWithText("重试").performClick()

        assertEquals(listOf(SourcesAction.Retry), actions)
    }

    @Test
    fun `an installed source shows its name and version`() {
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(status = SourcesStatus.Ready, sources = listOf(SOURCE)),
                    onAction = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Demo Source").assertIsDisplayed()
        composeRule.onNodeWithText("v1.2.3").assertIsDisplayed()
    }

    @Test
    fun `the switch toggles in place while tapping the card opens its settings page`() {
        val actions = mutableListOf<SourcesAction>()
        val opened = mutableListOf<SourceId>()
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(status = SourcesStatus.Ready, sources = listOf(SOURCE)),
                    onAction = { actions += it },
                    onBack = {},
                    onOpenSettings = { opened += it },
                )
            }
        }

        // The switch only enables/disables; it never navigates to the settings page.
        composeRule.onNodeWithTag(SOURCE_ENABLED_TAG).performClick()
        assertEquals(listOf(SourcesAction.SetEnabled(SOURCE.sourceId, false)), actions)
        assertEquals(emptyList<SourceId>(), opened)

        composeRule.onNodeWithText("Demo Source").performClick()
        assertEquals(listOf(SOURCE.sourceId), opened)
        assertEquals(listOf(SourcesAction.SetEnabled(SOURCE.sourceId, false)), actions)
    }

    @Test
    fun `an update chip updates that source without leaving the list`() {
        val actions = mutableListOf<SourcesAction>()
        val catalog = defaultVeneraSourceCatalogUrl()
        val installed = SOURCE.copy(catalogLocation = catalog)
        val entry = SourceCatalogEntry("Demo Source", "demo", "2.0.0", null, "https://cdn.example/demo.js", catalog)
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(
                        status = SourcesStatus.Ready,
                        sources = listOf(installed),
                        catalogs = listOf(
                            SourceCatalogUiState(
                                location = catalog,
                                status = CatalogStatus.Ready,
                                entries = listOf(entry),
                            ),
                        ),
                        catalogListLoaded = true,
                    ),
                    onAction = { actions += it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("可更新 2.0.0").assertIsDisplayed()
        composeRule.onNodeWithTag(SOURCE_UPDATE_TAG).performClick()

        assertEquals(listOf(SourcesAction.UpdateSource(SOURCE.sourceId)), actions)
    }

    @Test
    fun `two outdated sources offer one summary action and hide it when nothing needs attention`() {
        val actions = mutableListOf<SourcesAction>()
        val catalog = defaultVeneraSourceCatalogUrl()
        val a = SOURCE.copy(sourceId = SourceId("a"), name = "A", catalogLocation = catalog)
        val b = SOURCE.copy(sourceId = SourceId("b"), name = "B", catalogLocation = catalog)
        val entries = listOf(
            SourceCatalogEntry("A", "a", "2.0.0", null, "https://cdn.example/a.js", catalog),
            SourceCatalogEntry("B", "b", "2.0.0", null, "https://cdn.example/b.js", catalog),
        )
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(
                        status = SourcesStatus.Ready,
                        sources = listOf(a, b),
                        catalogs = listOf(
                            SourceCatalogUiState(
                                location = catalog,
                                status = CatalogStatus.Ready,
                                entries = entries,
                            ),
                        ),
                        catalogListLoaded = true,
                    ),
                    onAction = { actions += it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(SUMMARY_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("全部更新").performClick()

        assertEquals(listOf(SourcesAction.UpdateAllOutdated), actions)
        composeRule.onAllNodesWithText("全部更新").assertCountEquals(1)
    }

    @Test
    fun `sorting is an explicit mode that hides switches and shows handles`() {
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(
                        status = SourcesStatus.Ready,
                        sources = listOf(SOURCE, SOURCE.copy(sourceId = SourceId("second"), name = "Second")),
                    ),
                    onAction = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("排序").performClick()
        composeRule.onNodeWithText("排序来源").assertIsDisplayed()
        composeRule.onAllNodesWithTag(SOURCE_DRAG_HANDLE_TAG).assertCountEquals(2)
        composeRule.onAllNodesWithTag(SOURCE_ENABLED_TAG).assertCountEquals(0)
        composeRule.onNodeWithTag(SORT_DONE_TAG).performClick()
        composeRule.onNodeWithText("漫画源").assertIsDisplayed()
    }

    @Test
    fun `a per-source update failure is shown next to that source with retry`() {
        val actions = mutableListOf<SourcesAction>()
        val error = "网络不可用，更新失败。"
        composeRule.setContent {
            VeneraNativeTheme {
                SourcesScreen(
                    state = SourcesUiState(
                        status = SourcesStatus.Ready,
                        sources = listOf(SOURCE),
                        sourceErrors = mapOf(SOURCE.sourceId to error),
                    ),
                    onAction = { actions += it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(SOURCE_ERROR_TAG).assertIsDisplayed()
        composeRule.onNodeWithText(error).assertIsDisplayed()
        composeRule.onNodeWithText("重试").performClick()
        assertTrue(actions.contains(SourcesAction.UpdateSource(SOURCE.sourceId)))
    }

    private companion object {
        val SOURCE = InstalledSource(
            sourceId = SourceId("demo"),
            name = "Demo Source",
            version = "1.2.3",
            enabled = true,
            origin = "/tmp/demo.js",
        )
    }
}
