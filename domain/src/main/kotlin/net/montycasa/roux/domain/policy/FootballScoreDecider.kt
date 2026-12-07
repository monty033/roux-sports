package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflScoringPlay
import net.montycasa.roux.domain.repo.NotificationLedgerEntry
import kotlin.time.Instant

/**
 * What a football score should say, once the scoring summary has had its say.
 *
 * The scoreboard says a total moved; the summary says which plays moved it, in the feed's own words. The rules, in
 * the order they are applied:
 *
 *  - Only football is decided here. Hockey's alert is the score-total alert [NotificationDecider] already produces and
 *    never waits for a summary, because the watcher does not fetch one for it.
 *  - Nothing is decided without a recorded total to compare against. A game first seen without a score has its
 *    baseline recorded by the decider first; there is no announced total for a play to be above yet.
 *  - A play is news only between the total already announced and the total on the scoreboard now. A play at or below
 *    the announced total has been said (or the feed is correcting itself) and a play above the scoreboard's total is
 *    ahead of the source that decided a score was due; neither is posted.
 *  - A play whose running score the feed omitted has no total to compare, so it is skipped rather than read as zero.
 *  - Plays are announced in feed order, each with its own running score and sentence, so two scores between polls are
 *    two pieces of news rather than one guess at the latest.
 *  - When the summary has not yet reached the scoreboard's total - or could not be read at all - the plays it does
 *    have are still announced, and the moment the score was first seen is carried back so the caller can persist it.
 *    After [LeagueTiming.scoreSummaryWait] the plain score line is posted for the scoreboard's total, so the score is
 *    never lost to a summary the feed was late with.
 *
 * Pure: it reads the ledger and plays it is given and never writes, posts or fetches. The claim still decides
 * at-most-once; this only decides what is worth claiming.
 */
object FootballScoreDecider {
    /**
     * What to claim, and whether a score is still waiting to be named.
     *
     * [alerts] is oldest first. [pendingScoreSeenAt] is the first moment the scoreboard showed a score the summary
     * had not yet named, passed through unchanged across passes so the wait is bounded; null when nothing is waiting.
     */
    data class Decision(
        val alerts: List<Alert.Goal> = emptyList(),
        val pendingScoreSeenAt: Instant? = null,
    )

    fun decide(
        game: Game,
        ledger: NotificationLedgerEntry?,
        plays: List<NflScoringPlay>?,
        now: Instant,
        timing: LeagueTiming = LeagueTiming.NFL,
    ): Decision {
        if (game.id.league != League.NFL) return Decision()
        if (ledger == null || ledger.goalCountIsUnknown) return Decision()
        val away = game.awayScore ?: return Decision()
        val home = game.homeScore ?: return Decision()
        val currentTotal = away + home
        val announced = ledger.lastNotifiedGoalCount
        // Equal is the score already stated and lower is the feed correcting itself; both are the decider's problem,
        // and by the time a football score is due this cannot be either. Staying silent keeps this a score-only rule.
        if (currentTotal <= announced) return Decision()

        val alerts = mutableListOf<Alert.Goal>()
        for (play in plays.orEmpty()) {
            val playAway = play.awayScore ?: continue
            val playHome = play.homeScore ?: continue
            val total = playAway + playHome
            if (total <= announced || total > currentTotal) continue
            alerts +=
                Alert.Goal(
                    gameId = game.id,
                    goalCount = total,
                    awayScore = playAway,
                    homeScore = playHome,
                    // The sentence is the feed's, used as published. A blank one is no sentence, so the notifier
                    // states the plain score rather than a "Score · " with nothing after it.
                    playText = play.text.takeIf { it.isNotBlank() },
                )
        }

        if (alerts.any { it.goalCount == currentTotal }) {
            // The summary caught up: every play this pass owes is in the list, and nothing is pending any more.
            return Decision(alerts, pendingScoreSeenAt = null)
        }

        // The summary is behind, or absent. Remember when this was first seen - the ledger's own value if the earlier
        // pass recorded one - and keep announcing the plays it does have. The wait is measured from that first sighting
        // rather than from this pass, or a summary that never catches up would never reach the deadline.
        val seenAt = ledger.pendingScoreSeenAt ?: now
        return if (now >= seenAt + timing.scoreSummaryWait) {
            Decision(
                alerts = alerts + Alert.Goal(game.id, goalCount = currentTotal, awayScore = away, homeScore = home),
                pendingScoreSeenAt = null,
            )
        } else {
            Decision(alerts, pendingScoreSeenAt = seenAt)
        }
    }
}
