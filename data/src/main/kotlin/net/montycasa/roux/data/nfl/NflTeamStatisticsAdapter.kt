package net.montycasa.roux.data.nfl

import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.data.nfl.dto.NflStatCategoryDto
import net.montycasa.roux.data.nfl.dto.NflStatEntryDto
import net.montycasa.roux.data.nfl.dto.NflStatisticsTeamDto
import net.montycasa.roux.data.nfl.dto.NflTeamStatisticsDto
import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflStatCategory
import net.montycasa.roux.domain.model.NflStatLine
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef

/**
 * Turns ESPN's NFL club statistics into the Team Stats tab's categories.
 *
 * Three rules come from what the captures state:
 *
 * - **The feed's order is the tab's order.** Categories and stats are kept exactly as they arrive; there is no
 *   hand-written list of what a football club's statistics are.
 * - **`displayValue` is the value.** Eleven of the 167 captured entries are compounds such as `205-324` with no numeric
 *   `value`; the display text is the only value every entry carries, so it is the one rendered.
 * - **Silence is dropped, not drawn.** A stat with a blank `displayValue` is not a row, and a category left with no
 *   rows is not a heading. A reply with no usable category at all is a failure, never an empty card.
 */
internal object NflTeamStatisticsAdapter {
    private val feedJson =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    fun parse(json: String): ParseResult<NflTeamStatistics> {
        val payload =
            try {
                feedJson.decodeFromString<NflTeamStatisticsDto>(json)
            } catch (exception: SerializationException) {
                return ParseResult.Failure("NFL statistics decoding failed: ${exception.message}")
            }

        val team = payload.team?.toRef() ?: return ParseResult.Failure("NFL statistics mapping failed: no club")
        // The reader asked for `requestedSeason`; `season` is the fallback only when the feed omits that echo.
        val seasonLabel =
            payload.requestedSeason
                ?.displayName
                ?.takeIf { it.isNotBlank() }
                ?: payload.season?.displayName?.takeIf { it.isNotBlank() }
        val categories =
            payload.results
                ?.stats
                ?.categories
                .orEmpty()
                .mapNotNull { it.toCategory() }
        if (categories.isEmpty()) {
            return ParseResult.Failure("NFL statistics mapping failed: no usable categories", emptyPayload = true)
        }
        return ParseResult.Success(
            NflTeamStatistics(
                team = team,
                seasonLabel = seasonLabel?.trim(),
                categories = categories,
            ),
        )
    }

    private fun NflStatisticsTeamDto.toRef(): TeamRef? {
        val abbreviation = abbreviation?.takeIf { it.isNotBlank() } ?: return null
        return TeamRef(
            key = TeamKey(League.NFL, abbreviation),
            name = displayName?.takeIf { it.isNotBlank() },
            shortName = (nickname ?: name ?: shortDisplayName)?.takeIf { it.isNotBlank() },
            logoUrl = logo?.takeIf { it.isOnArtworkHost() },
        )
    }

    private fun NflStatCategoryDto.toCategory(): NflStatCategory? {
        val name = name?.takeIf { it.isNotBlank() } ?: return null
        val displayName = displayName?.takeIf { it.isNotBlank() } ?: name
        val stats = stats.orEmpty().mapNotNull { it.toLine() }
        if (stats.isEmpty()) return null
        return NflStatCategory(name = name, displayName = displayName, stats = stats)
    }

    private fun NflStatEntryDto.toLine(): NflStatLine? {
        val label = displayName?.takeIf { it.isNotBlank() } ?: return null
        // A blank display value is not a row. It is not a dash, and it is not zero.
        val value = displayValue?.takeIf { it.isNotBlank() } ?: return null
        return NflStatLine(
            label = label,
            abbreviation = abbreviation?.trim().orEmpty(),
            value = value,
            perGameValue = perGameDisplayValue?.takeIf { it.isNotBlank() },
        )
    }

    private fun String.isOnArtworkHost(): Boolean =
        try {
            val url = Url(this)
            url.protocol == URLProtocol.HTTPS && url.host == EspnHttpClientFactory.LOGO_HOST
        } catch (_: IllegalArgumentException) {
            false
        }
}
