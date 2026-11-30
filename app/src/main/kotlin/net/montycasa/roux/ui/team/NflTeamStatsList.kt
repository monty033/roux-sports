@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.team

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.montycasa.roux.R
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.NflStatCategory
import net.montycasa.roux.domain.model.NflStatLine
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.policy.NflLeagueRanking
import net.montycasa.roux.ui.common.LoadFailure

/**
 * The value column. Every figure the feed states is at most eight characters (`63-1,668`), so this holds the widest one
 * and leaves the label the rest of the row.
 */
private val VALUE_WIDTH = 64.dp

/**
 * The Team Stats tab: the club's league ranks above its season values, one card per category, in the feed's own order.
 *
 * The ranks card is drawn only when [ranking] is non-null: it comes from the standings, which are their own request,
 * so a statistics failure below it cannot take it away and a standings failure above it cannot take the categories
 * away. Nothing about the categories is typed here - the headings and the labels are the feed's `displayName` values,
 * and the value is its `displayValue`, the only value every stat line carries.
 *
 * One stat is one line. The feed also states a per-game figure for some stats, but it states those stats themselves
 * ("Net Passing Yards Per Game" is a row of its own), so drawing the second figure under the total made the tab a ragged
 * mix of one- and two-line rows without adding anything the reader could not already see. The season total is the page;
 * per-game derivations are the feed's redundancy, not a column here.
 */
@Composable
internal fun NflTeamStatsList(
    statistics: NflTeamStatistics?,
    isLoading: Boolean,
    error: LoadError?,
    ranking: NflLeagueRanking?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.testTag("nflTeam.stats"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "title") {
            Text(
                stringResource(R.string.team_tab_team_stats).uppercase(),
                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp).testTag("nflTeam.statsTitle"),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // The ranks come from the standings, so they draw whenever that answer arrived, whether or not the
        // statistics card below did. With no ranking there is no item at all: no empty card and no gap.
        if (ranking != null) {
            item(key = "ranks") {
                NflRanksCard(ranking)
            }
        }
        when {
            statistics != null -> {
                items(statistics.categories, key = { it.name }) { category ->
                    CategoryCard(category)
                }
            }

            error != null -> {
                item(key = "failure") {
                    LoadFailure(
                        message = stringResource(R.string.nfl_team_stats_failed),
                        onRetry = onRetry,
                        retryTag = "nflTeam.statsRetry",
                        tagPrefix = "nflTeam.stats",
                    )
                }
            }

            isLoading -> {
                item(key = "loading") {
                    Text(
                        text = stringResource(R.string.nfl_team_stats_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp).testTag("nflTeam.statsLoading"),
                    )
                }
            }

            else -> {
                item(key = "failure") {
                    LoadFailure(
                        message = stringResource(R.string.nfl_team_stats_failed),
                        onRetry = onRetry,
                        retryTag = "nflTeam.statsRetry",
                        tagPrefix = "nflTeam.stats",
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryCard(category: NflStatCategory) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("nflTeam.statsCategory.${category.name}"),
    ) {
        Text(
            text = category.displayName,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        HorizontalDivider(
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f),
        )
        category.stats.forEach { line -> StatRow(category, line) }
    }
}

/** One stat, one line: the label takes the row and the figure sits in the value column. */
@Composable
private fun StatRow(
    category: NflStatCategory,
    line: NflStatLine,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp)
                .padding(vertical = 4.dp)
                .testTag("nflTeam.statsRow.${category.name}.${line.abbreviation}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = line.label,
            modifier = Modifier.weight(1f).testTag("nflTeam.statsLabel.${category.name}.${line.abbreviation}"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = line.value,
            modifier =
                Modifier
                    .width(VALUE_WIDTH)
                    .testTag("nflTeam.statsValue.${category.name}.${line.abbreviation}"),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
