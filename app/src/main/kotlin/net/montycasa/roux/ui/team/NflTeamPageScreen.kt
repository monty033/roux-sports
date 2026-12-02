@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.team

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.montycasa.roux.R
import net.montycasa.roux.domain.model.FootballResult
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.NflClubSchedule
import net.montycasa.roux.domain.model.NflPlayerId
import net.montycasa.roux.domain.model.NflSeasonEntry
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.model.resultFor
import net.montycasa.roux.ui.common.LoadFailure
import net.montycasa.roux.ui.common.SubNavigationRow
import net.montycasa.roux.ui.common.ordinal
import net.montycasa.roux.ui.nav.NavSwipe
import net.montycasa.roux.ui.theme.Roux
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * A football club's page.
 *
 * Football's page is its own rather than a generalisation of hockey's: hockey's ranked league table has no football
 * equivalent, so football's Team Stats tab states the club's own season values instead. It opens on the schedule, which
 * is what a reader arriving from the teams list saw before the other tabs existed; the roster and Team Stats follow
 * behind the same bottom strip.
 *
 * The three destinations are a pager, exactly like the club page's tabs, so a swipe moves one destination at a time and
 * the strip follows the drag. Each page loads its own request, so one failing does not take the others away.
 */
@Composable
fun NflTeamPageScreen(
    state: NflTeamPageUiState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = {},
    onRosterRetry: () -> Unit = {},
    onStatsRetry: () -> Unit = {},
    onPlayerClick: (NflPlayerId) -> Unit = {},
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
) {
    val season = state.season
    val abbreviation = state.team?.key?.abbrev ?: state.teamKey.abbrev
    val name = state.team?.name ?: abbreviation
    val pager = rememberPagerState { NflTeamTab.entries.size }
    val scope = rememberCoroutineScope()
    // During a swipe the strip follows the page the pager is heading to, not the one it is leaving.
    val shownTab = NflTeamTab.entries[if (pager.isScrollInProgress) pager.targetPage else pager.currentPage]
    val tabState = rememberSaveableStateHolder()

    // The page paints its own background, as hockey's club page does: the window's is not the page's, and without
    // this the header sat on a bare surface in the dark theme.
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ClubHeader(
            team = state.team ?: TeamRef(state.teamKey),
            name = name,
            record = state.record.orEmpty(),
            detail = season?.seasonYear?.toString(),
            // Hockey's header says where the club stands; football's now says the one standing it can state - its place
            // among its conference, counted in the order a football conference is read.
            places = places(state),
            onBack = onBack,
            tagPrefix = "nflTeam",
            navTitle = name,
        )

        HorizontalPager(
            state = pager,
            // Off, horizontal drags belong to the pager; on, the shell's pager would claim them instead.
            userScrollEnabled = !NavSwipe.TURNS_PAGES,
            // The neighbouring tab is composed ahead of the drag, so a swipe reveals a finished page.
            beyondViewportPageCount = 1,
            flingBehavior =
                PagerDefaults.flingBehavior(
                    state = pager,
                    snapAnimationSpec = tween(durationMillis = TAB_SETTLE_MILLIS, easing = FastOutSlowInEasing),
                ),
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("nflTeam.pager"),
        ) { page ->
            val tab = NflTeamTab.entries[page]
            tabState.SaveableStateProvider(tab) {
                when (tab) {
                    NflTeamTab.Schedule -> {
                        ScheduleTab(
                            state = state,
                            season = season,
                            onRetry = onRetry,
                            zone = zone,
                            locale = locale,
                        )
                    }

                    NflTeamTab.Roster -> {
                        RosterTab(
                            state = state,
                            onRetry = onRosterRetry,
                            onPlayerClick = onPlayerClick,
                        )
                    }

                    NflTeamTab.TeamStats -> {
                        NflTeamStatsList(
                            statistics = state.statistics,
                            isLoading = state.statisticsLoading,
                            error = state.statisticsError,
                            ranking = state.ranking,
                            onRetry = onStatsRetry,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        // The page's own second level sits at the bottom, where the app's other navigation lives.
        NflTeamTabRow(
            selected = shownTab,
            onSelect = { tab -> scope.launch { pager.animateScrollToPage(tab.ordinal) } },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
        )
    }
}

/** The football club page's second level. Schedule is first, so a page opening on it has not changed for its reader. */
internal enum class NflTeamTab {
    Schedule,
    Roster,
    TeamStats,
}

@Composable
private fun NflTeamTabRow(
    selected: NflTeamTab,
    onSelect: (NflTeamTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    SubNavigationRow(
        entries = NflTeamTab.entries,
        selected = selected,
        onSelect = onSelect,
        tagPrefix = "nflTeam.tab",
        modifier = modifier,
        label = { tab ->
            stringResource(
                when (tab) {
                    NflTeamTab.Schedule -> R.string.nfl_team_tab_schedule
                    NflTeamTab.Roster -> R.string.nfl_team_tab_roster
                    NflTeamTab.TeamStats -> R.string.team_tab_team_stats
                },
            )
        },
    )
}

@Composable
private fun ScheduleTab(
    state: NflTeamPageUiState,
    season: NflClubSchedule?,
    onRetry: () -> Unit,
    zone: ZoneId,
    locale: Locale,
) {
    when {
        season != null -> {
            ScheduleList(season = season, teamKey = state.teamKey, zone = zone, locale = locale)
        }

        state.loading -> {
            Text(
                text = stringResource(R.string.nfl_team_loading),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp).testTag("nflTeam.loading"),
            )
        }

        else -> {
            LoadFailure(
                message = stringResource(R.string.nfl_team_failed),
                onRetry = onRetry,
                retryTag = "nflTeam.retry",
                tagPrefix = "nflTeam",
            )
        }
    }
}

@Composable
private fun RosterTab(
    state: NflTeamPageUiState,
    onRetry: () -> Unit,
    onPlayerClick: (NflPlayerId) -> Unit,
) {
    val roster = state.roster
    when {
        roster != null -> {
            NflTeamRosterList(roster = roster, onPlayerClick = onPlayerClick, modifier = Modifier.fillMaxSize())
        }

        state.rosterLoading -> {
            Text(
                text = stringResource(R.string.nfl_team_roster_loading),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp).testTag("nflTeam.rosterLoading"),
            )
        }

        else -> {
            LoadFailure(
                message = stringResource(R.string.nfl_team_roster_failed),
                onRetry = onRetry,
                retryTag = "nflTeam.rosterRetry",
                tagPrefix = "nflTeam.roster",
            )
        }
    }
}

@Composable
private fun ScheduleList(
    season: NflClubSchedule,
    teamKey: TeamKey,
    zone: ZoneId,
    locale: Locale,
) {
    val entries = season.entries
    // The next game is the first one the club has not played, which is the marker hockey's list carries.
    val nextWeek = entries.filterIsInstance<NflSeasonEntry.Game>().firstOrNull { it.game.state != GameState.Final }?.week
    LazyColumn(
        Modifier.fillMaxSize().testTag("nflTeam.schedule"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        // The month headings are hockey's: its schedule is read in months, and a football season is too. The week
        // stays the row's own label, so each league still says what its feed says, but the two lists are built alike.
        val months = monthsByEntry(entries)
        entries.forEachIndexed { index, entry ->
            val heading =
                months[index]
                    ?.takeIf { month -> index == 0 || months[index - 1] != month }
                    ?.getDisplayName(TextStyle.FULL, locale)
            if (heading != null) {
                item(key = "month-$index") {
                    Text(
                        heading,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            item(key = "${entry.week}-${entry::class.simpleName}") {
                when (entry) {
                    is NflSeasonEntry.Bye -> {
                        ByeRow(entry.week)
                    }

                    is NflSeasonEntry.Game -> {
                        GameRow(entry, teamKey, zone, locale, isNext = entry.week == nextWeek)
                    }
                }
            }
        }
    }
}

/**
 * The month each row falls in, which decides where hockey's headings land.
 *
 * A bye has no date of its own, so it joins the month of the game before it, or of the one after when it opens the
 * season - the place a reader looks for it.
 */
private fun monthsByEntry(entries: List<NflSeasonEntry>): List<Month?> {
    val direct = entries.map { entry -> (entry as? NflSeasonEntry.Game)?.game?.date?.let(::monthOf) }
    // Fill each bye from the nearest dated row before it, then from the nearest one after it.
    var carried: Month? = null
    val forward =
        direct.map { month ->
            if (month != null) carried = month
            month ?: carried
        }
    carried = null
    val backward =
        direct
            .asReversed()
            .map { month ->
                if (month != null) carried = month
                month ?: carried
            }.asReversed()
    return forward.zip(backward) { before, after -> before ?: after }
}

private fun monthOf(date: String): Month? = runCatching { LocalDate.parse(date).month }.getOrNull()

@Composable
private fun ByeRow(week: Int) {
    ClubScheduleRow(
        label = stringResource(R.string.nfl_team_week, week),
        labelWidth = WEEK_WIDTH,
        team = null,
        matchup = stringResource(R.string.nfl_team_bye),
        trailing = {},
        tag = "nflTeam.bye",
    )
}

@Composable
private fun GameRow(
    entry: NflSeasonEntry.Game,
    teamKey: TeamKey,
    zone: ZoneId,
    locale: Locale,
    isNext: Boolean,
) {
    val game = entry.game
    val home = game.home.key == teamKey
    val opponent = if (home) game.away else game.home
    val result = game.resultFor(teamKey)
    val detail =
        when (result) {
            FootballResult.Win -> stringResource(R.string.nfl_team_win, game.ownScore(teamKey), game.opponentScore(teamKey))
            FootballResult.Loss -> stringResource(R.string.nfl_team_loss, game.ownScore(teamKey), game.opponentScore(teamKey))
            FootballResult.Tie -> stringResource(R.string.nfl_team_tie, game.ownScore(teamKey), game.opponentScore(teamKey))
            FootballResult.Unplayed -> game.startTimeUtc?.let { kickoffLabel(it, zone, locale) }.orEmpty()
        }

    ClubScheduleRow(
        label = stringResource(R.string.nfl_team_week, entry.week),
        labelWidth = WEEK_WIDTH,
        team = opponent,
        matchup = stringResource(if (home) R.string.nfl_team_vs else R.string.nfl_team_at, opponentNickname(opponent)),
        trailing = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // A kickoff is two facts and takes two lines, as hockey's stacked "Next" and time do; on one line the
                // date alone would squeeze the matchup out of the row.
                val kickoff = game.startTimeUtc?.takeIf { result == FootballResult.Unplayed }
                val parts = kickoff?.let { kickoffParts(it, zone, locale) }
                if (isNext) {
                    Text(
                        text = stringResource(R.string.team_schedule_next),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Roux.accents.signature,
                    )
                }
                if (parts != null) {
                    Text(
                        text = parts.first,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Text(
                    text = parts?.second ?: detail,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = resultColor(result),
                    maxLines = 1,
                    modifier = Modifier.testTag("nflTeam.result.${entry.week}"),
                )
            }
        },
        tag = "nflTeam.game.${entry.week}",
    )
}

/**
 * The colour of a finished football result.
 *
 * The accent marks what happens next and the standing-relevant value, so a completed win is ordinary `onSurface`
 * type; a loss or tie is muted. Neither is painted with `primary`.
 */
@ReadOnlyComposable
@Composable
internal fun resultColor(result: FootballResult): Color =
    when (result) {
        FootballResult.Win -> MaterialTheme.colorScheme.onSurface

        FootballResult.Loss,
        FootballResult.Tie,
        FootballResult.Unplayed,
        -> MaterialTheme.colorScheme.onSurfaceVariant
    }

/** `Sun, Sep 13 · 1:00 PM` in the reader's own zone, which is the only place the kickoff means anything. */
internal fun kickoffLabel(
    instant: kotlin.time.Instant,
    zone: ZoneId,
    locale: Locale,
): String {
    val local =
        java.time.Instant
            .ofEpochMilli(instant.toEpochMilliseconds())
            .atZone(zone)
    val (day, time) = kickoffParts(instant, zone, locale)
    return "$day · $time"
}

/** The same kickoff as [kickoffLabel], split so a row can stack the day above the time. */
internal fun kickoffParts(
    instant: kotlin.time.Instant,
    zone: ZoneId,
    locale: Locale,
): Pair<String, String> {
    val local =
        java.time.Instant
            .ofEpochMilli(instant.toEpochMilliseconds())
            .atZone(zone)
    return local.format(DateTimeFormatter.ofPattern("EEE, MMM d", locale)) to
        local.format(DateTimeFormatter.ofPattern("h:mm a", locale))
}

private fun net.montycasa.roux.domain.model.ClubGame.ownScore(teamKey: TeamKey): Int =
    (if (home.key == teamKey) homeScore else awayScore) ?: 0

private fun net.montycasa.roux.domain.model.ClubGame.opponentScore(teamKey: TeamKey): Int =
    (if (home.key == teamKey) awayScore else homeScore) ?: 0

/**
 * The line under the club's record: its place among its conference, counted in seed order because that is the order a
 * football conference is read in. Before the tables arrive there is nothing to say, and the header prints nothing
 * rather than a placeholder - the same rule the rest of the page follows.
 */
@Composable
private fun places(state: NflTeamPageUiState): List<String> {
    val conference = state.conference ?: return emptyList()
    val place = state.conferencePlace ?: return emptyList()
    // Blanks keep the slots their names: football states no division or league place here, so the conference line
    // holds the conference slot and keeps its tag rather than sliding into the division one.
    return listOf("", stringResource(R.string.nfl_team_place_conference, ordinal(place), conference.name), "")
}

private val WEEK_WIDTH = 72.dp

/** The same settle the player and hockey-club page tabs use, so the three screens feel like one app. */
private const val TAB_SETTLE_MILLIS = 250
