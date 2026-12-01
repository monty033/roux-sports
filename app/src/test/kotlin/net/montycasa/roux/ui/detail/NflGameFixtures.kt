package net.montycasa.roux.ui.detail

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflBroadcast
import net.montycasa.roux.domain.model.NflGameClub
import net.montycasa.roux.domain.model.NflGameDetail
import net.montycasa.roux.domain.model.NflGameInfo
import net.montycasa.roux.domain.model.NflGameStatus
import net.montycasa.roux.domain.model.NflLeader
import net.montycasa.roux.domain.model.NflLeaderCategory
import net.montycasa.roux.domain.model.NflPlayerLine
import net.montycasa.roux.domain.model.NflPlayerTable
import net.montycasa.roux.domain.model.NflQuarterScore
import net.montycasa.roux.domain.model.NflScoringPlay
import net.montycasa.roux.domain.model.NflScoringQuarter
import net.montycasa.roux.domain.model.NflTeamLeaders
import net.montycasa.roux.domain.model.NflTeamStatComparison
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import kotlin.time.Instant

/**
 * Football game-page fixtures.
 *
 * The final is built from the shape of the captured DET 31 - NO 30 overtime summary. The live and scheduled values are
 * **crafted**, not captured: no NFL game was in progress or scheduled when the 25 November corpus was taken, so those
 * two states are synthetic and are labelled as such wherever they appear in a test.
 */
internal object NflGameFixtures {
    private val awayKey = TeamKey(League.NFL, "NO")
    private val homeKey = TeamKey(League.NFL, "DET")

    fun finalGame(): Game =
        Game(
            id = GameId(League.NFL, "401872923"),
            date = "2026-09-13",
            state = GameState.Final,
            away = TeamRef(awayKey, name = "New Orleans Saints", shortName = "Saints"),
            home = TeamRef(homeKey, name = "Detroit Lions", shortName = "Lions"),
            awayScore = 30,
            homeScore = 31,
            startTimeUtc = Instant.parse("2026-09-13T17:00:00Z"),
        )

    fun liveGame(): Game =
        finalGame().copy(
            id = GameId(League.NFL, "crafted-live"),
            state = GameState.Live(),
            away = TeamRef(TeamKey(League.NFL, "GB"), name = "Green Bay Packers", shortName = "Packers"),
            home = TeamRef(TeamKey(League.NFL, "LAR"), name = "Los Angeles Rams", shortName = "Rams"),
            awayScore = 10,
            homeScore = 17,
            startTimeUtc = Instant.parse("2026-11-20T01:15:00Z"),
        )

    fun scheduledGame(): Game =
        finalGame().copy(
            id = GameId(League.NFL, "crafted-scheduled"),
            state = GameState.Scheduled,
            away = TeamRef(TeamKey(League.NFL, "GB"), name = "Green Bay Packers", shortName = "Packers"),
            home = TeamRef(TeamKey(League.NFL, "LAR"), name = "Los Angeles Rams", shortName = "Rams"),
            awayScore = null,
            homeScore = null,
            startTimeUtc = Instant.parse("2026-11-20T01:15:00Z"),
        )

    fun finalDetail(): NflGameDetail =
        NflGameDetail(
            status = NflGameStatus.Final("Final/OT"),
            away =
                NflGameClub(
                    TeamRef(awayKey, name = "New Orleans Saints", shortName = "Saints"),
                    score = 30,
                    record = "0-1",
                    quarterScores = quarters(0, 0, 14, 10, 6),
                    playerTables = awayPlayerTables(),
                ),
            home =
                NflGameClub(
                    TeamRef(homeKey, name = "Detroit Lions", shortName = "Lions"),
                    score = 31,
                    record = "1-0",
                    quarterScores = quarters(7, 0, 14, 3, 7),
                    playerTables = homePlayerTables(),
                ),
            scoring = scoring(),
            teamStats = teamStats(),
            leaders = leaders(),
        )

    /** Crafted live state, mirroring the adapter's synthetic live payload. */
    fun craftedLiveDetail(): NflGameDetail =
        NflGameDetail(
            status = NflGameStatus.Live("14:12 - 3rd Quarter", period = 3, clock = "14:12"),
            away =
                NflGameClub(
                    TeamRef(TeamKey(League.NFL, "GB"), name = "Green Bay Packers", shortName = "Packers"),
                    score = 10,
                    quarterScores = quarters(0, 3, 7, 0),
                ),
            home =
                NflGameClub(
                    TeamRef(TeamKey(League.NFL, "LAR"), name = "Los Angeles Rams", shortName = "Rams"),
                    score = 17,
                    quarterScores = quarters(7, 3, 7, 0),
                ),
            scoring =
                listOf(
                    NflScoringQuarter(
                        number = 3,
                        plays =
                            listOf(
                                NflScoringPlay(
                                    clock = "14:12",
                                    teamAbbrev = "LAR",
                                    isHome = true,
                                    text = "Kyren Williams 7 Yd Rush (Brandon McManus Kick)",
                                    awayScore = 10,
                                    homeScore = 17,
                                ),
                            ),
                    ),
                ),
        )

