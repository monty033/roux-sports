package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameState
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Pure polling decisions using caller-supplied time and ISO YYYY-MM-DD date strings.
 * Prefer evidence of activity over the state string, the part of the payload most likely to change.
 * The numbers come from a [LeagueTiming]; the rules are the same for every league.
 */
object PollPolicy {
    val maxBackoff: Duration = 5.minutes

    // A renamed terminal state token would otherwise look like a game still in progress;
    // finalKind survives a stopped clock.
    private fun isTerminal(game: Game): Boolean = game.state is GameState.Final || game.finalKind != null

    /** Evidence that play is under way, as opposed to a state token that merely says so later. */
    private fun hasLiveEvidence(game: Game): Boolean =
        !isTerminal(game) &&
            (game.isLive || (game.state is GameState.Unknown && game.period?.running == true))

    /**
     * Whether the fast cadence may run yet: the scheduled start must be at least [LeagueTiming.startLag] old.
     *
     * The scheduled time is when the broadcast begins, not when play does. Polling at the live cadence during
     * that gap buys nothing - nothing has happened yet - so the fast cadence waits until a game can plausibly be
     * under way. A missing start cannot be measured, so live evidence is trusted on its own rather than
     * holding a game the feed says is in progress at the slow cadence indefinitely.
     */
    private fun fastCadenceAllowed(
        now: Instant,
        game: Game,
        timing: LeagueTiming,
    ): Boolean = game.startTimeUtc?.let { start -> now >= start + timing.startLag } ?: true

    /** First match wins: empty, live, warming, today, then no polling. */
    fun nextDelay(
        now: Instant,
        viewingDate: String,
        today: String,
        games: List<Game>,
        timing: LeagueTiming = LeagueTiming.NHL,
    ): Duration? {
        if (games.isEmpty()) return null
        // Terminal evidence outranks the state token: a payload that says Live while also
        // carrying a finalKind is contradictory, and believing the terminal half keeps a
        // finished game from polling at the live cadence forever.
        if (games.any { hasLiveEvidence(it) && fastCadenceAllowed(now, it, timing) }) {
            return timing.liveDelay
        }
        // Live evidence inside the start-lag gap. The broadcast has started and the feed may
        // already say Live, but nothing can have happened in play yet, so keep warming rather
        // than paying the live cadence for several minutes of empty updates.
        if (games.any { hasLiveEvidence(it) }) {
            return timing.warmingDelay
        }
        // Without a usable start, Unknown and Scheduled have no evidence to justify warming.
        // Bound the past window: without it, a postponed game polls every minute indefinitely.
        // An unknown state does not say the game is over, so it gets a plausible game length
        // rather than the short grace: a start is not the end of a game.
        if (games.any {
                !isTerminal(it) &&
                    (
                        it.state == GameState.Pre ||
                            when (it.state) {
                                GameState.Scheduled -> {
                                    it.startTimeUtc?.let { start ->
                                        now - start <= timing.postStartGrace && start - now <= timing.preStartWindow
                                    } == true
                                }

                                is GameState.Unknown -> {
                                    it.startTimeUtc?.let { start ->
                                        now - start <= timing.plausibleGameDuration &&
                                            start - now <= timing.preStartWindow
                                    } == true
                                }

                                else -> {
                                    false
                                }
                            }
                    )
            }
        ) {
            return timing.warmingDelay
        }
        return if (viewingDate == today) timing.idleDelay else null
    }

    /**
     * Exponential retry delay with ±10% jitter; attempts below one use the first retry.
     * [jitter] must return a value in 0.0..1.0 and is a parameter so the multiplier can be asserted exactly rather than sampled.
     */
    fun backoff(
        attempt: Int,
        jitter: () -> Double = { Random.Default.nextDouble() },
    ): Duration {
        // 25 * 2^4 already exceeds the cap; clamp the exponent to avoid overflow for large attempts.
        val exponent = attempt.coerceIn(1, 5) - 1
        val base = (25.seconds * (1 shl exponent)).coerceAtMost(maxBackoff)
        // Apply the cap again after jitter so the delay never exceeds five minutes.
        return (base * (0.9 + 0.2 * jitter())).coerceAtMost(maxBackoff)
    }
}
