package net.montycasa.roux.ui.team

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.montycasa.roux.domain.model.FootballResult
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Football's schedule row, after adopting the shell's shared row anatomy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflScheduleRowTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun aFootballScheduleRowCarriesTheOpponentsCrest() {
        rule.setContent {
            RouxTheme {
                NflTeamPageScreen(
                    state = NflTeamPageFixtures.buffalo(),
                    onBack = {},
                    zone = java.time.ZoneId.of("America/New_York"),
                )
            }
        }

        // Week 3 is Buffalo at home against Miami: the row carries Miami's crest, not a bare code.
        rule.onNodeWithTag("nflTeam.game.3.crest").assertWidthIsEqualTo(32.dp)
        rule.onNodeWithTag("nflTeam.game.3.name").assertTextEquals("vs Dolphins")
        val matchup = textStyle("nflTeam.game.3.name")
        assertEquals(16.sp, matchup.fontSize)
        assertEquals(FontWeight.Medium, matchup.fontWeight)
    }

    @Test
    fun aWinIsNotPaintedWithTheAccent() {
        var win = Color.Unspecified
        var primary = Color.Unspecified
        var onSurface = Color.Unspecified
        rule.setContent {
            RouxTheme {
                win = resultColor(FootballResult.Win)
                primary = MaterialTheme.colorScheme.primary
                onSurface = MaterialTheme.colorScheme.onSurface
            }
        }

        assertEquals(onSurface, win)
        assertNotEquals(primary, win)
    }

    private fun textStyle(tag: String) = textLayout(rule.onNodeWithTag(tag)).layoutInput.style

    private fun textLayout(node: androidx.compose.ui.test.SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }
}
