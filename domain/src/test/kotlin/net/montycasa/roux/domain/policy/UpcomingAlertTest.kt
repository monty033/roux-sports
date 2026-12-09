package net.montycasa.roux.domain.policy

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The one formula both the scheduler and the decider use. If this drifts, the device is woken at one moment and the
 * alert is allowed at another, or not at all.
 */
class UpcomingAlertTest {
    private val start = Instant.parse("2025-01-01T19:00:00Z")

    @Test
    fun theReminderIsTheChosenLeadBeforeTheListedStart() {
        assertEquals(start - 15.minutes, UpcomingAlert.dueAt(start, 15))
        assertEquals(start - 30.minutes, UpcomingAlert.dueAt(start, 30))
        assertEquals(start - 60.minutes, UpcomingAlert.dueAt(start, 60))
    }

    @Test
    fun aLeadTheAppDoesNotOfferIsReadAsThirtyMinutes() {
        assertEquals(start - 30.minutes, UpcomingAlert.dueAt(start, 45))
        assertEquals(start - 30.minutes, UpcomingAlert.dueAt(start, 0))
        assertEquals(start - 30.minutes, UpcomingAlert.dueAt(start, -15))
    }
}
