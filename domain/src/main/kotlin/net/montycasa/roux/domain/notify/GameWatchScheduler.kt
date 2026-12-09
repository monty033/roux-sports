package net.montycasa.roux.domain.notify

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.policy.LeagueTiming
import net.montycasa.roux.domain.policy.NotificationDecider
import net.montycasa.roux.domain.policy.UpcomingAlert
import net.montycasa.roux.domain.repo.TeamAlertPreferences
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Instant

/**
 * One league's slate for the day being reconciled.
 *
 * The league is stated rather than read off the games because a league that came back with no games is a fact the
 * scheduler has to be told: "football has nothing today" cancels football's watches, and a league whose feed did not
 * answer is simply absent here, so its watches are left exactly as they are.
 */
data class LeagueSlate(
    val league: League,
    val day: ScoreDay,
)

/**
 * One game whose alerts are wanted, how long to wait before watching it, and the moment that wait points at.
 *
 * [gameId] is the game's qualified key ([GameId.ledgerKey]), not its bare feed id: an ESPN event id and an NHL game
 * id are separate number spaces, and a watch must be able to tell the two apart. Hockey's keys have no prefix -
 * `2025020123` - because that is what every watch already queued on a phone was given, and those must keep running
 * as they were; football's are `nfl:401873107`.
 *
 * [firesAt] is carried because a reconcile has to recognise its own earlier decision. The same start time
 * means the work already scheduled is still the right work; a start time that moved means the old work would
 * wake the device for a game that is no longer starting then. Without it a scheduler can only choose between
 * duplicating work and keeping a schedule that has gone stale.
 *
 * It is null for a game already under way: that watch is due as soon as it can be enqueued, and there is no
 * time to compare it against.
 */
data class WatchedGame(
    val gameId: String,
    val delay: Duration,
    val firesAt: Instant?,
)

/**
 * Keeps scheduled background work in step with what the user follows.
 *
 * The interface lives in the domain module and takes plain values, so the scheduling rules can be
 * tested without Android and a different implementation - a UnifiedPush distributor, for instance -
 * can replace the WorkManager one without touching the rules.
 *
 * [reconcile] must be idempotent: it is called on every app start and on a periodic tick, and calling
 * it twice with the same day must leave exactly the same work scheduled, not two copies of it.
 */
interface GameWatchScheduler {
    /**
     * Schedule work for every game in [slates] that the user follows and that has not finished, or finished
     * recently enough that its final-score pass is still due, and cancel the work for every game that is not
     * wanted any more.
     *
     * Each slate is one league's day as its feed answered it. A league that was not read is absent, and its watches
     * are left untouched: a reconcile has no news about it, and cancelling work because a feed is down is the
     * opposite of what the user asked for.
     *
     * [alertPreferences] is passed in rather than looked up here: a scheduler that read the store would be
     * untestable, and the caller already has it to hand. The keys are league-qualified, so the Eagles and the
     * Flyers are asked separately.
     */
    suspend fun reconcile(
        now: Instant,
        slates: List<LeagueSlate>,
        alertPreferences: (TeamKey) -> TeamAlertPreferences,
    )

    /**
     * [reconcile] for a day of one league's games, which is the shape every caller had before football shared the
     * watch.
     *
     * The league is the games' own. A day with no games at all names none, and is read as hockey's: an empty slate
     * meant hockey's to every caller that ever had one. The app's reconciler calls the list overload, because only
     * it can say that a league came back with no games rather than not being read.
     */
    suspend fun reconcile(
        now: Instant,
        day: ScoreDay,
        alertPreferences: (TeamKey) -> TeamAlertPreferences,
    ) {
        val leagues = day.games.mapTo(linkedSetOf()) { it.id.league }.ifEmpty { setOf(League.NHL) }
        reconcile(now, leagues.map { LeagueSlate(it, day) }, alertPreferences)
    }

    /**
     * Watch [gameId] again after [delay], for a game that is still being played.
     *
     * [gameId] is the same qualified key the watch was given ([WatchedGame.gameId]), so the chain continues under
     * one unique work name and a pass cannot create a second watch beside the one it is continuing.
     *
     * Separate from [reconcile] because the two ask different questions: reconcile asks "is this watch still
     * wanted?", which for a live game is always yes and would re-enqueue it immediately. A fired watch asking
     * to be run again in 25 seconds is a different statement, and it is the one that keeps a live game followed
     * to its end.
     */
    suspend fun watchAgain(
        gameId: String,
        delay: Duration,
    )

