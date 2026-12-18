package net.montycasa.roux.ui.standings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.montycasa.roux.domain.policy.LeagueCalendar
import net.montycasa.roux.enterLeagueMode
import net.montycasa.roux.ui.nav.RouxNavHost
import net.montycasa.roux.ui.reach.PrimaryControlTag
import net.montycasa.roux.ui.scores.ScoreFixture
import net.montycasa.roux.ui.scores.ScoresIntegrationApp
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Uses ScoreFixtures' MockEngine and the captured dated standings table through the shipped shell. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScoresIntegrationApp::class, qualifiers = "en-rUS-w411dp-h923dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StandingsIntegrationTest {
    val rule = createComposeRule()

    /**
     * The container closes after the Compose rule has disposed the screen, not in `@After` before it:
     * closing first parks this thread in `runBlocking` while a screen coroutine's DataStore write still
     * needs it. See `ScoresIntegrationTest` for the full mechanism.
     */
    @get:Rule
    val rules: TestRule =
        RuleChain
            .outerRule(
                object : ExternalResource() {
                    override fun after() {
                        runBlocking { app.container.close() }
                    }
                },
            ).around(rule)

    private val app: ScoresIntegrationApp get() = RuntimeEnvironment.getApplication() as ScoresIntegrationApp
    private val fixtureTeams =
        Json
            .parseToJsonElement(ScoreFixture.bytes("standings.json").decodeToString())
            .jsonObject
            .getValue("standings")
            .jsonArray
            .map { it.jsonObject }
            .sortedBy { it.getValue("leagueSequence").jsonPrimitive.int }
            .map {
                it
                    .getValue("teamAbbrev")
                    .jsonObject
                    .getValue("default")
                    .jsonPrimitive.content
            }

    @After
    @OptIn(DelicateCoilApi::class)
    fun tearDown() {
        SingletonImageLoader.get(app).shutdown()
        SingletonImageLoader.reset()
    }

    @Test
    fun coldStartStandingsTabShowsEveryCapturedTeamThroughTheLastRow() {
        openStandingsFromColdStart()
        // The screen opens on the Eastern conference; the whole league is a tab away, and that is the table this
        // test walks end to end.
        rule.onNodeWithTag("standings.view.League").performClick()
        rule.waitForIdle()

        // Verify the table by scrolling through every captured row, including the last team, rather
        // than counting composed nodes. The expected count and last team come from the real fixture.
        val visited = mutableSetOf<String>()
        fixtureTeams.forEach { abbrev ->
            val tag = "standings.row.0.$abbrev"
            rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            // A tappable row merges its texts into one node, so the club name is read from the unmerged tree.
            rule.onNode(hasText(abbrev) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).assertIsDisplayed()
            visited += abbrev
        }
        assertEquals(fixtureTeams.size, visited.size)
        println("Standings in RouxNavHost: ${visited.size} fixture rows reached; last team=${visited.last()}")
    }

    @Test
    fun standingsRequestsUseTheContainersLeagueDayAndNeverNow() {
        openStandingsFromColdStart()

        val leagueDay =
            LeagueCalendar.leagueDay(
                app.container.clock.now(),
                TimeZone.currentSystemDefault(),
            )
        val expectedUrl = "https://api-web.nhle.com/v1/standings/$leagueDay"
        val standingsUrls = app.requests.filter { it.encodedPath.startsWith("/v1/standings/") }.map { it.toString() }
        assertEquals(listOf(expectedUrl), standingsUrls)
        assertFalse("No recorded request may use /now: ${app.requests}", app.requests.any { it.toString().endsWith("/now") })
        println("Standings integration recorded request URLs: ${app.requests.map { it.toString() }}")
    }

    @Test
    fun conferenceSwitcherChangesTheTableInTheRealShell() {
        openStandingsFromColdStart()

        // The tabs jump between conferences keeping the ranking; the ranking strip jumps within the conference.
        rule.onNodeWithTag("standings.view.Eastern").performClick().assertIsSelected()
        // The strip opens on the playoff picture, which is the first ranking.
        rule.onNodeWithTag("standings.mode.Playoffs").assertIsSelected()
        // The league name must not appear as a table heading in a conference view. The top bar's league chip
        // does say "NHL" now, so the assertion is scoped to the table rather than the whole tree.
        rule
            .onNode(hasText("NHL") and hasAnyAncestor(hasTestTag("standings.list")))
            .assertDoesNotExist()
        rule.onNodeWithTag("standings.mode.Division").performClick().assertIsSelected()
        rule.onNodeWithText("Atlantic").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("standings.view.Western").performClick().assertIsSelected()
        rule.onNodeWithText("Central").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("standings.view.League").performClick().assertIsSelected()
        // Scoped for the same reason: the chip also says "NHL", so this asks for the table's own heading.
        rule
            .onNode(hasText("NHL") and hasAnyAncestor(hasTestTag("standings.list")))
            .performScrollTo()
            .assertIsDisplayed()
    }

    private fun openStandingsFromColdStart() {
        assertTrue("No destination has run before mounting the shell", app.requests.isEmpty())
        rule.setContent { RouxTheme { RouxNavHost() } }
        rule.enterLeagueMode()
        // Scores is the start destination. Go directly to Standings without interacting with Scores
        // or Teams, so neither can initialise the standings repository on this destination's behalf.
        rule.onNode(hasText("Standings") and isSelectable()).performClick().assertIsSelected()
        // The chrome composes before the table does, so wait for a real row: the Eastern playoff picture is the
        // page that opens, and the whole league is one tab away.
        val anyRow =
            SemanticsMatcher("standings row") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("standings.row.") == true
            }
        rule.waitUntil(timeoutMillis = 10_000) {
            rule.onAllNodes(anyRow).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("standings.view.Eastern").assertIsSelected()
        rule.onNodeWithText("Atlantic").assertIsDisplayed()
        rule
            .onAllNodes(
                SemanticsMatcher("bottom navigation destination") {
                    it.config.getOrNull(PrimaryControlTag)?.startsWith("nav.") == true
                },
            ).assertCountEquals(4) // the menu seat plus the three destinations
        rule.onNode(hasText("Teams") and isSelectable()).assertIsNotSelected()
    }
}
