@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import net.montycasa.roux.R
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.NflGameClub
import net.montycasa.roux.domain.model.NflGameDetail
import net.montycasa.roux.domain.model.NflGameStatus
import net.montycasa.roux.domain.model.NflLeaderCategory
import net.montycasa.roux.domain.model.NflPlayerId
import net.montycasa.roux.domain.model.NflPlayerTable
import net.montycasa.roux.domain.model.NflQuarterScore
import net.montycasa.roux.domain.model.NflScoringPlay
import net.montycasa.roux.domain.model.NflTeamStatComparison
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.ui.common.LoadFailure
import net.montycasa.roux.ui.common.TeamNames
import net.montycasa.roux.ui.team.kickoffLabel
import net.montycasa.roux.ui.theme.LocalRouxAccents
import java.time.ZoneId
import java.util.Locale

/**
 * Football's game page.
 *
 * It is its own page rather than hockey's with different labels: one summary endpoint carries every section, the status
 * states the final wording, and each club's overall record is printed beside its name when the feed sends one. The
 * sections appear only when their payload exists, so a scheduled game shows its hero and nothing invented beneath it.
 */
@Composable
fun NflGameScreen(
    game: Game,
    state: NflGameUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayerClick: (NflPlayerId) -> Unit = {},
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
) {
    Column(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        DetailHeader(game = game, onBack = onBack)

        val detail = state.detail.data
        if (detail == null) {
            EmptyGame(state = state, onRetry = onRetry)
        } else {
            // 0 is Game; 1 and 2 are the away and home clubs, in that order. The three are pages, so a swipe moves
            // between them the same way the pills do.
            val pager = rememberPagerState(initialPage = 0) { 3 }
            val scope = rememberCoroutineScope()
            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f).testTag("nflGame.pager"),
            ) { page ->
                // Each page keeps its own scroll offset, and carries its own copy of the hero so the top of the page
                // reads the same whichever club you land on.
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
                ) {
                    GameHero(detail = detail, game = game, zone = zone, locale = locale)
                    when (page) {
                        0 -> {
                            NflGamePage(detail = detail, state = state, onPlayerClick = onPlayerClick)
                        }

                        else -> {
                            NflClubPage(
                                club = if (page == 1) detail.away else detail.home,
                                onPlayerClick = onPlayerClick,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }

            DetailTabStrip(
                away = detail.away.team,
                home = detail.home.team,
                selected = pager.currentPage,
                onSelect = { index -> scope.launch { pager.animateScrollToPage(index) } },
            )
        }
    }
}

/** Page 0: everything the football page has always shown, with the hero drawn above it by the pager. */
@Composable
private fun NflGamePage(
    detail: NflGameDetail,
    state: NflGameUiState,
    onPlayerClick: (NflPlayerId) -> Unit,
) {
    Column(Modifier.testTag("nflGame.page.game")) {
        if (detail.away.quarterScores.isNotEmpty() || detail.home.quarterScores.isNotEmpty()) {
            QuarterScores(detail = detail)
        }
        if (detail.scoring.isNotEmpty()) {
            ScoringByQuarter(detail = detail)
        }
        if (detail.teamStats.isNotEmpty()) {
            TeamStats(detail = detail)
        }
        if (detail.leaders.any { it.categories.isNotEmpty() }) {
            Leaders(detail = detail, onPlayerClick = onPlayerClick)
        }
        if (state.detail.freshness is Freshness.Stale) {
            Text(
                stringResource(R.string.nfl_game_stale),
                modifier = Modifier.padding(top = 8.dp).testTag("nflGame.stale"),
                style = MaterialTheme.typography.labelSmall,
                color = LocalRouxAccents.current.muted,
            )
        }
    }
}

/** One club's page: one emphasised card naming the club and holding its own player tables. */
@Composable
private fun NflClubPage(
    club: NflGameClub,
    onPlayerClick: (NflPlayerId) -> Unit,
) {
    val abbreviation = club.team.abbrev
    Column(Modifier.testTag("nflGame.page.club.$abbreviation")) {
        SectionCard(
            title = "${TeamNames.cityAndName(club.team).second} Player Stats",
            tag = "nflGame.players.$abbreviation",
            loadable = Loadable(club.playerTables, Freshness.Fresh, null),
            failureLabel = PLAYER_STATS_MISSING,
            emphasised = true,
            headerCrest = club.team,
        ) { tables ->
            if (tables.isEmpty()) {
                EmptySectionLine(PLAYER_STATS_MISSING)
            } else {
                NflPlayerTables(abbreviation = abbreviation, tables = tables, onPlayerClick = onPlayerClick)
            }
        }
    }
}

@Composable
private fun NflPlayerTables(
    abbreviation: String,
    tables: List<NflPlayerTable>,
    onPlayerClick: (NflPlayerId) -> Unit,
) {
    Column {
        tables.forEachIndexed { index, table ->
            if (index > 0) PeriodDivider(tag = "nflGame.players.$abbreviation.divider")
            NflPlayerTableBlock(abbreviation = abbreviation, table = table, onPlayerClick = onPlayerClick)
        }
    }
}

/**
 * One player-stat block: the category heading, the feed's labels, then one row per athlete.
 *
 * The table is as wide as its columns need; the sideways scroll is attached only when that width exceeds the viewport.
 * A fitting table therefore leaves horizontal drags to the pager, exactly as the football standings table does.
 */
@Composable
private fun NflPlayerTableBlock(
    abbreviation: String,
    table: NflPlayerTable,
    onPlayerClick: (NflPlayerId) -> Unit,
) {
    val heading = playerCategoryHeading(table.category)
    Column(Modifier.padding(top = 2.dp)) {
        Text(
            heading,
            modifier = Modifier.testTag("nflGame.players.$abbreviation.${table.category}.heading"),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val nameWidth = PLAYER_NAME_COLUMN
            val statWidth = PLAYER_STAT_COLUMN
            val needed = nameWidth + statWidth * table.labels.size
            val tableWidth = if (needed > maxWidth) needed else maxWidth
            val scroll = rememberScrollState()
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(if (needed > maxWidth) Modifier.horizontalScroll(scroll) else Modifier)
                    .testTag("nflGame.players.$abbreviation.${table.category}.table"),
            ) {
                Column(Modifier.width(tableWidth)) {
                    Row(
                        Modifier.width(tableWidth).height(PLAYER_HEADER_HEIGHT),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.weight(1f))
                        table.labels.forEach { label ->
                            Box(
                                Modifier.width(statWidth),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                Text(
                                    label,
                                    modifier =
                                        Modifier.testTag(
                                            "nflGame.players.$abbreviation.${table.category}.header.$label",
                                        ),
                                    textAlign = TextAlign.End,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LocalRouxAccents.current.muted,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    table.rows.forEachIndexed { index, row ->
                        val athleteId = row.athleteId
                        val action =
                            athleteId?.let { id ->
                                Modifier.clickable(role = Role.Button) { onPlayerClick(NflPlayerId(id)) }
                            } ?: Modifier
                        Row(
                            Modifier
                                .width(tableWidth)
                                .heightIn(min = PLAYER_ROW_HEIGHT)
                                .then(action)
                                .testTag("nflGame.players.$abbreviation.${table.category}.row.$index"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                row.athleteName,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                        .testTag(
                                            "nflGame.players.$abbreviation.${table.category}.row.$index.name",
                                        ),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            row.values.forEachIndexed { valueIndex, value ->
                                Box(
                                    Modifier.width(statWidth),
                                    contentAlignment = Alignment.CenterEnd,
                                ) {
                                    Text(
                                        value,
                                        modifier =
                                            Modifier.testTag(
                                                "nflGame.players.$abbreviation.${table.category}" +
                                                    ".row.$index.value.$valueIndex",
                                            ),
                                        textAlign = TextAlign.End,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The heading a club would read for a feed category: a single lowercase word is capitalised, and a camelCase name is
 * split into words with only its first word capitalised ("kickReturns" -> "Kick returns").
 */
internal fun playerCategoryHeading(category: String): String {
    val words = category.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase()
    return words.replaceFirstChar { it.uppercaseChar() }
}

private const val PLAYER_STATS_MISSING = "Player stats were not reported for this game."

@Composable
private fun EmptyGame(
    state: NflGameUiState,
    onRetry: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        if (state.refreshing) {
            Text(
                stringResource(R.string.nfl_game_loading),
                modifier = Modifier.padding(16.dp).testTag("nflGame.loading"),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            LoadFailure(
                message = stringResource(R.string.nfl_game_failed),
                onRetry = onRetry,
                retryTag = "nflGame.retry",
                tagPrefix = "nflGame",
            )
        }
    }
}

@Composable
private fun GameHero(
    detail: NflGameDetail,
    game: Game,
    zone: ZoneId,
    locale: Locale,
) {
    Column(
        Modifier
            .testTag("nflGame.hero")
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            statusText(detail.status, game, zone, locale),
            modifier = Modifier.testTag("nflGame.status"),
            style = MaterialTheme.typography.labelSmall,
            color = LocalRouxAccents.current.muted,
        )
        Spacer(Modifier.height(10.dp))
        ClubScoreLine(club = detail.away, fallback = game.awayScore, side = "away")
        Spacer(Modifier.height(6.dp))
        ClubScoreLine(club = detail.home, fallback = game.homeScore, side = "home")
    }
}

@Composable
private fun ClubScoreLine(
    club: NflGameClub,
    fallback: Int?,
    side: String,
) {
    val score = club.score ?: fallback
    val record = club.record
    // Hockey's hero splits the place from the club's own name: the place is a small label above the row, so the
    // nickname has the line to itself. Football's feed states both, and the naming helper takes the place off the
    // feed's full name rather than letting a hockey table answer for a football club.
    val (city, name) = TeamNames.cityAndName(club.team)
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("nflGame.hero.$side.club")
            .padding(vertical = 4.dp),
    ) {
        if (city != null) {
            // Indented past the crest so the place sits over the club name rather than at the card's edge, exactly
            // as hockey's hero does.
            Text(
                city.uppercase(),
                modifier = Modifier.padding(start = HERO_CREST + 12.dp).testTag("nflGame.hero.$side.city"),
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 0.6.sp,
                color = LocalRouxAccents.current.muted,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.testTag("nflGame.hero.$side.crest")) {
                TeamLogo(team = club.team, crestSize = HERO_CREST, imageTag = "nflGame.logo.$side")
            }
            Spacer(Modifier.width(12.dp))
            Text(
                name,
                modifier = Modifier.testTag("nflGame.hero.$side.name"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            if (record != null) {
                // Beside the name, not at the far edge: the spacer after it is what carries the score to the trailing
                // edge, so a record never reads as a detached column.
                Text(
                    record,
                    modifier = Modifier.padding(start = 8.dp).testTag("nflGame.hero.$side.record"),
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalRouxAccents.current.muted,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            if (score != null) {
                Text(
                    score.toString(),
                    modifier = Modifier.testTag("nflGame.hero.$side.score"),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * The hero's one line: the feed's final wording, the live quarter and clock, or the kickoff. Formatting the kickoff
 * needs the reader's zone and locale, which is why it lives here rather than in `:domain`.
 */
@Composable
private fun statusText(
    status: NflGameStatus,
    game: Game,
    zone: ZoneId,
    locale: Locale,
): String =
    when (status) {
        is NflGameStatus.Final -> {
            status.detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.nfl_game_status_final)
        }

        is NflGameStatus.Live -> {
            val period = status.period?.takeIf { it > 0 }?.let { quarterLabel(it) }
            val clock = status.clock
            when {
                period == null -> status.detail?.takeIf { it.isNotBlank() } ?: stringResource(R.string.nfl_game_status_live)
                clock.isNullOrBlank() -> period
                else -> stringResource(R.string.nfl_game_live_with_clock, period, clock)
            }
        }

        is NflGameStatus.Scheduled -> {
            (status.startTimeUtc ?: game.startTimeUtc)?.let { kickoffLabel(it, zone, locale) }
                ?: status.detail?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.nfl_game_status_scheduled)
        }

        is NflGameStatus.Unknown -> {
            status.detail.orEmpty()
        }
    }

/**
 * The game's points as a grid: one column per regulation quarter, an overtime column only when the game had one, then
 * the published total.
 *
 * This is hockey's [PeriodGrid] shape, copied for the quarter set football uses: the shared grid treats its fourth
 * column as overtime, which is true for a hockey period list but would label football's Q4 as OT. Hockey's drawing is
 * not edited for that difference.
 */
@Composable
private fun QuarterScores(detail: NflGameDetail) {
    val labels = quarterLabels(detail)
    GameSection(
        title = stringResource(R.string.nfl_game_scoring_title),
        tag = "nflGame.section.quarter",
    ) {
        Column(Modifier.testTag("nflGame.quarter.table")) {
            Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(PERIOD_CREST + 6.dp))
                Spacer(Modifier.weight(1f).padding(end = 8.dp))
                labels.forEach { label -> QuarterCell(label, header = true, tag = "nflGame.quarter.header.$label") }
                QuarterCell("T", header = true, tag = "nflGame.quarter.header.T")
            }
            QuarterRow(
                club = detail.away,
                labels = labels,
                values = quarterValues(detail.away.quarterScores, labels),
            )
            QuarterRow(
                club = detail.home,
                labels = labels,
                values = quarterValues(detail.home.quarterScores, labels),
            )
        }
    }
}

@Composable
private fun QuarterRow(
    club: NflGameClub,
    labels: List<String>,
    values: List<Int?>,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.testTag("nflGame.quarter.crest.${club.team.abbrev}")) {
            TeamLogo(
                team = club.team,
                crestSize = PERIOD_CREST,
                imageTag = "nflGame.logo.quarter.${club.team.abbrev}",
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            TeamNames.cityAndName(club.team).second,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        labels.forEachIndexed { index, label ->
            QuarterCell(
                text = values.getOrNull(index)?.toString() ?: "—",
                tag = "nflGame.quarter.${club.team.abbrev}.$label",
            )
        }
        QuarterCell(club.score?.toString() ?: "—", tag = "nflGame.quarter.${club.team.abbrev}.T")
    }
}

@Composable
private fun QuarterCell(
    text: String,
    header: Boolean = false,
    tag: String,
) {
    Text(
        text,
        modifier = Modifier.width(QUARTER_COLUMN).testTag(tag),
        textAlign = TextAlign.Center,
        style = if (header) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium,
        color = if (header) LocalRouxAccents.current.muted else MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * The columns a football scoreline needs. Regulation always has four; a fifth entry is overtime, and every late period
 * shares the single `OT` column the way hockey's summaries do.
 */
private fun quarterLabels(detail: NflGameDetail): List<String> {
    val hasOvertime = (detail.away.quarterScores + detail.home.quarterScores).any { it.period > REGULATION_QUARTERS }
    return (1..REGULATION_QUARTERS).map { it.toString() } + if (hasOvertime) listOf("OT") else emptyList()
}

private fun quarterValues(
    scores: List<NflQuarterScore>,
    labels: List<String>,
): List<Int?> =
    labels.map { label ->
        if (label == "OT") {
            scores
                .filter { it.period > REGULATION_QUARTERS }
                .mapNotNull { it.points }
                .takeIf { it.isNotEmpty() }
                ?.sum()
        } else {
            scores.firstOrNull { it.period == label.toInt() }?.points
        }
    }

@Composable
private fun ScoringByQuarter(detail: NflGameDetail) {
    GameSection(
        title = stringResource(R.string.nfl_game_scoring_summary_title),
        tag = "nflGame.section.scoring",
    ) {
        detail.scoring.forEachIndexed { index, quarter ->
            if (index > 0) {
                Spacer(Modifier.height(8.dp))
            }
            Text(
                quarterLabel(quarter.number),
                modifier = Modifier.padding(top = 2.dp).testTag("nflGame.scoring.quarter.${quarter.number}"),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            quarter.plays.forEachIndexed { playIndex, play ->
                ScoringRow(
                    play = play,
                    quarter = quarter.number,
                    index = playIndex,
                    away = detail.away.team,
                    home = detail.home.team,
                )
            }
        }
    }
}

/**
 * A play row: the scoring club's crest, then the clock and sentence, with the running score at the trailing edge. The
 * club is introduced by its crest here; no abbreviation is printed in this card.
 */
@Composable
private fun ScoringRow(
    play: NflScoringPlay,
    quarter: Int,
    index: Int,
    away: TeamRef,
    home: TeamRef,
) {
    val tag = "nflGame.scoring.$quarter.$index"
    val scoringTeam = if (play.isHome) home else away
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag(tag),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .size(ROW_CREST)
                .testTag("$tag.crest.${scoringTeam.abbrev}"),
        ) {
            TeamLogo(
                team = scoringTeam,
                crestSize = ROW_CREST,
                imageTag = "nflGame.logo.scoring.$quarter.$index.${scoringTeam.abbrev}",
            )
        }
        Spacer(Modifier.width(CREST_GAP))
        Column(Modifier.weight(1f)) {
            Text(
                play.clock,
                modifier = Modifier.fillMaxWidth().testTag("$tag.clock"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            Text(
                play.text,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                        .testTag("$tag.text"),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            runningScore(play),
            modifier = Modifier.padding(start = 8.dp).testTag("$tag.score"),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun runningScore(play: NflScoringPlay): String {
    val away = play.awayScore?.toString().orEmpty()
    val home = play.homeScore?.toString().orEmpty()
    return stringResource(R.string.nfl_game_play_score, away, home)
}

@Composable
private fun TeamStats(detail: NflGameDetail) {
    GameSection(
        title = stringResource(R.string.nfl_game_stats_title),
        tag = "nflGame.section.stats",
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                detail.away.team.abbrev,
                modifier = Modifier.width(STAT_WIDTH).testTag("nflGame.stats.away"),
                style = MaterialTheme.typography.labelSmall,
                color = LocalRouxAccents.current.muted,
            )
            Spacer(Modifier.weight(1f))
            Text(
                detail.home.team.abbrev,
                modifier = Modifier.width(STAT_WIDTH).testTag("nflGame.stats.home"),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.labelSmall,
                color = LocalRouxAccents.current.muted,
            )
        }
        detail.teamStats.forEach { stat -> TeamStatRow(stat) }
    }
}

@Composable
private fun TeamStatRow(stat: NflTeamStatComparison) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .testTag("nflGame.stat.${stat.name}"),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stat.away.orEmpty(),
                modifier = Modifier.width(STAT_WIDTH).testTag("nflGame.stat.${stat.name}.away"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                statLabel(stat.name),
                modifier = Modifier.weight(1f).testTag("nflGame.stat.${stat.name}.label"),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall,
                color = LocalRouxAccents.current.muted,
            )
            Text(
                stat.home.orEmpty(),
                modifier = Modifier.width(STAT_WIDTH).testTag("nflGame.stat.${stat.name}.home"),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        val awayValue = stat.awayValue
        val homeValue = stat.homeValue
        if (awayValue != null && homeValue != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .testTag("nflGame.stat.${stat.name}.bar"),
            ) {
                SplitBar(
                    awayValue = awayValue,
                    homeValue = homeValue,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun statLabel(name: String): String =
    when (name) {
        "firstDowns" -> stringResource(R.string.nfl_game_stat_first_downs)
        "totalYards" -> stringResource(R.string.nfl_game_stat_total_yards)
        "netPassingYards" -> stringResource(R.string.nfl_game_stat_passing_yards)
        "rushingYards" -> stringResource(R.string.nfl_game_stat_rushing_yards)
        "turnovers" -> stringResource(R.string.nfl_game_stat_turnovers)
        "thirdDownEff" -> stringResource(R.string.nfl_game_stat_third_down_efficiency)
        "possessionTime" -> stringResource(R.string.nfl_game_stat_time_of_possession)
        else -> name
    }

@Composable
private fun Leaders(
    detail: NflGameDetail,
    onPlayerClick: (NflPlayerId) -> Unit,
) {
    GameSection(
        title = stringResource(R.string.nfl_game_leaders_title),
        tag = "nflGame.section.leaders",
    ) {
        val clubs =
            listOf(detail.away, detail.home)
                .mapNotNull { side ->
                    detail.leaders
                        .firstOrNull { it.teamAbbrev.equals(side.team.abbrev, ignoreCase = true) }
                        ?.takeIf { it.categories.isNotEmpty() }
                        ?.let { side to it }
                }
        clubs.forEachIndexed { index, (side, club) ->
            if (index > 0) {
                Spacer(Modifier.height(8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(LEADERS_CREST).testTag("nflGame.leaders.${club.teamAbbrev}.crest")) {
                    TeamLogo(
                        team = side.team,
                        crestSize = LEADERS_CREST,
                        imageTag = "nflGame.logo.leaders.${club.teamAbbrev}",
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    TeamNames.cityAndName(side.team).second,
                    modifier = Modifier.testTag("nflGame.leaders.${club.teamAbbrev}.club"),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            club.categories.forEach { category -> LeaderLine(club.teamAbbrev, category, onPlayerClick) }
        }
    }
}

@Composable
private fun LeaderLine(
    abbrev: String,
    category: NflLeaderCategory,
    onPlayerClick: (NflPlayerId) -> Unit,
) {
    val leader = category.leaders.firstOrNull() ?: return
    val playerId = leader.athleteId?.takeIf { it.isNotBlank() }?.let(::NflPlayerId)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .then(
                if (playerId != null) {
                    Modifier.clickable(role = Role.Button) { onPlayerClick(playerId) }
                } else {
                    Modifier
                },
            ).testTag("nflGame.leaders.$abbrev.${category.name}"),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            category.displayName,
            modifier = Modifier.width(LEADER_CATEGORY_WIDTH).testTag("nflGame.leaders.$abbrev.${category.name}.category"),
            style = MaterialTheme.typography.labelSmall,
            color = LocalRouxAccents.current.muted,
        )
        Text(
            stringResource(R.string.nfl_game_leader_line, leader.athleteName, leader.displayValue),
            modifier = Modifier.weight(1f).testTag("nflGame.leaders.$abbrev.${category.name}.line"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun GameSection(
    title: String,
    tag: String,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(14.dp)
            .testTag(tag),
    ) {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun quarterLabel(number: Int): String =
    when {
        number in 1..REGULATION_QUARTERS -> stringResource(R.string.nfl_game_quarter, number)
        number == OVERTIME -> stringResource(R.string.nfl_game_overtime)
        else -> stringResource(R.string.nfl_game_overtime_numbered, number - REGULATION_QUARTERS)
    }

private const val REGULATION_QUARTERS = 4
private const val OVERTIME = 5

private val HERO_CREST = 38.dp
private val PLAYER_NAME_COLUMN = 132.dp
private val PLAYER_STAT_COLUMN = 42.dp
private val PLAYER_HEADER_HEIGHT = 22.dp
private val PLAYER_ROW_HEIGHT = 48.dp

/**
 * Hockey's grid gives each period 40 dp, which is right for at most five columns. A football scoreline has six once
 * overtime is included, and at 320 dp that budget leaves no room for the club name; 30 dp keeps both the numbers and
 * the name on the row without touching the shared grid's own constant.
 */
private val QUARTER_COLUMN = 30.dp
private val STAT_WIDTH = 46.dp
private val LEADERS_CREST = 24.dp
private val LEADER_CATEGORY_WIDTH = 96.dp
