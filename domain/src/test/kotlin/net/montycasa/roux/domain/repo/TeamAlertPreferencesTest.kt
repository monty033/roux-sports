package net.montycasa.roux.domain.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A team nobody has configured must not alert. Both controls are opt-in, so a fresh value starting on would send a
 * notification the user never asked for simply because they had not visited the sheet yet.
 */
class TeamAlertPreferencesTest {
    @Test
    fun aFreshTeamHasBothAlertsOff() {
        val preferences = TeamAlertPreferences()

        assertFalse("game-start alerts must start off", preferences.start)
        assertFalse("goal alerts must start off", preferences.goals)
    }

    @Test
    fun aTeamsSwitchesAreOnForTheGameWhenEitherTeamAskedForThem() {
        val home = TeamAlertPreferences(start = true, final = true)
        val away = TeamAlertPreferences(goals = true, intermission = true, upcoming = true)

        val merged = TeamAlertPreferences.forGame(home, away)

        assertTrue("the start was asked for by one team", merged.start)
        assertTrue("the goals were asked for by the other", merged.goals)
        assertTrue(merged.intermission)
        assertTrue(merged.final)
        assertTrue(merged.upcoming)
    }

    @Test
    fun theEarliestReminderLeadOfTheTeamsThatAskedWins() {
        val sixty = TeamAlertPreferences(upcoming = true, upcomingLeadMinutes = 60)
        val fifteen = TeamAlertPreferences(upcoming = true, upcomingLeadMinutes = 15)

        assertEquals("the larger lead is the earlier moment", 60, TeamAlertPreferences.forGame(sixty, fifteen).upcomingLeadMinutes)
        assertEquals(
            "and the order the teams are listed in does not change it",
            60,
            TeamAlertPreferences.forGame(fifteen, sixty).upcomingLeadMinutes,
        )
    }

    @Test
    fun aTeamWithTheReminderOffHasNoLeadToHonour() {
        val noReminder = TeamAlertPreferences(upcoming = false, upcomingLeadMinutes = 60)
        val fifteen = TeamAlertPreferences(upcoming = true, upcomingLeadMinutes = 15)

        assertEquals(15, TeamAlertPreferences.forGame(noReminder, fifteen).upcomingLeadMinutes)
        assertEquals(
            "neither asked, so the default is all there is",
            30,
            TeamAlertPreferences.forGame(noReminder, noReminder).upcomingLeadMinutes,
        )
    }

    @Test
    fun onlyThePreGameReminderIsNotAnInGameAlert() {
        assertFalse("the reminder is about a game that has not begun", TeamAlertPreferences(upcoming = true).hasInGameAlert)
        assertTrue(TeamAlertPreferences(start = true).hasInGameAlert)
        assertTrue(TeamAlertPreferences(goals = true).hasInGameAlert)
        assertTrue(TeamAlertPreferences(intermission = true).hasInGameAlert)
        assertTrue(TeamAlertPreferences(final = true).hasInGameAlert)
    }
}
