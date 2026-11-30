package net.montycasa.roux.ui.team

import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.ClubGame
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflClubRoster
import net.montycasa.roux.domain.model.NflClubSchedule
import net.montycasa.roux.domain.model.NflPlayerStatus
import net.montycasa.roux.domain.model.NflRosterPlayer
import net.montycasa.roux.domain.model.NflSeasonEntry
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.NflStatCategory
import net.montycasa.roux.domain.model.NflStatLine
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.policy.NflLeagueRanking
import net.montycasa.roux.ui.standings.NflStandingsFixtures
import kotlin.time.Instant

/**
 * A football season and roster for the screens that draw them.
 *
 * Built from the shape of the real capture rather than from the capture itself: the screens are what these fixtures
 * feed, and the captured payload is the adapter's business, proven where the adapter is tested.
 */
internal object NflTeamPageFixtures {
    val BILLS = TeamKey(League.NFL, "BUF")

    /** The nickname the football feed sends beside the code, so a matchup can read like hockey's. */
    private val nicknames =
        mapOf(
            "BUF" to "Bills",
            "HOU" to "Texans",
            "MIA" to "Dolphins",
            "KC" to "Chiefs",
            "NYJ" to "Jets",
        )

    fun buffalo(): NflTeamPageUiState =
        NflTeamPageUiState(
            teamKey = BILLS,
            team = TeamRef(BILLS, name = "Buffalo Bills"),
            season = season(),
            loading = false,
            roster = roster(),
            rosterLoading = false,
            statistics = statistics(),
            statisticsLoading = false,
            standings = Loadable(standings(), Freshness.Fresh, null),
        )

    /**
     * The captured conference tables the Team Stats tab projects its ranks from. The 18 November conference capture
     * is used rather than the division level because the tab asks the repository for exactly that level.
     */
    fun standings(): List<NflStandingTable> = NflStandingsFixtures.conferences

    /** Buffalo's ranks out of the 32-club capture: points for first, points against thirteenth, differential second. */
    fun ranking(): NflLeagueRanking = checkNotNull(NflLeagueRanking.of(standings(), BILLS))

    /**
     * Two of the feed's eleven categories, built from its shape: a percentage with a per-game value, a compound with
     * none, and a plain count. The tab must not need a hand-written list of the other nine to draw these.
     */
    internal fun statistics(): NflTeamStatistics =
        NflTeamStatistics(
            team = TeamRef(BILLS, name = "Buffalo Bills"),
            seasonLabel = "2026",
            categories =
                listOf(
                    NflStatCategory(
                        name = "passing",
                        displayName = "Passing",
                        stats =
                            listOf(
                                NflStatLine(
                                    label = "Completion Percentage",
                                    abbreviation = "CMP%",
                                    value = "63.3",
                                    perGameValue = "62.541",
                                ),
                                NflStatLine(
                                    label = "Comp-Att",
                                    abbreviation = "CMP-ATT",
                                    value = "205-324",
                                    perGameValue = null,
                                ),
                            ),
                    ),
                    NflStatCategory(
                        name = "rushing",
                        displayName = "Rushing",
                        stats =
                            listOf(
                                NflStatLine(
                                    label = "Rushing Attempts",
                                    abbreviation = "ATT",
                                    value = "270",
                                    perGameValue = "24.545",
                                ),
                            ),
                    ),
                ),
        )

    private fun season(): NflClubSchedule =
        NflClubSchedule(
            seasonYear = 2026,
            team = TeamRef(BILLS, name = "Buffalo Bills"),
            byeWeek = 2,
            statedByeWeek = 2,
            entries =
                listOf(
                    NflSeasonEntry.Game(1, game(home = "HOU", away = "BUF", homeScore = 31, awayScore = 36)),
                    NflSeasonEntry.Bye(2),
                    NflSeasonEntry.Game(3, game(home = "BUF", away = "MIA", homeScore = 17, awayScore = 24)),
                    NflSeasonEntry.Game(4, game(home = "BUF", away = "KC", state = GameState.Scheduled, finished = false)),
                    NflSeasonEntry.Game(5, game(home = "NYJ", away = "BUF", homeScore = 10, awayScore = 21)),
                ),
        )

    /**
     * Three players, in the order the adapter establishes: position abbreviation, then jersey, then name.
     *
     * Kader Kohou is the two-absent case at once - no jersey and no status - which is what the roster tab must not
     * fill in with "0" and "Active".
     */
    private fun roster(): NflClubRoster =
        NflClubRoster(
            team = TeamRef(BILLS, name = "Buffalo Bills"),
            players =
                listOf(
                    player(
                        id = "kohou",
                        name = "Kader Kohou",
                        jersey = null,
                        positionAbbreviation = "CB",
                        positionName = "Cornerback",
                        status = NflPlayerStatus.NotStated,
                    ),
                    player(
                        id = "durant",
                        name = "Zane Durant",
                        jersey = "71",
                        positionAbbreviation = "DT",
                        positionName = "Defensive Tackle",
                        status = NflPlayerStatus.Other("Day-To-Day"),
                    ),
                    player(
                        id = "allen",
                        name = "Josh Allen",
                        jersey = "17",
                        positionAbbreviation = "QB",
                        positionName = "Quarterback",
                        status = NflPlayerStatus.Active("Active"),
                    ),
                ),
        )

    private fun player(
        id: String,
        name: String,
        jersey: String?,
        positionAbbreviation: String,
        positionName: String,
        status: NflPlayerStatus,
    ): NflRosterPlayer =
        NflRosterPlayer(
            id = id,
            name = name,
            jersey = jersey,
            positionAbbreviation = positionAbbreviation,
            positionName = positionName,
            heightText = "6' 3\"",
            weightText = "230 lbs",
            age = 27,
            headshotUrl = null,
            status = status,
        )

    private fun game(
        home: String,
        away: String,
        homeScore: Int? = null,
        awayScore: Int? = null,
        state: GameState = GameState.Final,
        finished: Boolean = true,
    ): ClubGame =
        ClubGame(
            id = GameId(League.NFL, "$home-$away"),
            date = "2026-09-13",
            startTimeUtc = Instant.parse("2026-09-13T17:00:00Z"),
            home = TeamRef(TeamKey(League.NFL, home), shortName = nicknames[home]),
            away = TeamRef(TeamKey(League.NFL, away), shortName = nicknames[away]),
            state = state,
            finished = finished,
            homeScore = homeScore,
            awayScore = awayScore,
        )
}
