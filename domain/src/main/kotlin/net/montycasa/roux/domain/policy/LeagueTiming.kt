package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.League
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The numbers that make polling, cache lifetimes and alerts fit one league's games.
 *
 * The rules in [PollPolicy], [FreshnessPolicy] and [NotificationDecider] are the same for every league; how long a game
 * runs, how late play starts after the listed time and how often a live score is worth asking for are not. Keeping the
 * numbers in one value lets a second league change them without touching rules that took five review rounds to settle.
 *
 * Only the numbers that differ by sport live here. Retry backoff and the pre-start expiry lead are about the network
 * and the clock, not the game, so they stay with their policies.
 */
data class LeagueTiming(
    /** Poll cadence while a game is being played. */
    val liveDelay: Duration,
    /** Poll cadence around a start, before play can be under way. */
    val warmingDelay: Duration,
    /** Poll cadence on today's slate when nothing is live or starting. */
    val idleDelay: Duration,
    /** How long before the listed start the warming cadence begins. */
    val preStartWindow: Duration,
    /** How long after the listed start a still-scheduled game keeps warming. */
    val postStartGrace: Duration,
    /** The gap between the listed start, when the broadcast begins, and the moment play can begin. */
    val startLag: Duration,
    /** The longest a game in an unknown state is still treated as possibly under way. */
    val plausibleGameDuration: Duration,
    /** Cache lifetime of a day's scores while a game on it is live. */
    val liveScoreAge: Duration,
    /** Cache lifetime of a day's scores when nothing on it is live. */
    val idleScoreAge: Duration,
    /** Cache lifetime of a future day's scores. */
    val futureDayAge: Duration,
    /** Cache lifetime of the standings while a game is live. */
    val liveStandingsAge: Duration,
    /** Cache lifetime of the standings when no game is live. */
    val idleStandingsAge: Duration,
    /** Cache lifetime of a live game page. */
    val liveDetailAge: Duration,
    /** Cache lifetime of a game page before its game starts. */
    val scheduledDetailAge: Duration,
    /** Cache lifetime of a finished game page; bounded because the league corrects credits the next day. */
    val finalDetailAge: Duration,
    /** How long after its start a finished game can still be announced, and stays wanted by the watch plan. */
    val finalWindow: Duration,
    /** How long a finished game's deduplication record is kept after its last write. */
    val ledgerRetention: Duration,
    /**
     * How long a new score waits for the scoring summary to name the play before the plain score is announced.
     *
     * Football only: the watcher reads the scoreboard, and the sentence that says what happened lives in the summary,
     * which the feed publishes a little late. Ruled by Patrick on 2026-12-07: at most **two minutes** after the
     * scoreboard total first moved, so no score is ever lost. Hockey never fetches a summary and never waits, so its
     * value is zero: a hockey score is the alert it always was.
     */
    val scoreSummaryWait: Duration,
) {
    companion object {
        /** Hockey: the values in force before the league was a parameter, unchanged. */
        val NHL: LeagueTiming =
            LeagueTiming(
                liveDelay = 25.seconds,
                warmingDelay = 60.seconds,
                idleDelay = 5.minutes,
                // S2.1's detailed acceptance specifies nine minutes; the plan overview says ten.
                // The detailed step is authoritative here; the discrepancy is raised with the human
                // rather than silently reconciled in code or the approved plan.
                preStartWindow = 9.minutes,
                postStartGrace = 20.minutes,
                // The listed time is when the broadcast begins: the opening faceoff is five or more minutes later.
                startLag = 5.minutes,
                // The twenty-minute grace assumes the state tells us the game is over; an unknown state does not.
                // About three hours with intermissions, rounded up to four as a ceiling.
                plausibleGameDuration = 4.hours,
                liveScoreAge = 25.seconds,
                idleScoreAge = 5.minutes,
                futureDayAge = 6.hours,
                liveStandingsAge = 10.minutes,
                idleStandingsAge = 1.hours,
                liveDetailAge = 30.seconds,
                scheduledDetailAge = 5.minutes,
                // A final boxscore is not immutable: the league corrects goal and assist credits the day after a game.
                // Serving the first copy for ever meant a corrected boxscore never appeared; a day picks them up.
                finalDetailAge = 24.hours,
                // Long enough for the longest game plus the pass that follows the horn.
                finalWindow = 6.hours,
                ledgerRetention = 24.hours,
                // Hockey's score alert never waits for a summary, because no summary is fetched: see the property.
                scoreSummaryWait = Duration.ZERO,
            )

        /**
         * Football: one game a week per club, from `docs/nfl-plan.md` §5 as ruled on 2026-12-06. Values §5 does not
         * name are hockey's, by the same ruling.
         */
        val NFL: LeagueTiming =
            NHL.copy(
                // A football score moves less often per minute than a hockey one, and the scoreboard is larger.
                liveDelay = 30.seconds,
                // Kickoff follows the anthem and the coin toss, so the window opens and closes a little wider.
                preStartWindow = 10.minutes,
                postStartGrace = 25.minutes,
                // Ruled: football begins at the listed kickoff time, so the live cadence is not held back.
                startLag = Duration.ZERO,
                // A game runs about three hours ten; overtime and weather delays push it past four.
                plausibleGameDuration = 4.hours + 30.minutes,
                // Kept equal to the live cadence, as hockey's are: a shorter cache would be read for nothing, and a
                // longer one would serve each poll the previous answer.
                liveScoreAge = 30.seconds,
                // Football standings change only when a game ends, a few days a week.
                liveStandingsAge = 30.minutes,
                idleStandingsAge = 6.hours,
                // Patrick's ruling of 2026-12-07: the play may take a moment to reach the summary, so give it two
                // minutes from the scoreboard's first move, then state the plain score so nothing is lost.
                scoreSummaryWait = 2.minutes,
            )

        /** The timing for [league]; the one place a league is turned into its numbers. */
        fun of(league: League): LeagueTiming =
            when (league) {
                League.NHL -> NHL
                League.NFL -> NFL
            }
    }
}