    /** Cancel every scheduled watch, for when alerts are turned off entirely. */
    suspend fun cancelAll()
}

/**
 * Which games deserve a watch, and when.
 *
 * Pure and separate from the scheduler so the rules can be read and tested on their own: the WorkManager
 * implementation's job is only to make the platform agree with this list.
 */
object GameWatchPlan {
    /**
     * The games in [day] to watch, in the feed's order.
     *
     * A game is watched when a team in it has any alert switch on - any kind counts, since a watch that
     * only reported goals would have to be started by something else. Favourites play no part. The two teams are
     * merged once per game, so a lead chosen by either is honoured and the plan and the pass cannot disagree.
     *
     * A finished game stays wanted for its league's [LeagueTiming.finalWindow] after its start, so one pass still
     * happens after the horn and a reconcile cannot cancel it; outside the window it is not wanted. A finished game
     * with no start time has no window to measure and is not wanted. A game already under way is watched immediately: the app may have
     * been closed through the start, and the goals are what the user opened it for - but only when a team asked
     * for an alert that is about the game itself, because a reminder-only game has nothing left to send once it
     * has begun. A scheduled game is watched at the earlier of its reminder and its start. A scheduled game with
     * no readable start time is skipped rather than treated as starting now, which would wake the device for a
     * game there is no time to wait for.
     *
     * Each game is measured against its own league's timing, taken from its [Game.id], so a day carrying both
     * leagues needs no caller to say which numbers apply to which game.
     */
    fun wanted(
        now: Instant,
        day: ScoreDay,
        alertPreferences: (TeamKey) -> TeamAlertPreferences,
    ): List<WatchedGame> {
        val wanted = mutableListOf<WatchedGame>()
        for (game in day.games) {
            val merged =
                TeamAlertPreferences.forGame(
                    alertPreferences(game.home.key),
                    alertPreferences(game.away.key),
                )
            if (!merged.anyOn) continue
            wanted += schedule(now, game, merged) ?: continue
        }
        // A feed that lists the same game twice must not produce two watches - and one watch per game per league,
        // because the key carries the league: two leagues' ids that happen to be equal are two different games.
        return wanted.distinctBy { it.gameId }
    }

    /** Null when the game cannot be scheduled: it is neither under way, recently final, nor has a start time to wait for. */
    private fun schedule(
        now: Instant,
        game: Game,
        merged: TeamAlertPreferences,
    ): WatchedGame? {
        val timing = LeagueTiming.of(game.id.league)
        // The watch is named by the game's qualified key, so football's work can never be mistaken for hockey's.
        val key = game.id.ledgerKey
        return when (game.state) {
            is GameState.Live, GameState.Pre -> {
                WatchedGame(key, ZERO, firesAt = null).takeIf { merged.hasInGameAlert }
            }

            GameState.Scheduled -> {
                val start = game.startTimeUtc ?: return null
                if (now >= start) {
                    // Already under way as far as this is concerned. A reminder-only team has nothing left to
                    // send, so it is not wanted - which also stops a reconcile re-arming a no-op pass.
                    return WatchedGame(key, ZERO, firesAt = null).takeIf { merged.hasInGameAlert }
                }
                val due = UpcomingAlert.dueAt(start, merged.upcomingLeadMinutes)
                when {
                    merged.upcoming && now < due -> {
                        WatchedGame(key, due - now, firesAt = due)
                    }

                    merged.upcoming -> {
                        // The lead has already elapsed - a reminder set ten minutes before a game, say. It still
                        // arrives now rather than being silently dropped.
                        WatchedGame(key, ZERO, firesAt = null)
                    }

                    else -> {
                        WatchedGame(key, start - now, firesAt = start)
                    }
                }
            }

            // One pass after the horn announces the final; the same window the decider applies, so a pass is never
            // scheduled for a final it would refuse.
            GameState.Final -> {
                WatchedGame(key, ZERO, firesAt = null).takeIf {
                    NotificationDecider.isWithinFinalWindow(game.startTimeUtc, now, timing)
                }
            }

            else -> {
                null
            }
        }
    }
}
