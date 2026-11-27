package net.montycasa.roux.ui.common

import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The scoreboard names a club in full before any endpoint answers, so the table is the only source for the city.
 * These pin that it covers the league, and that a club it has never heard of still renders.
 */
class TeamNamesTest {
    private val leagueAbbrevs =
        listOf(
            "ANA",
            "BOS",
            "BUF",
            "CGY",
            "CAR",
            "CHI",
            "COL",
            "CBJ",
            "DAL",
            "DET",
            "EDM",
            "FLA",
            "LAK",
            "MIN",
            "MTL",
            "NSH",
            "NJD",
            "NYI",
            "NYR",
            "OTT",
            "PHI",
            "PIT",
            "SJS",
            "SEA",
            "STL",
            "TBL",
            "TOR",
            "UTA",
            "VAN",
            "VGK",
            "WSH",
            "WPG",
        )

    @Test
    fun everyClubInTheLeagueHasACityAndAName() {
        assertEquals(32, leagueAbbrevs.size)
        leagueAbbrevs.forEach { abbrev ->
            assertTrue("no city for $abbrev", TeamNames.city(abbrev) != null)
            assertTrue("no name for $abbrev", TeamNames.nickname(abbrev) != null)
        }
    }

    @Test
    fun aClubInTheTableIsWrittenCityThenName() {
        val (city, name) = TeamNames.cityAndName(TeamRef(TeamKey(League.NHL, "PHI"), name = "Flyers"))

        assertEquals("Philadelphia", city)
        assertEquals("Flyers", name)
    }

    @Test
    fun aClubOutsideTheTableFallsBackToWhatTheFeedSaid() {
        val (city, name) = TeamNames.cityAndName(TeamRef(TeamKey(League.NHL, "XYZ"), name = "Metropolitans"))

        assertNull(city)
        assertEquals("Metropolitans", name)
    }

    @Test
    fun aClubWithNothingButAnAbbreviationStillRenders() {
        val (city, name) = TeamNames.cityAndName(TeamRef(TeamKey(League.NHL, "XYZ")))

        assertNull(city)
        assertEquals("XYZ", name)
    }

    /**
     * Ten football abbreviations also name a hockey club, and the hockey table must not answer for football.
     *
     * "BUF" is Buffalo in both leagues and "DET" is Detroit in both, but the clubs are the Bills and the Lions, not
     * the Sabres and the Red Wings. A football page printing a hockey club is the worst kind of wrong name: plausible.
     */
    @Test
    fun aFootballClubIsNeverGivenAHockeyName() {
        val (_, buffalo) = TeamNames.cityAndName(TeamRef(TeamKey(League.NFL, "BUF"), name = "Buffalo Bills", shortName = "Bills"))
        val (_, detroit) = TeamNames.cityAndName(TeamRef(TeamKey(League.NFL, "DET"), name = "Detroit Lions", shortName = "Lions"))

        assertEquals("Bills", buffalo)
        assertEquals("Lions", detroit)
    }

    @Test
    fun aFootballClubWithNoNameAtAllFallsBackToItsAbbreviation() {
        val (city, name) = TeamNames.cityAndName(TeamRef(TeamKey(League.NFL, "DET")))

        assertNull(city)
        assertEquals("DET", name)
    }

    @Test
    fun aFootballClubKnownOnlyByItsFullNameIsPrintedWhole() {
        // With no club word of its own the page prints the full name it was given rather than guessing where the place
        // ends - "Houston Texans" is right, and a guessed split is only right until the first two-word club.
        val (city, name) = TeamNames.cityAndName(TeamRef(TeamKey(League.NFL, "HOU"), name = "Houston Texans"))

        assertNull(city)
        assertEquals("Houston Texans", name)
    }
}
