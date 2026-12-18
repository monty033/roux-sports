@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.standings

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflBracket
import net.montycasa.roux.domain.model.NflBracketSeed
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflPostseasonWeek
import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.NflWeekId
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.policy.NflBracketAssembly
import kotlin.time.Instant

/**
 * Invented brackets built the way the app builds them: weeks of invented games and standings tables go
 * through [NflBracketAssembly.assemble], so a frame shows what assembly really produces and a fixture
 * cannot drift from it. Clubs are named as the feeds name them - a full name and a short one - and no
 * figure is captured from a real payload.
 */
internal object NflBracketFixtures {
    /** A fixed instant for renders and kickoff labels: nothing in these fixtures follows the wall clock. */
    val NOW: Instant = Instant.parse("2027-01-16T20:00:00Z")

    private fun team(
        abbrev: String,
        name: String,
        short: String,
    ): TeamRef = TeamRef(TeamKey(League.NFL, abbrev), name = name, shortName = short)

    // Seed order: the index is the playoff seed (1..7), so a slot's seed and club can never disagree.
    private val afcTeams =
        listOf(
            team("KC", "Kansas City Chiefs", "Chiefs"),
            team("BUF", "Buffalo Bills", "Bills"),
            team("BAL", "Baltimore Ravens", "Ravens"),
            team("HOU", "Houston Texans", "Texans"),
            team("LAC", "Los Angeles Chargers", "Chargers"),
            team("DEN", "Denver Broncos", "Broncos"),
            team("PIT", "Pittsburgh Steelers", "Steelers"),
        )
    private val nfcTeams =
        listOf(
            team("PHI", "Philadelphia Eagles", "Eagles"),
            team("SF", "San Francisco 49ers", "49ers"),
            team("DET", "Detroit Lions", "Lions"),
            team("TB", "Tampa Bay Buccaneers", "Buccaneers"),
            team("MIN", "Minnesota Vikings", "Vikings"),
            team("LAR", "Los Angeles Rams", "Rams"),
            team("GB", "Green Bay Packers", "Packers"),
        )

    val afcSeeds: List<NflBracketSeed> = afcTeams.mapIndexed { index, club -> NflBracketSeed(index + 1, club) }
    val nfcSeeds: List<NflBracketSeed> = nfcTeams.mapIndexed { index, club -> NflBracketSeed(index + 1, club) }

    private val tbdTeam = TeamRef(TeamKey(League.NFL, "TBD"))

    fun club(
        conference: NflConference,
        seed: Int,
    ): TeamRef {
        val seeds = if (conference == NflConference.AFC) afcSeeds else nfcSeeds
        return seeds.single { it.seed == seed }.team
    }

    /** The two conference tables assembly joins seeds and conferences from. */
    private fun standings(): List<NflStandingTable> =
        listOf(
            NflStandingTable("American Football Conference", afcSeeds.map { NflStandingRow(it.team, playoffSeed = it.seed) }),
            NflStandingTable("National Football Conference", nfcSeeds.map { NflStandingRow(it.team, playoffSeed = it.seed) }),
        )

    private fun game(
        id: String,
        home: TeamRef? = null,
        away: TeamRef? = null,
        state: GameState = GameState.Scheduled,
        homeScore: Int? = null,
        awayScore: Int? = null,
        kickoff: Instant? = null,
    ): Game =
        Game(
            id = GameId(League.NFL, id),
            date = "",
            state = state,
            home = home ?: tbdTeam,
            away = away ?: tbdTeam,
            homeScore = homeScore,
            awayScore = awayScore,
            startTimeUtc = kickoff,
        )

    private fun final(
        id: String,
        home: TeamRef,
        away: TeamRef,
        homeScore: Int,
        awayScore: Int,
        kickoff: String,
    ): Game =
        game(
            id = id,
            home = home,
            away = away,
            state = GameState.Final,
            homeScore = homeScore,
            awayScore = awayScore,
            kickoff = Instant.parse(kickoff),
        )

    /** A round nobody has been named for yet: the feed's TBD placeholders, stamped midnight Eastern. */
    private fun placeholders(
        prefix: String,
        count: Int,
        kickoff: String,
    ): List<Game> = List(count) { index -> game("$prefix-${index + 1}", kickoff = Instant.parse(kickoff)) }

