package net.montycasa.roux.ui.scores

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.policy.FavoritesHint
import net.montycasa.roux.ui.reach.PrimaryControlTag
import net.montycasa.roux.ui.reach.Reach
import net.montycasa.roux.ui.reach.assertPrimaryControlsReachable
import net.montycasa.roux.ui.reach.reachTargets
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScoresScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val date = "2025-10-25"
    private val index = listOf(DateIndexEntry("2025-10-28", 2), DateIndexEntry(date, 0))
    private val fresh = ScoresUiState(date, today = date, freshness = Freshness.Fresh, dateIndex = index)
    private val game =
        Game(
            id = GameId(League.NHL, "2025020123"),
            date = date,
            state = GameState.Scheduled,
            home = TeamRef(TeamKey(League.NHL, "TOR"), name = "Toronto Maple Leafs"),
            away = TeamRef(TeamKey(League.NHL, "MTL"), name = "Montréal Canadiens"),
            startTimeUtc = Instant.parse("2025-10-25T23:00:00Z"),
        )
    private val stale =
        fresh.copy(
            rows = listOf(game),
            freshness = Freshness.Stale(Instant.parse("2025-10-25T23:42:00Z")),
        )
    private val offSeasonCard =
        ScoresUiState(
            selectedDate = "2026-06-14",
            today = "2026-07-20",
            rows = listOf(game.copy(id = GameId(League.NHL, "2025030411"), date = "2026-06-14", state = GameState.Final)),
            freshness = Freshness.Fresh,
            dateIndex = listOf(DateIndexEntry("2026-06-14", 1), DateIndexEntry("2026-07-20", 0)),
            offSeason = OffSeasonUi("2026-06-14", "2026-09-19", "2025–26"),
        )
    private val offSeasonDark =
        ScoresUiState(
            selectedDate = "2026-07-20",
            today = "2026-07-20",
            freshness = Freshness.Fresh,
            dateIndex = listOf(DateIndexEntry("2026-06-14", 1), DateIndexEntry("2026-07-20", 0)),
            offSeason = OffSeasonUi("2026-06-14", "2026-09-19", "2025–26"),
        )
    private val offSeasonOpener =
        ScoresUiState(
            selectedDate = "2026-09-29",
            today = "2026-07-20",
            rows = listOf(game.copy(id = GameId(League.NHL, "2026020001"), date = "2026-09-29", state = GameState.Final)),
            freshness = Freshness.Fresh,
            dateIndex = listOf(DateIndexEntry("2026-06-14", 1), DateIndexEntry("2026-09-29", 1)),
            offSeason =
                OffSeasonUi(
                    "2026-06-14",
                    "2026-09-19",
                    "2025–26",
                    openingNight = OpeningNightUi("2026-09-29", "2026–27"),
                ),
        )
    private val suppliedState = mutableStateOf(fresh)
    private val fontScale = mutableStateOf(1f)

    private fun launchScreen(
        state: ScoresUiState = fresh,
        onRefresh: () -> Unit = {},
        onGameClick: (Game) -> Unit = {},
        onSelectDate: (String) -> Unit = {},
    ) {
        suppliedState.value = state
        rule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale.value)) {
                RouxTheme {
                    ScoresScreen(suppliedState.value, onRefresh, onGameClick, onSelectDate)
                }
            }
        }
    }

    @Test
    fun aSwipeStepsTheDateInsteadOfLeavingTheScreen() {
        val picked = mutableListOf<String>()
        // 10-28 sits before 10-25 in the loaded index, so a leftward swipe has a date to step to.
        launchScreen(fresh.copy(selectedDate = "2025-10-28"), onSelectDate = { picked += it })
        // The screen keeps the gesture, so this steps the day rather than leaving Scores.
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(listOf(date), picked)
    }

    /**
     * Football pages are its game days: Thu to Sun to Mon directly, with no empty Friday or Saturday
     * page between them, and the shelf arrow and the calendar dots read that same sparse index.
     */
    @Test
    fun nflSwipesGoFromThursdayToSundayToMondayWithNoEmptyDayBetween() {
        val thu = "2026-10-29"
        val sun = "2026-11-01"
        val mon = "2026-11-02"

        fun nflGame(
            gameDate: String,
            id: String,
        ): Game =
            game.copy(
                id = GameId(League.NFL, id),
                date = gameDate,
                home = TeamRef(TeamKey(League.NFL, "PHI"), name = "Philadelphia Eagles"),
                away = TeamRef(TeamKey(League.NFL, "DAL"), name = "Dallas Cowboys"),
            )
        val thuGame = nflGame(thu, "nfl-thu")
        val sunGame = nflGame(sun, "nfl-sun")
        val monGame = nflGame(mon, "nfl-mon")
        val byDate = mapOf(thu to listOf(thuGame), sun to listOf(sunGame), mon to listOf(monGame))
        val picked = mutableListOf<String>()
        val nflState =
            ScoresUiState(
                selectedDate = thu,
                today = "2026-10-27",
                freshness = Freshness.Fresh,
                loadedDate = thu,
                rows = listOf(thuGame),
                dateIndex = listOf(DateIndexEntry(thu, 1), DateIndexEntry(sun, 16), DateIndexEntry(mon, 1)),
                rowsByDate = byDate,
                selectedLeagueId = "nfl",
                favouritesOnly = false,
            )
        launchScreen(
            nflState,
            onSelectDate = { pickedDate ->
                picked += pickedDate
                suppliedState.value =
                    suppliedState.value.copy(
                        selectedDate = pickedDate,
                        loadedDate = pickedDate,
                        rows = byDate[pickedDate].orEmpty(),
                    )
            },
        )
        rule.onNodeWithTag("scores.game.${thuGame.id.value}").assertIsDisplayed()

        // The shelf's next arrow steps to the next game day, not to Friday.
        rule.onNodeWithTag("scores.next").performClick()
        rule.waitForIdle()
        assertEquals(listOf(sun), picked)
        rule.onNodeWithTag("scores.game.${sunGame.id.value}").assertIsDisplayed()

        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(listOf(sun, mon), picked)
        rule.onNodeWithTag("scores.game.${monGame.id.value}").assertIsDisplayed()
        rule.onNodeWithText("No games on Fri, Oct 30").assertDoesNotExist()
        rule.onNodeWithText("No games on Sat, Oct 31").assertDoesNotExist()

        // Past Monday there is no page: Friday and Saturday were never pages to land on.
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(listOf(sun, mon), picked)

        rule.onNodeWithTag("scores.dateLabel").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("calendar.dot.$mon", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("calendar.dot.2026-10-30", useUnmergedTree = true).assertDoesNotExist()
    }

    /**
     * When the index grows at the near end - the week before Thursday arriving while Thursday is on
     * screen - the new days become pages without the visible page changing its date.
     */
    @Test
    fun prependingGameDaysKeepsTheVisiblePageOnItsDate() {
        val prevThu = "2026-10-22"
        val prevSun = "2026-10-25"
        val prevMon = "2026-10-26"
        val thu = "2026-10-29"
        val sun = "2026-11-01"
        val mon = "2026-11-02"

        fun nflGame(
            gameDate: String,
            id: String,
        ): Game =
            game.copy(
                id = GameId(League.NFL, id),
                date = gameDate,
                home = TeamRef(TeamKey(League.NFL, "PHI"), name = "Philadelphia Eagles"),
                away = TeamRef(TeamKey(League.NFL, "DAL"), name = "Dallas Cowboys"),
            )
        val prevMonGame = nflGame(prevMon, "nfl-prev-mon")
        val thuGame = nflGame(thu, "nfl-thu")
        val byDate =
            mapOf(
                prevThu to listOf(nflGame(prevThu, "nfl-prev-thu")),
                prevSun to listOf(nflGame(prevSun, "nfl-prev-sun")),
                prevMon to listOf(prevMonGame),
                thu to listOf(thuGame),
                sun to listOf(nflGame(sun, "nfl-sun")),
                mon to listOf(nflGame(mon, "nfl-mon")),
            )
        val picked = mutableListOf<String>()
        val nflState =
            ScoresUiState(
                selectedDate = thu,
                today = "2026-10-27",
                freshness = Freshness.Fresh,
                loadedDate = thu,
                rows = listOf(thuGame),
                dateIndex = listOf(DateIndexEntry(thu, 1), DateIndexEntry(sun, 16), DateIndexEntry(mon, 1)),
                rowsByDate = byDate,
                selectedLeagueId = "nfl",
                favouritesOnly = false,
            )
        launchScreen(
            nflState,
            onSelectDate = { pickedDate ->
                picked += pickedDate
                suppliedState.value =
                    suppliedState.value.copy(
                        selectedDate = pickedDate,
                        loadedDate = pickedDate,
                        rows = byDate[pickedDate].orEmpty(),
                    )
            },
        )
        rule.onNodeWithTag("scores.game.${thuGame.id.value}").assertIsDisplayed()

        // The week before arrives at the front of the index while Thursday is on screen.
        rule.runOnIdle {
            suppliedState.value =
                suppliedState.value.copy(
                    dateIndex =
                        listOf(
                            DateIndexEntry(prevThu, 1),
                            DateIndexEntry(prevSun, 16),
                            DateIndexEntry(prevMon, 1),
                        ) + suppliedState.value.dateIndex,
                )
        }
        rule.waitForIdle()

        // No pick was made for us, and Thursday is still the page on screen.
        assertEquals(emptyList<String>(), picked)
        rule.onNodeWithTag("scores.game.${thuGame.id.value}").assertIsDisplayed()

        rule.onRoot().performTouchInput { swipeRight() }
        rule.waitForIdle()
        assertEquals(listOf(prevMon), picked)
        rule.onNodeWithTag("scores.game.${prevMonGame.id.value}").assertIsDisplayed()
    }

    /**
     * The pages belong to the league: switching the routed league rebuilds them, so Thursday's next
     * page is football's Sunday and never hockey's Friday, even when both leagues hold Thursday.
     */
    @Test
    fun switchingLeagueRebuildsThePagerPagesForTheNewLeague() {
        val thu = "2026-10-29"
        val fri = "2026-10-30"
        val sun = "2026-11-01"
        val mon = "2026-11-02"
        val nhlThu =
            game.copy(
                id = GameId(League.NHL, "nhl-thu"),
                date = thu,
            )
        val nflThu =
            game.copy(
                id = GameId(League.NFL, "nfl-thu"),
                date = thu,
                home = TeamRef(TeamKey(League.NFL, "PHI"), name = "Philadelphia Eagles"),
                away = TeamRef(TeamKey(League.NFL, "DAL"), name = "Dallas Cowboys"),
            )
        val picked = mutableListOf<String>()
        launchScreen(
            ScoresUiState(
                selectedDate = thu,
                today = thu,
                freshness = Freshness.Fresh,
                loadedDate = thu,
                rows = listOf(nhlThu),
                dateIndex =
                    listOf("2026-10-28", thu, fri, "2026-10-31").map { DateIndexEntry(it, 1) },
                rowsByDate = mapOf(thu to listOf(nhlThu)),
                favouritesOnly = false,
            ),
            onSelectDate = { picked += it },
        )
        rule.onNodeWithTag("scores.game.${nhlThu.id.value}").assertIsDisplayed()

        rule.runOnIdle {
            suppliedState.value =
                ScoresUiState(
                    selectedDate = thu,
                    today = thu,
                    freshness = Freshness.Fresh,
                    loadedDate = thu,
                    rows = listOf(nflThu),
                    dateIndex = listOf(DateIndexEntry(thu, 1), DateIndexEntry(sun, 16), DateIndexEntry(mon, 1)),
                    rowsByDate = mapOf(thu to listOf(nflThu)),
                    selectedLeagueId = "nfl",
                    favouritesOnly = false,
                )
        }
        rule.waitForIdle()
        rule.onNodeWithTag("scores.game.${nflThu.id.value}").assertIsDisplayed()
        rule.onNodeWithTag("scores.game.${nhlThu.id.value}").assertDoesNotExist()

        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(listOf(sun), picked)
    }

    @Test
    fun aDayBeingReloadedKeepsTheRowsItAlreadyHad() {
        // The state can name the day while its rows are still empty - that is what a reload looks like. A page that
        // draws nothing in that window is the frame that went blank on the device, so the rows already known for the
        // day have to carry it.
        launchScreen(
            fresh.copy(
                rows = emptyList(),
                loadedDate = date,
                isRefreshing = true,
                rowsByDate = mapOf(date to listOf(game)),
            ),
        )
        rule.onNodeWithTag("scores.game.${game.id.value}").assertExists()
    }

    @Test
    fun aDayWithCachedRowsNeverShowsTheLoadingCopy() {
        // The device recording: mid-swipe the screen went to "Loading scores..." for two frames while the page it
        // was on had rows all along. A selection that has not loaded yet reports Freshness.Missing with no rows -
        // that is a fact about the *selected* day - and the page was reading it as a fact about every page, so a
        // neighbour with cached games traded real content for a loading line. The copy belongs to a page that has
        // nothing to draw, not to the screen.
        launchScreen(
            fresh.copy(
                rows = emptyList(),
                loadedDate = null,
                freshness = Freshness.Missing,
                isRefreshing = true,
                rowsByDate = mapOf(date to listOf(game)),
            ),
        )

        rule.onNodeWithTag("scores.game.${game.id.value}").assertExists()
        rule.onNodeWithTag("scores.loading").assertDoesNotExist()
    }

    @Test
    fun anArrivingDayIndexDoesNotChangeThePageOnScreen() {
        val picked = mutableListOf<String>()
        launchScreen(fresh.copy(rows = listOf(game), loadedDate = date), onSelectDate = { picked += it })
        rule.onNodeWithText("No games on Sat, Oct 25").assertDoesNotExist()

        // A load lands and reports a wider window than the one the pages were built from - the day index gains a date
        // in front. The page on screen is addressed by position, so rebuilding the list for it would slide every page
        // one along: the day named by the strip would then belong to a different page's games.
        suppliedState.value =
            suppliedState.value.copy(
                dateIndex = listOf(DateIndexEntry("2025-10-24", 3)) + fresh.dateIndex,
                rowsByDate = mapOf(date to listOf(game)),
            )
        rule.waitForIdle()

        assertEquals(emptyList<String>(), picked)
        rule.onNodeWithTag("scores.game.${game.id.value}").assertExists()
    }

    @Test
    fun anEmptySelectedDayDoesNotDrawItsBannerOverANeighbourWithGames() {
        // The NFL shape: the feed reports no date index at all, but the pager still holds the days it was built
        // with under the league shown before, so Thursday and Friday sit side by side here. Friday loaded empty;
        // Thursday's game is remembered in rowsByDate from when it was the selection.
        val thursday = "2025-10-23"
        val friday = "2025-10-24"
        val thursdayGame =
            game.copy(
                id = GameId(League.NFL, "401671001"),
                date = thursday,
                home = TeamRef(TeamKey(League.NFL, "PHI"), name = "Philadelphia Eagles"),
                away = TeamRef(TeamKey(League.NFL, "DAL"), name = "Dallas Cowboys"),
            )
        val seeded =
            ScoresUiState(
                selectedDate = friday,
                today = friday,
                freshness = Freshness.Fresh,
                loadedDate = friday,
                rows = emptyList(),
                dateIndex = listOf(DateIndexEntry(thursday, 1), DateIndexEntry(friday, 0)),
                rowsByDate = mapOf(thursday to listOf(thursdayGame), friday to emptyList()),
            )
        val picked = mutableListOf<String>()
        launchScreen(seeded, onSelectDate = { picked += it })
        rule.runOnIdle { suppliedState.value = seeded.copy(dateIndex = emptyList()) }
        rule.waitForIdle()

        rule.onRoot().performTouchInput { swipeRight() }
        rule.waitForIdle()

        assertEquals(listOf(thursday), picked)
        rule.onNodeWithTag("scores.game.${thursdayGame.id.value}").assertIsDisplayed()
        rule.onNodeWithText("No games on Fri, Oct 24").assertDoesNotExist()
        rule.onNodeWithText("No games on Thu, Oct 23").assertDoesNotExist()
    }

    @Test
    fun anUncachedNeighbourPageDoesNotClaimAnEmptyDayFromTheSelection() {
        // Same retained pages as above, but Thursday was never loaded this session: nothing is known about it,
        // so its page must not borrow Friday's loaded verdict while the swipe is in flight.
        val thursday = "2025-10-23"
        val friday = "2025-10-24"
        val seeded =
            ScoresUiState(
                selectedDate = friday,
                today = friday,
                freshness = Freshness.Fresh,
                loadedDate = friday,
                rows = emptyList(),
                dateIndex = listOf(DateIndexEntry(thursday, 1), DateIndexEntry(friday, 0)),
                rowsByDate = mapOf(friday to emptyList()),
            )
        val picked = mutableListOf<String>()
        launchScreen(seeded, onSelectDate = { picked += it })
        rule.runOnIdle { suppliedState.value = seeded.copy(dateIndex = emptyList()) }
        rule.waitForIdle()

        rule.onRoot().performTouchInput { swipeRight() }
        rule.waitForIdle()

        assertEquals(listOf(thursday), picked)
        rule.onNodeWithText("No games on Fri, Oct 24").assertDoesNotExist()
        rule.onNodeWithText("No games on Thu, Oct 23").assertDoesNotExist()
    }

    @Test
    fun theOffSeasonCardDoesNotDrawOverANeighborWithGames() {
        // The selected day is the last game day, so its card is drawn there. The neighbor is a regular
        // day with its own cached games, so mid-swipe it must show those games without the card over them.
        val lastDate = "2026-06-14"
        val neighborDate = "2026-06-15"
        val lastGame =
            game.copy(id = GameId(League.NHL, "2025030411"), date = lastDate, state = GameState.Final)
        val neighborGame =
            game.copy(id = GameId(League.NHL, "2026061501"), date = neighborDate, state = GameState.Final)
        val seeded =
            ScoresUiState(
                selectedDate = lastDate,
                today = "2026-07-20",
                freshness = Freshness.Fresh,
                loadedDate = lastDate,
                rows = listOf(lastGame),
                dateIndex = listOf(DateIndexEntry(lastDate, 1), DateIndexEntry(neighborDate, 1)),
                rowsByDate = mapOf(lastDate to listOf(lastGame), neighborDate to listOf(neighborGame)),
                offSeason = OffSeasonUi(lastDate, "2026-09-19", "2025–26"),
                favouritesOnly = false,
            )
        val picked = mutableListOf<String>()
        launchScreen(seeded, onSelectDate = { picked += it })
        rule.onNodeWithTag("scores.offseason").assertIsDisplayed()

        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()

        assertEquals(listOf(neighborDate), picked)
        rule.onNodeWithTag("scores.game.${neighborGame.id.value}").assertIsDisplayed()
        rule.onNodeWithTag("scores.offseason").assertDoesNotExist()
    }

    @Test
    fun noFavoriteGamesHintDoesNotDrawOverANeighborWithGames() {
        // The selected day has no favorite games, so it claims the hint there. The neighbor has a cached
        // favorite game of its own, so mid-swipe it must show that game without the selected day's hint.
        val selectedDate = "2025-10-25"
        val neighborDate = "2025-10-26"
        val neighborGame =
            game.copy(id = GameId(League.NHL, "2025020124"), date = neighborDate)
        val seeded =
            ScoresUiState(
                selectedDate = selectedDate,
                today = selectedDate,
                freshness = Freshness.Fresh,
                loadedDate = selectedDate,
                rows = emptyList(),
                dateIndex = listOf(DateIndexEntry(selectedDate, 2), DateIndexEntry(neighborDate, 1)),
                rowsByDate =
                    mapOf(selectedDate to emptyList(), neighborDate to listOf(neighborGame)),
                favoritesHint = FavoritesHint.NoFavouriteGames,
                favouriteTeams = setOf(TeamKey(League.NHL, "TOR")),
            )
        val picked = mutableListOf<String>()
        val hint =
            "Your favorite teams have no games this day. Choose NHL in the leagues drawer to see all games."
        launchScreen(seeded, onSelectDate = { picked += it })
        rule.onNodeWithText(hint).assertIsDisplayed()

        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()

        assertEquals(listOf(neighborDate), picked)
        rule.onNodeWithTag("scores.game.${neighborGame.id.value}").assertIsDisplayed()
        rule.onNodeWithText(hint).assertDoesNotExist()
    }

    @Test
    fun anUncachedNeighborDoesNotClaimTheOffSeasonCard() {
        // The neighbor was never loaded this session, so nothing is known about it: it must not borrow
        // the selected last game day's card while the swipe is in flight.
        val lastDate = "2026-06-14"
        val neighborDate = "2026-06-15"
        val lastGame =
            game.copy(id = GameId(League.NHL, "2025030411"), date = lastDate, state = GameState.Final)
        val seeded =
            ScoresUiState(
                selectedDate = lastDate,
                today = "2026-07-20",
                freshness = Freshness.Fresh,
                loadedDate = lastDate,
                rows = listOf(lastGame),
                dateIndex = listOf(DateIndexEntry(lastDate, 1), DateIndexEntry(neighborDate, 1)),
                rowsByDate = mapOf(lastDate to listOf(lastGame)),
                offSeason = OffSeasonUi(lastDate, "2026-09-19", "2025–26"),
                favouritesOnly = false,
            )
        val picked = mutableListOf<String>()
        launchScreen(seeded, onSelectDate = { picked += it })
        rule.onNodeWithTag("scores.offseason").assertIsDisplayed()

        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()

        assertEquals(listOf(neighborDate), picked)
        rule.onNodeWithTag("scores.offseason").assertDoesNotExist()
    }

    @Test
    fun anUncachedNeighborDoesNotClaimTheNoFavoriteGamesHint() {
        // Same unknown neighbor, for the favorites hint: the selected day's verdict is not the neighbor's.
        val selectedDate = "2025-10-25"
        val neighborDate = "2025-10-26"
        val seeded =
            ScoresUiState(
                selectedDate = selectedDate,
                today = selectedDate,
                freshness = Freshness.Fresh,
                loadedDate = selectedDate,
                rows = emptyList(),
                dateIndex = listOf(DateIndexEntry(selectedDate, 2), DateIndexEntry(neighborDate, 1)),
                rowsByDate = mapOf(selectedDate to emptyList()),
                favoritesHint = FavoritesHint.NoFavouriteGames,
                favouriteTeams = setOf(TeamKey(League.NHL, "TOR")),
            )
        val picked = mutableListOf<String>()
        val hint =
            "Your favorite teams have no games this day. Choose NHL in the leagues drawer to see all games."
        launchScreen(seeded, onSelectDate = { picked += it })
        rule.onNodeWithText(hint).assertIsDisplayed()

        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()

        assertEquals(listOf(neighborDate), picked)
        rule.onNodeWithText(hint).assertDoesNotExist()
        rule.onNodeWithText("No games on", substring = true).assertDoesNotExist()
    }

    @Test
    fun pickTeamsHintShowsOnEveryPage() {
        // No favorites are picked on any day, so this hint is screen-wide by nature: it belongs on the
        // neighbor page too, unlike the per-day hints above.
        val selectedDate = "2025-10-25"
        val neighborDate = "2025-10-26"
        val neighborGame =
            game.copy(id = GameId(League.NHL, "2025020124"), date = neighborDate)
        val seeded =
            ScoresUiState(
                selectedDate = selectedDate,
                today = selectedDate,
                freshness = Freshness.Fresh,
                loadedDate = selectedDate,
                rows = listOf(game),
                dateIndex = listOf(DateIndexEntry(selectedDate, 1), DateIndexEntry(neighborDate, 1)),
                rowsByDate =
                    mapOf(selectedDate to listOf(game), neighborDate to listOf(neighborGame)),
                favoritesHint = FavoritesHint.PickTeams,
                favouritesOnly = false,
            )
        val picked = mutableListOf<String>()
        val hint = "You haven’t picked favorite teams yet. Choose teams in the Teams tab."
        launchScreen(seeded, onSelectDate = { picked += it })
        rule.onNodeWithText(hint).assertIsDisplayed()

        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()

        assertEquals(listOf(neighborDate), picked)
        rule.onNodeWithTag("scores.game.${neighborGame.id.value}").assertIsDisplayed()
        rule.onNodeWithText(hint).assertIsDisplayed()
    }

    @Test
    fun offSeasonCardNamesTheSeasonAndTheNextGamesAboveTheLastGames() {
        launchScreen(offSeasonCard)

        rule.onNodeWithTag("scores.offseason").assertIsDisplayed()
        rule
            .onNodeWithText("Off-season · Last games of 2025–26 · Next games Sat, Sep 19")
            .assertIsDisplayed()
        rule.onNodeWithTag("scores.game.2025030411").assertIsDisplayed()
        rule.onNodeWithText("Show last games").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h923dp-420dpi")
    fun openerCardNamesTheSeasonAndShowsLastGamesOnOneLine() {
        val selected = mutableListOf<String>()
        launchScreen(offSeasonOpener, onSelectDate = { selected += it })

        val copy = "Off-season · 2026–27 opens Tue, Sep 29"
        rule.onNodeWithText(copy).assertIsDisplayed()
        val copyBounds = rule.onNodeWithText(copy).getUnclippedBoundsInRoot()
        val copyHeight = copyBounds.bottom - copyBounds.top
        assertTrue("opener copy must fit one line, height was $copyHeight", copyHeight.value <= 32f)
        rule.onNodeWithText("No games until Sat, Sep 19").assertDoesNotExist()
        rule.onNodeWithText("Show last games").assertIsDisplayed().performClick()
        assertEquals(listOf("2026-06-14"), selected)
        assertReach(offSeasonOpener, "scores.showLastGames")
    }

    @Test
    fun emptyDarkDayShowsNoGamesUntilAndA56DpShowLastGamesButton() {
        val selected = mutableListOf<String>()
        launchScreen(offSeasonDark, onSelectDate = { selected += it })

        rule.onNodeWithText("No games until Sat, Sep 19").assertIsDisplayed()
        rule.onNodeWithText("No games on Mon, Jul 20").assertDoesNotExist()
        rule
            .onNodeWithText("Show last games")
            .assertIsDisplayed()
            .assertHeightIsEqualTo(56.dp)
            .performClick()
        assertEquals(listOf("2026-06-14"), selected)
        assertReach(offSeasonDark, "scores.showLastGames")
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h780dp-420dpi")
    fun offSeasonCopyWrapsAtDoubleTypeOnTheSmallPhone() {
        launchScreen(offSeasonCard)
        rule.runOnIdle { fontScale.value = 2f }
        rule
            .onNodeWithText("Off-season · Last games of 2025–26 · Next games Sat, Sep 19")
            .assertIsDisplayed()

        rule.runOnIdle { suppliedState.value = offSeasonDark }
        rule.onNodeWithText("No games until Sat, Sep 19").assertIsDisplayed()
        rule.onNodeWithText("Show last games").assertIsDisplayed()
    }

    @Test
    fun aBackwardSwipeOnTheFirstLoadedDateDoesNothing() {
        val picked = mutableListOf<String>()
        // 10-25 is the first loaded date; there is nothing behind it to step to.
        launchScreen(fresh.copy(dateIndex = fresh.dateIndex.drop(1)), onSelectDate = { picked += it })
        rule.onRoot().performTouchInput { swipeRight() }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), picked)
    }

    /**
     * Hockey's pager is append-only. Its dense index re-centers on the selected day on every load, so
     * loading the first page delivers three earlier days; those must not become pages in front, or
     * hockey could swipe backward past the window it was built with forever. Football prepends; hockey
     * does not.
     */
    @Test
    fun hockeyDoesNotGrowItsPagesAtTheFrontWhenEarlierDaysArrive() {
        val days = listOf("2026-10-23", "2026-10-24", "2026-10-25", "2026-10-26", "2026-10-27", "2026-10-28", "2026-10-29")
        val first = "2026-10-26"
        val second = "2026-10-27"

        fun nhlGame(
            gameDate: String,
            id: String,
        ): Game = game.copy(id = GameId(League.NHL, id), date = gameDate)
        val byDate = days.associateWith { listOf(nhlGame(it, "hockey-$it")) }
        val firstGame = byDate.getValue(first).single()
        val secondGame = byDate.getValue(second).single()
        val picked = mutableListOf<String>()
        launchScreen(
            ScoresUiState(
                selectedDate = second,
                today = second,
                freshness = Freshness.Fresh,
                loadedDate = second,
                rows = listOf(secondGame),
                dateIndex = listOf("2026-10-26", second, "2026-10-28").map { DateIndexEntry(it, 1) },
                rowsByDate = byDate,
                favouritesOnly = false,
            ),
            onSelectDate = { pickedDate ->
                picked += pickedDate
                suppliedState.value =
                    suppliedState.value.copy(
                        selectedDate = pickedDate,
                        loadedDate = pickedDate,
                        rows = byDate[pickedDate].orEmpty(),
                    )
            },
        )
        rule.onNodeWithTag("scores.game.${secondGame.id.value}").assertIsDisplayed()

        // Back to the first page the pager was built with.
        rule.onRoot().performTouchInput { swipeRight() }
        rule.waitForIdle()
        assertEquals(listOf(first), picked)
        rule.onNodeWithTag("scores.game.${firstGame.id.value}").assertIsDisplayed()

        // That day's load re-centers hockey's dense index: three earlier days arrive in front of it.
        rule.runOnIdle {
            suppliedState.value =
                suppliedState.value.copy(dateIndex = days.map { DateIndexEntry(it, 1) })
        }
        rule.waitForIdle()
        assertEquals(listOf(first), picked)
        rule.onNodeWithTag("scores.game.${firstGame.id.value}").assertIsDisplayed()

        // The front did not grow: another backward swipe has nowhere to go.
        rule.onRoot().performTouchInput { swipeRight() }
        rule.waitForIdle()
        assertEquals(listOf(first), picked)
        rule.onNodeWithTag("scores.game.${firstGame.id.value}").assertIsDisplayed()
    }

    @Test
    fun emptyDateShowsTheExactDayAndNextGamesButtonNavigatesToTheIndexedDate() {
        val selected = mutableListOf<String>()
        launchScreen(onSelectDate = { selected += it })
        rule.onNodeWithText("No games on Sat, Oct 25").assertIsDisplayed()
        rule.onNodeWithText("Next games: Tue, Oct 28").assertIsDisplayed().performClick()
        assertEquals(listOf("2025-10-28"), selected)
    }

    @Test
    fun staleShowsTheDeviceClockAndRetryIsAPrimaryInTheBottomThirtyPercent() {
        val originalZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Honolulu"))
            var retries = 0
            launchScreen(stale, onRefresh = { retries++ })
            rule.onNodeWithText("Updated", substring = true).assertIsDisplayed()
            // The fixture is an older day, so it carries its date; 23:42Z is 1:42 PM in Honolulu.
            rule.onNodeWithText("Oct 25, 1:42 PM", substring = true).assertIsDisplayed()
            rule.onNodeWithText("Showing saved scores. They may be out of date.").assertIsDisplayed()
            rule.onNodeWithText("Retry").assertIsDisplayed().performClick()
            assertEquals(1, retries)
            assertReach(stale, "scores.retry")
            assertRecoveryInBottomThirtyPercent()
            // A cache from another day carries its date instead of a bare clock that would read as today.
            rule.runOnIdle {
                suppliedState.value = stale.copy(freshness = Freshness.Stale(Instant.parse("2025-12-26T00:42:00Z")))
            }
            rule.onNodeWithText("Updated", substring = true).assertIsDisplayed()
            rule.onNodeWithText("Dec 25", substring = true).assertIsDisplayed()
        } finally {
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun missingShowsAnErrorWithAPrimaryRetryThatRefreshes() {
        var retries = 0
        val missing = ScoresUiState(date, today = date, error = LoadError.Network)
        launchScreen(missing, onRefresh = { retries++ })
        rule.onNodeWithText("Couldn’t load scores.").assertIsDisplayed()
        rule.onNodeWithText("Check your connection and try again.").assertIsDisplayed()
        rule.onNodeWithText("No games on Sat, Oct 25").assertDoesNotExist()
        rule.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
        assertReach(missing, "scores.retry")
        assertRecoveryInBottomThirtyPercent()
    }

    @Test
    fun swipingDownCallsOnRefresh() {
        var refreshes = 0
        launchScreen(fresh.copy(rows = listOf(game)), onRefresh = { refreshes++ })
        rule.onNodeWithTag("scores.refresh").performTouchInput {
            swipe(Offset(center.x, height * 0.1f), Offset(center.x, height * 0.95f), durationMillis = 600)
        }
        rule.waitForIdle()
        assertEquals(1, refreshes)
    }

    @Test
    fun swipingAnEmptyDateAlsoRefreshes() {
        var refreshes = 0
        launchScreen(onRefresh = { refreshes++ })
        rule.onNodeWithTag("scores.refresh").performTouchInput {
            swipe(Offset(center.x, height * 0.1f), Offset(center.x, height * 0.95f), durationMillis = 600)
        }
        rule.waitForIdle()
        assertEquals(1, refreshes)
    }

    @Test
    fun tappingAGameRowCallsOnGameClickWithTheWholeRow() {
        // The detail route needs the row's teams, score and state to draw its hero before any endpoint answers.
        val clicked = mutableListOf<Game>()
        launchScreen(fresh.copy(rows = listOf(game)), onGameClick = { clicked += it })
        rule.onNodeWithTag("scores.game.${game.id.value}").performClick()
        assertEquals(listOf(game.id), clicked.map { it.id })
        assertEquals(listOf(game.away), clicked.map { it.away })
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h923dp-mdpi")
    fun gameCardsAreSeventySixDpWithEightDpPageGaps() {
        val next = game.copy(id = GameId(League.NHL, "2025020124"))
        launchScreen(fresh.copy(rows = listOf(game, next)))
        val first = rule.onNodeWithTag("scores.game.${game.id.value}")
        val second = rule.onNodeWithTag("scores.game.${next.id.value}")
        first.assertHeightIsEqualTo(76.dp)
        second.assertHeightIsEqualTo(76.dp)
        val gap = second.getUnclippedBoundsInRoot().top - first.getUnclippedBoundsInRoot().bottom
        assertEquals(8f, gap.value, 0.5f)
        first.assertWidthIsEqualTo(387.dp)
        // The rail's width is the width the widest state needs rather than a fixed number, so what
        // is asserted here is that every card draws it at the same width, and that it is never
        // narrower than the card's own floor.
        val rails = rule.onAllNodesWithTag(STATE_RAIL_TAG, useUnmergedTree = true)
        rails.assertCountEquals(2)
        val railWidth = rails[0].getUnclippedBoundsInRoot().width
        assertEquals(
            "every card draws its rail at the same width",
            railWidth,
            rails[1].getUnclippedBoundsInRoot().width,
        )
        assertTrue("the rail is $railWidth, under its 92 dp floor", railWidth >= 92.dp)
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h780dp-mdpi")
    fun gameCardGapEqualsReachMinimumAndTheWholeDayStillScrolls() {
        val games = (0..11).map { game.copy(id = GameId(League.NHL, "game-$it")) }
        launchScreen(fresh.copy(rows = games))
        val first = rule.onNodeWithTag("scores.game.${games[0].id.value}")
        val second = rule.onNodeWithTag("scores.game.${games[1].id.value}")
        first.assertHeightIsEqualTo(76.dp).assertWidthIsEqualTo(336.dp)
        rule
            .onAllNodesWithTag(STATE_RAIL_TAG, useUnmergedTree = true)[0]
            .assertWidthIsAtLeast(128.dp)
        rule.onAllNodesWithTag(CREST_TAG, useUnmergedTree = true)[0].assertWidthIsEqualTo(32.dp)
        val gap = second.getUnclippedBoundsInRoot().top - first.getUnclippedBoundsInRoot().bottom
        assertEquals(Reach.MIN_TARGET_GAP_DP, gap.value, 0.01f)
        listOf(1f, 2f).forEach { scale ->
            rule.runOnIdle { fontScale.value = scale }
            rule.onNodeWithTag("scores.list").performScrollToNode(hasTestTag("scores.game.${games.last().id.value}"))
            rule.onNodeWithTag("scores.game.${games.last().id.value}").assertIsDisplayed()
            val last = rule.onNodeWithTag("scores.game.${games.last().id.value}").getUnclippedBoundsInRoot()
            val list = rule.onNodeWithTag("scores.list").getUnclippedBoundsInRoot()
            assertTrue(last.top >= list.top && last.bottom <= list.bottom)
        }
    }

    @Test
    fun dateSelectionForwardsIntentAndTheShelfHasNoFavouritesToggle() {
        val selected = mutableListOf<String>()
        launchScreen(onSelectDate = { selected += it })
        rule.onNodeWithTag("scores.next").performClick()
        assertEquals(listOf("2025-10-26"), selected)
        rule.onNodeWithContentDescription("Favourites only").assertDoesNotExist()
        rule.onNode(SemanticsMatcher.expectValue(PrimaryControlTag, "scores.favourites")).assertDoesNotExist()
    }

    @Test
    fun failedRefreshKeepsRowsAndShowsANonBlockingBannerForEveryError() {
        launchScreen(fresh.copy(rows = listOf(game)))
        val errors =
            listOf(
                LoadError.Network,
                LoadError.Http(503),
                LoadError.Parse,
                LoadError.MismatchedDay(date, "2025-10-26"),
            )
        errors.forEach { error ->
            rule.runOnIdle { suppliedState.value = stale.copy(error = error) }
            rule.onNodeWithTag("scores.game.${game.id.value}").assertIsDisplayed()
            rule.onNodeWithText("Updated", substring = true).assertIsDisplayed()
            rule.onNodeWithText("7:42 PM", substring = true).assertIsDisplayed()
            rule.onNodeWithText("Couldn’t refresh. Showing saved scores.").assertIsDisplayed()
            rule.onNodeWithTag("scores.error").assertDoesNotExist()
            rule.onNodeWithText("Retry").assertIsDisplayed()
        }
        rule.runOnIdle { suppliedState.value = fresh.copy(rows = listOf(game)) }
        rule.onNodeWithText("7:42 PM", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Retry").assertDoesNotExist()
        rule.onNodeWithTag("scores.game.${game.id.value}").assertIsDisplayed()
    }

    @Test
    fun anErrorWithFreshOrMissingMetadataStillDoesNotHideExistingRows() {
        launchScreen(fresh.copy(rows = listOf(game), error = LoadError.Network))
        listOf(Freshness.Fresh, Freshness.Missing).forEach { freshness ->
            rule.runOnIdle { suppliedState.value = fresh.copy(rows = listOf(game), freshness = freshness, error = LoadError.Network) }
            rule.onNodeWithTag("scores.game.${game.id.value}").assertIsDisplayed()
            rule.onNodeWithText("Couldn’t refresh. Showing saved scores.").assertIsDisplayed()
            rule.onNodeWithTag("scores.error").assertDoesNotExist()
        }
    }

    @Test
    fun favouriteHintsDistinguishUnpickedTeamsFromTeamsWithoutGames() {
        launchScreen(fresh.copy(rows = listOf(game), favoritesHint = FavoritesHint.PickTeams))
        rule.onNodeWithText("You haven’t picked favorite teams yet. Choose teams in the Teams tab.").assertIsDisplayed()
        rule.onNodeWithTag("scores.game.${game.id.value}").assertIsDisplayed()
        rule.runOnIdle { suppliedState.value = fresh.copy(favoritesHint = FavoritesHint.NoFavouriteGames) }
        rule
            .onNodeWithText(
                "Your favorite teams have no games this day. Choose NHL in the leagues drawer to see all games.",
            ).assertIsDisplayed()
        rule.onNodeWithText("You haven’t picked favorite teams yet. Choose teams in the Teams tab.").assertDoesNotExist()
        rule.onNodeWithText("No games on Sat, Oct 25").assertDoesNotExist()
        rule.onNodeWithText("Next games: Tue, Oct 28").assertDoesNotExist()
    }

    @Test
    fun anEmptyIndexDoesNotInventANextGamesButton() {
        launchScreen(fresh.copy(dateIndex = emptyList()))
        rule.onNodeWithText("No games on Sat, Oct 25").assertIsDisplayed()
        rule.onNodeWithText("Next games:", substring = true).assertDoesNotExist()
    }

    @Test
    fun initialLoadingDoesNotClaimAnEmptyDayOrAnErrorAndRefreshingPreservesRows() {
        launchScreen(ScoresUiState(date, today = date, isRefreshing = true))
        rule.onNodeWithText("Loading scores…").assertIsDisplayed()
        rule.onNodeWithTag("scores.error").assertDoesNotExist()
        rule.onNodeWithText("No games on Sat, Oct 25").assertDoesNotExist()
        rule.runOnIdle { suppliedState.value = stale.copy(isRefreshing = true, error = LoadError.Network) }
        rule.onNodeWithTag("scores.game.${game.id.value}").assertIsDisplayed()
        rule.onNodeWithText("Refreshing…").assertIsNotEnabled()
    }

    @Test
    fun reachPassesOnTheReferencePhoneAtNormalAndDoubleType() = auditStatesAtBothFontScales()

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h780dp-420dpi")
    fun reachPassesOnThePlanSmallPhoneAtNormalAndDoubleType() = auditStatesAtBothFontScales()

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp-420dpi")
    fun reachPassesOnTheShellSmallPhoneAtNormalAndDoubleType() = auditStatesAtBothFontScales()

    private fun auditStatesAtBothFontScales() {
        launchScreen()
        listOf(1f, 2f).forEach { scale ->
            rule.runOnIdle { fontScale.value = scale }
            val states =
                listOf(
                    fresh to "scores.nextGames",
                    stale to "scores.retry",
                    stale.copy(error = LoadError.Network) to "scores.retry",
                    ScoresUiState(date, today = date, error = LoadError.Network) to "scores.retry",
                    fresh.copy(rows = listOf(game)) to null,
                    offSeasonCard to null,
                    offSeasonDark to "scores.showLastGames",
                    offSeasonOpener to "scores.showLastGames",
                    fresh.copy(favoritesHint = FavoritesHint.PickTeams) to "scores.nextGames",
                    fresh.copy(favoritesHint = FavoritesHint.NoFavouriteGames) to null,
                )
            states.forEach { (state, action) ->
                rule.runOnIdle { suppliedState.value = state }
                assertReach(state, action)
                if (action == "scores.retry") assertRecoveryInBottomThirtyPercent()
            }
        }
    }

    private fun assertReach(
        state: ScoresUiState,
        action: String? = null,
    ) {
        // Derived from the same policy call the screen makes, rather than a hand-pinned window: pinning the
        // window here let the screen be narrowed to three days to satisfy this fixture instead of the plan.
        val chips = listOf("scores.previous", "scores.next")
        val primaries = chips + listOfNotNull("scores.dateLabel", action)
        rule.assertPrimaryControlsReachable(*primaries.toTypedArray())
        val frequent = rule.reachTargets().filter { it.primary && (it.tag in chips || it.tag == "scores.dateLabel") }
        assertEquals(chips.size + 1, frequent.size)
        assertTrue(frequent.all { it.frequent })
        assertTrue(rule.reachTargets().any { it.tag == "scores.pullToRefresh" && !it.primary })
    }

    private fun assertRecoveryInBottomThirtyPercent() {
        val retry = rule.reachTargets().single { it.tag == "scores.retry" }
        val heightDp =
            rule
                .onRoot()
                .fetchSemanticsNode()
                .size.height / rule.density.density
        assertTrue("Retry must be primary", retry.primary)
        assertTrue("Retry starts at ${retry.rawTop} in $heightDp dp", retry.rawTop >= heightDp * Reach.FREQUENT_TOP_MAX_FRACTION)
    }
}
