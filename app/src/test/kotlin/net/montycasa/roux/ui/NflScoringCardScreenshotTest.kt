package net.montycasa.roux.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.github.takahirom.roborazzi.captureRoboImage
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.ui.common.LocalLeagueCrestArtwork
import net.montycasa.roux.ui.detail.NflGameFixtures
import net.montycasa.roux.ui.detail.NflGameScreen
import net.montycasa.roux.ui.detail.NflGameUiState
import net.montycasa.roux.ui.scores.LocalTeamLogoArtwork
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId

/**
 * Football's scoring summary on its own, in both themes.
 *
 * The matrix's game-page capture stops at the quarter grid: the scoring card sits below the fold, so no existing golden
 * shows its crest placement. This records the card at a tall phone width, with the same DET @ NO fixture the matrix
 * uses, so the 44 dp crest row is reviewable without scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflScoringCardScreenshotTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun footballScoringCardInBothThemes() {
        val dark = mutableStateOf(false)
        rule.setContent {
            RouxTheme(dark = dark.value) {
                CompositionLocalProvider(LocalLeagueCrestArtwork provides false, LocalTeamLogoArtwork provides false) {
                    NflGameScreen(
                        game = NflGameFixtures.finalGame(),
                        state = NflGameUiState(detail = Loadable(NflGameFixtures.finalDetail(), Freshness.Fresh, null)),
                        onBack = {},
                        onRetry = {},
                        zone = ZoneId.of("America/New_York"),
                    )
                }
            }
        }
        listOf(false, true).forEach { isDark ->
            val theme = if (isDark) "dark" else "light"
            rule.runOnIdle { dark.value = isDark }
            rule.waitForIdle()
            rule
                .onNodeWithTag("nflGame.section.scoring")
                .captureRoboImage("src/test/screenshots/matrix/nfl-scoring-card-$theme.png")
        }
    }
}
