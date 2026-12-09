package net.montycasa.roux.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import net.montycasa.roux.MainActivity
import net.montycasa.roux.R
import net.montycasa.roux.domain.model.FinalKind
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.policy.Alert
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What happened to an alert, so a caller can record it rather than guess. */
sealed interface NotificationOutcome {
    /** Posted, replacing any notification already shown for this game and kind. */
    data class Posted(
        val id: Int,
    ) : NotificationOutcome

    /** Nothing was posted, and nothing will be until the reason is resolved. */
    data class NotPosted(
        val reason: Reason,
    ) : NotificationOutcome

    /** Nothing was posted because there was nothing to post: a baseline is ledger bookkeeping, not news. */
    data object NothingToPost : NotificationOutcome

    enum class Reason {
        /** The user has not allowed notifications for this app (API 33+ runtime permission). */
        PermissionMissing,

        /** Notifications are allowed for the app but switched off for it - a channel or app-level block. */
        NotificationsOff,
    }
}

/**
 * Posts the alerts the decider asked for.
 *
 * One channel per kind of alert, because the user's answer to "tell me when it starts" is not always their answer
 * to "tell me about every goal" or "tell me how it ended": each can be silenced without silencing the others.
 *
 * The tap target is an **explicit** intent naming [MainActivity] with the game id as an extra. A data
 * URI would also work, but an implicit route can be claimed by any app that registers for the scheme,
 * and the id would arrive through a parser this app does not control. An extra is data this app wrote.
 *
 * An id is derived from the game and the kind of alert, so a second goal replaces the first notification
 * for that game instead of stacking a second one: the score line is the news, not the history of it.
 *
 * [zone] is the zone a reminder states its start time in; it is a parameter so a test can fix the clock's
 * words rather than depend on where the machine thinks it is.
 */
