package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflBracketMatchup
import net.montycasa.roux.domain.model.NflBracketRound
import net.montycasa.roux.domain.model.NflBracketSlot
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflPostseasonWeek
import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.NflWeekId
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

/**
 * The bracket is a join, and these invented slates pin every seam of it: seeds and conferences come from
 * standings by abbreviation, rounds from calendar labels, winners from final scores, and TBD sides stay
 * placeholders with no kickoff worth printing. No feed body is needed - the games are built as the adapter
 * builds them, `TBD` sides and all - so each mixed state (projected, partially decided, a week missing, a
 * club standings never named) is stated exactly.
 */
class NflBracketAssemblyTest {
    private fun team(abbrev: String): TeamRef = TeamRef(TeamKey(League.NFL, abbrev), name = abbrev)

    private fun game(
        id: String,
        home: String,
        away: String,
        state: GameState = GameState.Scheduled,
        homeScore: Int? = 0,
        awayScore: Int? = 0,
        kickoff: String = "2027-01-17T18:00Z",
    ): Game =
        Game(
            id = GameId(League.NFL, id),
            date = kickoff.take(10),
            state = state,
            home = team(home),
            away = team(away),
            homeScore = homeScore,
            awayScore = awayScore,
            startTimeUtc = instant(kickoff),
        )

