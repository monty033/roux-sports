package net.montycasa.roux.data.nfl.dto

import kotlinx.serialization.Serializable

/**
 * ESPN's NFL club statistics: `/apis/site/v2/sports/football/nfl/teams/{abbr}/statistics`.
 *
 * The captured payload carries eleven categories and 167 stat entries under `results.stats.categories`. The same eleven
 * categories appear again under `results.opponent` as opponent-allowed values; that branch is not read here.
 *
 * Every stat's `displayValue` is a non-blank string, while its numeric `value` is absent on eleven compound entries
 * (`CMP-ATT`, `SYL`, `F-L`, `G-ATT`, …). Both optional fields therefore stay nullable: a model that requires `value`
 * would fail on real rows.
 */
@Serializable
data class NflTeamStatisticsDto(
    val season: NflStatisticsSeasonDto? = null,
    val requestedSeason: NflStatisticsSeasonDto? = null,
    val team: NflStatisticsTeamDto? = null,
    val results: NflStatisticsResultsDto? = null,
)

/** The season block, present as both `season` and `requestedSeason` in every capture. */
@Serializable
data class NflStatisticsSeasonDto(
    val year: Int? = null,
    val type: Int? = null,
    val name: String? = null,
    val displayName: String? = null,
)

/** The club whose statistics these are. */
@Serializable
data class NflStatisticsTeamDto(
    val id: String? = null,
    val abbreviation: String? = null,
    val location: String? = null,
    val name: String? = null,
    val displayName: String? = null,
    val shortDisplayName: String? = null,
    val nickname: String? = null,
    /** The feed's artwork URL; only the authorized artwork host is kept by the adapter. */
    val logo: String? = null,
)

@Serializable
data class NflStatisticsResultsDto(
    val stats: NflStatisticsSplitsDto? = null,
)

/** One split's categories. The capture has a single split, `All Splits`. */
@Serializable
data class NflStatisticsSplitsDto(
    val id: String? = null,
    val name: String? = null,
    val abbreviation: String? = null,
    val categories: List<NflStatCategoryDto>? = null,
)

/** One category of statistics, in the feed's order. */
@Serializable
data class NflStatCategoryDto(
    val name: String? = null,
    val displayName: String? = null,
    val abbreviation: String? = null,
    val stats: List<NflStatEntryDto>? = null,
)

/**
 * One stat line.
 *
 * `value` is the optional numeric form, absent on the eleven compound entries; `displayValue` is always present and is
 * what the tab renders. `perGameDisplayValue` is present on 97 of the 167 captured entries and absent on the rest.
 */
@Serializable
data class NflStatEntryDto(
    val name: String? = null,
    val displayName: String? = null,
    val shortDisplayName: String? = null,
    val description: String? = null,
    val abbreviation: String? = null,
    val displayValue: String? = null,
    val value: Double? = null,
    val perGameValue: Double? = null,
    val perGameDisplayValue: String? = null,
)