    private fun week(
        label: String,
        number: Int,
        games: List<Game>?,
    ): NflPostseasonWeek = NflPostseasonWeek(NflWeekId(3, number), label, games = games)

    /** The 2026 calendar shape: Wild Card 1, Divisional 2, Conference Championships 3, Super Bowl 4. */
    private fun postseason(
        wildCard: List<Game>?,
        divisional: List<Game>?,
        championship: List<Game>?,
        superBowl: List<Game>?,
    ): List<NflPostseasonWeek> =
        listOf(
            week("Wild Card", 1, wildCard),
            week("Divisional Round", 2, divisional),
            week("Conference Championships", 3, championship),
            week("Super Bowl", 4, superBowl),
        )

    private fun assemble(weeks: List<NflPostseasonWeek>): NflBracket = NflBracketAssembly.assemble(weeks, standings())

    /**
     * December: the feed publishes TBD placeholders for every round and names nobody, so assembly projects
     * the Wild Card pairings from the seeds and leaves the later rounds as placeholders.
     */
    fun projected(): NflBracket =
        assemble(
            postseason(
                wildCard = placeholders("proj-wc", 6, "2027-01-17T05:00:00Z"),
                divisional = placeholders("proj-div", 4, "2027-01-24T05:00:00Z"),
                championship = placeholders("proj-cc", 2, "2027-01-31T05:00:00Z"),
                superBowl = placeholders("proj-sb", 1, "2027-02-14T05:00:00Z"),
            ),
        )

    /**
     * Wild Card weekend: an AFC game with an announced kickoff, an AFC final and an AFC game in progress,
     * one NFC game still to come, and every later round as a placeholder.
     */
    fun wildCard(): NflBracket =
        assemble(
            postseason(
                wildCard =
                    listOf(
                        game(
                            "401900001",
                            home = club(NflConference.AFC, 2),
                            away = club(NflConference.AFC, 7),
                            kickoff = Instant.parse("2027-01-17T18:00:00Z"),
                        ),
                        final("401900002", club(NflConference.AFC, 3), club(NflConference.AFC, 6), 27, 17, "2027-01-16T21:30:00Z"),
                        game(
                            "401900003",
                            home = club(NflConference.AFC, 4),
                            away = club(NflConference.AFC, 5),
                            state = GameState.Live(),
                            homeScore = 10,
                            awayScore = 7,
                            kickoff = Instant.parse("2027-01-17T01:00:00Z"),
                        ),
                        game(
                            "401900004",
                            home = club(NflConference.NFC, 2),
                            away = club(NflConference.NFC, 7),
                            kickoff = Instant.parse("2027-01-18T01:00:00Z"),
                        ),
                    ),
                divisional = placeholders("wc-div", 4, "2027-01-24T05:00:00Z"),
                championship = placeholders("wc-cc", 2, "2027-01-31T05:00:00Z"),
                superBowl = placeholders("wc-sb", 1, "2027-02-14T05:00:00Z"),
            ),
        )

    /**
     * Mid-Divisional: the Wild Card round is played (three finals a conference), the AFC's first Divisional
     * game is final, its second is a placeholder stamped at midnight Eastern (never printed as a time), the
     * NFC has one real game with an announced kickoff and one whose kickoff is not announced (a TBD date).
     */
    fun divisional(): NflBracket =
        assemble(
            postseason(
                wildCard =
                    listOf(
                        final("401900020", club(NflConference.AFC, 2), club(NflConference.AFC, 7), 28, 21, "2027-01-17T18:00:00Z"),
                        final("401900021", club(NflConference.AFC, 3), club(NflConference.AFC, 6), 24, 17, "2027-01-17T21:30:00Z"),
                        // The 5 seed wins on the road, so the frame shows a winner on the away side too.
                        final("401900022", club(NflConference.AFC, 4), club(NflConference.AFC, 5), 20, 27, "2027-01-18T01:00:00Z"),
                        final("401900023", club(NflConference.NFC, 2), club(NflConference.NFC, 7), 31, 13, "2027-01-17T18:00:00Z"),
                        final("401900024", club(NflConference.NFC, 3), club(NflConference.NFC, 6), 17, 20, "2027-01-17T21:30:00Z"),
                        final("401900025", club(NflConference.NFC, 4), club(NflConference.NFC, 5), 24, 23, "2027-01-18T01:00:00Z"),
                    ),
                divisional =
                    listOf(
                        final("401900010", club(NflConference.AFC, 2), club(NflConference.AFC, 3), 24, 20, "2027-01-24T01:00:00Z"),
                        game(
                            "401900011",
                            home = club(NflConference.AFC, 1),
                            away = club(NflConference.AFC, 4),
                            kickoff = Instant.parse("2027-01-24T05:00:00Z"),
                        ),
                        game(
                            "401900012",
                            home = club(NflConference.NFC, 1),
                            away = club(NflConference.NFC, 3),
                            kickoff = Instant.parse("2027-01-24T21:00:00Z"),
                        ),
                        game("401900013", home = club(NflConference.NFC, 2), away = club(NflConference.NFC, 6)),
                    ),
                championship = placeholders("div-cc", 2, "2027-01-31T05:00:00Z"),
                superBowl = placeholders("div-sb", 1, "2027-02-14T05:00:00Z"),
            ),
        )

