package net.montycasa.roux.ui.player

import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflGameColumn
import net.montycasa.roux.domain.model.NflGameLog
import net.montycasa.roux.domain.model.NflGameLogEntry
import net.montycasa.roux.domain.model.NflGameStatGroup
import net.montycasa.roux.domain.model.NflPlayerId
import net.montycasa.roux.domain.model.NflPlayerProfile
import net.montycasa.roux.domain.model.NflPlayerSeason
import net.montycasa.roux.domain.model.NflSeasonStat
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef

/**
 * One football player, loaded: a quarterback whose feed states every identity fact, with a two-game log across two stat
 * groups. Shared by the screen's own tests and the screenshot matrix, so the photograph and the assertions describe the
 * same page.
 */
internal object NflPlayerFixtures {
    fun goff(): NflPlayerUiState =
        NflPlayerUiState(
            playerId = NflPlayerId("3046779"),
            profile = Loadable(profile(), Freshness.Fresh, null),
            gameLog = Loadable(log(), Freshness.Fresh, null),
            loading = false,
        )

    fun profile(): NflPlayerProfile =
        NflPlayerProfile(
            playerId = NflPlayerId("3046779"),
            name = "Jared Goff",
            positionAbbreviation = "QB",
            jersey = "#16",
            heightText = "6' 4\"",
            weightText = "217 lbs",
            age = 32,
            college = "California",
            experienceText = "11th Season",
            team = TeamRef(TeamKey(League.NFL, "DET"), name = "Detroit Lions"),
            season = NflPlayerSeason(year = 2026, displayName = "2026"),
            seasonSummaryTitle = "2026 regular season stats",
            seasonStats =
                listOf(
                    NflSeasonStat("passingYards", "Passing Yards", "2,716"),
                    NflSeasonStat("passingTouchdowns", "Passing Touchdowns", "20"),
                    NflSeasonStat("interceptions", "Interceptions", "4"),
                    NflSeasonStat("adjQBR", "Adjusted QBR", "63.9"),
                ),
        )

    fun log(): NflGameLog =
        NflGameLog(
            seasonLabel = "2026 Regular Season",
            groups =
                listOf(
                    NflGameStatGroup(
                        name = "passing",
                        displayName = "Passing",
                        columns =
                            listOf(
                                column("completions", "Completions", "CMP"),
                                column("interceptions", "Interceptions", "INT"),
                            ),
                    ),
                    NflGameStatGroup(
                        name = "rushing",
                        displayName = "Rushing",
                        columns = listOf(column("rushingYards", "Rushing Yards", "YDS")),
                    ),
                ),
            games =
                listOf(
                    NflGameLogEntry(
                        eventId = "401872923",
                        gameDate = "2026-11-20T18:00:00.000+00:00",
                        atVs = "@",
                        opponentAbbreviation = "GB",
                        result = "W",
                        stats = mapOf("completions" to "19", "rushingYards" to "4"),
                    ),
                    NflGameLogEntry(
                        eventId = "401873081",
                        gameDate = "2026-11-26T18:00:00.000+00:00",
                        atVs = "vs",
                        opponentAbbreviation = "CHI",
                        result = "L",
                        stats = mapOf("completions" to "25", "rushingYards" to "10"),
                    ),
                ),
        )

    private fun column(
        name: String,
        displayName: String,
        shortLabel: String,
    ) = NflGameColumn(name = name, displayName = displayName, shortLabel = shortLabel)
}
