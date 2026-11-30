package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Football's ranks are computed from the 32-club standings the app already has.
 *
 * The rows below are the measured values of the two 24 November division captures
 * (`nfl-standings-divisions-afc.json` and `…-nfc.json`): sixteen clubs in each, points for, points against,
 * differential and the feed's own win-percentage display. The ranks the tests name are read off those figures,
 * not off the enum's direction, so a flipped direction or a lost `+ 1` cannot hide behind the fixture.
 */
class NflLeagueRankingTest {
    private val bills = TeamKey(League.NFL, "BUF")

    @Test
    fun theTwoConferenceTablesRankAllThirtyTwoClubs() {
        assertEquals(32, ranking().clubCount)
    }

    /**
     * Points for is higher-is-better. Dallas leads on 337, San Francisco is second on 316, and Buffalo's 313 is
     * third in the captured 24 November table.
     */
    @Test
    fun pointsForRanksTheHighestFirst() {
        val ranking = ranking()

        assertEquals(1, rankFor("DAL", NflRankMetric.PointsFor))
        assertEquals(2, rankFor("SF", NflRankMetric.PointsFor))
        assertEquals(3, ranking.rankOf(NflRankMetric.PointsFor))
    }

    /** Win percentage is the metric Buffalo does lead: .900, tied with San Francisco, so both are first. */
    @Test
    fun aTiedBestWinPercentageSharesTheFirstRank() {
        val ranking = ranking()

        assertEquals(1, ranking.rankOf(NflRankMetric.WinPercent))
        assertEquals(1, rankFor("SF", NflRankMetric.WinPercent))
        // Four clubs sit on .800; the two .900 clubs fill first and second place, so .800 starts at third.
        assertEquals(3, rankFor("DET", NflRankMetric.WinPercent))
    }

    @Test
    fun theTwoClubsTiedOn221PointsForShareARankAndTheNextRankIsSkipped() {
        // New England and the Jets are both on 221: eighteen clubs are strictly above them, so both rank 19th and
        // Washington, the next club down on 218, is 21st rather than 20th.
        assertEquals(19, rankFor("NE", NflRankMetric.PointsFor))
        assertEquals(19, rankFor("NYJ", NflRankMetric.PointsFor))
        assertEquals(21, rankFor("WSH", NflRankMetric.PointsFor))
    }

    @Test
    fun pointsAgainstRanksTheFewestFirst() {
        // Minnesota concedes the fewest (161) and Buffalo's 208 is ninth.
        assertEquals(1, rankFor("MIN", NflRankMetric.PointsAgainst))
        assertEquals(9, rankFor("BUF", NflRankMetric.PointsAgainst))
    }

    @Test
    fun aRowWithNoPointsForGetsNoRankAndDoesNotCountAgainstTheOthers() {
        val withoutBuffaloPoints =
            tables(afc = afcRows.map { if (it.team.key == bills) it.copy(pointsFor = null) else it })

        assertNull(ranking(withoutBuffaloPoints).rankOf(NflRankMetric.PointsFor))
        // Buffalo's missing 313 stops counting against Cincinnati: the three clubs above 298 are now two.
        assertEquals(1, rankFor("DAL", NflRankMetric.PointsFor, withoutBuffaloPoints))
        assertEquals(2, rankFor("SF", NflRankMetric.PointsFor, withoutBuffaloPoints))
        assertEquals(3, rankFor("CIN", NflRankMetric.PointsFor, withoutBuffaloPoints))
    }

    @Test
    fun aClubAbsentFromTheTablesHasNoRanking() {
        assertNull(NflLeagueRanking.of(tables(), TeamKey(League.NFL, "ZZZ")))
    }

    @Test
    fun theBarIsFullForFirstPlaceAndOneClubsShareForLast() {
        val ranking = ranking()

        assertEquals(1f, ranking.barFractionOf(NflRankMetric.WinPercent)!!, 0f)
        // Miami's 157 points for is the lowest of the 32 rows, so it is 32nd and fills 1 / 32 of the track.
        assertEquals(32, rankFor("MIA", NflRankMetric.PointsFor))
        assertEquals(1f / 32f, barFor("MIA", NflRankMetric.PointsFor)!!, 0.000_001f)
    }

