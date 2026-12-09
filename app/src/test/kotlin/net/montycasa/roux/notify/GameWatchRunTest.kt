package net.montycasa.roux.notify

import androidx.test.core.app.ApplicationProvider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.data.prefs.DataStorePreferencesRepository
import net.montycasa.roux.data.repo.nflScoresRepository
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.FinalKind
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflGameClub
import net.montycasa.roux.domain.model.NflGameDetail
import net.montycasa.roux.domain.model.NflGameStatus
import net.montycasa.roux.domain.model.NflScoringPlay
import net.montycasa.roux.domain.model.NflScoringQuarter
import net.montycasa.roux.domain.model.PeriodInfo
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.notify.GameWatchScheduler
import net.montycasa.roux.domain.notify.LeagueSlate
import net.montycasa.roux.domain.policy.Alert
import net.montycasa.roux.domain.repo.NflGameDetailRepository
import net.montycasa.roux.domain.repo.NotificationLedgerEntry
import net.montycasa.roux.domain.repo.PreferencesRepository
import net.montycasa.roux.domain.repo.ScoresRepository
import net.montycasa.roux.domain.repo.TeamAlertPreferences
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * One pass of a watched game, end to end: what it claims, what it posts, and what it asks for next.
 *
 * The poster is a recorder, so "posted" means an alert actually reached the notifier rather than a claim
 * having been taken - and the counting tests below fail if the order (claim first, post second) is reversed
 * and a claim is silently dropped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GameWatchRunTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val now = Instant.parse("2025-01-02T02:00:00Z")
    private val zone = ZoneId.of("America/New_York")
    private val gameId = "2025020123"

    private fun game(
        state: GameState = GameState.Live(),
        away: Int? = 1,
        home: Int? = 0,
        finalKind: FinalKind? = null,
        period: PeriodInfo? = null,
    ) = Game(
        id = GameId(League.NHL, gameId),
        date = "2025-01-01",
        state = state,
        home = TeamRef(TeamKey(League.NHL, "MTL")),
        away = TeamRef(TeamKey(League.NHL, "TOR")),
        startTimeUtc = now - 30.minutes,
        awayScore = away,
        homeScore = home,
        finalKind = finalKind,
        period = period,
    )

    private val footballId = "401873107"

    /**
     * The key a football watch carries: what the scheduler gives the worker's input, and what a pass hands back when
     * it asks to be run again. The bare event id belongs to hockey's namespace, so it is never the football key.
     */
    private val footballKey = "nfl:$footballId"

    private fun football(
        state: GameState = GameState.Live(),
        away: Int? = 7,
        home: Int? = 0,
        start: Instant = now - 30.minutes,
        period: PeriodInfo? = null,
    ) = Game(
        id = GameId(League.NFL, footballId),
        date = "2025-01-01",
        state = state,
        home = TeamRef(TeamKey(League.NFL, "DAL")),
        away = TeamRef(TeamKey(League.NFL, "PHI")),
        startTimeUtc = start,
        awayScore = away,
        homeScore = home,
        period = period,
    )

    private fun period(
        ordinal: Int,
        inIntermission: Boolean = true,
    ) = PeriodInfo(ordinal = ordinal, periodType = "REG", clock = "00:00", inIntermission = inIntermission)

    private fun intermission(period: Int = 1) =
        Alert.Intermission(
            gameId = GameId(League.NHL, gameId),
            period = period,
            awayAbbrev = "TOR",
            homeAbbrev = "MTL",
            awayScore = 1,
            homeScore = 0,
        )

    private fun day(game: Game) =
        ScoreDay(
            date = "2025-01-01",
            games = listOf(game),
            dateIndex = listOf(DateIndexEntry("2025-01-01", 1)),
            droppedCount = 0,
        )

    private class FakeScores(
        private val answer: () -> Loadable<ScoreDay>,
    ) : ScoresRepository {
        /** Every date this repository was asked for, so a test can prove a league's feed was never touched. */
        val requestedDates = CopyOnWriteArrayList<String>()

        override suspend fun loadDay(
            date: String,
            today: String,
        ): Loadable<ScoreDay> {
            requestedDates += date
            return answer()
        }

        override suspend fun prefetchAdjacent(
            date: String,
            today: String,
        ) = Unit
    }

    /**
     * A league with no slate: what the repository a watch is not for must look like, so a test that passes with both
     * repositories serving the same game cannot hide a watch reading the wrong one.
     */
    private object MissingScores : ScoresRepository {
        override suspend fun loadDay(
            date: String,
            today: String,
        ): Loadable<ScoreDay> = Loadable(null, Freshness.Missing, null)

        override suspend fun prefetchAdjacent(
            date: String,
            today: String,
        ) = Unit
    }

    private class RecordingScheduler : GameWatchScheduler {
        val repeated = CopyOnWriteArrayList<Pair<String, Duration>>()

        override suspend fun reconcile(
            now: Instant,
            slates: List<LeagueSlate>,
            alertPreferences: (TeamKey) -> TeamAlertPreferences,
        ) = Unit

        override suspend fun watchAgain(
            gameId: String,
            delay: Duration,
        ) {
            repeated += gameId to delay
        }

        override suspend fun cancelAll() = Unit
    }

    private class RecordingPoster(
        private val ableFor: (Alert) -> Boolean = { true },
    ) : AlertPoster {
        val posted = CopyOnWriteArrayList<Alert>()

        override fun canPost(alert: Alert): Boolean = ableFor(alert)

        override fun post(
            alert: Alert,
            game: Game,
        ): NotificationOutcome {
            posted += alert
            return NotificationOutcome.Posted(alert.gameId.value.hashCode())
        }
    }

    private fun preferences(): DataStorePreferencesRepository =
        DataStorePreferencesRepository(
            directory = temporaryFolder.newFolder("datastore").absolutePath.toPath(),
            scope = CoroutineScope(Dispatchers.IO),
        )

    /**
     * A football summary the test controls, and a record of when it was asked for: the watcher must fetch it only for
     * a football score that is due, never for hockey and never for a pass with nothing to announce.
     */
    private class FakeNflDetail(
        private val answer: () -> Loadable<NflGameDetail?> = { Loadable(null, Freshness.Missing, null) },
    ) : NflGameDetailRepository {
        val loads = CopyOnWriteArrayList<GameId>()
        val refreshes = CopyOnWriteArrayList<GameId>()

        override suspend fun load(
            gameId: GameId,
            state: GameState,
        ): Loadable<NflGameDetail?> {
            loads += gameId
            return answer()
        }

        override suspend fun refresh(
            gameId: GameId,
            state: GameState,
        ): Loadable<NflGameDetail?> {
            refreshes += gameId
            return answer()
        }
    }

    /** A summary stating exactly [plays], with no other section the watcher reads. */
    private fun summary(vararg plays: NflScoringPlay) =
        NflGameDetail(
            status = NflGameStatus.Live(detail = "Q4 2:00"),
            away = NflGameClub(TeamRef(TeamKey(League.NFL, "PHI"))),
            home = NflGameClub(TeamRef(TeamKey(League.NFL, "DAL"))),
            scoring = if (plays.isEmpty()) emptyList() else listOf(NflScoringQuarter(number = 4, plays = plays.toList())),
        )

    private fun play(
        away: Int?,
        home: Int?,
        text: String,
    ) = NflScoringPlay(clock = "2:00", teamAbbrev = "PHI", isHome = false, text = text, awayScore = away, homeScore = home)

    private fun details(vararg plays: NflScoringPlay) = FakeNflDetail { Loadable<NflGameDetail?>(summary(*plays), Freshness.Fresh, null) }

    /**
     * Alerts are opt-in now, so a test that expects one has to ask for it. Until this helper existed these fixtures
     * relied on the old default being on, which made "nothing posted" and "the alert was off" look identical.
     */
    private suspend fun DataStorePreferencesRepository.enableAlerts(team: TeamKey = TeamKey(League.NHL, "TOR")) {
        setTeamAlertPreferences(team, TeamAlertPreferences(start = true, goals = true))
    }

    private fun run(
        scores: ScoresRepository,
        scheduler: GameWatchScheduler,
        poster: AlertPoster,
        preferences: PreferencesRepository,
        details: NflGameDetailRepository = FakeNflDetail(),
        clock: Clock = fixedClock(now),
        nflScores: ScoresRepository = MissingScores,
    ) = GameWatchRun(
        preferences = preferences,
        scores = scores,
        nflScores = nflScores,
        scheduler = scheduler,
        poster = poster,
        clock = clock,
        nflGameDetail = details,
        zone = zone,
    )

    private fun fixedClock(instant: Instant) =
        object : Clock {
            override fun now(): Instant = instant
        }

    @Test
    fun aLiveFavouriteIsClaimedAndAnnouncedOnce() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val pass = run(FakeScores { Loadable(day(game()), Freshness.Fresh, null) }, scheduler, poster, preferences)

            val first = pass.run(gameId)
            val second = pass.run(gameId)

            assertEquals("one start alert, however many passes see the same score", 1, first.posted)
            assertEquals("and the second pass announces nothing", 0, second.posted)
            assertTrue(poster.posted.single() is Alert.GameStart)
            // The ledger is written before the post, so a crash between them loses an alert rather than repeating it.
            assertTrue(preferences.getNotificationLedgerEntry(gameId)!!.startNotified)
        }

    @Test
    fun aNewGoalIsAnnouncedAndTheNextOneIsNot() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            var current = game(away = 1, home = 0)
            val pass =
                run(
                    FakeScores { Loadable(day(current), Freshness.Fresh, null) },
                    scheduler,
                    poster,
                    preferences,
                )
            pass.run(gameId)
            poster.posted.clear()

            current = game(away = 2, home = 0)
            val goal = pass.run(gameId)
            val repeat = pass.run(gameId)

            assertEquals("the new total is announced", 1, goal.posted)
            assertEquals("the same total again is not", 0, repeat.posted)
            assertEquals(Alert.Goal(GameId(League.NHL, gameId), goalCount = 2, awayScore = 2, homeScore = 0), poster.posted.single())
        }

    @Test
    fun aGameNobodyFollowsIsIgnored() =
        runBlocking {
            val preferences = preferences()
            val poster = RecordingPoster()
            val outcome =
                run(FakeScores { Loadable(day(game()), Freshness.Fresh, null) }, RecordingScheduler(), poster, preferences)
                    .run(gameId)

            assertEquals(0, outcome.posted)
            assertEquals(emptyList<Alert>(), poster.posted)
        }

    @Test
    fun aFinishedGameWithTheFinalSwitchOffPostsNothingAndIsNotFollowedFurther() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()

            val outcome =
                run(
                    FakeScores { Loadable(day(game(state = GameState.Final)), Freshness.Fresh, null) },
                    scheduler,
                    poster,
                    preferences,
                ).run(gameId)

            assertEquals(0, outcome.posted)
            assertEquals(emptyList<Alert>(), poster.posted)
            assertEquals("a finished game is not polled again", emptyList<Pair<String, Duration>>(), scheduler.repeated)
        }

    @Test
    fun aRunOnAFinalGamePostsOnceAndSchedulesNoFurtherPass() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(final = true))
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val ended = game(state = GameState.Final, away = 3, home = 2, finalKind = FinalKind.OT)
            val pass = run(FakeScores { Loadable(day(ended), Freshness.Fresh, null) }, scheduler, poster, preferences)

            val first = pass.run(gameId)
            val second = pass.run(gameId)

            assertEquals(1, first.posted)
            assertEquals("the claim, not the schedule, keeps a final from repeating", 0, second.posted)
            assertEquals(
                listOf<Alert>(Alert.Final(GameId(League.NHL, gameId), awayScore = 3, homeScore = 2, finalKind = FinalKind.OT)),
                poster.posted.toList(),
            )
            assertEquals("a final ends the chain, whatever the outcome", emptyList<Pair<String, Duration>>(), scheduler.repeated)
            assertTrue(preferences.getNotificationLedgerEntry(gameId)!!.finalNotified)
        }

    @Test
    fun aFinalThatCouldNotBePostedIsNotClaimedAndStillEndsTheChain() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(final = true))
            val scheduler = RecordingScheduler()
            val ended = game(state = GameState.Final, away = 3, home = 2)

            val blocked =
                run(FakeScores { Loadable(day(ended), Freshness.Fresh, null) }, scheduler, RecordingPoster { false }, preferences)
                    .run(gameId)

            assertEquals(0, blocked.posted)
            assertEquals("canPost is asked before the claim, so nothing was spent", null, preferences.getNotificationLedgerEntry(gameId))
            assertEquals(emptyList<Pair<String, Duration>>(), scheduler.repeated)
        }

    @Test
    fun aFinalWithAMissingScorePostsNothingClaimsNothingAndEndsTheChain() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(final = true))
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val ended = game(state = GameState.Final, away = null, home = 2)

            val outcome =
                run(FakeScores { Loadable(day(ended), Freshness.Fresh, null) }, scheduler, poster, preferences).run(gameId)

            assertEquals(0, outcome.posted)
            assertEquals(emptyList<Alert>(), poster.posted.toList())
            assertEquals(null, preferences.getNotificationLedgerEntry(gameId))
            assertEquals(emptyList<Pair<String, Duration>>(), scheduler.repeated)
        }

    @Test
    fun aFinalOutsideTheWindowIsNotAnnouncedEvenWhenItsLedgerRowWasSwept() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(final = true))
            val poster = RecordingPoster()
            val yesterdays = game(state = GameState.Final, away = 3, home = 2).copy(startTimeUtc = now - 30.hours)

            val outcome =
                run(FakeScores { Loadable(day(yesterdays), Freshness.Fresh, null) }, RecordingScheduler(), poster, preferences)
                    .run(gameId)

            assertEquals(0, outcome.posted)
            assertEquals(emptyList<Alert>(), poster.posted.toList())
            assertEquals(null, preferences.getNotificationLedgerEntry(gameId))
        }

    @Test
    fun aTeamThatIsNotAFavouriteIsFollowedWhenASwitchIsOn() =
        runBlocking {
            val preferences = preferences()
            // No favourites at all: the bell on a team is the whole request.
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "MTL"), TeamAlertPreferences(start = true))
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()

            val outcome =
                run(FakeScores { Loadable(day(game()), Freshness.Fresh, null) }, scheduler, poster, preferences).run(gameId)

            assertEquals(1, outcome.posted)
            assertTrue(poster.posted.single() is Alert.GameStart)
            assertEquals("and the live game is still watched", 1, scheduler.repeated.size)
        }

    @Test
    fun aFinalOnlySwitchOnTheOpposingTeamIsEnoughForTheFinal() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "MTL"), TeamAlertPreferences(final = true))
            val poster = RecordingPoster()
            val ended = game(state = GameState.Final, away = 3, home = 2)

            run(FakeScores { Loadable(day(ended), Freshness.Fresh, null) }, RecordingScheduler(), poster, preferences)
                .run(gameId)

            assertEquals(
                listOf<Alert>(Alert.Final(GameId(League.NHL, gameId), awayScore = 3, homeScore = 2, finalKind = null)),
                poster.posted.toList(),
            )
        }

    @Test
    fun aLiveGameAsksToBeCheckedAgainOnThePollPolicyCadence() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val scheduler = RecordingScheduler()

            run(FakeScores { Loadable(day(game()), Freshness.Fresh, null) }, scheduler, RecordingPoster(), preferences)
                .run(gameId)

            val (repeatedId, delay) = scheduler.repeated.single()
            assertEquals(gameId, repeatedId)
            // The scores screen's live cadence, not a number invented in the worker.
            assertEquals(25.seconds, delay)
        }

    @Test
    fun aServerPauseIsHonouredByTheFollowUp() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val scheduler = RecordingScheduler()
            val pause =
                Loadable<ScoreDay>(
                    data = day(game()),
                    freshness = Freshness.Stale(now - 1.minutes),
                    error = LoadError.Http(status = 429, retryAfter = 90.seconds),
                )

            val outcome = run(FakeScores { pause }, scheduler, RecordingPoster(), preferences).run(gameId)

            assertEquals(90.seconds, outcome.retryAfter)
            assertTrue(
                "the follow-up must not be sooner than the pause the server asked for: ${scheduler.repeated}",
                scheduler.repeated.single().second >= 90.seconds,
            )
        }

    @Test
    fun aSlateThatCouldNotBeLoadedAsksForARetry() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val failed = Loadable<ScoreDay>(null, Freshness.Missing, LoadError.Network)

            val outcome =
                run(FakeScores { failed }, RecordingScheduler(), RecordingPoster(), preferences).run(gameId)

            assertTrue("nothing was read, so nothing can be said about the game", outcome.failed)
            assertFalse("and no score was announced", outcome.posted > 0)
        }

    @Test
    fun aGameTheFeedStillCallsScheduledIsWatchedFurther() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            // A watch fires at the scheduled start; the feed lags and still says Scheduled. Re-chaining only on
            // Live would end the chain exactly when the goals start arriving.
            val scheduled = game(state = GameState.Scheduled, away = null, home = null)

            run(FakeScores { Loadable(day(scheduled), Freshness.Fresh, null) }, scheduler, poster, preferences)
                .run(gameId)

            assertEquals("a game that has not finished is watched again", 1, scheduler.repeated.size)
            assertTrue("and not sooner than the poll policy allows", scheduler.repeated.single().second >= 25.seconds)
        }

    @Test
    fun aReminderIsPostedOnceAndClaimedForItsGameAcrossTwoPasses() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(
                TeamKey(League.NHL, "TOR"),
                TeamAlertPreferences(upcoming = true, upcomingLeadMinutes = 30),
            )
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val start = now + 30.minutes
            val upcoming = game(state = GameState.Scheduled, away = null, home = null).copy(startTimeUtc = start)
            val pass = run(FakeScores { Loadable(day(upcoming), Freshness.Fresh, null) }, scheduler, poster, preferences)

            val first = pass.run(gameId)
            val second = pass.run(gameId)

            assertEquals("the reminder is due at its lead", 1, first.posted)
            assertEquals("and the claim keeps it from repeating", 0, second.posted)
            assertEquals(
                listOf<Alert>(Alert.Upcoming(GameId(League.NHL, gameId), startsAt = start)),
                poster.posted.toList(),
            )
            assertTrue(preferences.getNotificationLedgerEntry(gameId)!!.upcomingNotified)
            assertEquals("a reminder-only team has nothing to watch after it", emptyList<Pair<String, Duration>>(), scheduler.repeated)
        }

    @Test
    fun nothingIsPostedBeforeTheRemindersDueTime() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(
                TeamKey(League.NHL, "TOR"),
                TeamAlertPreferences(upcoming = true, upcomingLeadMinutes = 30),
            )
            val poster = RecordingPoster()
            val start = now + 31.minutes
            val upcoming = game(state = GameState.Scheduled, away = null, home = null).copy(startTimeUtc = start)
            val pass = run(FakeScores { Loadable(day(upcoming), Freshness.Fresh, null) }, RecordingScheduler(), poster, preferences)

            assertEquals(0, pass.run(gameId).posted)
            assertEquals(emptyList<Alert>(), poster.posted.toList())
            assertNull("nothing is claimed before the reminder is due", preferences.getNotificationLedgerEntry(gameId))
        }

    @Test
    fun nothingIsPostedAfterTheListedStart() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(
                TeamKey(League.NHL, "TOR"),
                TeamAlertPreferences(upcoming = true, upcomingLeadMinutes = 30),
            )
            val poster = RecordingPoster()
            val started = game(state = GameState.Scheduled, away = null, home = null).copy(startTimeUtc = now - 1.minutes)
            val pass = run(FakeScores { Loadable(day(started), Freshness.Fresh, null) }, RecordingScheduler(), poster, preferences)

            assertEquals(0, pass.run(gameId).posted)
            assertEquals(emptyList<Alert>(), poster.posted.toList())
            assertNull(preferences.getNotificationLedgerEntry(gameId))
        }

    @Test
    fun afterAReminderPassTheWatchAsksForTheStartNotTheIdleCadence() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(
                TeamKey(League.NHL, "TOR"),
                TeamAlertPreferences(start = true, upcoming = true, upcomingLeadMinutes = 30),
            )
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val start = now + 30.minutes
            val upcoming = game(state = GameState.Scheduled, away = null, home = null).copy(startTimeUtc = start)
            val pass = run(FakeScores { Loadable(day(upcoming), Freshness.Fresh, null) }, scheduler, poster, preferences)

            assertEquals(1, pass.run(gameId).posted)

            val (repeatedId, delay) = scheduler.repeated.single()
            assertEquals(gameId, repeatedId)
            assertEquals("the next event is the listed start, so the wait is exactly that", 30.minutes, delay)
        }

    @Test
    fun aReminderOnlyGameInProgressIsNotWatchedFurther() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(
                TeamKey(League.NHL, "TOR"),
                TeamAlertPreferences(upcoming = true),
            )
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            // The feed has moved on to Live; the reminder's window closed at the start and no other switch is on.
            val pass = run(FakeScores { Loadable(day(game()), Freshness.Fresh, null) }, scheduler, poster, preferences)

            assertEquals(0, pass.run(gameId).posted)
            assertEquals("a reminder-only game is not polled through play", emptyList<Pair<String, Duration>>(), scheduler.repeated)
        }

    @Test
    fun aBlockedReminderChannelDoesNotSpendTheReminder() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(
                TeamKey(League.NHL, "TOR"),
                TeamAlertPreferences(upcoming = true, upcomingLeadMinutes = 30),
            )
            val start = now + 30.minutes
            val upcoming = game(state = GameState.Scheduled, away = null, home = null).copy(startTimeUtc = start)
            val scheduler = RecordingScheduler()
            val blocked = RecordingPoster { alert -> alert !is Alert.Upcoming }
            val first =
                run(FakeScores { Loadable(day(upcoming), Freshness.Fresh, null) }, scheduler, blocked, preferences).run(gameId)

            assertEquals(0, first.posted)
            assertNull("a silenced channel does not spend the reminder", preferences.getNotificationLedgerEntry(gameId))

            val allowed = RecordingPoster()
            val after = run(FakeScores { Loadable(day(upcoming), Freshness.Fresh, null) }, scheduler, allowed, preferences).run(gameId)

            assertEquals(1, after.posted)
            assertEquals(listOf<Alert>(Alert.Upcoming(GameId(League.NHL, gameId), startsAt = start)), allowed.posted.toList())
        }

    @Test
    fun aGameStillPlayingAfterMidnightIsFoundInThePreviousDay() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val poster = RecordingPoster()
            // 02:00Z on the 2nd is still the evening of the 1st in New York; the slate it belongs to is the 1st.
            // The watch fires at 00:30 local on the 2nd, when "today" is already the 2nd.
            val pass =
                GameWatchRun(
                    preferences = preferences,
                    scores =
                        object : ScoresRepository {
                            override suspend fun loadDay(
                                date: String,
                                today: String,
                            ): Loadable<ScoreDay> =
                                if (date == "2025-01-01") {
                                    Loadable(day(game()), Freshness.Stale(now - 1.minutes), null)
                                } else {
                                    Loadable(null, Freshness.Missing, null)
                                }

                            override suspend fun prefetchAdjacent(
                                date: String,
                                today: String,
                            ) = Unit
                        },
                    scheduler = RecordingScheduler(),
                    poster = poster,
                    clock =
                        object : Clock {
                            override fun now(): Instant = Instant.parse("2025-01-02T05:30:00Z")
                        },
                    nflGameDetail = FakeNflDetail(),
                    nflScores = MissingScores,
                    zone = zone,
                )

            val outcome = pass.run(gameId)

            assertEquals("the game is found where it was played, not where the clock now is", 1, outcome.posted)
            assertTrue(poster.posted.single() is Alert.GameStart)
        }

    @Test
    fun aBlockedPosterDoesNotSpendTheClaim() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val blocked = RecordingPoster { false }
            val scheduler = RecordingScheduler()
            val pass = run(FakeScores { Loadable(day(game()), Freshness.Fresh, null) }, scheduler, blocked, preferences)

            val blockedOutcome = pass.run(gameId)

            assertEquals(0, blockedOutcome.posted)
            assertEquals(
                "nothing was claimed while the user could not receive notifications",
                null,
                preferences.getNotificationLedgerEntry(gameId),
            )

            // Granting the permission afterwards still gets the start: the claim was never spent.
            val allowed = RecordingPoster()
            val after = run(FakeScores { Loadable(day(game()), Freshness.Fresh, null) }, scheduler, allowed, preferences).run(gameId)
            assertEquals(1, after.posted)
            assertTrue(allowed.posted.single() is Alert.GameStart)
        }

    @Test
    fun aSilencedGoalsChannelDoesNotSpendTheGoal() =
        runBlocking {
            val preferences = preferences()
            preferences.setFavourites(setOf(TeamKey(League.NHL, "TOR")))
            preferences.enableAlerts()
            val scheduler = RecordingScheduler()
            var current = game(away = 1, home = 0)
            // Starts are allowed, goals are silenced: the two channels are separate promises.
            val goalsMuted = RecordingPoster { alert -> alert !is Alert.Goal }
            val pass = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, goalsMuted, preferences)
            pass.run(gameId)

            current = game(away = 2, home = 0)
            assertEquals("a silenced goal is not claimed", 0, pass.run(gameId).posted)

            // Unsilencing the channel afterwards still gets the goal that was missed.
            val allAllowed = RecordingPoster()
            val after = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, allAllowed, preferences).run(gameId)
            assertEquals(1, after.posted)
            assertEquals(Alert.Goal(GameId(League.NHL, gameId), goalCount = 2, awayScore = 2, homeScore = 0), allAllowed.posted.single())
        }

    @Test
    fun anIntermissionIsPostedOnceForTwoPollsAndClaimedForItsPeriod() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(intermission = true))
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val current = game(period = period(1))
            val pass = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, poster, preferences)

            val first = pass.run(gameId)
            val second = pass.run(gameId)

            assertEquals("the break is announced", 1, first.posted)
            assertEquals("the next poll inside it is silent", 0, second.posted)
            assertEquals(listOf<Alert>(intermission(period = 1)), poster.posted.toList())
            assertEquals(
                "the claim records which period was announced",
                1,
                preferences.getNotificationLedgerEntry(gameId)!!.lastIntermissionNotified,
            )
        }

    @Test
    fun theSecondPeriodsIntermissionIsASeparateAlert() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(intermission = true))
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            var current = game(period = period(1))
            val pass = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, poster, preferences)

            assertEquals(1, pass.run(gameId).posted)
            current = game(period = period(2))
            assertEquals("the next break is news again", 1, pass.run(gameId).posted)
            assertEquals("but not twice", 0, pass.run(gameId).posted)

            assertEquals(listOf<Alert>(intermission(period = 1), intermission(period = 2)), poster.posted.toList())
            assertEquals(2, preferences.getNotificationLedgerEntry(gameId)!!.lastIntermissionNotified)
        }

    @Test
    fun aGameAlreadyBackInPlayOnFirstSightGetsNoRetroactiveIntermission() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(intermission = true))
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val current = game(period = period(2, inIntermission = false))
            val pass = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, poster, preferences)

            assertEquals(0, pass.run(gameId).posted)
            assertEquals("only the score baseline is written", emptyList<Alert>(), poster.posted.toList())
            assertEquals(0, preferences.getNotificationLedgerEntry(gameId)?.lastIntermissionNotified ?: 0)
        }

    @Test
    fun theIntermissionSwitchOffPostsNothingEvenWhenGoalsAreOn() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(goals = true))
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val current = game(period = period(1))
            val pass = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, poster, preferences)

            assertEquals(0, pass.run(gameId).posted)
            assertEquals("goals being on is not permission for an intermission", emptyList<Alert>(), poster.posted.toList())
            assertEquals(0, preferences.getNotificationLedgerEntry(gameId)?.lastIntermissionNotified ?: 0)
        }

    @Test
    fun anIntermissionThatCannotBePostedIsNotClaimed() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(intermission = true))
            val scheduler = RecordingScheduler()
            val current = game(period = period(1))
            val blocked = RecordingPoster { false }
            val pass = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, blocked, preferences)

            assertEquals(0, pass.run(gameId).posted)
            assertEquals(
                "a silenced channel does not spend the break",
                0,
                preferences.getNotificationLedgerEntry(gameId)?.lastIntermissionNotified ?: 0,
            )

            val allowed = RecordingPoster()
            val after = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, allowed, preferences).run(gameId)
            assertEquals(1, after.posted)
            assertEquals(listOf<Alert>(intermission(period = 1)), allowed.posted.toList())
        }

    @Test
    fun theClaimStopsTwoPollsThatBothSawTheBreakFromPostingTwice() =
        runBlocking {
            val backing = preferences()
            backing.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(intermission = true))
            // Both passes decide from a ledger that has not yet seen the other's claim. The decider cannot tell them
            // apart; only the atomic claim can, which is why the claim is the rule that makes the alert at-most-once.
            val staleLedger =
                object : PreferencesRepository by backing {
                    override suspend fun getNotificationLedgerEntry(gameId: String): NotificationLedgerEntry? = null
                }
            val poster = RecordingPoster()
            val scheduler = RecordingScheduler()
            val current = game(period = period(1))
            val pass = run(FakeScores { Loadable(day(current), Freshness.Fresh, null) }, scheduler, poster, staleLedger)

            assertEquals(1, pass.run(gameId).posted)
            assertEquals(0, pass.run(gameId).posted)
            assertEquals("the same break is posted once", listOf<Alert>(intermission(period = 1)), poster.posted.toList())
            assertEquals(1, backing.getNotificationLedgerEntry(gameId)!!.lastIntermissionNotified)
        }

    @Test
    fun aFootballGamesLedgerIsStoredUnderItsOwnLeague() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(start = true, goals = true))
            val poster = RecordingPoster()
            val pass =
                run(
                    MissingScores,
                    RecordingScheduler(),
                    poster,
                    preferences,
                    nflScores = FakeScores { Loadable(day(football()), Freshness.Fresh, null) },
                )

            assertEquals(1, pass.run(footballKey).posted)
            assertTrue(
                "the football row is written under its league",
                preferences.getNotificationLedgerEntry("nfl:$footballId")!!.startNotified,
            )
            assertNull(
                "and nothing is written into hockey's namespace",
                preferences.getNotificationLedgerEntry(footballId),
            )
        }

    @Test
    fun aFootballGamePollsAtFootballsLiveCadence() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            val scheduler = RecordingScheduler()

            run(
                MissingScores,
                scheduler,
                RecordingPoster(),
                preferences,
                nflScores = FakeScores { Loadable(day(football()), Freshness.Fresh, null) },
            ).run(footballKey)

            val (repeatedId, delay) = scheduler.repeated.single()
            assertEquals("the chain continues under the key it was given, so it stays one watch", footballKey, repeatedId)
            assertEquals("football's cadence, not hockey's 25 seconds", 30.seconds, delay)
        }

    @Test
    fun aFootballGameIsLiveAtTheListedKickoffRatherThanFiveMinutesLater() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            val scheduler = RecordingScheduler()
            // Two minutes after the listed kickoff. Football is live by ruling (start lag zero); hockey's five-minute
            // lag would still be warming up, so this cannot be posted by hockey's timing.
            val kickedOff = football(start = now - 2.minutes)

            run(
                MissingScores,
                scheduler,
                RecordingPoster(),
                preferences,
                nflScores = FakeScores { Loadable(day(kickedOff), Freshness.Fresh, null) },
            ).run(footballKey)

            assertEquals(
                "football's zero start lag, not hockey's five minutes",
                30.seconds,
                scheduler.repeated.single().second,
            )
        }

    @Test
    fun aFootballWatchReadsFootballsSlateAndAHockeyWatchReadsHockeys() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(goals = true))
            val footballFeed = FakeScores { Loadable(day(football()), Freshness.Fresh, null) }
            val hockeyFeed = FakeScores { Loadable(day(game()), Freshness.Fresh, null) }
            val pass = run(hockeyFeed, RecordingScheduler(), RecordingPoster(), preferences, nflScores = footballFeed)

            pass.run(footballKey)
            assertEquals("football's game is found in football's slate", listOf("2025-01-01"), footballFeed.requestedDates.toList())
            assertEquals("and football's watch never reads hockey's feed", emptyList<String>(), hockeyFeed.requestedDates.toList())

            pass.run(gameId)
            assertEquals("hockey's watch reads hockey's feed", listOf("2025-01-01"), hockeyFeed.requestedDates.toList())
            assertEquals("and never football's", listOf("2025-01-01"), footballFeed.requestedDates.toList())
        }

    @Test
    fun aLegacyWatchInputWithNoLeagueIsReadAsHockeys() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(goals = true))
            val footballFeed = FakeScores { Loadable(day(football()), Freshness.Fresh, null) }
            val hockeyFeed = FakeScores { Loadable(day(game()), Freshness.Fresh, null) }
            val scheduler = RecordingScheduler()

            // `2025020123` is the input an older build enqueued; it names hockey and must keep doing so.
            run(hockeyFeed, scheduler, RecordingPoster(), preferences, nflScores = footballFeed).run(gameId)

            assertEquals("the legacy key is served by hockey's feed", listOf("2025-01-01"), hockeyFeed.requestedDates.toList())
            assertEquals("and football's feed is not asked", emptyList<String>(), footballFeed.requestedDates.toList())
            assertEquals("the chain continues under the same unqualified name", gameId, scheduler.repeated.single().first)
        }

    /**
     * Football's warming window is ten minutes before the listed kickoff, hockey's nine: half a minute past hockey's
     * window, football is already warming at its one-minute cadence and hockey is still idling. A pass that read
     * hockey's numbers for a football game would idle here.
     *
     * The state is Unknown rather than Scheduled on purpose: a scheduled game before its start now waits for that
     * start directly (see [afterAReminderPassTheWatchAsksForTheStartNotTheIdleCadence]), so the league's pre-start
     * window is what governs an unrecognised status near kickoff.
     */
    @Test
    fun aFootballGameWarmsUpInsideFootballsWindowAndNotHockeys() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(goals = true))
            val footballScheduler = RecordingScheduler()
            val hockeyScheduler = RecordingScheduler()
            val kickoffInNineAndAHalfMinutes = now + 9.minutes + 30.seconds

            run(
                MissingScores,
                footballScheduler,
                RecordingPoster(),
                preferences,
                nflScores =
                    FakeScores {
                        Loadable(
                            day(football(state = GameState.Unknown("TBD"), start = kickoffInNineAndAHalfMinutes)),
                            Freshness.Fresh,
                            null,
                        )
                    },
            ).run(footballKey)
            run(
                FakeScores {
                    Loadable(
                        day(game(state = GameState.Unknown("TBD")).copy(startTimeUtc = kickoffInNineAndAHalfMinutes)),
                        Freshness.Fresh,
                        null,
                    )
                },
                hockeyScheduler,
                RecordingPoster(),
                preferences,
            ).run(gameId)

            assertEquals(
                "football's ten-minute window is open at nine and a half minutes out",
                60.seconds,
                footballScheduler.repeated.single().second,
            )
            assertEquals(
                "hockey's nine-minute window is not, so it idles as it always did",
                5.minutes,
                hockeyScheduler.repeated.single().second,
            )
        }

    @Test
    fun theSummaryIsFetchedOnlyWhenFootballHasAScoreToAnnounce() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(goals = true))
            // The summary names the play, so the score is claimed and the next pass has nothing due.
            val details = FakeNflDetail { Loadable<NflGameDetail?>(summary(play(7, 0, "Jahmyr Gibbs 1 Yd Rush")), Freshness.Fresh, null) }
            var slate: Game = football(away = 0, home = 0)
            val pass =
                run(
                    MissingScores,
                    RecordingScheduler(),
                    RecordingPoster(),
                    preferences,
                    details,
                    nflScores = FakeScores { Loadable(day(slate), Freshness.Fresh, null) },
                )

            // First sight of a football game records a baseline, and there is no score above it yet.
            pass.run(footballKey)
            assertEquals("no score due, no summary", emptyList<GameId>(), details.refreshes.toList())

            slate = football(away = 7, home = 0)
            pass.run(footballKey)
            assertEquals(
                "a football score is due, so the summary is read",
                listOf(GameId(League.NFL, footballId)),
                details.refreshes.toList(),
            )

            pass.run(footballKey)
            assertEquals("the same score again is not news", 1, details.refreshes.size)

            // Hockey's score never reads a football summary: its first sight is a baseline and its goal is the
            // scoreboard's own alert.
            var hockeyScore = 1
            val hockeyPass =
                run(
                    FakeScores { Loadable(day(game(away = hockeyScore, home = 0)), Freshness.Fresh, null) },
                    RecordingScheduler(),
                    RecordingPoster(),
                    preferences,
                    details,
                )
            hockeyPass.run(gameId)
            hockeyScore = 2
            hockeyPass.run(gameId)
            assertEquals("hockey never asks for a summary", 1, details.refreshes.size)
        }

    /** Patrick's ruling: the wait is two minutes from the first sighting, and it has to survive WorkManager's passes. */
    @Test
    fun thePendingScoreTimePersistsBetweenRunsAndTheScoreIsNeverLost() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            preferences.setNotificationLedgerEntry(
                "nfl:$footballId",
                NotificationLedgerEntry(lastNotifiedGoalCount = 0, startNotified = true, updatedAt = now),
            )
            val details = FakeNflDetail { Loadable<NflGameDetail?>(summary(), Freshness.Fresh, null) }
            val poster = RecordingPoster()
            var currentTime = now
            val clock =
                object : Clock {
                    override fun now(): Instant = currentTime
                }
            val pass =
                run(
                    MissingScores,
                    RecordingScheduler(),
                    poster,
                    preferences,
                    details,
                    clock,
                    nflScores = FakeScores { Loadable(day(football(away = 7, home = 0)), Freshness.Fresh, null) },
                )

            assertEquals("the summary has no play yet, so nothing is stated", 0, pass.run(footballKey).posted)
            assertEquals(
                "the first sighting is recorded",
                now,
                preferences.getNotificationLedgerEntry("nfl:$footballId")!!.pendingScoreSeenAt,
            )

            currentTime = now + 1.minutes
            assertEquals("inside the two minutes it still waits", 0, pass.run(footballKey).posted)
            assertEquals(
                "and the wait is measured from the first sighting, not restarted",
                now,
                preferences.getNotificationLedgerEntry("nfl:$footballId")!!.pendingScoreSeenAt,
            )

            currentTime = now + 2.minutes
            assertEquals("two minutes later the score is stated rather than lost", 1, pass.run(footballKey).posted)
            assertEquals(
                listOf<Alert>(Alert.Goal(GameId(League.NFL, footballId), goalCount = 7, awayScore = 7, homeScore = 0)),
                poster.posted.toList(),
            )
            val ledger = preferences.getNotificationLedgerEntry("nfl:$footballId")!!
            assertEquals("the scoreboard total is claimed", 7, ledger.lastNotifiedGoalCount)
            assertNull("and nothing is waiting any more", ledger.pendingScoreSeenAt)
        }

    @Test
    fun aPendingStampLeftAfterTheScoreWasSettledIsCleared() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            // A crash after the total was claimed would leave the wait behind; the next pass has no score to
            // announce and must clear it, or a later score would skip its own wait.
            preferences.setNotificationLedgerEntry(
                "nfl:$footballId",
                NotificationLedgerEntry(
                    lastNotifiedGoalCount = 7,
                    startNotified = true,
                    updatedAt = now,
                    pendingScoreSeenAt = now - 1.minutes,
                ),
            )
            val details = FakeNflDetail { Loadable<NflGameDetail?>(summary(), Freshness.Fresh, null) }

            run(
                MissingScores,
                RecordingScheduler(),
                RecordingPoster(),
                preferences,
                details,
                nflScores = FakeScores { Loadable(day(football(away = 7, home = 0)), Freshness.Fresh, null) },
            ).run(footballKey)

            assertNull(
                "nothing is waiting when the score is already announced",
                preferences.getNotificationLedgerEntry("nfl:$footballId")!!.pendingScoreSeenAt,
            )
            assertEquals("and no summary was fetched", emptyList<GameId>(), details.refreshes.toList())
        }

    @Test
    fun eachPlayIsClaimedAndAnnouncedUnderTheFootballLedger() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(goals = true))
            preferences.setNotificationLedgerEntry(
                "nfl:$footballId",
                NotificationLedgerEntry(lastNotifiedGoalCount = 0, startNotified = true, updatedAt = now),
            )
            val poster = RecordingPoster()
            val details =
                details(
                    play(3, 0, "Jake Bates 42 Yd Field Goal"),
                    play(10, 0, "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)"),
                )
            val pass =
                run(
                    MissingScores,
                    RecordingScheduler(),
                    poster,
                    preferences,
                    details,
                    nflScores = FakeScores { Loadable(day(football(away = 10, home = 0)), Freshness.Fresh, null) },
                )

            assertEquals("both plays are news", 2, pass.run(footballKey).posted)
            assertEquals(
                listOf(
                    Alert.Goal(
                        GameId(League.NFL, footballId),
                        goalCount = 3,
                        awayScore = 3,
                        homeScore = 0,
                        playText = "Jake Bates 42 Yd Field Goal",
                    ),
                    Alert.Goal(
                        GameId(League.NFL, footballId),
                        goalCount = 10,
                        awayScore = 10,
                        homeScore = 0,
                        playText = "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)",
                    ),
                ),
                poster.posted.toList(),
            )
            assertEquals(
                "each play's total was claimed in order, under the league-qualified key",
                10,
                preferences.getNotificationLedgerEntry("nfl:$footballId")!!.lastNotifiedGoalCount,
            )
            assertNull("nothing was written into hockey's namespace", preferences.getNotificationLedgerEntry(footballId))
        }

    /**
     * The measurement behind NFL 8.5: Sunday's 13:00 slate puts up to eleven watches in flight at once, and each one
     * loads the same day from the same feed. Every watch is a separate WorkManager chain, but they all run in this
     * process and share the container's one NFL scores repository.
     *
     * The gate holds every request open until all watches have reached the network, so this counts overlap rather
     * than a race between a request and the cache write it would otherwise be hidden by. Four watches must cost one
     * scoreboard request, not four.
     */
    @Test
    fun concurrentFootballWatchesShareOneScoreboardRequest() =
        runBlocking {
            val requests = AtomicInteger()
            val gate = CompletableDeferred<Unit>()
            val fixture =
                requireNotNull(javaClass.getResourceAsStream("/fx-nfl/2026-11-18/live/scoreboard-2055.json")) {
                    "the live scoreboard fixture must be on the test resources"
                }.use { it.readBytes() }
            val engine =
                MockEngine {
                    requests.incrementAndGet()
                    gate.await()
                    respond(
                        fixture,
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val clock = fixedClock(Instant.parse("2026-11-18T20:55:00Z"))
            val cache = ResponseCache(directory = temporaryFolder.newFolder("nfl-cache").absolutePath.toPath(), clock = clock)
            val api = EspnApi(EspnHttpClientFactory.create(engine, "test-version"))
            val repository = nflScoresRepository(api, cache, clock, Dispatchers.IO)

            // Counted at the call each watch makes, so the measurement knows every watch has reached the load before
            // the first answer is allowed through.
            val counted =
                object : ScoresRepository by repository {
                    val loads = AtomicInteger()

                    override suspend fun loadDay(
                        date: String,
                        today: String,
                    ): Loadable<ScoreDay> {
                        loads.incrementAndGet()
                        return repository.loadDay(date, today)
                    }
                }

            val pass =
                GameWatchRun(
                    preferences = preferences(),
                    scores = MissingScores,
                    nflScores = counted,
                    scheduler = RecordingScheduler(),
                    poster = RecordingPoster(),
                    clock = clock,
                    nflGameDetail = FakeNflDetail(),
                    zone = ZoneId.of("UTC"),
                )
            // Four distinct football watches on the captured live day: one game under way and three still scheduled.
            val watched =
                listOf("nfl:401873066", "nfl:401873070", "nfl:401873071", "nfl:401873073")
            val runs = watched.map { id -> async(Dispatchers.Default) { pass.run(id) } }

            withTimeout(10.seconds) {
                while (counted.loads.get() < watched.size) delay(10)
            }
            // A moment for all four to pass their cache read and reach the gated request. Generous on purpose:
            // a watch that arrives after the first answer starts its own request, which would measure scheduling.
            delay(500)
            gate.complete(Unit)
            runs.awaitAll()

            assertEquals(
                "N football watches for one day must make one scoreboard request, not N: ${requests.get()}",
                1,
                requests.get(),
            )
        }
}
