package net.montycasa.roux.ui.nav

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import net.montycasa.roux.domain.model.AppLocation
import net.montycasa.roux.ui.scores.ScoreFixture
import net.montycasa.roux.ui.scores.ScoresIntegrationApp
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.After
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

/**
 * A cold launch reopens the stored location, and only a location this build can actually draw.
 *
 * The tests drive the shipped host over the real preference store so the record survives a process restart in the
 * only way that matters: as bytes. A stored detail page opens, a stored tab opens, an unknown tab or route is ignored
 * rather than navigated to, and a notification tap outranks whatever was stored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScoresIntegrationApp::class, qualifiers = "en-rUS-w411dp-h923dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResumeLocationTest {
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

    @After
    @OptIn(DelicateCoilApi::class)
    fun tearDown() {
        SingletonImageLoader.get(app).shutdown()
        SingletonImageLoader.reset()
    }

    @Test
    fun aStoredLocationOnADetailRouteOpensThatPage() {
        seed(AppLocation(leagueId = "nhl", tab = "teams", route = "team/ANA?league=nhl"))
        launch()

        waitForTag("team.page.ANA")
        rule.onNodeWithTag("team.name").assertExists()
    }

    @Test
    fun aStoredTabWithNoRouteOpensThatTab() {
        seed(AppLocation(leagueId = "nhl", tab = "teams", route = null))
        launch()

        waitForTag("teams.list")
        rule.onNode(hasText("Teams") and isSelectable()).assertIsSelected()
        assertTrue("a stored tab must not be replaced by a detail page", nodes("team.page.ANA").isEmpty())
    }

    @Test
    fun anUnknownTabFallsBackToScoresAndTheAppStillOpens() {
        // The store refuses to read a tab this build does not offer, so this is the same as no stored location.
        seed(AppLocation(leagueId = "nhl", tab = "settings", route = null))
        launch()

        waitForTag("scores.list")
        rule.onNode(hasText("Scores") and isSelectable()).assertIsSelected()
    }

    @Test
    fun anUnknownRouteFallsBackToScoresAndTheAppStillOpens() {
        seed(AppLocation(leagueId = "nhl", tab = "scores", route = "https://example.invalid/not-a-destination"))
        launch()

        waitForTag("scores.list")
        rule.onNode(hasText("Scores") and isSelectable()).assertIsSelected()
        assertTrue(nodes("team.page.ANA").isEmpty())
        assertTrue(nodes("detail.back").isEmpty())
    }

    @Test
    fun noStoredLocationBehavesExactlyAsToday() {
        launch()

        waitForTag("scores.list")
        rule.onNode(hasText("Scores") and isSelectable()).assertIsSelected()
    }

    @Test
    fun navigatingToATeamPageAndBackSavesTheDetailRouteAndThenTheTab() {
        launch()
        waitForTag("scores.list")

        rule.onNode(hasText("Teams") and isSelectable()).performClick()
        rule.waitUntil(timeoutMillis = 10_000) { nodes("teams.row.body.ANA").isNotEmpty() }
        rule.onNodeWithTag("teams.row.body.ANA").performClick()
        waitForTag("team.page.ANA")

        waitUntilStored { location -> location?.route == "team/ANA?league=nhl" && location.tab == "teams" }

        rule.onNodeWithTag("team.back").performClick()
        rule.waitUntil(timeoutMillis = 10_000) { nodes("teams.list").isNotEmpty() }
        waitUntilStored { location -> location?.route == null && location?.tab == "teams" }
    }

    @Test
    fun aNotificationRequestBeatsTheStoredRouteAndTheStoredOneIsNotReplayed() {
        seed(AppLocation(leagueId = "nhl", tab = "teams", route = "team/ANA?league=nhl"))
        val requestedId =
            ScoreFixture.games
                .first()
                .getValue("id")
                .jsonPrimitive.content
        launch(requestedGame = GameRequest(requestedId, nonce = 1))

        waitForTag("detail.back")
        rule.onNodeWithTag("team.page.ANA").assertDoesNotExist()

        // Back from the notification's game must land on the tabs, not on a stored club page restored alongside it.
        rule.onNodeWithTag("detail.back").performClick()
        rule.waitUntil(timeoutMillis = 10_000) { nodes("scores.list").isNotEmpty() }
        rule.onNodeWithTag("team.page.ANA").assertDoesNotExist()
    }

    private fun seed(location: AppLocation) {
        runBlocking { app.container.preferences.saveAppLocation(location) }
    }

    private fun launch(requestedGame: GameRequest? = null) {
        rule.setContent {
            RouxTheme {
                RouxNavHost(requestedGame = requestedGame)
            }
        }
    }

    private fun nodes(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes()

    private fun waitForTag(tag: String) {
        rule.waitUntil(timeoutMillis = 15_000) { nodes(tag).isNotEmpty() }
    }

    private fun waitUntilStored(predicate: (AppLocation?) -> Boolean) {
        rule.waitUntil(timeoutMillis = 15_000) {
            runBlocking {
                predicate(
                    app.container.preferences
                        .observeAppLocation()
                        .first(),
                )
            }
        }
    }
}
