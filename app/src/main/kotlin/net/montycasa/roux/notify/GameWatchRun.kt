package net.montycasa.roux.notify

import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.notify.GameWatchScheduler
import net.montycasa.roux.domain.policy.Alert
import net.montycasa.roux.domain.policy.FootballScoreDecider
import net.montycasa.roux.domain.policy.LeagueTiming
import net.montycasa.roux.domain.policy.NotificationDecider
import net.montycasa.roux.domain.policy.PollPolicy
import net.montycasa.roux.domain.repo.NflGameDetailRepository
import net.montycasa.roux.domain.repo.NotificationLedgerEntry
import net.montycasa.roux.domain.repo.PreferencesRepository
import net.montycasa.roux.domain.repo.ScoresRepository
import net.montycasa.roux.domain.repo.TeamAlertPreferences
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Something that can post an alert. Narrower than [Notifier] so a test can watch what was asked for. */
interface AlertPoster {
    fun post(
        alert: Alert,
        game: Game,
    ): NotificationOutcome

    /**
     * Whether this alert could land right now, asked **before** its claim is taken.
     *
     * A claim is permanent and a refusal is not: the user who has not granted the permission yet, or has silenced
     * the goals channel and may unsilence it, would otherwise lose the start - or the goal - for good. The
     * crash-between-claim-and-post tradeoff is about a crash, not about a recoverable "not now". The check is per
     * alert because the answer is per channel: silencing goals does not silence starts.
     */
    fun canPost(alert: Alert): Boolean = true
}

/**
 * One pass of a watched game: look at the score, claim what is new, post it, and ask to be run again.
 *
 * The order is the whole point. **Every claim is written before its notification is posted**, so a crash
 * between the two loses an alert rather than repeating it: a missed goal is a disappointment, a goal announced
 * twice - or a whole game's goals announced again after a restart - is the app being wrong about the score.
 * The claim is also what makes two workers racing on the same game harmless: only one of them wins it.
 *
 * A game that is absent from the slate or not followed produces nothing, and a finished one produces at most its
 * final-score alert and is never watched again. A slate that could not be
 * loaded produces nothing either, and says so through [Outcome.retryAfter] when the feed asked for a pause.
 */
