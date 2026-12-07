package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Football's numbers, read back through the policies that use them rather than off the value itself: a policy that
 * ignored the timing it was handed would still give hockey's answers, and every case here is one where the two differ.
 */
class LeagueTimingTest {
    private val now = Instant.parse("2026-11-22T18:00:00Z")
    private val today = "2026-11-22"

    @Test
    fun eachLeagueGetsItsOwnTiming() {
        assertSame(LeagueTiming.NHL, LeagueTiming.of(League.NHL))
        assertSame(LeagueTiming.NFL, LeagueTiming.of(League.NFL))
    }

    @Test
    fun aLiveFootballGamePollsEveryThirtySeconds() {
        assertEquals(30.seconds, delay(game(GameState.Live(), now - 1.hours)))
    }

    /** Football begins at the listed kickoff: there is no gap after it in which the live cadence is held back. */
    @Test
    fun aLiveFootballGameAtTheListedKickoffPollsLive() {
        assertEquals(30.seconds, delay(game(GameState.Live(), now)))
        assertEquals(30.seconds, delay(game(GameState.Live(), now - 1.minutes)))
    }

    @Test
    fun aKickoffTenMinutesAwayWarms() {
        assertEquals(60.seconds, delay(game(start = now + 10.minutes)))
        assertEquals(5.minutes, delay(game(start = now + 10.minutes + 1.nanoseconds)))
    }

    @Test
    fun aScheduledGameKeepsWarmingForTwentyFiveMinutesAfterKickoff() {
        assertEquals(60.seconds, delay(game(start = now - 25.minutes)))
        assertEquals(5.minutes, delay(game(start = now - 25.minutes - 1.nanoseconds)))
    }

    @Test
    fun anUnknownStateIsPlausiblyUnderWayForFourAndAHalfHours() {
        val unknown = GameState.Unknown("TBD")
        assertEquals(60.seconds, delay(game(unknown, now - (4.hours + 30.minutes))))
        assertEquals(5.minutes, delay(game(unknown, now - (4.hours + 30.minutes) - 1.nanoseconds)))
    }

    @Test
    fun aLiveFootballDayIsCachedForItsLiveCadence() {
        val live = DaySlate(size = 1, live = 1)
        assertEquals(30.seconds, FreshnessPolicy.scoreDayMaxAge(now, live, DayRelation.Today, null, LeagueTiming.NFL))
    }

    @Test
    fun footballStandingsAreTrustedForHalfAnHourLiveAndSixHoursIdle() {
        assertEquals(30.minutes, FreshnessPolicy.standingsMaxAge(anyGameLive = true, timing = LeagueTiming.NFL))
        assertEquals(6.hours, FreshnessPolicy.standingsMaxAge(anyGameLive = false, timing = LeagueTiming.NFL))
    }

    /** Values §5 does not name were ruled to be hockey's; pinned so a change to either is a deliberate one. */
    @Test
    fun footballKeepsHockeysValuesWhereThePlanNamesNone() {
        val nfl = LeagueTiming.NFL
        assertEquals(60.seconds, nfl.warmingDelay)
        assertEquals(5.minutes, nfl.idleDelay)
        assertEquals(5.minutes, nfl.idleScoreAge)
        assertEquals(6.hours, nfl.futureDayAge)
        assertEquals(30.seconds, FreshnessPolicy.detailMaxAge(isLive = true, isFinal = false, timing = nfl))
        assertEquals(24.hours, FreshnessPolicy.detailMaxAge(isLive = false, isFinal = true, timing = nfl))
        assertEquals(5.minutes, FreshnessPolicy.detailMaxAge(isLive = false, isFinal = false, timing = nfl))
        assertEquals(6.hours, nfl.finalWindow)
        assertEquals(24.hours, nfl.ledgerRetention)
    }

    @Test
    fun aFootballFinalIsAnnouncedWithinSixHoursOfKickoff() {
        val kickoff = now - 6.hours
        assertTrue(NotificationDecider.isWithinFinalWindow(kickoff, now, LeagueTiming.NFL))
        assertFalse(NotificationDecider.isWithinFinalWindow(kickoff - 1.nanoseconds, now, LeagueTiming.NFL))
    }

    private fun delay(game: Game): Duration? = PollPolicy.nextDelay(now, today, today, listOf(game), LeagueTiming.NFL)

    private fun game(
        state: GameState = GameState.Scheduled,
        start: Instant? = null,
    ): Game =
        Game(
            id = GameId(League.NFL, "401872923"),
            date = today,
            state = state,
            home = TeamRef(TeamKey(League.NFL, "PHI")),
            away = TeamRef(TeamKey(League.NFL, "DAL")),
            startTimeUtc = start,
        )
}
