package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.repo.UpcomingLead
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * When a team's pre-game reminder is due.
 *
 * Shared by the scheduler and the decider so that the moment the device is woken and the moment the alert is
 * allowed to be posted cannot drift apart. The lead is measured from the game's listed start, because that is the
 * moment the app itself states as the puck drop or kickoff.
 */
object UpcomingAlert {
    /** When the reminder is due: the lead the user chose before the listed start, which is what the app shows as the puck drop. */
    fun dueAt(
        start: Instant,
        leadMinutes: Int,
    ): Instant = start - UpcomingLead.coerce(leadMinutes).minutes
}