    /** A four-quarter final, for the column rules that only apply without overtime. */
    fun regulationDetail(): NflGameDetail =
        finalDetail().let { detail ->
            detail.copy(
                status = NflGameStatus.Final("Final"),
                away = detail.away.copy(quarterScores = quarters(0, 10, 14, 6)),
                home = detail.home.copy(quarterScores = quarters(7, 10, 7, 7)),
                scoring = detail.scoring.filter { it.number <= 4 },
            )
        }

    /** The captured five-quarter final: the overtime column only exists because this game has one. */
    fun overtimeDetail(): NflGameDetail = finalDetail()

    private fun quarters(vararg points: Int): List<NflQuarterScore> =
        points.mapIndexed { index, value -> NflQuarterScore(period = index + 1, points = value) }

    /**
     * A representative slice of the captured player tables: passing is the eight-column table that must slide, fumbles
     * is the three-column table that must fit, and rushing sits between them.
     */
    private fun awayPlayerTables(): List<NflPlayerTable> =
        listOf(
            NflPlayerTable(
                category = "passing",
                labels = listOf("C/ATT", "YDS", "AVG", "TD", "INT", "SACKS", "QBR", "RTG"),
                rows =
                    listOf(
                        NflPlayerLine(
                            athleteId = "4360689",
                            athleteName = "T. Shough",
                            values = listOf("35/56", "410", "7.3", "3", "2", "5-32", "47.6", "87.6"),
                            headshotUrl = "https://a.espncdn.com/i/headshots/nfl/players/full/4360689.png",
                        ),
                    ),
            ),
            NflPlayerTable(
                category = "rushing",
                labels = listOf("CAR", "YDS", "AVG", "TD", "LONG"),
                rows =
                    listOf(
                        NflPlayerLine(
                            athleteId = "4241457",
                            athleteName = "Travis Etienne Jr.",
                            values = listOf("9", "46", "5.1", "0", "14"),
                            headshotUrl = "https://a.espncdn.com/i/headshots/nfl/players/full/4241457.png",
                        ),
                    ),
            ),
            NflPlayerTable(
                category = "fumbles",
                labels = listOf("FUM", "LOST", "REC"),
                rows =
                    listOf(
                        NflPlayerLine(
                            athleteId = "4360689",
                            athleteName = "T. Shough",
                            values = listOf("0", "0", "0"),
                            headshotUrl = "https://a.espncdn.com/i/headshots/nfl/players/full/4360689.png",
                        ),
                    ),
            ),
        )

    private fun homePlayerTables(): List<NflPlayerTable> =
        listOf(
            NflPlayerTable(
                category = "passing",
                labels = listOf("C/ATT", "YDS", "AVG", "TD", "INT", "SACKS", "QBR", "RTG"),
                rows =
                    listOf(
                        NflPlayerLine(
                            athleteId = "3046779",
                            athleteName = "J. Goff",
                            values = listOf("26/39", "206", "5.3", "2", "0", "1-2", "52.8", "96.7"),
                            headshotUrl = "https://a.espncdn.com/i/headshots/nfl/players/full/3046779.png",
                        ),
                    ),
            ),
            NflPlayerTable(
                category = "rushing",
                labels = listOf("CAR", "YDS", "AVG", "TD", "LONG"),
                rows =
                    listOf(
                        NflPlayerLine(
                            athleteId = "4429795",
                            athleteName = "Jahmyr Gibbs",
                            values = listOf("29", "156", "5.4", "2", "45"),
                            headshotUrl = "https://a.espncdn.com/i/headshots/nfl/players/full/4429795.png",
                        ),
                    ),
            ),
            NflPlayerTable(
                category = "fumbles",
                labels = listOf("FUM", "LOST", "REC"),
                rows =
                    listOf(
                        NflPlayerLine(
                            athleteId = "3046779",
                            athleteName = "J. Goff",
                            values = listOf("0", "0", "0"),
                            headshotUrl = "https://a.espncdn.com/i/headshots/nfl/players/full/3046779.png",
                        ),
                    ),
            ),
        )

    /** Crafted scheduled state, mirroring the adapter's synthetic pre-kickoff payload. */
    fun craftedScheduledDetail(): NflGameDetail =
        NflGameDetail(
            status = NflGameStatus.Scheduled("Thu, November 19th at 8:15 PM EST", startTimeUtc = Instant.parse("2026-11-20T01:15:00Z")),
            away = NflGameClub(TeamRef(TeamKey(League.NFL, "GB"), name = "Green Bay Packers", shortName = "Packers")),
            home = NflGameClub(TeamRef(TeamKey(League.NFL, "LAR"), name = "Los Angeles Rams", shortName = "Rams")),
        )

