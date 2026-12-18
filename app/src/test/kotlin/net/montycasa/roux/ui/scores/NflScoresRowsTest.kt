package net.montycasa.roux.ui.scores

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflGameDetail
import net.montycasa.roux.ui.nav.RouxNavHost
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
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
 * Football's scoreboard draws rows, and a row opens football's game page.
 *
 * Neither half was covered before, and both failed silently. The harness answered every date with an empty day, so a
 * scoreboard showing no rows looked exactly like a scoreboard whose league was broken; and the row itself was
 * deliberately left dead while the game page did not exist, which a reader experiences as "nothing happens in NFL".
 * This test dates the request to a captured day, asserts the row is drawn, and asserts that tapping it lands on
 * football's page rather than nothing at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ScoresIntegrationApp::class, qualifiers = "en-rUS-w411dp-h923dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflScoresRowsTest {
    private val testScheduler = TestCoroutineScheduler()
    private val testDispatcher = StandardTestDispatcher(testScheduler)

    val rule = createComposeRule(effectContext = testDispatcher)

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
    fun aFootballDayDrawsItsGameAndTheRowOpensFootballsPage() {
        // The summary fetch runs on this rule's test dispatcher, retargeted here (see
        // `ScoresIntegrationApp.engineDispatcher`), and `loadSummary` below drives that scheduler
        // to completion under a generous 120s budget. Together they take the tap-to-hero path off
        // the 15s wall-clock race it kept losing in the full suite (isolated it is ~0.4s; in-suite
        // it timed out — see `loadSummary`), while a load that never finishes now fails within
        // ~2 minutes naming its event and phase instead of hanging the suite to the task timeout.
        // The page's own view model still loads the summary through the real repository, cache
        // and engine handler — only the thread that runs the handler, and who waits for it, change.
        app.engineDispatcher.target = testDispatcher
        rule.setContent { RouxTheme { RouxNavHost() } }
        rule.waitForIdle()

        // The football ids the harness actually serves for the clock's week: the week fallback capture
        // (ScoreFixtures answers any unlisted week with it) holds exactly one game, and a matcher over
        // these ids can never select a row of another league - hockey ids are a different shape entirely.
        val footballIds = servedFootballIds()
        val footballRow =
            SemanticsMatcher("a football game row") { node ->
                node.config
                    .getOrNull(SemanticsProperties.TestTag)
                    ?.removePrefix("scores.game.")
                    ?.let { it in footballIds } == true
            }
        // A league-blind row matcher, the one this test used to select with: the guard below counts
        // hockey's rows with it.
        val anyScoredRow =
            SemanticsMatcher("a scored game row") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("scores.game.") == true
            }

        // Guard, while hockey's page is what the app draws: its rows are there, and the football matcher
        // selects none of them. Deterministic - it proves the matcher is league-specific without needing
        // the league-switch race to happen.
        rule.waitUntil(timeoutMillis = 15_000) {
            rule.onAllNodes(anyScoredRow).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            "the football matcher must select none of hockey's rows",
            0,
            rule.onAllNodes(footballRow).fetchSemanticsNodes().size,
        )

        // Football through the control a reader uses: the league menu, pulled up from the bar.
        rule.onNodeWithTag("nav.bar").performTouchInput {
            down(center)
            moveBy(Offset(0f, -2000f))
            up()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("leagues.nfl").performClick()
        rule.waitForIdle()

        rule.onNode(hasText("Scores") and isSelectable()).performClick()
        rule.waitForIdle()

        // The one football row the served week draws: the matcher above only ever matches football ids,
        // so this wait cannot be satisfied by hockey's rows.
        rule.waitUntil(timeoutMillis = 15_000) {
            rule.onAllNodes(footballRow).fetchSemanticsNodes().isNotEmpty()
        }
        // [0] is unambiguous, and said so: the served week holds exactly this one game, Green Bay at
        // Los Angeles (`401873079`).
        rule.onAllNodes(footballRow).assertCountEquals(1)
        val row = rule.onAllNodes(footballRow)[0]
        val eventId =
            row
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.TestTag)
                ?.removePrefix("scores.game.")
                ?: error("a football row must name its game")
        assertEquals("the tapped row is the served week's only game", "401873079", eventId)

        // Load this game's summary through the real repository before tapping, so the tap's own
        // load is the cache hit production would serve a reader who had just seen the summary.
        // The captured rows are finals (the scoreboard adapter maps STATUS_FINAL to Final, and
        // every capture this harness serves is final), so Final is the state the page will ask
        // with. `loadSummary` allows 120s: a suite-JVM stall during the fetch, parse or cache put
        // is absorbed there instead of spent from the hero wait below, while a load that never
        // finishes fails within that budget naming this event instead of hanging the suite.
        assertNotNull("the tapped game's summary must load", loadSummary(eventId, forceRefresh = true).data)
        row.performClick()

        // The page loads the same summary again after navigation (a cache hit now, started at
        // the tap). Wait for that work the same way (120s budget, named failure on expiry): when
        // this identical load returns, the page's load — the same parse, started moments
        // earlier — has landed too, leaving the hero wait below only the emit and the
        // composition on the test scheduler.
        assertNotNull("the tapped game's summary must load on its page", loadSummary(eventId, forceRefresh = false).data)

        rule.waitUntil(timeoutMillis = 15_000) {
            rule.onAllNodesWithTag("nflGame.hero").fetchSemanticsNodes().isNotEmpty()
        }
        // The hero that answered is this game's: the fixed clock lands in Week 7, whose capture
        // the harness serves for any unlisted week carries one game, Green Bay at Los Angeles
        // (`401873079`), and [0] is its only row.
        rule.onNodeWithTag("nflGame.hero.away.name").assertTextEquals("Packers")
        rule.onNodeWithTag("nflGame.hero.home.name").assertTextEquals("Rams")
        // Hockey's page must not be what answered: its pager is the tag only it carries.
        rule.onAllNodesWithTag("detail.pager").assertCountEquals(0)
    }

    /** The football event ids the harness serves for the clock's week: the one game of the fallback capture. */
    private fun servedFootballIds(): Set<String> =
        Json
            .parseToJsonElement(ScoreFixture.nfl("2026-10-24", "nfl-scoreboard-2026-10-24.json").decodeToString())
            .jsonObject
            .getValue("events")
            .jsonArray
            .map {
                it.jsonObject
                    .getValue("id")
                    .jsonPrimitive.content
            }.toSet()

    /**
     * Runs one summary load to completion, driving the test scheduler the engine runs on while
     * the repository's IO work (cache files, parse) finishes in parallel. Completion — or the
     * load's own failure, rethrown by `await` — is the signal, subject to a generous 120s
     * wall-clock budget: far above the worst stall seen in the suite (~15s), so a merely slow
     * load is still absorbed here instead of spending the hero wait's 15s, but a load that
     * never finishes fails within ~2 minutes naming the event and this load's phase (prime or
     * post-tap) instead of spinning until the 15-minute task timeout kills the step with no
     * result at all.
     */
    private fun loadSummary(
        eventId: String,
        forceRefresh: Boolean,
    ): Loadable<NflGameDetail?> {
        val phase = if (forceRefresh) "prime" else "post-tap"
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val deferred =
            scope.async {
                val gameId = GameId(League.NFL, eventId)
                if (forceRefresh) {
                    app.container.nflGameDetail.refresh(gameId, GameState.Final)
                } else {
                    app.container.nflGameDetail.load(gameId, GameState.Final)
                }
            }
        try {
            val deadlineNanos = System.nanoTime() + SUMMARY_LOAD_TIMEOUT_NANOS
            while (!deferred.isCompleted) {
                if (System.nanoTime() >= deadlineNanos) {
                    job.cancel()
                    fail(
                        "summary load for event $eventId did not finish within 120s during the " +
                            "$phase load; the load never completed instead of merely being slow",
                    )
                }
                testScheduler.runCurrent()
                Thread.sleep(10)
            }
            return runBlocking { deferred.await() }
        } finally {
            job.cancel()
        }
    }

    private companion object {
        /** 120s in nanoseconds: generous against the ~15s worst observed stall, far below the task timeout. */
        const val SUMMARY_LOAD_TIMEOUT_NANOS = 120_000_000_000L
    }
}
