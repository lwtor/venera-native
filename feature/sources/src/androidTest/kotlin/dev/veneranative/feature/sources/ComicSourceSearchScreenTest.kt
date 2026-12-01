package dev.veneranative.feature.sources

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.veneranative.core.designsystem.VeneraNativeTheme
import org.junit.Rule
import org.junit.Test

/**
 * The scan form must never look usable when no catalog can answer: an empty list used to leave the
 * submit button silently disabled, which reads as a broken feature.
 */
class ComicSourceSearchScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `an empty catalog list explains why the scan cannot start`() {
        setContent(
            SourcesUiState(
                catalogListLoaded = true,
                comicQuery = "one piece",
            ),
        )

        composeRule.onNodeWithText("还没有添加来源目录", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(COMIC_SCAN_SUBMIT_TAG).assertIsNotEnabled()
    }

    @Test
    fun `a ready catalog enables the scan`() {
        setContent(
            SourcesUiState(
                catalogListLoaded = true,
                comicQuery = "one piece",
                catalogs = listOf(
                    SourceCatalogUiState("https://example.com/index.json", CatalogStatus.Ready),
                ),
            ),
        )

        composeRule.onNodeWithTag(COMIC_SCAN_SUBMIT_TAG).assertIsEnabled()
    }

    private fun setContent(state: SourcesUiState) {
        composeRule.setContent {
            VeneraNativeTheme {
                ComicSourceSearchScreen(
                    state = state,
                    onAction = {},
                    onBack = {},
                    onOpenComic = {},
                )
            }
        }
    }
}