    private fun scoring(): List<NflScoringQuarter> =
        listOf(
            NflScoringQuarter(
                number = 1,
                plays =
                    listOf(
                        NflScoringPlay(
                            "3:39",
                            "DET",
                            isHome = true,
                            text = "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)",
                            awayScore = 0,
                            homeScore = 7,
                        ),
                    ),
            ),
            NflScoringQuarter(
                number = 3,
                plays =
                    listOf(
                        NflScoringPlay(
                            "11:14",
                            "DET",
                            isHome = true,
                            text = "Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)",
                            awayScore = 0,
                            homeScore = 14,
                        ),
                        NflScoringPlay(
                            "4:27",
                            "NO",
                            isHome = false,
                            text = "Kendre Miller 8 Yd Rush (Daniel Carlson Kick)",
                            awayScore = 7,
                            homeScore = 21,
                        ),
                    ),
            ),
            NflScoringQuarter(
                number = 4,
                plays =
                    listOf(
                        NflScoringPlay(
                            "7:41",
                            "NO",
                            isHome = false,
                            text = "Daniel Carlson 28 Yd Field Goal",
                            awayScore = 17,
                            homeScore = 21,
                        ),
                    ),
            ),
            NflScoringQuarter(
                number = 5,
                plays =
                    listOf(
                        NflScoringPlay(
                            "5:04",
                            "DET",
                            isHome = true,
                            text = "Amon-Ra St. Brown 4 Yd pass from J. Goff (Jake Bates Kick)",
                            awayScore = 24,
                            homeScore = 31,
                        ),
                    ),
            ),
        )

    /**
     * The captured 25 November comparison. `totalYards` and `turnovers` print their display strings but the feed writes
     * `"-"` in their numeric `value`, so they keep no bar. Those two rows are the fixtures' proof that a missing number
     * is an absent bar, not a zero one.
     */
    private fun teamStats(): List<NflTeamStatComparison> =
        listOf(
            NflTeamStatComparison("firstDowns", away = "29", home = "26", awayValue = 29.0, homeValue = 26.0),
            NflTeamStatComparison("totalYards", away = "469", home = "369", awayValue = 469.0, homeValue = 369.0),
            NflTeamStatComparison("netPassingYards", away = "378", home = "204", awayValue = 378.0, homeValue = 204.0),
            NflTeamStatComparison("rushingYards", away = "91", home = "165", awayValue = 91.0, homeValue = 165.0),
            NflTeamStatComparison("turnovers", away = "3", home = "1", awayValue = 3.0, homeValue = 1.0),
            NflTeamStatComparison(
                "thirdDownEff",
                away = "8-17",
                home = "5-13",
                awayValue = 0.4705882353,
                homeValue = 0.3846153846,
            ),
            NflTeamStatComparison(
                "possessionTime",
                away = "31:35",
                home = "36:51",
                awayValue = 1895.0,
                homeValue = 2211.0,
            ),
        )

    private fun leaders(): List<NflTeamLeaders> =
        listOf(
            NflTeamLeaders(
                teamAbbrev = "DET",
                categories =
                    listOf(
                        category("passingYards", "Passing Yards", "J. Goff", "26/39, 206 YDS, 2 TD"),
                        category("rushingYards", "Rushing Yards", "Jahmyr Gibbs", "29 CAR, 156 YDS, 2 TD"),
                        category("receivingYards", "Receiving Yards", "Amon-Ra St. Brown", "10 REC, 67 YDS, 2 TD"),
                        category("sacks", "Sacks", "Aidan Hutchinson", "2"),
                        category("totalTackles", "Tackles", "D.J. Reed", "10"),
                    ),
            ),
            NflTeamLeaders(
                teamAbbrev = "NO",
                categories =
                    listOf(
                        category("passingYards", "Passing Yards", "T. Shough", "35/56, 410 YDS, 3 TD, 2 INT"),
                        category("rushingYards", "Rushing Yards", "Travis Etienne Jr.", "9 CAR, 46 YDS"),
                        category("receivingYards", "Receiving Yards", "Chris Olave", "10 REC, 182 YDS"),
                        category("sacks", "Sacks", "Carl Granderson", "1"),
                        category("totalTackles", "Tackles", "Jonas Sanker", "10"),
                    ),
            ),
        )

    private fun category(
        name: String,
        displayName: String,
        athlete: String,
        value: String,
    ): NflLeaderCategory =
        NflLeaderCategory(
            name = name,
            displayName = displayName,
            leaders = listOf(NflLeader(athlete, value)),
        )

    /**
     * The same game with the facts the feed states about itself: a stadium, its city, and one national carrier. The
     * plain [finalDetail] carries none, because a finished game's payload comes back without a broadcast list.
     */
    fun finalDetailWithInfo(): NflGameDetail =
        finalDetail().copy(
            info =
                NflGameInfo(
                    venueName = "Ford Field",
                    venueCity = "Detroit",
                    broadcasts = listOf(NflBroadcast("Prime Video", isNational = true), NflBroadcast("FOX")),
                ),
        )
}