class Notifier(
    private val context: Context,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : AlertPoster {
    private val notificationManager: NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    /** Creates every channel. Safe to call on every launch; the platform keeps the user's settings. */
    fun ensureChannels() {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                GAME_START_CHANNEL,
                context.getString(R.string.notify_channel_start),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notify_channel_start_description)
            },
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(
                GOALS_CHANNEL,
                context.getString(R.string.notify_channel_goals),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notify_channel_goals_description)
            },
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(
                FINAL_CHANNEL,
                context.getString(R.string.notify_channel_final),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notify_channel_final_description)
            },
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(
                INTERMISSION_CHANNEL,
                context.getString(R.string.notify_channel_intermission),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notify_channel_intermission_description)
            },
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(
                GAME_REMINDER_CHANNEL,
                context.getString(R.string.notify_channel_reminder),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notify_channel_reminder_description)
            },
        )
    }

    /**
     * Whether [alert] could be posted now, by the same rules [post] applies.
     *
     * Per channel, because the channels are separate promises: a user who silenced goals has not silenced
     * starts, and a claim spent on the silenced one would mean unsilencing it later changes nothing. The answer
     * here and the answer in [post] are the same function, so they cannot drift.
     */
    override fun canPost(alert: Alert): Boolean {
        // A baseline is bookkeeping with no notification: it must never be held back, or the ledger would never
        // learn the score it needs before it can tell a goal from the first sighting.
        if (alert is Alert.Baseline) return true
        ensureChannels()
        return blockage(channelOf(alert)) == null
    }

    override fun post(
        alert: Alert,
        game: Game,
    ): NotificationOutcome {
        // A baseline is bookkeeping, and its answer is the same whatever the notification settings say.
        if (alert is Alert.Baseline) return NotificationOutcome.NothingToPost

        // Created here rather than trusted to a caller: on API 26+ a post to a channel that does not exist is
        // dropped by the platform, so a notifier that relied on an earlier call would quietly do nothing in any
        // process that posted first.
        ensureChannels()
        val channel = channelOf(alert)
        val blocked = blockage(channel)
        if (blocked != null) return NotificationOutcome.NotPosted(blocked)

        val id = idOf(alert)
        val away = game.away.key.abbrev
        val home = game.home.key.abbrev
        // Football says "score" where hockey says "goal", and its only named break is halftime rather than a period
        // intermission. The alert kinds are shared; only the words differ, and only for football.
        val football = game.id.league == League.NFL
        val notification =
            when (alert) {
                is Alert.GameStart -> {
                    base(id, channel, alert.gameId.value)
                        .setContentTitle(context.getString(R.string.notify_start_title, away, home))
                        .setContentText(context.getString(R.string.notify_start_text))
                        .build()
                }

                is Alert.Upcoming -> {
                    // The same words as a start, because it is the same game about to begin; the body states the
                    // start time the decider verified, in the notifier's own zone.
                    val startsAt =
                        java.time.Instant
                            .ofEpochSecond(alert.startsAt.epochSeconds, alert.startsAt.nanosecondsOfSecond.toLong())
                            .atZone(zone)
                            .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
                            // Newer locale data separates the time from AM/PM with a narrow no-break space. The
                            // message is one line of ordinary words, so the space is made ordinary too.
                            .replace('\u202F', ' ')
                            .replace('\u00A0', ' ')
                    base(id, channel, alert.gameId.value)
                        .setContentTitle(context.getString(R.string.notify_start_title, away, home))
                        .setContentText(context.getString(R.string.notify_upcoming_text, startsAt))
                        .build()
                }

                is Alert.Goal -> {
                    // A score the feed has not given is not zero: printing "0" would state a fact this app does
                    // not have, and the user would read it as the score.
                    val title =
                        when {
                            alert.awayScore == null || alert.homeScore == null -> {
                                context.getString(R.string.notify_goal_unscored_title, away, home)
                            }

                            // A box score pairs each team with its own score; hockey's line interleaves the scores.
                            football -> {
                                context.getString(R.string.notify_score_title, away, alert.awayScore, home, alert.homeScore)
                            }

                            else -> {
                                context.getString(R.string.notify_goal_title, away, alert.awayScore, alert.homeScore, home)
                            }
                        }
                    base(id, channel, alert.gameId.value)
                        .setContentTitle(title)
                        .setContentText(
                            when {
                                // Football's sentence is the feed's own: it says who scored and how. It is used as
                                // published, with no play-type prefix invented here.
                                football && alert.playText != null -> {
                                    context.getString(R.string.notify_score_play_text, alert.playText)
                                }

                                football -> {
                                    context.getString(R.string.notify_score_text)
                                }

                                else -> {
                                    context.getString(R.string.notify_goal_text)
                                }
                            },
                        ).build()
                }

                is Alert.Intermission -> {
                    // Football's break is halftime and nothing else: the feed names no quarter break, so an ordinal
                    // would promise a period-by-period alert the app does not send.
                    val title =
                        if (football) {
                            context.getString(
                                R.string.notify_halftime_title,
                                alert.awayAbbrev,
                                alert.awayScore,
                                alert.homeAbbrev,
                                alert.homeScore,
                            )
                        } else {
                            context.getString(
                                R.string.notify_intermission_title,
                                periodOrdinal(alert.period),
                                alert.awayAbbrev,
                                alert.awayScore,
                                alert.homeScore,
                                alert.homeAbbrev,
                            )
                        }
                    // Title only: the break and the score are the whole message, so a second line would
                    // only repeat it.
                    base(id, channel, alert.gameId.value)
                        .setContentTitle(title)
                        .build()
                }

                is Alert.Final -> {
                    val teams =
                        context.getString(
                            R.string.notify_final_teams,
                            displayName(game.away),
                            alert.awayScore,
                            displayName(game.home),
                            alert.homeScore,
                        )
                    // Only a kind the feed actually gave is worded: regulation and "not stated" are both a plain
                    // "Final", because inventing "/OT" or "/SO" would be a claim about how the game ended.
                    val title =
                        when (alert.finalKind) {
                            FinalKind.OT -> context.getString(R.string.notify_final_ot_title, teams)
                            FinalKind.SO -> context.getString(R.string.notify_final_so_title, teams)
                            FinalKind.REG, null -> context.getString(R.string.notify_final_title, teams)
                        }
                    base(id, channel, alert.gameId.value)
                        .setContentTitle(title)
                        .build()
                }

                // Unreachable - a baseline returned above - but the when has to name every alert to stay total.
                is Alert.Baseline -> {
                    error("a baseline is not news")
                }
            }

        // The decision above already read the permission, but it can be revoked before this call. Check once
        // more where the platform requires it, and treat a SecurityException from a revocation in the gap as
        // the same answer: nothing was posted, so nothing may be claimed.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return NotificationOutcome.NotPosted(NotificationOutcome.Reason.PermissionMissing)
        }
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            return NotificationOutcome.NotPosted(NotificationOutcome.Reason.PermissionMissing)
        }
        return NotificationOutcome.Posted(id)
    }

    /**
     * The id shown for a game and kind; also the request code of its tap target.
     *
     * A reminder shares the start's id, so the start for one game replaces the reminder instead of stacking a
     * second line about the same game. Every existing kind keeps the number it always had: changing one would
     * renumber the notifications users already have in the shade.
     */
    fun idOf(alert: Alert): Int {
        val kind =
            when (alert) {
                is Alert.GameStart, is Alert.Upcoming -> START_KIND

                is Alert.Goal -> GOAL_KIND

                is Alert.Intermission -> INTERMISSION_KIND

                is Alert.Final -> FINAL_KIND

                // Never posted, so the id is only asked for by the exhaustive when; it shares the goal's, as it always did.
                is Alert.Baseline -> GOAL_KIND
            }
        val base = alert.gameId.value.hashCode() * KINDS + kind
        // Football can score twice between polls, and each play's sentence is its own news. Hockey keeps one line per
        // game that reads as the current score; a football score line is a fact about a play, so each total gets its
        // own notification rather than replacing the one before it. Everything else stays keyed as it always was.
        val id =
            if (alert is Alert.Goal && alert.gameId.league == League.NFL) {
                base * 31 + alert.goalCount
            } else {
                base
            }
        // Positive because a PendingIntent request code must be; a collision only merges two games' updates.
        return id and Int.MAX_VALUE
    }

    private fun base(
        id: Int,
        channel: String,
        gameId: String,
    ): NotificationCompat.Builder =
        NotificationCompat
            .Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_roux)
            .setContentIntent(tapTarget(id, gameId))
            .setAutoCancel(true)

    private fun tapTarget(
        id: Int,
        gameId: String,
    ): PendingIntent {
        val intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_GAME_ID, gameId)
                // Reuse the task that is already open rather than stacking a second copy of the app.
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Every alert type is named, with no fallback, so a new type is a compile error here rather than a notification
     * quietly routed to the wrong channel.
     */
    private fun channelOf(alert: Alert): String =
        when (alert) {
            is Alert.GameStart -> GAME_START_CHANNEL
            is Alert.Upcoming -> GAME_REMINDER_CHANNEL
            is Alert.Goal -> GOALS_CHANNEL
            is Alert.Intermission -> INTERMISSION_CHANNEL
            is Alert.Final -> FINAL_CHANNEL
            is Alert.Baseline -> error("a baseline is not news and has no channel")
        }

    /** The club's short name where the feed gave one, then its full name, then its abbreviation. */
    private fun displayName(team: TeamRef): String =
        team.shortName?.takeIf { it.isNotBlank() } ?: team.name?.takeIf { it.isNotBlank() } ?: team.key.abbrev

    /**
     * Why nothing can be posted, or null when it can.
     *
     * The channel is checked as well as the app, because the two are separate answers: a user who silences
     * goals but not starts has said something specific, and reporting that goal as posted would be reporting a
     * notification the platform dropped.
     */
    private fun blockage(channel: String): NotificationOutcome.Reason? =
        when {
            !hasPermission() -> NotificationOutcome.Reason.PermissionMissing
            !NotificationManagerCompat.from(context).areNotificationsEnabled() -> NotificationOutcome.Reason.NotificationsOff
            channelBlocked(channel) -> NotificationOutcome.Reason.NotificationsOff
            else -> null
        }

    private fun channelBlocked(channel: String): Boolean =
        notificationManager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE

    private fun hasPermission(): Boolean = hasNotificationPermission(context)

    companion object {
        const val GAME_START_CHANNEL = "game_start"
        const val GAME_REMINDER_CHANNEL = "game_reminders"
        const val GOALS_CHANNEL = "goals"
        const val INTERMISSION_CHANNEL = "intermissions"
        const val FINAL_CHANNEL = "final_scores"
        const val EXTRA_GAME_ID = "net.montycasa.roux.extra.GAME_ID"

        private const val START_KIND = 0
        private const val GOAL_KIND = 1
        private const val INTERMISSION_KIND = 2
        private const val FINAL_KIND = 3
        private const val KINDS = 4
    }
}
