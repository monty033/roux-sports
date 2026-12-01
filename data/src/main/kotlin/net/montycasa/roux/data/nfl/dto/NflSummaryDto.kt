package net.montycasa.roux.data.nfl.dto

import kotlinx.serialization.Serializable

/**
 * ESPN's NFL game summary. Only the fields this stage reads are described; `ignoreUnknownKeys` lets the rest pass
 * through, including the payloads' large drives, odds, injuries and win-probability blocks.
 */
@Serializable
data class NflSummaryDto(
    val header: NflSummaryHeaderDto? = null,
    val scoringPlays: List<NflScoringPlayDto>? = null,
    val boxscore: NflBoxscoreDto? = null,
    val leaders: List<NflLeadersTeamDto>? = null,
    val gameInfo: NflGameInfoDto? = null,
    val broadcasts: List<NflSummaryBroadcastDto>? = null,
)

/**
 * Where the game was played. The venue's own name is `fullName` and the place is nested under `address`, so a stadium
 * reads as "Ford Field · Detroit" rather than as the bare building.
 */
@Serializable
data class NflGameInfoDto(
    val venue: NflVenueDto? = null,
    val attendance: Int? = null,
)

@Serializable
data class NflVenueDto(
    val fullName: String? = null,
    val address: NflVenueAddressDto? = null,
)

@Serializable
data class NflVenueAddressDto(
    val city: String? = null,
)

/**
 * Who carried the game. The summary sends this as a top-level list and only while the game is still ahead of the
 * reader - a finished game's list is empty, which is why the card hides rather than saying "not available".
 *
 * The network's name lives in `media.shortName` (or `station`); `market.type` says whether it was national.
 */
@Serializable
data class NflSummaryBroadcastDto(
    val station: String? = null,
    val media: NflSummaryBroadcastMediaDto? = null,
    val market: NflSummaryBroadcastMarketDto? = null,
)

@Serializable
data class NflSummaryBroadcastMediaDto(
    val shortName: String? = null,
    val name: String? = null,
)

@Serializable
data class NflSummaryBroadcastMarketDto(
    val type: String? = null,
)

@Serializable
data class NflSummaryHeaderDto(
    val competitions: List<NflSummaryCompetitionDto>? = null,
)

/** The summary competition carries the date and status at this level, unlike a scoreboard event's competition. */
@Serializable
data class NflSummaryCompetitionDto(
    val date: String? = null,
    val status: NflStatusDto? = null,
    val competitors: List<NflCompetitorDto>? = null,
)

/**
 * One scoring play. `period` is an object (`{ "number": 1 }`), not a number, which is why it gets its own type.
 * Scores here are JSON numbers, unlike the competitor's string score.
 */
@Serializable
data class NflScoringPlayDto(
    val id: String? = null,
    val text: String? = null,
    val awayScore: Int? = null,
    val homeScore: Int? = null,
    val period: NflScoringPeriodDto? = null,
    val clock: NflScoringClockDto? = null,
    val team: NflTeamDto? = null,
)

@Serializable
data class NflScoringPeriodDto(
    val number: Int? = null,
)

@Serializable
data class NflScoringClockDto(
    val displayValue: String? = null,
)

@Serializable
data class NflBoxscoreDto(
    val teams: List<NflBoxscoreTeamDto>? = null,
    val players: List<NflBoxscorePlayerTeamDto>? = null,
)

/** One club's player-stat block in the boxscore, in the feed's category order. */
@Serializable
data class NflBoxscorePlayerTeamDto(
    val team: NflTeamDto? = null,
    val statistics: List<NflPlayerStatisticsDto>? = null,
)

/** One player-stat category: its feed name, its column headings, and its athlete lines. */
@Serializable
data class NflPlayerStatisticsDto(
    val name: String? = null,
    val labels: List<String>? = null,
    val athletes: List<NflBoxscoreAthleteDto>? = null,
)

/** One athlete line in a player-stat category. `stats` is positional against the category's labels. */
@Serializable
data class NflBoxscoreAthleteDto(
    val athlete: NflLeaderAthleteDto? = null,
    val stats: List<String>? = null,
)

@Serializable
data class NflBoxscoreTeamDto(
    val team: NflTeamDto? = null,
    val homeAway: String? = null,
    val statistics: List<NflBoxscoreStatDto>? = null,
)

/**
 * One team statistic. `displayValue` is what the page prints; `value` is the numeric form the comparison bar is drawn
 * from. The feed mixes numbers and `"-"` in `value`, so the serializer turns anything non-numeric into null.
 */
@Serializable
data class NflBoxscoreStatDto(
    val name: String? = null,
    val displayValue: String? = null,
    val label: String? = null,
    @Serializable(with = NflOptionalDoubleSerializer::class)
    val value: Double? = null,
)

@Serializable
data class NflLeadersTeamDto(
    val team: NflTeamDto? = null,
    val leaders: List<NflLeaderCategoryDto>? = null,
)

@Serializable
data class NflLeaderCategoryDto(
    val name: String? = null,
    val displayName: String? = null,
    val leaders: List<NflLeaderDto>? = null,
)

@Serializable
data class NflLeaderDto(
    val displayValue: String? = null,
    val athlete: NflLeaderAthleteDto? = null,
)

@Serializable
data class NflLeaderAthleteDto(
    val id: String? = null,
    val displayName: String? = null,
    /** The feed's own abbreviated form ("T. Shough") where it states one; hockey's feed always does. */
    val shortName: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val headshot: NflLeaderHeadshotDto? = null,
)

@Serializable
data class NflLeaderHeadshotDto(
    val href: String? = null,
)
