@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.montycasa.roux.R
import net.montycasa.roux.ui.theme.Roux

/** The value column. A caller's header uses the same width, so a row and its column heading cannot drift apart. */
internal val METRIC_VALUE_WIDTH = 72.dp

/** The rank column, aligned with [METRIC_VALUE_WIDTH]'s header in the same way. */
internal val METRIC_RANK_WIDTH = 72.dp

private val BAR_HEIGHT = 4.dp

/**
 * One ranked metric: its label, the club's value, the rank and a bar for the club's share of the league.
 *
 * This is hockey's row, extracted because football's ranks are the same shape. The drawing is unchanged - the
 * label takes the row, the value and rank sit in their fixed columns, and a rank with no fraction draws no bar -
 * so hockey's goldens are the proof the move did not move a pixel.
 *
 * [tagPrefix] names the row and [tagKey] keeps each metric's tags apart when a screen has several rows. The label
 * deliberately carries one tag for the whole column (`"$tagPrefix.label"`), because hockey's tests count labels
 * across rows; every other element is `"$tagPrefix.<kind>.<key>"`. With no [tagKey] the kind alone is enough.
 *
 * The rank cell is the spoken row: a bare "7th" would not say which metric or out of how many clubs, so its
 * content description carries the label, the value and the whole rank. The bar is decoration and says nothing.
 */
@Composable
internal fun MetricRankRow(
    label: String,
    value: String,
    rank: Int?,
    clubCount: Int,
    barFraction: Float?,
    tagPrefix: String,
    tagKey: String? = null,
) {
    val spoken =
        if (rank == null) {
            stringResource(R.string.team_stats_rank_missing, label)
        } else {
            stringResource(R.string.team_stats_rank_spoken, label, value, ordinal(rank), clubCount)
        }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag(tagged(tagPrefix, "row", tagKey)),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                modifier = Modifier.weight(1f).testTag("$tagPrefix.label"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                value,
                modifier = Modifier.width(METRIC_VALUE_WIDTH).testTag(tagged(tagPrefix, "value", tagKey)),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.End,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                rank?.let { ordinal(it) } ?: "—",
                modifier =
                    Modifier
                        .width(METRIC_RANK_WIDTH)
                        .semantics { contentDescription = spoken }
                        .testTag(tagged(tagPrefix, "rank", tagKey)),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.End,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // A club with no rank for this metric has no share of the league to show, so its row draws no bar.
        barFraction?.let { fraction ->
            Spacer(Modifier.height(4.dp))
            RankBar(fraction, tagged(tagPrefix, "bar", tagKey), tagged(tagPrefix, "barFill", tagKey))
        }
    }
}

/**
 * A rank as the reader says it: `1st`, `2nd`, `3rd`, `4th`, and `11th`–`13th` rather than `11st`.
 *
 * A rank of zero means the feed did not place the club, so the row says nothing rather than "0th".
 */
internal fun ordinal(rank: Int): String {
    if (rank <= 0) return "–"
    val suffix =
        when {
            rank % 100 in 11..13 -> "th"
            rank % 10 == 1 -> "st"
            rank % 10 == 2 -> "nd"
            rank % 10 == 3 -> "rd"
            else -> "th"
        }
    return "$rank$suffix"
}

private fun tagged(
    prefix: String,
    kind: String,
    key: String?,
): String = if (key == null) "$prefix.$kind" else "$prefix.$kind.$key"

/**
 * The rank as a bar: a track the width of the row, filled to the club's share of the league. Rank 1 fills the track,
 * and the last place fills `1 / clubCount` of it.
 */
@Composable
private fun RankBar(
    fraction: Float,
    trackTag: String,
    fillTag: String,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(BAR_HEIGHT)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.outlineVariant)
            .testTag(trackTag),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .background(Roux.accents.signature)
                .testTag(fillTag),
        )
    }
}
