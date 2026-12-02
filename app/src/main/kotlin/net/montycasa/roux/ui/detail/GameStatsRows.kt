@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameRightRail
import net.montycasa.roux.ui.theme.LocalRouxAccents
import kotlin.math.roundToInt

/** One comparison row, already formatted for display, with the numbers its bar is drawn from. */
internal data class StatRow(
    val label: String,
    val awayText: String,
    val homeText: String,
    val awayValue: Int,
    val homeValue: Int,
)

/**
 * One comparison row for the shared card, with the magnitudes its bar is drawn from.
 *
 * [awayValue] and [homeValue] are null together when the two numbers cannot be weighed against each other - a `8-17`
 * or a `31:35` prints as stated and draws no bar, because a bar would claim a share the number does not have. [tag] lets
 * a sport name its own rows for tests without the card knowing which sport drew it.
 */
internal data class ComparisonRow(
    val label: String,
    val awayText: String,
    val homeText: String,
    val awayValue: Double? = null,
    val homeValue: Double? = null,
    val tag: String? = null,
)

/** The league's category codes, in the order the design shows them. */
private val TEAM_STAT_LABELS =
    linkedMapOf(
        "sog" to "Shots",
        "faceoffWinningPctg" to "Faceoffs",
        "powerPlay" to "Power play",
        "pim" to "Penalty minutes",
        "hits" to "Hits",
        "blockedShots" to "Blocked shots",
        "giveaways" to "Giveaways",
        "takeaways" to "Takeaways",
    )

@Composable
internal fun GameStatsRows(
    game: Game,
    rail: GameRightRail,
) {
    ComparisonRows(
        awayAbbrev = game.away.abbrev,
        homeAbbrev = game.home.abbrev,
        rows = rail.comparisonRows().map { it.asComparisonRow() },
        awayTag = "detail.stats.away",
        homeTag = "detail.stats.home",
    )
}

/**
 * The one comparison card both sports draw: the club over its own numbers, a label between them, and a bar per row.
 *
 * Hockey's version is the reference; football had a second implementation of the same card with its own column width
 * and its own bar call, which is how two sports end up disagreeing about a card that is meant to look the same.
 */
@Composable
internal fun ComparisonRows(
    awayAbbrev: String,
    homeAbbrev: String,
    rows: List<ComparisonRow>,
    awayTag: String,
    homeTag: String,
) {
    Column {
        // The numbers below are meaningless without the club they belong to, so each 46 dp column is named over its
        // own values. The abbreviations stay muted and small: the numbers remain the loudest thing in a row.
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                awayAbbrev.uppercase(),
                modifier =
                    Modifier
                        .width(STAT_COLUMN)
                        .testTag(awayTag),
                style = MaterialTheme.typography.labelSmall,
                color = LocalRouxAccents.current.muted,
            )
            Spacer(Modifier.weight(1f))
            Text(
                homeAbbrev.uppercase(),
                modifier =
                    Modifier
                        .width(STAT_COLUMN)
                        .testTag(homeTag),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.labelSmall,
                color = LocalRouxAccents.current.muted,
            )
        }
        rows.forEach { row ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    row.awayText,
                    modifier =
                        Modifier
                            .width(STAT_COLUMN)
                            .then(row.tag?.let { Modifier.testTag("$it.away") } ?: Modifier),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    row.label.uppercase(),
                    modifier =
                        Modifier
                            .weight(1f)
                            .then(row.tag?.let { Modifier.testTag("$it.label") } ?: Modifier),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = LocalRouxAccents.current.muted,
                )
                Text(
                    row.homeText,
                    modifier =
                        Modifier
                            .width(STAT_COLUMN)
                            .then(row.tag?.let { Modifier.testTag("$it.home") } ?: Modifier),
                    textAlign = TextAlign.End,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            val awayValue = row.awayValue
            val homeValue = row.homeValue
            if (awayValue != null && homeValue != null) {
                SplitBar(
                    awayValue = awayValue,
                    homeValue = homeValue,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .then(row.tag?.let { Modifier.testTag("$it.bar") } ?: Modifier),
                )
            }
        }
    }
}

/**
 * The rail's own rows, ordered, with the duplicate notations folded away.
 *
 * The payload sends ten rows, and two of them are the same fact in another notation: `faceoffWins` repeats
 * `faceoffWinningPctg`, and `powerPlayPctg` repeats `powerPlay`. Drawing both would be two bars for one stat.
 *
 * Values arrive as integers, fractions of one, or `made/chances` strings depending on the row, so each is parsed as the
 * kind of number it is. A blanket integer coercion is what turned 0.56 into 56% of a bar, and turned `28/50` into
 * nothing at all.
 */