    /**
     * The season over. The Wild Card winners advance, and the Divisional games pair each 1 seed with the
     * lowest remaining seed (AFC: 1v5, 2v3; NFC: 1v6, 2v4), then the championship pairs what is left, and
     * the Super Bowl is the two champions. Every round is final, so every row is a result.
     */
    fun final(): NflBracket =
        assemble(
            postseason(
                wildCard =
                    listOf(
                        final("fin-wc-1", club(NflConference.AFC, 2), club(NflConference.AFC, 7), 28, 21, "2027-01-17T18:00:00Z"),
                        final("fin-wc-2", club(NflConference.AFC, 3), club(NflConference.AFC, 6), 24, 17, "2027-01-17T21:30:00Z"),
                        // The 5 seed wins, so the AFC's remaining seeds are 1, 2, 3 and 5.
                        final("fin-wc-3", club(NflConference.AFC, 4), club(NflConference.AFC, 5), 20, 27, "2027-01-18T01:00:00Z"),
                        final("fin-wc-4", club(NflConference.NFC, 2), club(NflConference.NFC, 7), 31, 13, "2027-01-17T18:00:00Z"),
                        // The 6 seed wins, so the NFC's remaining seeds are 1, 2, 4 and 6.
                        final("fin-wc-5", club(NflConference.NFC, 3), club(NflConference.NFC, 6), 17, 20, "2027-01-17T21:30:00Z"),
                        final("fin-wc-6", club(NflConference.NFC, 4), club(NflConference.NFC, 5), 24, 23, "2027-01-18T01:00:00Z"),
                    ),
                divisional =
                    listOf(
                        final("fin-div-1", club(NflConference.AFC, 1), club(NflConference.AFC, 5), 27, 24, "2027-01-24T01:00:00Z"),
                        final("fin-div-2", club(NflConference.AFC, 2), club(NflConference.AFC, 3), 31, 17, "2027-01-24T21:00:00Z"),
                        final("fin-div-3", club(NflConference.NFC, 1), club(NflConference.NFC, 6), 30, 20, "2027-01-25T01:00:00Z"),
                        // The 4 seed wins, so the NFC's remaining seeds are 1 and 4.
                        final("fin-div-4", club(NflConference.NFC, 2), club(NflConference.NFC, 4), 23, 26, "2027-01-25T21:00:00Z"),
                    ),
                championship =
                    listOf(
                        final("fin-cc-1", club(NflConference.AFC, 1), club(NflConference.AFC, 2), 24, 31, "2027-01-31T23:30:00Z"),
                        final("fin-cc-2", club(NflConference.NFC, 1), club(NflConference.NFC, 4), 27, 20, "2027-02-01T02:00:00Z"),
                    ),
                superBowl =
                    listOf(
                        final("fin-sb", club(NflConference.AFC, 2), club(NflConference.NFC, 1), 27, 24, "2027-02-14T23:30:00Z"),
                    ),
            ),
        )

    /** One week could not be read: both conferences' Divisional sections say so and everything else draws. */
    fun unavailable(): NflBracket =
        assemble(
            postseason(
                wildCard = listOf(final("un-wc-1", club(NflConference.AFC, 2), club(NflConference.AFC, 7), 28, 21, "2027-01-17T18:00:00Z")),
                divisional = null,
                championship = placeholders("un-cc", 2, "2027-01-31T05:00:00Z"),
                superBowl = placeholders("un-sb", 1, "2027-02-14T05:00:00Z"),
            ),
        )
}