    /** Kickoffs as the feed writes them, to the minute; the seconds are added back, as the adapter does. */
    private fun instant(text: String): Instant =
        Instant.parse(if (Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}Z""").matches(text)) "${text.dropLast(1)}:00Z" else text)

    private fun tbdGame(
        id: String,
        kickoff: String = "2027-01-16T05:00Z",
    ): Game = game(id, "TBD", "TBD", kickoff = kickoff)

    private fun week(
        label: String,
        number: Int,
        games: List<Game>?,
    ): NflPostseasonWeek = NflPostseasonWeek(NflWeekId(3, number), label, games = games)

    /** The 2026 calendar shape: Wild Card 1, Divisional 2, Conference Championships 3, Super Bowl 4. */
    private fun weeks2026(
        wildCard: List<Game>? = listOf(tbdGame("wc1"), tbdGame("wc2")),
        divisional: List<Game>? = listOf(tbdGame("dv1", "2027-01-23T05:00Z")),
        conference: List<Game>? = listOf(tbdGame("cc1", "2027-01-31T05:00Z")),
        superBowl: List<Game>? = listOf(tbdGame("sb1", "2027-02-14T23:30Z")),
    ): List<NflPostseasonWeek> =
        listOf(
            week("Wild Card", 1, wildCard),
            week("Divisional Round", 2, divisional),
            week("Conference Championships", 3, conference),
            week("Super Bowl", 4, superBowl),
        )

    private fun table(
        name: String,
        vararg seeded: Pair<String, Int>,
    ): NflStandingTable =
        NflStandingTable(
            name,
            seeded.map { (abbrev, seed) -> NflStandingRow(team(abbrev), playoffSeed = seed) },
        )

    /** Invented December seeds: every conference's 1-7, in table order that is not seed order. */
    private val standings =
        listOf(
            table(
                "American Football Conference",
                "PIT" to 7,
                "BUF" to 1,
                "DEN" to 6,
                "KC" to 2,
                "HOU" to 5,
                "CIN" to 3,
                "JAX" to 4,
                "NYJ" to 8,
            ),
            table(
                "National Football Conference",
                "ATL" to 7,
                "SF" to 1,
                "GB" to 6,
                "DET" to 2,
                "SEA" to 5,
                "PHI" to 3,
                "DAL" to 4,
            ),
        )

    private fun NflBracketMatchup.homeAbbrev(): String? = (home as? NflBracketSlot.Known)?.team?.abbrev

    private fun NflBracketMatchup.awayAbbrev(): String? = (away as? NflBracketSlot.Known)?.team?.abbrev

    @Test
    fun projectedDecemberPairsTheSeedsAndByesTheOneSeed() {
        val bracket = NflBracketAssembly.assemble(weeks2026(), standings)

        assertTrue("no club named anywhere is the projection", bracket.projected)
        val afc = bracket.conferences.single { it.conference == NflConference.AFC }
        assertEquals(
            listOf(1 to "BUF", 2 to "KC", 3 to "CIN", 4 to "JAX", 5 to "HOU", 6 to "DEN", 7 to "PIT"),
            afc.seeds.map { it.seed to it.team.abbrev },
        )

        val wildCard = afc.rounds.first().games
        assertEquals(
            listOf("KC" to "PIT", "CIN" to "DEN", "JAX" to "HOU"),
            wildCard.map { it.homeAbbrev() to it.awayAbbrev() },
        )
        assertEquals(listOf(2, 3, 4), wildCard.map { it.home.seed })
        assertEquals(listOf(7, 6, 5), wildCard.map { it.away.seed })
        assertTrue("the 1 seed is on the bye, in no projected game", wildCard.none { "BUF" in listOf(it.homeAbbrev(), it.awayAbbrev()) })
        assertTrue("a projected pairing has no feed game behind it", wildCard.all { it.gameId == null && it.state == null })
        assertTrue(wildCard.all { it.kickoffIsPlaceholder })

        // Later rounds and the Super Bowl are placeholders awaiting winners, not pairings nobody can make yet.
        val divisional = afc.rounds[1]
        assertTrue(divisional.isAvailable)
        assertEquals(2, divisional.games.size)
        assertTrue(divisional.games.all { it.home is NflBracketSlot.Tbd && it.away is NflBracketSlot.Tbd && it.gameId == null })
        assertEquals(1, afc.rounds[2].games.size)

        val superBowl = bracket.superBowl.games.single()
        assertEquals(GameId(League.NFL, "sb1"), superBowl.gameId)
        assertTrue(superBowl.home is NflBracketSlot.Tbd && superBowl.away is NflBracketSlot.Tbd)
        assertNull(superBowl.conference)
    }

    @Test
    fun wildCardSetLeavesDivisionalAsTbdPlaceholders() {
        val wildCard =
            listOf(
                game("wc-afc2", "KC", "PIT", GameState.Final, homeScore = 27, awayScore = 17),
                game("wc-afc3", "CIN", "DEN"),
                game("wc-afc4", "JAX", "HOU"),
                game("wc-nfc2", "DET", "ATL", GameState.Final, homeScore = 31, awayScore = 28),
            )
        val bracket =
            NflBracketAssembly.assemble(
                weeks2026(wildCard = wildCard, divisional = listOf(tbdGame("dv1"), tbdGame("dv2"), tbdGame("dv3"), tbdGame("dv4"))),
                standings,
            )

        assertFalse(bracket.projected)
        val afc = bracket.conferences.single { it.conference == NflConference.AFC }
        val afcWildCard = afc.rounds.first().games
        // DEN is the away side of CIN's game; KC's final is filed with its seed and its winner.
        assertEquals(
            listOf("KC" to "PIT", "CIN" to "DEN", "JAX" to "HOU"),
            afcWildCard.map { it.homeAbbrev() to it.awayAbbrev() },
        )
        assertEquals(2, afcWildCard[0].home.seed)
        assertEquals("KC", afcWildCard[0].winnerTeam?.abbrev)
        assertEquals(GameId(League.NFL, "wc-afc2"), afcWildCard[0].gameId)
        assertNull(afcWildCard[1].winnerTeam)

        val divisional = afc.rounds[1]
        assertTrue(divisional.isAvailable)
        assertEquals(2, divisional.games.size)
        assertTrue(
            "divisional placeholders claim no feed game and no kickoff",
            divisional.games.all { it.gameId == null && it.kickoffIsPlaceholder && it.home is NflBracketSlot.Tbd },
        )
    }

    @Test
    fun midDivisionalKeepsFinalsAndWinners() {
        val wildCard =
            listOf(
                game("wc1", "KC", "PIT", GameState.Final, homeScore = 27, awayScore = 17),
                game("wc2", "DET", "ATL", GameState.Final, homeScore = 20, awayScore = 24),
            )
        val divisional =
            listOf(
                game("dv1", "BUF", "PIT", GameState.Final, homeScore = 24, awayScore = 10, kickoff = "2027-01-24T01:30Z"),
                game("dv2", "SF", "ATL", kickoff = "2027-01-24T21:30Z"),
                game("dv3", "KC", "DET", kickoff = "2027-01-25T01:15Z"),
            )
        val bracket = NflBracketAssembly.assemble(weeks2026(wildCard = wildCard, divisional = divisional), standings)

        assertFalse(bracket.projected)
        val afcDivisional =
            bracket.conferences
                .single { it.conference == NflConference.AFC }
                .rounds[1]
                .games
        val decided = afcDivisional.single { it.gameId?.value == "dv1" }
        assertEquals("BUF", decided.winnerTeam?.abbrev)
        assertEquals(1, decided.home.seed)
        assertEquals(7, decided.away.seed)

        val nfcDivisional =
            bracket.conferences
                .single { it.conference == NflConference.NFC }
                .rounds[1]
                .games
        // SF-ATL is a real scheduled game; KC-DET was filed by its home club's conference.
        val scheduled = nfcDivisional.single { it.gameId?.value == "dv2" }
        assertNull(scheduled.winnerTeam)
        assertFalse(scheduled.kickoffIsPlaceholder)
    }

    @Test
    fun aConferenceCanBeDecidedWhileTheOtherIsStillPlaying() {
        val conference =
            listOf(
                game("cc-afc", "BUF", "KC", GameState.Final, homeScore = 30, awayScore = 27, kickoff = "2027-01-31T23:30Z"),
                game("cc-nfc", "SF", "DET", kickoff = "2027-02-01T01:30Z"),
            )
        val bracket = NflBracketAssembly.assemble(weeks2026(conference = conference), standings)

        val afcFinal =
            bracket.conferences
                .single { it.conference == NflConference.AFC }
                .rounds[2]
                .games
                .single()
        assertEquals("cc-afc", afcFinal.gameId?.value)
        assertEquals("BUF", afcFinal.winnerTeam?.abbrev)

        val nfcFinal =
            bracket.conferences
                .single { it.conference == NflConference.NFC }
                .rounds[2]
                .games
                .single()
        assertEquals("cc-nfc", nfcFinal.gameId?.value)
        assertNull(nfcFinal.winnerTeam)
        assertFalse(nfcFinal.kickoffIsPlaceholder)
    }

    @Test
    fun allFinalThroughTheSuperBowl() {
        val weeks =
            listOf(
                week(
                    "Wild Card",
                    1,
                    listOf(game("wc1", "KC", "PIT", GameState.Final, homeScore = 27, awayScore = 17)),
                ),
                week(
                    "Divisional Round",
                    2,
                    listOf(game("dv1", "BUF", "KC", GameState.Final, homeScore = 24, awayScore = 31, kickoff = "2027-01-24T01:30Z")),
                ),
                week(
                    "Conference Championship",
                    3,
                    listOf(game("cc1", "KC", "CIN", GameState.Final, homeScore = 23, awayScore = 20, kickoff = "2027-01-31T23:30Z")),
                ),
                week(
                    "Super Bowl",
                    4,
                    listOf(game("sb1", "KC", "SF", GameState.Final, homeScore = 27, awayScore = 24, kickoff = "2027-02-14T23:30Z")),
                ),
            )

        val bracket = NflBracketAssembly.assemble(weeks, standings)

        assertFalse(bracket.projected)
        val superBowl = bracket.superBowl.games.single()
        assertEquals(NflBracketRound.SUPER_BOWL, superBowl.round)
        assertNull(superBowl.conference)
        assertEquals("KC", superBowl.winnerTeam?.abbrev)
        assertEquals(27, superBowl.homeScore)
        assertEquals(24, superBowl.awayScore)
        assertEquals(2, superBowl.home.seed)
        assertEquals(1, superBowl.away.seed)
        assertFalse(superBowl.kickoffIsPlaceholder)
    }

    @Test
    fun the2025CalendarShapePutsTheSuperBowlAtWeekFiveBehindAProBowl() {
        val weeks =
            listOf(
                week("Wild Card", 1, listOf(game("wc1", "KC", "PIT", GameState.Final, homeScore = 27, awayScore = 17))),
                week("Divisional Round", 2, listOf(game("dv1", "BUF", "KC", GameState.Final, homeScore = 31, awayScore = 24))),
                week("Conference Championships", 3, listOf(game("cc1", "BUF", "CIN", GameState.Final, homeScore = 27, awayScore = 20))),
                week("Pro Bowl", 4, listOf(game("pb1", "BUF", "SF", GameState.Final, homeScore = 7, awayScore = 3))),
                week(
                    "Super Bowl",
                    5,
                    listOf(game("sb5", "BUF", "SF", GameState.Final, homeScore = 30, awayScore = 24, kickoff = "2026-02-08T23:30Z")),
                ),
            )

        val bracket = NflBracketAssembly.assemble(weeks, standings)

        val everyGameId =
            bracket.conferences.flatMap { conference -> conference.rounds.flatMap { it.games } }.map { it.gameId?.value } +
                bracket.superBowl.games.map { it.gameId?.value }
        assertFalse("the Pro Bowl exhibition is no bracket round", "pb1" in everyGameId)
        val superBowl = bracket.superBowl.games.single()
        assertEquals(GameId(League.NFL, "sb5"), superBowl.gameId)
        assertEquals("BUF", superBowl.winnerTeam?.abbrev)
    }

    @Test
    fun aMissingWeekMakesOnlyItsRoundUnavailable() {
        val weeks =
            weeks2026(
                wildCard = listOf(game("wc1", "KC", "PIT", GameState.Final, homeScore = 27, awayScore = 17)),
                divisional = null,
            )

        val bracket = NflBracketAssembly.assemble(weeks, standings)

        bracket.conferences.forEach { conference ->
            val divisional = conference.rounds.single { it.round == NflBracketRound.DIVISIONAL }
            assertFalse(divisional.isAvailable)
            assertTrue(divisional.games.isEmpty())
        }
        // The rest of the bracket still renders around the hole.
        assertFalse(bracket.projected)
        assertEquals(14, bracket.conferences.sumOf { it.seeds.size })
        assertTrue(
            bracket.conferences
                .first()
                .rounds
                .first()
                .isAvailable,
        )
        assertTrue(bracket.superBowl.isAvailable)
        assertEquals(1, bracket.superBowl.games.size)
    }

    @Test
    fun aClubMissingFromStandingsShowsWithoutASeed() {
        val weeks =
            weeks2026(
                wildCard = listOf(game("wc1", "XXX", "PIT", GameState.Final, homeScore = 21, awayScore = 24)),
            )

        val bracket = NflBracketAssembly.assemble(weeks, standings)

        val matchup =
            bracket.conferences
                .single { it.conference == NflConference.AFC }
                .rounds
                .first()
                .games
                .single { it.gameId?.value == "wc1" }
        val homeSlot = matchup.home as NflBracketSlot.Known
        assertEquals("XXX", homeSlot.team.abbrev)
        assertNull(homeSlot.seed)
        assertEquals(7, matchup.away.seed)
        assertEquals("PIT", matchup.winnerTeam?.abbrev)
    }

    @Test
    fun placeholderKickoffsAreMarkedAndRealOnesAreNot() {
        val weeks =
            weeks2026(
                wildCard =
                    listOf(
                        tbdGame("wc-tbd", "2027-01-16T05:00Z"),
                        game("wc-real", "KC", "PIT", kickoff = "2027-01-17T18:00Z"),
                        game("wc-midnight", "CIN", "DEN", kickoff = "2027-01-18T05:00Z"),
                    ),
                superBowl = listOf(tbdGame("sb-tbd", "2027-02-14T23:30Z")),
            )

        val bracket = NflBracketAssembly.assemble(weeks, standings)
        val afcWildCard =
            bracket.conferences
                .single { it.conference == NflConference.AFC }
                .rounds
                .first()
                .games

        val real = afcWildCard.single { it.gameId?.value == "wc-real" }
        assertFalse(real.kickoffIsPlaceholder)
        val midnightStamped = afcWildCard.single { it.gameId?.value == "wc-midnight" }
        assertTrue("a midnight-Eastern stamp is the placeholder, named clubs or not", midnightStamped.kickoffIsPlaceholder)
        // The TBD games are both-sides placeholders in this slate, so no AFC matchup carries their kickoff;
        // the Super Bowl's is marked because its clubs are still TBD, however plausible its slot reads.
        assertTrue(
            bracket.superBowl.games
                .single()
                .kickoffIsPlaceholder,
        )
    }

    @Test
    fun superBowlHomeAwayIsADesignationNotAConference() {
        val weeks =
            weeks2026(
                superBowl =
                    listOf(
                        game("sb1", "BUF", "SF", GameState.Final, homeScore = 30, awayScore = 24, kickoff = "2027-02-14T23:30Z"),
                    ),
            )

        val bracket = NflBracketAssembly.assemble(weeks, standings)

        val superBowl = bracket.superBowl.games.single()
        assertEquals("BUF", superBowl.homeAbbrev())
        assertEquals("SF", superBowl.awayAbbrev())
        assertNull("the designated home club's conference must not claim the game", superBowl.conference)
        val inConferenceRounds =
            bracket.conferences.flatMap { conference -> conference.rounds.flatMap { it.games } }
        assertTrue("sb1" !in inConferenceRounds.map { it.gameId?.value })
    }
}
