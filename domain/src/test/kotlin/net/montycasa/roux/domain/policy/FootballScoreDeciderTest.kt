package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflScoringPlay
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.repo.NotificationLedgerEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Football's score sentence: which plays are announced, with which running score, and how long the feed may take
 * before the plain score is stated instead. Every case here is one a Sunday produces, and each is a way the score
 * could be said twice, said wrongly, or lost.
 */
class FootballScoreDeciderTest {
    private val now = Instant.parse("2026-12-06T18:30:00Z")
    private val gameId = GameId(League.NFL, "401873107")

    private fun game(
        away: Int?,
        home: Int?,
        league: League = League.NFL,
    ) = Game(
        id = GameId(league, gameId.value),
        date = "2026-12-06",
        state = GameState.Live(),
        home = TeamRef(TeamKey(league, "DAL")),
        away = TeamRef(TeamKey(league, "PHI")),
        awayScore = away,
        homeScore = home,
    )

    private fun ledger(
        announced: Int,
        pending: Instant? = null,
    ) = NotificationLedgerEntry(
        lastNotifiedGoalCount = announced,
        startNotified = true,
        updatedAt = now,
        pendingScoreSeenAt = pending,
    )

    private fun play(
        away: Int?,
        home: Int?,
        text: String,
    ) = NflScoringPlay(
        clock = "2:00",
        teamAbbrev = "PHI",
        isHome = false,
        text = text,
        awayScore = away,
        homeScore = home,
    )

    @Test
    fun oneNewPlayIsAnnouncedWithItsSentenceAndItsRunningScore() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 7, home = 0),
                ledger = ledger(announced = 0),
                plays = listOf(play(7, 0, "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)")),
                now = now,
            )

        assertEquals(
            listOf(
                Alert.Goal(
                    gameId = gameId,
                    goalCount = 7,
                    awayScore = 7,
                    homeScore = 0,
                    playText = "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)",
                ),
            ),
            decision.alerts,
        )
        assertNull("the summary named the play, so nothing is waiting", decision.pendingScoreSeenAt)
    }

    /** The feed states a touchdown and its extra point as one scoring play, and it is one piece of news, not two. */
    @Test
    fun aTouchdownAndItsExtraPointAreOneAlert() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 7, home = 0),
                ledger = ledger(announced = 0),
                plays = listOf(play(7, 0, "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)")),
                now = now,
            )

        assertEquals(1, decision.alerts.size)
        assertEquals(7, decision.alerts.single().goalCount)
    }

    @Test
    fun twoPlaysBetweenPollsAreTwoAlertsInOrderWithTheirOwnScores() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 0),
                plays =
                    listOf(
                        play(3, 0, "Jake Bates 42 Yd Field Goal"),
                        play(10, 0, "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)"),
                    ),
                now = now,
            )

        assertEquals(listOf(3, 10), decision.alerts.map { it.goalCount })
        assertEquals(listOf(3, 10), decision.alerts.map { it.awayScore })
        assertEquals(
            listOf("Jake Bates 42 Yd Field Goal", "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)"),
            decision.alerts.map { it.playText },
        )
        assertNull(decision.pendingScoreSeenAt)
    }

    @Test
    fun aSummaryBehindTheScoreboardPostsNothingAndRecordsWhenItWasFirstSeen() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 0),
                plays = emptyList(),
                now = now,
            )

        assertEquals(emptyList<Alert.Goal>(), decision.alerts)
        assertEquals("the two minutes start at this sighting", now, decision.pendingScoreSeenAt)
    }

    @Test
    fun aSummaryStillBehindInsideTheWaitPostsNothingAndKeepsTheFirstSighting() {
        val firstSeen = now - 1.minutes
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 0, pending = firstSeen),
                plays = emptyList(),
                now = now,
            )

        assertEquals(emptyList<Alert.Goal>(), decision.alerts)
        assertEquals("measured from the first sighting, not restarted here", firstSeen, decision.pendingScoreSeenAt)
    }

    @Test
    fun thePlaysTheSummaryDoesHaveAreAnnouncedWhileTheTotalCatchesUp() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 0),
                plays = listOf(play(3, 0, "Jake Bates 42 Yd Field Goal")),
                now = now,
            )

        assertEquals(listOf(3), decision.alerts.map { it.goalCount })
        assertEquals("the score at 10 still waits for its play", now, decision.pendingScoreSeenAt)
    }

    @Test
    fun afterTwoMinutesThePlainScoreIsAnnouncedForTheScoreboardTotal() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 0, pending = now - 2.minutes),
                plays = emptyList(),
                now = now,
            )

        assertEquals(
            listOf(Alert.Goal(gameId, goalCount = 10, awayScore = 10, homeScore = 0)),
            decision.alerts,
        )
        assertNull("the total is being stated, so nothing is waiting any more", decision.pendingScoreSeenAt)
    }

    @Test
    fun aPlayWithoutAScoreIsSkippedRatherThanReadAsZero() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 0),
                plays = listOf(play(null, 3, "a play with no running score"), play(10, 0, "Jahmyr Gibbs 1 Yd Rush")),
                now = now,
            )

        assertEquals("only the play with a stated score is news", listOf(10), decision.alerts.map { it.goalCount })
        assertNull(decision.pendingScoreSeenAt)
    }

    @Test
    fun aPlayAtOrBelowTheAnnouncedTotalIsNotAnnouncedAgain() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 7),
                plays = listOf(play(7, 0, "already announced"), play(10, 0, "new touchdown")),
                now = now,
            )

        assertEquals(listOf(10), decision.alerts.map { it.goalCount })
        assertEquals(listOf("new touchdown"), decision.alerts.map { it.playText })
    }

    @Test
    fun aPlayAboveTheScoreboardTotalIsAheadOfTheSourceAndIsNotAnnounced() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 3, home = 0),
                ledger = ledger(announced = 0),
                plays = listOf(play(3, 0, "field goal"), play(10, 0, "a play the scoreboard has not reached")),
                now = now,
            )

        assertEquals(listOf(3), decision.alerts.map { it.goalCount })
    }

    @Test
    fun aBlankSentenceLeavesThePlainTextToTheNotifier() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 7, home = 0),
                ledger = ledger(announced = 0),
                plays = listOf(play(7, 0, "   ")),
                now = now,
            )

        assertNull("a blank sentence is no sentence", decision.alerts.single().playText)
    }

    @Test
    fun hockeyIsNeverDecidedHere() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 2, home = 1, league = League.NHL),
                ledger = ledger(announced = 0),
                plays = listOf(play(2, 1, "a hockey goal is not a scoring play")),
                now = now,
            )

        assertEquals(FootballScoreDecider.Decision(), decision)
    }

    @Test
    fun aScoreAlreadyAnnouncedNeedsNoPlay() {
        val decision =
            FootballScoreDecider.decide(
                game = game(away = 10, home = 0),
                ledger = ledger(announced = 10),
                plays = listOf(play(10, 0, "already announced")),
                now = now,
            )

        assertEquals(FootballScoreDecider.Decision(), decision)
    }
}
