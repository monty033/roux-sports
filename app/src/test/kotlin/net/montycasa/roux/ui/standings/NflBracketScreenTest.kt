@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.standings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflBracket
import net.montycasa.roux.ui.nav.detailRoute
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * The Bracket tab on the football standings screen: every bracket state drawn at 360 dp, and what each
 * row says to a screen reader. Fixtures are invented brackets through the domain model, and rows are
 * selected by game id or by their league-specific tag - never as "the first row".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w360dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflBracketScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val opened = mutableListOf<Game>()

    // Kickoff labels are drawn on the device clock; pin the zone so the expected time is a fact, not the CI box's.
    private val defaultZone = TimeZone.getDefault()

    @Before
    fun pinZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
    }

    @After
    fun restoreZone() {
        TimeZone.setDefault(defaultZone)
    }

    private fun launch(bracket: NflBracket) {
        val state = NflStandingsFixtures.state(NflStandingsTab.Bracket).copy(bracket = bracket)
        rule.setContent {
            RouxTheme {
                NflStandingsFixtures.Page(state, onGameClick = { opened += it })
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun theProjectedBracketSaysSoAndShowsTheBye() {
        launch(NflBracketFixtures.projected())

        rule.onNodeWithTag("nfl.bracket.projected").assertIsDisplayed()
        rule.onNodeWithText("Projected — if the season ended today").assertExists()
        // The 1 seed plays no Wild Card game, and the projection states that rather than leaving it to inference.
        rule.onNodeWithText("1 · KC — bye").assertExists()
        rule.onNodeWithText("1 · PHI — bye").assertExists()
        // Every projected pairing is marked once per conference on the Wild Card heading, not on every row.
        rule.onNodeWithTag("nfl.bracket.projected.round.AFC").assertExists()
        rule.onNodeWithTag("nfl.bracket.projected.round.NFC").assertExists()
        rule.onAllNodesWithTag("nfl.bracket.projected.row").assertCountEquals(0)

        // The shape is the round's, per conference: three Wild Card pairings, then 2, 1 and the Super Bowl.
        (0..2).forEach { index ->
            rule.onNodeWithTag("nfl.bracket.matchup.WILD_CARD.AFC.$index").assertExists()
            rule.onNodeWithTag("nfl.bracket.matchup.WILD_CARD.NFC.$index").assertExists()
        }
        rule.onNodeWithTag("nfl.bracket.matchup.WILD_CARD.AFC.3").assertDoesNotExist()
        rule.onNodeWithTag("nfl.bracket.matchup.DIVISIONAL.AFC.1").assertExists()
        rule.onNodeWithTag("nfl.bracket.matchup.DIVISIONAL.AFC.2").assertDoesNotExist()
        rule.onNodeWithTag("nfl.bracket.matchup.CONFERENCE_CHAMPIONSHIP.NFC.0").assertExists()
        rule.onNodeWithTag("nfl.bracket.game.proj-sb-1").assertExists()

        // And no projected row is a control: there is no feed game behind it.
        rule.onNodeWithTag("nfl.bracket.matchup.WILD_CARD.AFC.0").assertHasNoClickAction()
        rule.onNodeWithTag("nfl.bracket.matchup.WILD_CARD.NFC.2").assertHasNoClickAction()
        assertNull(roleOf("nfl.bracket.matchup.WILD_CARD.AFC.0"))
    }

    @Test
    fun aFeedPlaceholderWithTbdSidesIsNotAButton() {
        launch(NflBracketFixtures.projected())

        // The Super Bowl placeholder is a real feed game - it has an id - but it names nobody, so it opens
        // nothing and announces as plain text.
        rule.onNodeWithTag("nfl.bracket.game.proj-sb-1").assertHasNoClickAction()
        assertNull(roleOf("nfl.bracket.game.proj-sb-1"))
        assertEquals("To be decided", descriptionOf("nfl.bracket.game.proj-sb-1"))
    }

    @Test
    fun wildCardGamesTapThroughToTheirOwnGamePage() {
        launch(NflBracketFixtures.wildCard())

        rule.onNodeWithTag("nfl.bracket.game.401900001").assertHasClickAction()
        rule.onNodeWithTag("nfl.bracket.game.401900002").performClick()

        assertEquals(listOf("401900002"), opened.map { it.id.value })
        val game = opened.single()
        assertEquals(League.NFL, game.id.league)
        assertEquals("BAL", game.home.abbrev)
        assertEquals("DEN", game.away.abbrev)
        // The row opens the app's existing NFL game page for exactly that id.
        assertTrue(detailRoute(game).startsWith("detail/401900002?"))

        // A TBD placeholder has no feed game in these fixtures, so it is not a control.
        rule.onNodeWithTag("nfl.bracket.matchup.DIVISIONAL.AFC.0").assertHasNoClickAction()
    }

    @Test
    fun theDivisionalRoundShowsNoTimeForAPlaceholderKickoff() {
        launch(NflBracketFixtures.divisional())

        // A feed game stamped at midnight Eastern: the date is never printed as a time.
        val placeholderTexts = textsOf("nfl.bracket.game.401900011")
        assertTrue(
            "a placeholder kickoff prints no time: $placeholderTexts",
            placeholderTexts.none { it.contains("AM") || it.contains("PM") },
        )
        // What it says instead is TBD for the date.
        assertEquals(1, placeholderTexts.count { it == "TBD" })

        // A real kickoff is printed: Jan 24 21:00Z is Sunday 4:00 PM in New York.
        val announced = textsOf("nfl.bracket.game.401900012")
        assertTrue("the announced kickoff is drawn: $announced", announced.contains("Sunday 4:00 PM"))

        // A real game whose kickoff is not announced says TBD for the date, with no invented time.
        val unannounced = textsOf("nfl.bracket.game.401900013")
        assertEquals(1, unannounced.count { it == "TBD" })
        assertTrue(unannounced.none { it.contains("AM") || it.contains("PM") })

        // The Wild Card round is behind us, not missing: three finals per conference, each with its own id.
        (20..25).forEach { id -> rule.onNodeWithTag("nfl.bracket.game.4019000$id").assertExists() }
        assertEquals(
            "Final: Buffalo Bills 28, Pittsburgh Steelers 21, Buffalo Bills won",
            descriptionOf("nfl.bracket.game.401900020"),
        )
        // One was an upset, so the winner is the away club.
        assertEquals(
            "Final: Houston Texans 20, Los Angeles Chargers 27, Los Angeles Chargers won",
            descriptionOf("nfl.bracket.game.401900022"),
        )
    }

    @Test
    fun aFinishedSeasonDrawsEveryRoundFinalThroughTheSuperBowl() {
        launch(NflBracketFixtures.final())

        // The full shape of a finished season, id by id: 3 Wild Card, 2 Divisional and 1 Conference
        // Championship per conference, then the Super Bowl. A missing round cannot pass this.
        val expected =
            mapOf(
                "Wild Card" to (1..6).map { "fin-wc-$it" },
                "Divisional Round" to (1..4).map { "fin-div-$it" },
                "Conference Championship" to (1..2).map { "fin-cc-$it" },
                "Super Bowl" to listOf("fin-sb"),
            )
        expected.forEach { (round, ids) ->
            ids.forEach { id ->
                rule.onNodeWithTag("nfl.bracket.game.$id").assertExists()
            }
            println("MEASURED $round: ${ids.size} games")
        }

        // Every matchup on the page is a result - thirteen of them - and none still says TBD.
        rule.onAllNodes(hasContentDescription("Final:", substring = true)).assertCountEquals(13)
        rule.onAllNodesWithText("TBD").assertCountEquals(0)
        rule.onNodeWithTag("nfl.bracket.round.SUPER_BOWL").assertExists()
        // The Super Bowl's score is the final's, on both sides.
        val superBowl = textsOf("nfl.bracket.game.fin-sb")
        assertTrue(superBowl.contains("27"))
        assertTrue(superBowl.contains("24"))
        rule.onNodeWithTag("nfl.bracket.projected").assertDoesNotExist()
    }

    @Test
    fun anUnavailableRoundSaysSoAndTheRestStillDraws() {
        launch(NflBracketFixtures.unavailable())

        // The week could not be read, so both conferences' Divisional sections say so...
        rule.onNodeWithTag("nfl.bracket.unavailable.AFC.DIVISIONAL").assertExists()
        rule.onNodeWithTag("nfl.bracket.unavailable.NFC.DIVISIONAL").assertExists()
        rule.onAllNodesWithText("Couldn’t load this round").assertCountEquals(2)
        // ...and the other conference, the other rounds and the Super Bowl are still on the page.
        rule.onNodeWithTag("nfl.bracket.conference.NFC").assertExists()
        rule.onNodeWithTag("nfl.bracket.round.AFC.WILD_CARD").assertExists()
        rule.onNodeWithTag("nfl.bracket.round.SUPER_BOWL").assertExists()
    }

    @Test
    fun aMatchupRowAnnouncesAsOneSentence() {
        launch(NflBracketFixtures.wildCard())

        // An announced kickoff: round, conference, away at home, and the time.
        assertEquals(
            "Wild Card, AFC: 7 Pittsburgh Steelers at 2 Buffalo Bills, Sunday 1:00 PM",
            descriptionOf("nfl.bracket.game.401900001"),
        )
        // A final: the result and who won.
        assertEquals(
            "Final: Baltimore Ravens 27, Denver Broncos 17, Baltimore Ravens won",
            descriptionOf("nfl.bracket.game.401900002"),
        )
        // In progress: the live state and the score.
        assertEquals("Live: Houston Texans 10, Los Angeles Chargers 7", descriptionOf("nfl.bracket.game.401900003"))
        // Nobody named yet: no invented matchup.
        assertEquals("To be decided", descriptionOf("nfl.bracket.matchup.DIVISIONAL.AFC.0"))
        // A row with a game is a button; one without is not.
        assertEquals(Role.Button, roleOf("nfl.bracket.game.401900001"))
        assertNull(roleOf("nfl.bracket.matchup.DIVISIONAL.AFC.0"))
    }

    private fun semanticsOf(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode()

    private fun textsOf(tag: String): List<String> =
        semanticsOf(tag)
            .config
            .getOrNull(SemanticsProperties.Text)
            ?.map { it.text }
            .orEmpty()

    private fun descriptionOf(tag: String): String =
        semanticsOf(tag)
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString("")
            .orEmpty()

    private fun roleOf(tag: String): Role? = semanticsOf(tag).config.getOrNull(SemanticsProperties.Role)
}