class GameWatchRun(
    private val preferences: PreferencesRepository,
    /** Hockey's slate. */
    private val scores: ScoresRepository,
    /**
     * Football's slate, from its own feed and cache.
     *
     * A watch names its league in the key it was given ([net.montycasa.roux.domain.model.GameId.ledgerKey]), and the
     * game has to be read from the feed that knows it: an ESPN game is not in hockey's scoreboard, and asking the
     * wrong feed would end a football watch with "no such game" on the first pass.
     */
    private val nflScores: ScoresRepository,
    private val scheduler: GameWatchScheduler,
    private val poster: AlertPoster,
    private val clock: Clock,
    /**
     * Football's scoring summary, read only when the scoreboard says a football score is due: it is what says which
     * play scored and in whose words. Hockey never fetches it.
     */
    private val nflGameDetail: NflGameDetailRepository,
    private val decider: NotificationDecider = NotificationDecider(),
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    /** What a pass did, so the worker can choose between success and a retry. */
    data class Outcome(
        val posted: Int,
        /** Set when the feed asked for a pause; the follow-up must not be sooner than this. */
        val retryAfter: Duration? = null,
        /** Set when the pass could not read what it needed. */
        val failed: Boolean = false,
    )

    suspend fun run(gameId: String): Outcome {
        val now = clock.now()
        val today = civilDate(now)

        // The key the watch was given names the game and its league; a key with no league prefix is hockey's, which
        // is what every watch already queued by an earlier build carries.
        val wanted = GameId.fromKey(gameId)
        val slate = repositoryFor(wanted.league)

        // Today first, then the previous civil day: a game that is still being played after the device's clock
        // rolls over is no longer in today's slate, and its watch is still running. Looking only at today would
        // end the chain at midnight, mid-game.
        var failure: LoadError? = null
        var slateDate: String? = null
        var game: Game? = null
        for (date in listOf(today, previousDay(today))) {
            val load = slate.loadDay(date, today)
            if (load.error != null && failure == null) failure = load.error
            val found = load.data?.games?.firstOrNull { it.id == wanted } ?: continue
            slateDate = date
            game = found
            break
        }

        val playing = game ?: return Outcome(posted = 0, failed = failure != null, retryAfter = pauseAsked(failure))

        // Both teams are asked, favourite or not: an alert switched on for either team is a request about this game.
        // The alert is wanted if either team asked for it, because the user asked on a team that is playing. The
        // merge also keeps the earliest reminder lead, so the two teams' answers cannot silently become thirty.
        val forAlert =
            TeamAlertPreferences.forGame(
                preferences.getTeamAlertPreferences(playing.home.key),
                preferences.getTeamAlertPreferences(playing.away.key),
            )
        if (!forAlert.anyOn) return Outcome(posted = 0)

        // The league decides the numbers (its final window, its ledger retention) and the ledger's namespace. A
        // football row is stored under `nfl:<id>`; hockey keeps the bare id its earlier builds wrote.
        val timing = LeagueTiming.of(playing.id.league)
        val ledgerKey = playing.id.ledgerKey
        val ledger = preferences.getNotificationLedgerEntry(ledgerKey)
        val alerts = footballScoreAlerts(playing, ledger, now, timing, forAlert)

        // Each alert is checked against its own channel before its claim is spent, so a silenced channel costs
        // nothing permanent; the game stays watched either way.
        val posted = alerts.count { alert -> poster.canPost(alert) && claim(alert, ledgerKey, now) && post(alert, playing) }

        // Keep following a game that has not finished - not only one the feed calls Live. A watch fires at the
        // scheduled start and the feed often still says Scheduled for the first minutes, so re-chaining only on
        // Live would end the chain exactly when the goals begin. A final ends the chain whatever happened above:
        // the claim, not another pass, is what stops the alert repeating. A reminder-only team ends it at the
        // reminder: once the game has begun its window has closed and no other switch is on.
        val start = playing.startTimeUtc
        if (playing.state !is GameState.Final && forAlert.hasInGameAlert) {
            val cadence =
                if (playing.state is GameState.Scheduled && start != null && now < start) {
                    // The next event is the listed start, so waiting to the start is what the chain is for;
                    // the idle cadence would poll through a game that has not begun.
                    start - now
                } else {
                    PollPolicy.nextDelay(now, slateDate ?: today, today, listOf(playing), timing)
                        ?: DEFAULT_IN_PROGRESS_DELAY
                }
            scheduler.watchAgain(gameId, maxOf(cadence, pauseAsked(failure) ?: Duration.ZERO))
        }

        return Outcome(posted = posted, retryAfter = pauseAsked(failure), failed = failure != null && game == null)
    }

    /**
     * The claims this pass should attempt.
     *
     * Hockey takes the decider's answer untouched. Football has one extra source: when the scoreboard says a score is
     * due, the summary is fetched so each play can be announced with its own running score and its own sentence. The
     * fetch happens only then - never for hockey, and never on a pass with no score to announce - because it is the
     * large request and most passes do not need it. When the summary lags the scoreboard, the wait is recorded in the
     * ledger, so a later pass measures it from the first sighting rather than restarting it.
     */
    private suspend fun footballScoreAlerts(
        playing: Game,
        ledger: NotificationLedgerEntry?,
        now: kotlin.time.Instant,
        timing: LeagueTiming,
        forAlert: TeamAlertPreferences,
    ): List<Alert> {
        val fromScoreboard = decider.decide(playing, ledger, forAlert, now, timing)
        if (playing.id.league != League.NFL) return fromScoreboard

        val scoreDue = fromScoreboard.any { it is Alert.Goal }
        if (!scoreDue) {
            // Nothing is waiting for a summary. A pending stamp left by an earlier pass is cleared, so a score that
            // was settled another way cannot make the next one skip its wait.
            if (ledger?.pendingScoreSeenAt != null) preferences.setPendingScoreSeenAt(playing.id.ledgerKey, null)
            return fromScoreboard
        }

        // refresh, not load: the scoreboard has already moved, and a cached summary that predates the score would
        // say the old total. A failed fetch falls back to whatever was cached, and no summary at all is a null list.
        val summary = nflGameDetail.refresh(playing.id, playing.state)
        val plays = summary.data?.scoring?.flatMap { it.plays }
        val decision = FootballScoreDecider.decide(playing, ledger, plays, now, timing)

        // Persist the wait before anything is claimed: it is bookkeeping, not a claim, and it must survive a work
        // pass that is killed between deciding and posting. Writing the ledger's own value again is skipped.
        if (decision.pendingScoreSeenAt != ledger?.pendingScoreSeenAt) {
            preferences.setPendingScoreSeenAt(playing.id.ledgerKey, decision.pendingScoreSeenAt)
        }

        // The scoreboard's one-line notice is replaced by the plays the summary can name. When it can name none, the
        // replacement is empty and the score waits, rather than being stated without its play.
        return fromScoreboard.filterNot { it is Alert.Goal } + decision.alerts
    }

    private suspend fun claim(
        alert: Alert,
        ledgerKey: String,
        now: kotlin.time.Instant,
    ): Boolean =
        when (alert) {
            is Alert.GameStart -> preferences.claimStart(ledgerKey, alert.goalBaseline, now)
            is Alert.Upcoming -> preferences.claimUpcoming(ledgerKey, now)
            is Alert.Goal -> preferences.claimGoal(ledgerKey, alert.goalCount, now)
            is Alert.Intermission -> preferences.claimIntermission(ledgerKey, alert.period, now)
            is Alert.Final -> preferences.claimFinal(ledgerKey, now)
            is Alert.Baseline -> preferences.claimBaseline(ledgerKey, alert.goalCount, now)
        }

    /** A baseline is a ledger entry, not news, so it is claimed and never posted. */
    private fun post(
        alert: Alert,
        game: Game,
    ): Boolean {
        if (alert is Alert.Baseline) return false
        return poster.post(alert, game) is NotificationOutcome.Posted
    }

    /** A usable server-requested pause, and only when the server actually asked for one. */
    private fun pauseAsked(error: LoadError?): Duration? = (error as? LoadError.Http)?.retryAfter

    /** The feed that answers for [league]: one repository per league, never one standing in for the other. */
    private fun repositoryFor(league: League): ScoresRepository =
        when (league) {
            League.NHL -> scores
            League.NFL -> nflScores
        }

    private fun previousDay(date: String): String =
        java.time.LocalDate
            .parse(date)
            .minusDays(1)
            .toString()

    private fun civilDate(instant: kotlin.time.Instant): String =
        java.time.Instant
            .ofEpochMilli(instant.toEpochMilliseconds())
            .atZone(zone)
            .toLocalDate()
            .toString()

    companion object {
        /** Used when the poll policy declines to name a cadence for a game that has not finished. */
        val DEFAULT_IN_PROGRESS_DELAY: Duration = 15.minutes
    }
}