internal fun StatRow.asComparisonRow(): ComparisonRow =
    ComparisonRow(
        label = label,
        awayText = awayText,
        homeText = homeText,
        awayValue = awayValue.toDouble(),
        homeValue = homeValue.toDouble(),
    )

/** The width of one club's numbers, the same on both sides because the two numbers are the thing being compared. */
private val STAT_COLUMN = 46.dp

internal fun GameRightRail.comparisonRows(): List<StatRow> {
    val byCategory = teamStats.associateBy { it.label }
    return buildList {
        shots?.let {
            add(StatRow("Shots", it.awayShots.toString(), it.homeShots.toString(), it.awayShots, it.homeShots))
        }
        powerPlay?.let {
            add(
                StatRow(
                    label = "Power play",
                    awayText = "${it.awayGoals}/${it.awayChances}",
                    homeText = "${it.homeGoals}/${it.homeChances}",
                    awayValue = it.awayGoals,
                    homeValue = it.homeGoals,
                ),
            )
        }
        TEAM_STAT_LABELS.forEach { (category, label) ->
            // Shots and the power play already came from their typed rows above.
            if (category == "sog" || category == "powerPlay") return@forEach
            val stat = byCategory[category] ?: return@forEach
            val away = parseStatValue(category, stat.away) ?: return@forEach
            val home = parseStatValue(category, stat.home) ?: return@forEach
            add(
                StatRow(
                    label = label,
                    awayText = formatStatText(category, stat.away, away),
                    homeText = formatStatText(category, stat.home, home),
                    awayValue = away,
                    homeValue = home,
                ),
            )
        }
    }
}

/** The number the bar is drawn from: a fraction of one as whole percent, a fraction as its numerator, else the value. */
private fun parseStatValue(
    category: String,
    raw: String,
): Int? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    return when {
        category == "faceoffWinningPctg" -> text.toDoubleOrNull()?.let { (it * 100).roundToInt() }
        text.contains('/') -> text.substringBefore('/').trim().toIntOrNull()
        else -> text.toIntOrNull() ?: text.toDoubleOrNull()?.roundToInt()
    }
}

private fun formatStatText(
    category: String,
    raw: String,
    value: Int,
): String {
    val text = raw.trim()
    return when {
        category == "faceoffWinningPctg" -> "$value%"
        text.contains('/') -> text
        else -> value.toString()
    }
}

/** The narrowest either half of a comparison bar may be, so a zero never reads as a finished full-width bar. */
internal const val MIN_BAR_SIDE_DP = 13f

/**
 * The two halves of a comparison bar, as fractions of the track.
 *
 * Split by share of the total, then floored at [minSideDp] a side - the floor is what stops a 1-0 from drawing as a
 * solid bar. Both zero means nothing to divide: the caller draws the empty track and no fill, rather than inventing
 * 50/50.
 */
internal fun barShares(
    awayValue: Int,
    homeValue: Int,
    trackDp: Float,
    minSideDp: Float = MIN_BAR_SIDE_DP,
): Pair<Float, Float> = barShares(awayValue.toDouble(), homeValue.toDouble(), trackDp, minSideDp)

/** The same split for values that are not whole numbers, such as a goals-against average. */
internal fun barShares(
    awayValue: Double,
    homeValue: Double,
    trackDp: Float,
    minSideDp: Float = MIN_BAR_SIDE_DP,
): Pair<Float, Float> {
    if (awayValue <= 0.0 && homeValue <= 0.0) return 0f to 0f
    if (trackDp <= 0f) return 0f to 0f
    val awayPart = awayValue.coerceAtLeast(0.0).toFloat()
    val homePart = homeValue.coerceAtLeast(0.0).toFloat()
    val total = awayPart + homePart
    var away = awayPart / total * trackDp
    var home = homePart / total * trackDp
    val floor = minOf(minSideDp, trackDp / 2f)
    if (away < floor) {
        away = floor
        home = trackDp - away
    }
    if (home < floor) {
        home = floor
        away = trackDp - home
    }
    return (away / trackDp) to (home / trackDp)
}

@Composable
internal fun SplitBar(
    awayValue: Double,
    homeValue: Double,
    modifier: Modifier = Modifier,
) {
    val accents = LocalRouxAccents.current
    val track = accents.muted.copy(alpha = 0.28f)
    BoxWithConstraints(
        modifier
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(track)
            .clearAndSetSemantics { },
    ) {
        val (awayShare, homeShare) = barShares(awayValue, homeValue, maxWidth.value)
        if (awayShare > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(awayShare)
                    .height(6.dp)
                    .background(accents.fill),
            )
        }
        if (homeShare > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(homeShare)
                    .height(6.dp)
                    .align(Alignment.CenterEnd)
                    .background(accents.muted),
            )
        }
    }
}
