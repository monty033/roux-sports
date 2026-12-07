package net.montycasa.roux.notify

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.montycasa.roux.data.prefs.DataStorePreferencesRepository
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.repo.ScoresRepository
import net.montycasa.roux.domain.repo.TeamAlertPreferences
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * What a reconcile does when the app watches two leagues: which slates it reads, which switches it asks about, and the
 * work the platform ends up holding.
 *
 * The scheduler here is the real [WorkManagerGameWatchScheduler] over Robolectric's WorkManager, and the preferences
 * store is the app's own, so "a football watch was scheduled" means a row in the platform's queue under the name a
 * worker will read back - not a call that was recorded and could have been ignored.
 *
 * Football alerts become live on phones with this step, and the ways it can go wrong are all quiet: a football game
 * that is never watched, a hockey watch cancelled because football's feed was down, or one league's watch replacing
 * the other's because their feed ids happened to be equal.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GameWatchReconcilerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var workManager: WorkManager

    // Every game is two hours away, so nothing is due and no worker runs under the inline test executor: this test is
    // about what was enqueued.
    private val now = Instant.parse("2026-12-06T18:00:00Z")
    private val zone = ZoneId.of("America/New_York")

    private val hockeyId = "2025020123"
    private val footballId = "401873107"

    /** The key each league's watch carries: hockey's is the bare id it has always been, football's is prefixed. */
    private val hockeyKey = hockeyId
    private val footballKey = "nfl:$footballId"

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration
                .Builder()
                .setExecutor(SynchronousExecutor())
                .build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    private class FakeScores : ScoresRepository {
        val requestedDates = CopyOnWriteArrayList<String>()

        /** What this feed answers; a null day is a feed that could not be read and had nothing cached. */
        var answer: Loadable<ScoreDay> = Loadable(null, Freshness.Missing, null)

        override suspend fun loadDay(
            date: String,
            today: String,
        ): Loadable<ScoreDay> {
            requestedDates += date
            return answer
        }

        override suspend fun prefetchAdjacent(
            date: String,
            today: String,
        ) = Unit
    }

    private fun hockeyGame(id: String = hockeyId) =
        Game(
            id = GameId(League.NHL, id),
            date = "2026-12-06",
            state = GameState.Scheduled,
            home = TeamRef(TeamKey(League.NHL, "MTL")),
            away = TeamRef(TeamKey(League.NHL, "TOR")),
            startTimeUtc = now + 2.hours,
        )

    private fun footballGame(id: String = footballId) =
        Game(
            id = GameId(League.NFL, id),
            date = "2026-12-06",
            state = GameState.Scheduled,
            home = TeamRef(TeamKey(League.NFL, "DAL")),
            away = TeamRef(TeamKey(League.NFL, "PHI")),
            startTimeUtc = now + 2.hours,
        )

    private fun day(vararg games: Game) =
        Loadable(
            ScoreDay("2026-12-06", games.toList(), listOf(DateIndexEntry("2026-12-06", games.size)), 0),
            Freshness.Fresh,
            null,
        )

    private fun preferences(): DataStorePreferencesRepository =
        DataStorePreferencesRepository(
            directory = temporaryFolder.newFolder("datastore").absolutePath.toPath(),
            scope = CoroutineScope(Dispatchers.IO),
        )

    private fun reconciler(
        preferences: DataStorePreferencesRepository,
        hockey: FakeScores,
        football: FakeScores,
    ) = GameWatchReconciler(
        preferences = preferences,
        scores = hockey,
        nflScores = football,
        scheduler = WorkManagerGameWatchScheduler(workManager),
        clock =
            object : Clock {
                override fun now(): Instant = now
            },
        zone = zone,
    )

    /**
     * The work the platform holds for [key], read back by the literal name a watch is enqueued under.
     *
     * The string is spelled out rather than built through [WorkManagerGameWatchScheduler.watchName], because the
     * point of these tests is that hockey's name is the one earlier builds used: a rename would follow a helper
     * silently and leave this file green while every watch already on a phone was orphaned.
     */
    private fun watchesOf(key: String): List<WorkInfo> = workManager.getWorkInfosForUniqueWork("watch-$key").get()

    /** Every watch the app scheduled, by the tag each carries. */
    private fun everyWatch(): List<WorkInfo> = workManager.getWorkInfosByTag(WorkManagerGameWatchScheduler.WATCH_TAG).get()

    private fun watchesForKey(key: String) = everyWatch().filter { "watch-$key" in it.tags }

    @Test
    fun aFootballGameWhoseNflTeamHasAnAlertOnIsWatched() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(start = true))
            val hockey = FakeScores()
            val football = FakeScores().apply { answer = day(footballGame()) }

            reconciler(preferences, hockey, football).reconcile()

            val work = watchesOf(footballKey).single()
            assertEquals("one football watch, under football's qualified name", WorkInfo.State.ENQUEUED, work.state)
            assertEquals("waiting for the listed kickoff", 2.hours.inWholeMilliseconds, work.initialDelayMillis)
            assertTrue(
                "the worker is told which game by the qualified key: ${work.tags}",
                "watch-$footballKey" in work.tags,
            )
            assertEquals(
                "the entry point reads both leagues' slates for the device's day",
                listOf("2026-12-06"),
                football.requestedDates.toList(),
            )
        }

    @Test
    fun hockeysWorkNameIsUnchangedByAFootballWatchBesideIt() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(start = true))
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(start = true))
            val hockey = FakeScores().apply { answer = day(hockeyGame()) }
            val football = FakeScores().apply { answer = day(footballGame()) }

            reconciler(preferences, hockey, football).reconcile()

            // The bare name, read back by name: an earlier build's queued work is found under exactly this, and a
            // rename would leave this phone with two watches for one hockey game - or with none it could cancel.
            assertEquals(WorkInfo.State.ENQUEUED, watchesOf(hockeyKey).single().state)
            assertEquals("exactly one watch carries hockey's bare name", 1, watchesForKey(hockeyKey).size)
            assertEquals("and football's is a watch of its own beside it", 1, watchesForKey(footballKey).size)
        }

    @Test
    fun theSameNumericIdInTwoLeaguesIsTwoWatchesAndCancellingOneLeavesTheOther() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(start = true))
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(start = true))
            // One id, two games: an ESPN event id and an NHL game id are separate number spaces.
            val shared = "401873107"
            val hockey = FakeScores().apply { answer = day(hockeyGame(id = shared)) }
            val football = FakeScores().apply { answer = day(footballGame(id = shared)) }
            val reconciler = reconciler(preferences, hockey, football)

            reconciler.reconcile()

            assertEquals("hockey's watch for its own 401873107", WorkInfo.State.ENQUEUED, watchesOf(shared).single().state)
            assertEquals(
                "football's watch for its own, under the qualified name",
                WorkInfo.State.ENQUEUED,
                watchesOf("nfl:$shared").single().state,
            )

            // Turning hockey's switch off must not take football's watch with it.
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences())
            reconciler.reconcile()

            assertEquals(
                "hockey's watch is cancelled when its own team stops following it",
                WorkInfo.State.CANCELLED,
                watchesOf(shared).single().state,
            )
            assertEquals(
                "and football's is untouched",
                WorkInfo.State.ENQUEUED,
                watchesOf("nfl:$shared").single().state,
            )
        }

    @Test
    fun aFootballFeedThatDidNotAnswerLeavesHockeysWatchesAlone() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(start = true))
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(start = true))
            val hockey = FakeScores().apply { answer = day(hockeyGame()) }
            val football = FakeScores().apply { answer = day(footballGame()) }
            val reconciler = reconciler(preferences, hockey, football)
            reconciler.reconcile()

            // Football's feed answers nothing at all: a reconcile has no news about football, and no news about
            // football is not news that hockey's watch is unwanted.
            football.answer = Loadable(null, Freshness.Missing, null)
            reconciler.reconcile()

            assertEquals(
                "hockey's watch survives football's outage",
                WorkInfo.State.ENQUEUED,
                watchesOf(hockeyKey).single().state,
            )
            assertEquals(
                "and football's watch is left as it was rather than cancelled on a guess",
                WorkInfo.State.ENQUEUED,
                watchesOf(footballKey).single().state,
            )
        }

    @Test
    fun aHockeyFeedThatDidNotAnswerLeavesFootballsWatchesAlone() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(start = true))
            preferences.setTeamAlertPreferences(TeamKey(League.NFL, "PHI"), TeamAlertPreferences(start = true))
            val hockey = FakeScores().apply { answer = day(hockeyGame()) }
            val football = FakeScores().apply { answer = day(footballGame()) }
            val reconciler = reconciler(preferences, hockey, football)
            reconciler.reconcile()

            hockey.answer = Loadable(null, Freshness.Missing, null)
            reconciler.reconcile()

            assertEquals(
                "football's watch survives hockey's outage",
                WorkInfo.State.ENQUEUED,
                watchesOf(footballKey).single().state,
            )
            assertEquals(
                "and hockey's is left as it was",
                WorkInfo.State.ENQUEUED,
                watchesOf(hockeyKey).single().state,
            )
        }

    @Test
    fun aSwitchOnHockeysPhiDoesNotWatchFootballsPhi() =
        runBlocking {
            val preferences = preferences()
            // The same abbreviation in both leagues, switched on only for the Flyers.
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "PHI"), TeamAlertPreferences(start = true))
            val hockey =
                FakeScores().apply {
                    answer =
                        day(
                            Game(
                                id = GameId(League.NHL, hockeyId),
                                date = "2026-12-06",
                                state = GameState.Scheduled,
                                home = TeamRef(TeamKey(League.NHL, "PHI")),
                                away = TeamRef(TeamKey(League.NHL, "NYR")),
                                startTimeUtc = now + 2.hours,
                            ),
                        )
                }
            val football = FakeScores().apply { answer = day(footballGame()) }

            reconciler(preferences, hockey, football).reconcile()

            assertEquals("hockey's Flyers game is watched", 1, watchesOf(hockeyKey).size)
            assertTrue(
                "and football's PHI game is not: the switches are read by league-qualified key",
                watchesOf(footballKey).isEmpty(),
            )
        }

    @Test
    fun nothingIsCancelledWhenNeitherFeedAnswers() =
        runBlocking {
            val preferences = preferences()
            preferences.setTeamAlertPreferences(TeamKey(League.NHL, "TOR"), TeamAlertPreferences(start = true))
            val hockey = FakeScores().apply { answer = day(hockeyGame()) }
            val football = FakeScores()
            val reconciler = reconciler(preferences, hockey, football)
            reconciler.reconcile()
            assertEquals(WorkInfo.State.ENQUEUED, watchesOf(hockeyKey).single().state)

            hockey.answer = Loadable(null, Freshness.Missing, null)
            reconciler.reconcile()

            assertEquals(
                "a reconcile that read nothing at all leaves the queue exactly as it found it",
                WorkInfo.State.ENQUEUED,
                watchesOf(hockeyKey).single().state,
            )
        }
}