    @Test
    fun theFeedsLeadingDotPercentageParsesAndAnUnparseableOneIsAbsent() {
        assertEquals(0.9, NflRankMetric.WinPercent.valueFor(row("BUF", winPercent = ".900"))!!, 0.000_001)
        assertNull(NflRankMetric.WinPercent.valueFor(row("BUF", winPercent = "not a number")))

        val unparseableTables =
            tables(afc = afcRows.map { if (it.team.key == bills) it.copy(winPercent = "not a number") else it })
        assertNull(ranking(unparseableTables).rankOf(NflRankMetric.WinPercent))
        // The unparseable club is absent from that metric, so it does not count against the club below it.
        assertEquals(1, rankFor("SF", NflRankMetric.WinPercent, unparseableTables))
    }

    private fun ranking(tables: List<NflStandingTable> = tables()): NflLeagueRanking = checkNotNull(NflLeagueRanking.of(tables, bills))

    private fun rankFor(
        abbrev: String,
        metric: NflRankMetric,
        tables: List<NflStandingTable> = tables(),
    ): Int? = NflLeagueRanking.of(tables, TeamKey(League.NFL, abbrev))?.rankOf(metric)

    private fun barFor(
        abbrev: String,
        metric: NflRankMetric,
    ): Float? = NflLeagueRanking.of(tables(), TeamKey(League.NFL, abbrev))?.barFractionOf(metric)

    private fun tables(
        afc: List<NflStandingRow> = afcRows,
        nfc: List<NflStandingRow> = nfcRows,
    ): List<NflStandingTable> =
        listOf(
            NflStandingTable(name = "AFC", rows = afc),
            NflStandingTable(name = "NFC", rows = nfc),
        )

    private fun row(
        abbrev: String,
        pointsFor: Int? = null,
        pointsAgainst: Int? = null,
        differential: Int? = null,
        winPercent: String? = null,
    ) = NflStandingRow(
        team = TeamRef(TeamKey(League.NFL, abbrev), name = abbrev),
        pointsFor = pointsFor,
        pointsAgainst = pointsAgainst,
        differential = differential,
        winPercent = winPercent,
    )

    /** The AFC table of the 24 November capture, in the feed's order. */
    private val afcRows =
        listOf(
            row("BUF", 313, 208, 105, ".900"),
            row("NE", 221, 242, -21, ".500"),
            row("NYJ", 221, 278, -57, ".273"),
            row("MIA", 157, 250, -93, ".100"),
            row("CIN", 298, 215, 83, ".700"),
            row("CLE", 188, 220, -32, ".600"),
            row("PIT", 214, 201, 13, ".600"),
            row("BAL", 242, 294, -52, ".364"),
            row("JAX", 287, 167, 120, ".700"),
            row("HOU", 259, 222, 37, ".400"),
            row("IND", 211, 297, -86, ".273"),
            row("TEN", 197, 290, -93, ".100"),
            row("DEN", 236, 210, 26, ".800"),
            row("KC", 271, 163, 108, ".800"),
            row("LV", 275, 327, -52, ".364"),
            row("LAC", 168, 266, -98, ".100"),
        )

    /** The NFC table of the 24 November capture, in the feed's order. */
    private val nfcRows =
        listOf(
            row("NYG", 226, 214, 12, ".650"),
            row("DAL", 337, 312, 25, ".455"),
            row("WSH", 218, 243, -25, ".450"),
            row("PHI", 167, 237, -70, ".300"),
            row("DET", 288, 220, 68, ".800"),
            row("CHI", 262, 197, 65, ".800"),
            row("MIN", 186, 161, 25, ".700"),
            row("GB", 226, 221, 5, ".600"),
            row("CAR", 254, 269, -15, ".500"),
            row("TB", 223, 209, 14, ".300"),
            row("ATL", 201, 258, -57, ".300"),
            row("NO", 215, 257, -42, ".300"),
            row("SF", 316, 206, 110, ".900"),
            row("SEA", 223, 175, 48, ".600"),
            row("LAR", 248, 187, 61, ".600"),
            row("ARI", 191, 323, -132, ".273"),
        )
}
