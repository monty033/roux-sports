@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.standings

import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflBracket
import net.montycasa.roux.domain.model.NflBracketConference
import net.montycasa.roux.domain.model.NflBracketMatchup
import net.montycasa.roux.domain.model.NflBracketRound
import net.montycasa.roux.domain.model.NflBracketRoundSection
import net.montycasa.roux.domain.model.NflBracketSeed
import net.montycasa.roux.domain.model.NflBracketSlot
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import kotlin.time.Instant

/**
 * Invented brackets through the domain model: every state the Bracket tab draws is built here, so a
 * test names the exact game it means rather than "the first row". Clubs are named as the feeds name
 * them - a full name and a short one - and no figure is captured from a real payload.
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

    private fun seedsOf(conference: NflConference): List<NflBracketSeed> = if (conference == NflConference.AFC) afcSeeds else nfcSeeds

    fun club(
        conference: NflConference,
        seed: Int,
    ): TeamRef = seedsOf(conference).single { it.seed == seed }.team

    private fun seeded(
        conference: NflConference,
        seed: Int,
    ): NflBracketSlot.Known = NflBracketSlot.Known(club(conference, seed), seed)

    @Suppress("LongParameterList")
    private fun matchup(
        round: NflBracketRound,
        conference: NflConference?,
        home: NflBracketSlot,
        away: NflBracketSlot,
        gameId: String? = null,
        state: GameState? = null,
        homeScore: Int? = null,
        awayScore: Int? = null,
        winnerTeam: TeamRef? = null,
        kickoff: Instant? = null,
        kickoffIsPlaceholder: Boolean = kickoff == null,
    ): NflBracketMatchup =
        NflBracketMatchup(
            round = round,
            conference = conference,
            home = home,
            away = away,
            gameId = gameId?.let { GameId(League.NFL, it) },
            state = state,
            homeScore = homeScore,
            awayScore = awayScore,
            winnerTeam = winnerTeam,
            kickoff = kickoff,
            kickoffIsPlaceholder = kickoffIsPlaceholder,
        )

    private fun tbd(
        round: NflBracketRound,
        conference: NflConference?,
        gameId: String? = null,
        kickoff: Instant? = null,
    ): NflBracketMatchup =
        matchup(
            round = round,
            conference = conference,
            home = NflBracketSlot.Tbd,
            away = NflBracketSlot.Tbd,
            gameId = gameId,
            state = gameId?.let { GameState.Scheduled },
            kickoff = kickoff,
        )

    private fun projected(
        conference: NflConference,
        home: Int,
        away: Int,
    ): NflBracketMatchup =
        matchup(
            round = NflBracketRound.WILD_CARD,
            conference = conference,
            home = seeded(conference, home),
            away = seeded(conference, away),
        )

    private fun conference(
        conference: NflConference,
        wildCard: List<NflBracketMatchup>? = null,
        divisional: List<NflBracketMatchup>? = null,
        championship: List<NflBracketMatchup>? = null,
        unavailable: Set<NflBracketRound> = emptySet(),
    ): NflBracketConference =
        NflBracketConference(
            conference = conference,
            seeds = seedsOf(conference),
            rounds =
                listOf(
                    NflBracketRound.WILD_CARD to wildCard,
                    NflBracketRound.DIVISIONAL to divisional,
                    NflBracketRound.CONFERENCE_CHAMPIONSHIP to championship,
                ).map { (round, games) ->
                    NflBracketRoundSection(
                        round = round,
                        games = games.orEmpty(),
                        isAvailable = round !in unavailable,
                    )
                },
        )

    /**
     * One finished Wild Card game: both clubs named by seed, a final score and the winner from it. Used by
     * the mid-playoff fixture, where the Wild Card round is behind us and must still draw in full.
     */
    @Suppress("LongParameterList")
    private fun wildCardFinal(
        conference: NflConference,
        homeSeed: Int,
        awaySeed: Int,
        gameId: String,
        homeScore: Int,
        awayScore: Int,
        kickoff: String,
    ): NflBracketMatchup {
        val home = seeded(conference, homeSeed)
        val away = seeded(conference, awaySeed)
        return matchup(
            round = NflBracketRound.WILD_CARD,
            conference = conference,
            home = home,
            away = away,
            gameId = gameId,
            state = GameState.Final,
            homeScore = homeScore,
            awayScore = awayScore,
            winnerTeam = if (homeScore > awayScore) home.team else away.team,
            kickoff = Instant.parse(kickoff),
            kickoffIsPlaceholder = false,
        )
    }

    /** The three Wild Card games a conference plays: 2v7, 3v6, 4v5, all final. One is an upset on purpose. */
    private fun playedWildCard(
        conference: NflConference,
        firstId: Int,
    ): List<NflBracketMatchup> =
        listOf(
            wildCardFinal(conference, 2, 7, "4019000$firstId", 28, 21, "2027-01-17T18:00:00Z"),
            wildCardFinal(conference, 3, 6, "4019000${firstId + 1}", 24, 17, "2027-01-17T21:30:00Z"),
            // The 5 seed wins on the road, so the frame shows a winner on the away side too.
            wildCardFinal(conference, 4, 5, "4019000${firstId + 2}", 20, 27, "2027-01-18T01:00:00Z"),
        )

    /** December: no postseason club named yet, so the seeds make the Wild Card pairings and everything after is TBD. */
    fun projected(): NflBracket =
        NflBracket(
            projected = true,
            conferences =
                NflConference.entries.map { conference ->
                    this.conference(
                        conference,
                        wildCard = listOf(projected(conference, 2, 7), projected(conference, 3, 6), projected(conference, 4, 5)),
                        divisional = listOf(tbd(NflBracketRound.DIVISIONAL, conference), tbd(NflBracketRound.DIVISIONAL, conference)),
                        championship = listOf(tbd(NflBracketRound.CONFERENCE_CHAMPIONSHIP, conference)),
                    )
                },
            superBowl = NflBracketRoundSection(NflBracketRound.SUPER_BOWL, listOf(tbd(NflBracketRound.SUPER_BOWL, null))),
        )

    /**
     * Wild Card weekend: an AFC game with an announced kickoff, an AFC final and an AFC game in progress,
     * one NFC game still to come, and every later round as a placeholder.
     */
    fun wildCard(): NflBracket {
        val buffalo = seeded(NflConference.AFC, 2)
        val pittsburgh = seeded(NflConference.AFC, 7)
        val baltimore = seeded(NflConference.AFC, 3)
        val houston = seeded(NflConference.AFC, 4)
        val chargers = seeded(NflConference.AFC, 5)
        val denver = seeded(NflConference.AFC, 6)
        val niners = seeded(NflConference.NFC, 2)
        val packers = seeded(NflConference.NFC, 7)
        return NflBracket(
            projected = false,
            conferences =
                listOf(
                    conference(
                        NflConference.AFC,
                        wildCard =
                            listOf(
                                matchup(
                                    round = NflBracketRound.WILD_CARD,
                                    conference = NflConference.AFC,
                                    home = buffalo,
                                    away = pittsburgh,
                                    gameId = "401900001",
                                    state = GameState.Scheduled,
                                    kickoff = Instant.parse("2027-01-17T18:00:00Z"),
                                    kickoffIsPlaceholder = false,
                                ),
                                matchup(
                                    round = NflBracketRound.WILD_CARD,
                                    conference = NflConference.AFC,
                                    home = baltimore,
                                    away = denver,
                                    gameId = "401900002",
                                    state = GameState.Final,
                                    homeScore = 27,
                                    awayScore = 17,
                                    winnerTeam = baltimore.team,
                                    kickoff = Instant.parse("2027-01-16T21:30:00Z"),
                                    kickoffIsPlaceholder = false,
                                ),
                                matchup(
                                    round = NflBracketRound.WILD_CARD,
                                    conference = NflConference.AFC,
                                    home = houston,
                                    away = chargers,
                                    gameId = "401900003",
                                    state = GameState.Live(),
                                    homeScore = 10,
                                    awayScore = 7,
                                    kickoff = Instant.parse("2027-01-17T01:00:00Z"),
                                    kickoffIsPlaceholder = false,
                                ),
                            ),
                        divisional =
                            listOf(
                                tbd(NflBracketRound.DIVISIONAL, NflConference.AFC),
                                tbd(NflBracketRound.DIVISIONAL, NflConference.AFC),
                            ),
                        championship = listOf(tbd(NflBracketRound.CONFERENCE_CHAMPIONSHIP, NflConference.AFC)),
                    ),
                    conference(
                        NflConference.NFC,
                        wildCard =
                            listOf(
                                matchup(
                                    round = NflBracketRound.WILD_CARD,
                                    conference = NflConference.NFC,
                                    home = niners,
                                    away = packers,
                                    gameId = "401900004",
                                    state = GameState.Scheduled,
                                    kickoff = Instant.parse("2027-01-18T01:00:00Z"),
                                    kickoffIsPlaceholder = false,
                                ),
                            ),
                        divisional =
                            listOf(
                                tbd(NflBracketRound.DIVISIONAL, NflConference.NFC),
                                tbd(NflBracketRound.DIVISIONAL, NflConference.NFC),
                            ),
                        championship = listOf(tbd(NflBracketRound.CONFERENCE_CHAMPIONSHIP, NflConference.NFC)),
                    ),
                ),
            superBowl = NflBracketRoundSection(NflBracketRound.SUPER_BOWL, listOf(tbd(NflBracketRound.SUPER_BOWL, null))),
        )
    }

    /**
     * Mid-Divisional: the AFC's first Divisional game is final, its second is a placeholder stamped at
     * midnight Eastern (never printed as a time), and the NFC has one real game whose kickoff is not
     * announced (a TBD date, no time).
     */
    fun divisional(): NflBracket {
        val buffalo = seeded(NflConference.AFC, 2)
        val kansas = seeded(NflConference.AFC, 1)
        val baltimore = seeded(NflConference.AFC, 3)
        val houston = seeded(NflConference.AFC, 4)
        val eagles = seeded(NflConference.NFC, 1)
        val lions = seeded(NflConference.NFC, 3)
        return NflBracket(
            projected = false,
            conferences =
                listOf(
                    conference(
                        NflConference.AFC,
                        wildCard = playedWildCard(NflConference.AFC, firstId = 20),
                        divisional =
                            listOf(
                                matchup(
                                    round = NflBracketRound.DIVISIONAL,
                                    conference = NflConference.AFC,
                                    home = buffalo,
                                    away = baltimore,
                                    gameId = "401900010",
                                    state = GameState.Final,
                                    homeScore = 24,
                                    awayScore = 20,
                                    winnerTeam = buffalo.team,
                                    kickoff = Instant.parse("2027-01-24T01:00:00Z"),
                                    kickoffIsPlaceholder = false,
                                ),
                                matchup(
                                    round = NflBracketRound.DIVISIONAL,
                                    conference = NflConference.AFC,
                                    home = kansas,
                                    away = houston,
                                    gameId = "401900011",
                                    state = GameState.Scheduled,
                                    kickoff = Instant.parse("2027-01-24T05:00:00Z"),
                                    kickoffIsPlaceholder = true,
                                ),
                            ),
                        championship = listOf(tbd(NflBracketRound.CONFERENCE_CHAMPIONSHIP, NflConference.AFC)),
                    ),
                    conference(
                        NflConference.NFC,
                        wildCard = playedWildCard(NflConference.NFC, firstId = 23),
                        divisional =
                            listOf(
                                matchup(
                                    round = NflBracketRound.DIVISIONAL,
                                    conference = NflConference.NFC,
                                    home = eagles,
                                    away = lions,
                                    gameId = "401900012",
                                    state = GameState.Scheduled,
                                    kickoff = Instant.parse("2027-01-24T21:00:00Z"),
                                    kickoffIsPlaceholder = false,
                                ),
                                matchup(
                                    round = NflBracketRound.DIVISIONAL,
                                    conference = NflConference.NFC,
                                    home = NflBracketSlot.Tbd,
                                    away = NflBracketSlot.Tbd,
                                    gameId = "401900013",
                                    state = GameState.Scheduled,
                                ),
                            ),
                        championship = listOf(tbd(NflBracketRound.CONFERENCE_CHAMPIONSHIP, NflConference.NFC)),
                    ),
                ),
            superBowl = NflBracketRoundSection(NflBracketRound.SUPER_BOWL, listOf(tbd(NflBracketRound.SUPER_BOWL, null))),
        )
    }

    /** The season over: each conference championship and the Super Bowl final, with a winner on each game. */
    fun final(): NflBracket {
        fun championship(
            conference: NflConference,
            seed: Int,
            kickoff: String,
        ): NflBracketMatchup {
            val home = seeded(conference, seed)
            val away = seeded(conference, seed + 2)
            return matchup(
                round = NflBracketRound.CONFERENCE_CHAMPIONSHIP,
                conference = conference,
                home = home,
                away = away,
                gameId = "40190002$seed",
                state = GameState.Final,
                homeScore = 31,
                awayScore = 24,
                winnerTeam = home.team,
                kickoff = Instant.parse(kickoff),
                kickoffIsPlaceholder = false,
            )
        }
        val afcChampion = seeded(NflConference.AFC, 2)
        val nfcChampion = seeded(NflConference.NFC, 1)
        return NflBracket(
            projected = false,
            conferences =
                listOf(
                    conference(
                        NflConference.AFC,
                        wildCard = listOf(tbd(NflBracketRound.WILD_CARD, NflConference.AFC)),
                        divisional = listOf(tbd(NflBracketRound.DIVISIONAL, NflConference.AFC)),
                        championship = listOf(championship(NflConference.AFC, 2, "2027-01-31T23:30:00Z")),
                    ),
                    conference(
                        NflConference.NFC,
                        wildCard = listOf(tbd(NflBracketRound.WILD_CARD, NflConference.NFC)),
                        divisional = listOf(tbd(NflBracketRound.DIVISIONAL, NflConference.NFC)),
                        championship = listOf(championship(NflConference.NFC, 1, "2027-02-01T02:00:00Z")),
                    ),
                ),
            superBowl =
                NflBracketRoundSection(
                    NflBracketRound.SUPER_BOWL,
                    listOf(
                        matchup(
                            round = NflBracketRound.SUPER_BOWL,
                            conference = null,
                            home = afcChampion,
                            away = nfcChampion,
                            gameId = "401900030",
                            state = GameState.Final,
                            homeScore = 27,
                            awayScore = 24,
                            winnerTeam = afcChampion.team,
                            kickoff = Instant.parse("2027-02-14T23:30:00Z"),
                            kickoffIsPlaceholder = false,
                        ),
                    ),
                ),
        )
    }

    /** One round could not be read: the AFC Divisional section says so and everything else still draws. */
    fun unavailable(): NflBracket =
        NflBracket(
            projected = false,
            conferences =
                listOf(
                    conference(
                        NflConference.AFC,
                        wildCard = listOf(tbd(NflBracketRound.WILD_CARD, NflConference.AFC)),
                        unavailable = setOf(NflBracketRound.DIVISIONAL),
                    ),
                    conference(NflConference.NFC),
                ),
            superBowl = NflBracketRoundSection(NflBracketRound.SUPER_BOWL, listOf(tbd(NflBracketRound.SUPER_BOWL, null))),
        )
}
