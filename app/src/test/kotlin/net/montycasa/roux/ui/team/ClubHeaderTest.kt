package net.montycasa.roux.ui.team

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One header, drawn from both leagues' configuration: if either drifts, this fails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClubHeaderTest {
    @get:Rule
    val rule = createComposeRule()

    private val hockey = TeamRef(TeamKey(League.NHL, "TOR"), name = "Toronto Maple Leafs", shortName = "Maple Leafs")
    private val football = TeamRef(TeamKey(League.NFL, "BUF"), name = "Buffalo Bills", shortName = "Bills")

    private fun showBoth() {
        rule.setContent {
            RouxTheme {
                Column {
                    ClubHeader(
                        team = hockey,
                        name = "Toronto Maple Leafs",
                        record = "9-2-1",
                        detail = "19 points",
                        places = listOf("2nd in Atlantic", "3rd in East", "7th in League"),
                        onBack = {},
                        tagPrefix = "team",
                        navTitle = "Toronto Maple Leafs",
                        imageTag = "team.logo",
                    )
                    ClubHeader(
                        team = football,
                        name = "Buffalo Bills",
                        record = "2-1-0",
                        detail = "2026",
                        places = emptyList(),
                        onBack = {},
                        tagPrefix = "nflTeam",
                    )
                }
            }
        }
    }

    @Test
    fun theSameHeaderIsDrawnForBothLeagues() {
        showBoth()

        rule.onNodeWithTag("team.crest").assertWidthIsEqualTo(56.dp)
        rule.onNodeWithTag("nflTeam.crest").assertWidthIsEqualTo(56.dp)

        assertEquals(24.sp, textStyle("team.name").fontSize)
        assertEquals(24.sp, textStyle("nflTeam.name").fontSize)
        assertEquals(FontWeight.Bold, textStyle("team.name").fontWeight)
        assertEquals(FontWeight.Bold, textStyle("nflTeam.name").fontWeight)

        rule.onNodeWithTag("team.record").assertTextEquals("9-2-1")
        rule.onNodeWithTag("team.points").assertTextEquals("19 points")
        rule.onNodeWithTag("nflTeam.record").assertTextEquals("2-1-0")
        rule.onNodeWithTag("nflTeam.points").assertTextEquals("2026")

        rule.onNodeWithTag("team.place.division").assertTextEquals("2nd in Atlantic")
        rule.onNodeWithTag("nflTeam.place.division").assertDoesNotExist()
    }

    @Test
    fun aHeaderWithNoRecordShowsTheCallersPlaceholder() {
        rule.setContent {
            RouxTheme {
                ClubHeader(
                    team = hockey,
                    name = "Toronto Maple Leafs",
                    record = "",
                    detail = null,
                    places = emptyList(),
                    onBack = {},
                    tagPrefix = "team",
                    navTitle = "Toronto Maple Leafs",
                    imageTag = "team.logo",
                    placeholder = { Text("Loading record…") },
                )
            }
        }

        rule.onNodeWithText("Loading record…").assertIsDisplayed()
        rule.onNodeWithTag("team.record").assertDoesNotExist()
    }

    private fun textStyle(tag: String) = textLayout(rule.onNodeWithTag(tag)).layoutInput.style

    private fun textLayout(node: androidx.compose.ui.test.SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }
}
