@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.scores

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import net.montycasa.roux.R
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.policy.DateStrip
import net.montycasa.roux.domain.policy.DateStripItem
import net.montycasa.roux.domain.policy.FavoritesHint
import net.montycasa.roux.ui.common.RetryButton
import net.montycasa.roux.ui.common.StaleBanner
import net.montycasa.roux.ui.nav.NavSwipe
import net.montycasa.roux.ui.nav.stepOnHorizontalSwipe
import net.montycasa.roux.ui.reach.Reach
import net.montycasa.roux.ui.reach.primaryControl
import net.montycasa.roux.ui.reach.reachTarget
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val DAY_SETTLE_MILLIS = 360

/** The padding at each side of a card in the list. */
private val CARD_SIDE_PADDING = 12.dp

/**
 * Renders the selected day's state without owning loading or filtering. Callbacks map to refresh,
 * selectDate on ScoresViewModel; game navigation belongs to the host.
 * Cached rows survive every refresh failure, with recovery and frequent controls near the thumb.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScoresScreen(
    state: ScoresUiState,
    onRefresh: () -> Unit,
    onGameClick: (Game) -> Unit,
    onSelectDate: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenLeagues: () -> Unit = {},
    onOpenCalendar: (() -> Unit)? = null,
    showHeader: Boolean = true,
) {
    val locale = LocalConfiguration.current.locales[0]
    val formatter =
        remember(locale) {
            DateTimeFormatter.ofPattern("EEE, MMM d", locale).withZone(ZoneId.of("America/Toronto"))
        }
    // A fact about the *selected* day. Every page used to read it, so a neighbour whose games were already cached
    // swapped them for "Loading scores..." the instant the selection moved - two frames of an empty page in the
    // recording. The copy is decided per page below, where "does this page have anything to draw" is known.
    val missing = state.freshness == Freshness.Missing && state.rows.isEmpty()
    val offSeason = state.offSeason
    val atLastGameDate = offSeason != null && state.selectedDate == offSeason.lastGameDate
    val atOpeningNight = offSeason?.openingNight?.date == state.selectedDate
    // An empty date inside the off-season window, but not the two days the card exists to name.
    val emptyDark =
        offSeason != null &&
            !missing &&
            state.rows.isEmpty() &&
            !atLastGameDate &&
            !atOpeningNight &&
            state.favoritesHint != FavoritesHint.NoFavouriteGames
    val emptyDate = !missing && state.rows.isEmpty() && state.favoritesHint != FavoritesHint.NoFavouriteGames
    // Football swipes between its own game days: the index it is handed is already sparse, and every
    // control on this screen reads that same index. Hockey keeps its dense window exactly as it was.
    val football = state.selectedLeagueId == League.NFL.id
    val nextDate =
        if (emptyDate && !emptyDark && offSeason == null) {
            if (football) {
                // A sparse index holds the selected game day itself, so the next games are the first
                // game day strictly after it; hockey keeps nextGameDate's at-or-after rule.
                state.dateIndex
                    .filter { it.numberOfGames > 0 && it.date > state.selectedDate }
                    .minOfOrNull { it.date }
            } else {
                DateStrip.nextGameDate(state.dateIndex, state.selectedDate)
            }
        } else {
            null
        }
    val offSeasonNextLabel = offSeason?.nextGameDate?.let { LocalDate.parse(it).format(formatter) }
    // The plan's window is a week either way; the strip scrolls, so a partially visible chip is the
    // affordance, not a defect to be designed away. For football the shelf holds the game days
    // themselves, so its arrows step game day to game day instead of landing on empty days; a day the
    // viewer picked off the calendar is held in the list so the arrows stay positioned on it.
    val dates =
        remember(state.selectedLeagueId, state.dateIndex, state.selectedDate) {
            if (football) {
                val gameDays =
                    state.dateIndex
                        .filter { it.numberOfGames > 0 }
                        .distinctBy { it.date }
                        .sortedBy { it.date }
                        .map { DateStripItem(it.date, it.numberOfGames) }
                if (gameDays.any { it.date == state.selectedDate } || gameDays.isEmpty()) {
                    gameDays.ifEmpty { DateStrip.items(state.dateIndex, state.selectedDate) }
                } else {
                    (gameDays + DateStripItem(state.selectedDate, 0)).sortedBy { it.date }
                }
            } else {
                DateStrip.items(state.dateIndex, state.selectedDate)
            }
        }

    var calendarOpen by rememberSaveable { mutableStateOf(false) }
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().then(if (calendarOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
            if (showHeader) ScoresHeader(state.liveCount, Modifier.fillMaxWidth())
            // Left and right step through the loaded dates, which is the axis this screen already has. The chip row
            // and the list keep their own gestures: children claim their drags before this sees them.
            val dateOrder =
                if (football) {
                    state.dateIndex
                        .filter { it.numberOfGames > 0 }
                        .map { it.date }
                        .distinct()
                        .sorted()
                } else {
                    state.dateIndex.map { it.date }.distinct()
                }
            // One page per day, so a drag tracks the finger and the day being moved towards is already on screen.
            // A state with no index yet still needs a page: with none, the pager shows nothing and the list - including
            // its error and empty states - disappears with it.
            //
            // The list of pages is rebuilt only when the day changes, never when a load delivers a new day index. A pager
            // addresses its pages by position, so a rebuilt list re-points every page after the first difference: the
            // page under the finger then holds a different date, and the list shows one day's games beneath another
            // day's date until the pager is re-scrolled. Days the index adds at the far end are appended, which leaves
            // every existing page where it is. Football alone also prepends days added at the near end, and the sync
            // effect below re-points its pager at the visible date's new index, so the page under the finger does not
            // change date; hockey never grows at the front, because its dense index re-centers on every load and
            // prepending would let it swipe backward past the window it was built with.
            //
            // The pages belong to one league: keying them on the routed league rebuilds them when the league
            // switches, so a football page list can never keep showing hockey's days (or the reverse) under the
            // new league's selection.
            val pages = remember(state.selectedLeagueId) { mutableStateListOf<String>() }
            LaunchedEffect(state.selectedDate, dateOrder) {
                val selected = state.selectedDate
                when {
                    pages.isEmpty() -> {
                        pages.addAll(dateOrder.ifEmpty { listOf(selected) })
                    }

                    // Moved by a chip, the calendar or a swipe past the end of the list: re-anchor around the selection.
                    selected !in pages || pages.size == 1 -> {
                        pages.clear()
                        pages.addAll(dateOrder.ifEmpty { listOf(selected) })
                    }

                    // Football's sparse index only grows by whole weeks at either end: appended days leave
                    // every page where it is, prepended days shift each page by their count and the pager is
                    // re-pointed below. Hockey's dense index re-centers on the selected day on every load, so
                    // it grows only at the far end, exactly as it always has.
                    else -> {
                        if (football) {
                            val front = dateOrder.filter { it < pages.first() && it !in pages }.sorted()
                            if (front.isNotEmpty()) pages.addAll(0, front)
                            dateOrder.filter { it > pages.last() && it !in pages }.forEach { pages.add(it) }
                        } else {
                            dateOrder.filter { it > pages.last() }.forEach { pages.add(it) }
                        }
                    }
                }
                if (selected !in pages) pages.add(selected)
            }
            val dayPager =
                key(state.selectedLeagueId) {
                    rememberPagerState(initialPage = pages.indexOf(state.selectedDate).coerceAtLeast(0)) { pages.size }
                }
            // Chips move the pager; a drag moves the selection. The remembered page is what keeps those two apart: only a
            // settle at a page we did not scroll to ourselves is a user gesture, and only that may change the day. Without
            // it the pager reports its opening page as if the viewer had chosen it, and overrides a selection it was
            // never told about.
            // A plain holder, not snapshot state: these effects only read it, and making it observable would recompose
            // the whole screen every time the pager settles.
            val syncedPage = remember(state.selectedLeagueId) { intArrayOf(-1) }
            LaunchedEffect(state.selectedDate, pages.size) {
                val target = pages.indexOf(state.selectedDate)
                if (football) {
                    if (target >= 0) {
                        // Record the destination before scrolling: this effect is what moves the pager to the
                        // selected day - a chip, a calendar pick, or a prepend that shifted every page - and a
                        // settle there is ours, never a gesture, so it must not call onSelectDate. Recording it
                        // after the scroll would let the settle effect read the move as the viewer's.
                        syncedPage[0] = target
                        if (dayPager.currentPage != target) dayPager.scrollToPage(target)
                    } else {
                        syncedPage[0] = dayPager.currentPage
                    }
                } else {
                    if (target >= 0 && dayPager.currentPage != target) dayPager.scrollToPage(target)
                    syncedPage[0] = dayPager.currentPage
                }
            }
            LaunchedEffect(dayPager.settledPage) {
                if (dayPager.settledPage != syncedPage[0]) {
                    pages.getOrNull(dayPager.settledPage)?.let(onSelectDate)
                    syncedPage[0] = dayPager.settledPage
                }
            }
            val stepDate: (Int) -> Unit = { by ->
                val at = dateOrder.indexOf(state.selectedDate)
                if (at >= 0) dateOrder.getOrNull(at + by)?.let(onSelectDate)
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Reach.MIN_TARGET_GAP_DP.dp),
            ) {
                HorizontalPager(
                    state = dayPager,
                    // Off, horizontal drags belong to the shell's pager, exactly as before.
                    userScrollEnabled = !NavSwipe.TURNS_PAGES,
                    // The settle is the part you could not drag: the default spring covers it in a handful of frames,
                    // which reads as the page being yanked away at the end of the gesture. A tween eases that last
                    // stretch at the same pace the eye is already following.
                    flingBehavior =
                        PagerDefaults.flingBehavior(
                            state = dayPager,
                            snapAnimationSpec = tween(durationMillis = DAY_SETTLE_MILLIS, easing = FastOutSlowInEasing),
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                ) { page ->
                    val pageDate = pages.getOrNull(page)
                    // The selected day prefers its own rows but keeps the cached copy until those land: swapping the list
                    // for a loading state at the instant the page settles is the other half of the end-of-swipe jolt.
                    // Rows belong to a day, not to "the selected one": state.rows is whatever day was last loaded, so
                    // during the frames after a settle it can still be the day you just left. Reading it for a page that
                    // is not that day is a flash of the wrong slate; the page shows its own cached copy until the load
                    // lands, and only then swaps to state.rows - the same games, same keys, no rebuild.
                    // A row list with no day recorded on it can only belong to the day being shown; once a day is
                    // named, only that day may use it.
                    val rowsAreThisPage =
                        state.loadedDate == pageDate || (state.loadedDate == null && pageDate == state.selectedDate)
                    // Whatever the state hands this page, fall back to the day's known rows rather than draw nothing: a
                    // page that renders empty for one frame is the flicker, and rows we already have are always better
                    // than a gap while the same day is being fetched again.
                    val pageRows =
                        (if (rowsAreThisPage) state.rows else emptyList()).ifEmpty {
                            state.rowsByDate[pageDate].orEmpty()
                        }
                    // The empty-day banner is decided per page, from that page's own date and rows: the selected
                    // day's verdict must not be drawn over a neighbour's games while the pager is moving.
                    val pageKnownEmpty =
                        pageRows.isEmpty() &&
                            ((rowsAreThisPage && !missing) || (pageDate != null && state.rowsByDate.containsKey(pageDate)))
                    // The card is this page's own when the page is the last games, opening night, or a known dark
                    // day between them: OffSeasonUi carries those bounds, so the page needs no new state to tell.
                    val pageDark =
                        offSeason != null &&
                            pageKnownEmpty &&
                            pageDate != null &&
                            pageDate > offSeason.lastGameDate &&
                            (offSeason.nextGameDate == null || pageDate < offSeason.nextGameDate)
                    val pageOffSeason =
                        offSeason?.takeIf { season ->
                            pageDark || pageDate == season.lastGameDate || pageDate == season.openingNight?.date
                        }
                    // PickTeams is the same on every day - no favourites are picked - so it stays screen-wide.
                    // NoFavouriteGames is this page's own filtered rows, claimed only by a known-empty page
                    // outside the all-games finals window; an unknown neighbor claims nothing.
                    val pageAllGames = offSeason != null && (pageDark || pageDate == offSeason.lastGameDate)
                    val pageFavoritesHint =
                        when (state.favoritesHint) {
                            FavoritesHint.PickTeams -> {
                                FavoritesHint.PickTeams
                            }

                            FavoritesHint.NoFavouriteGames -> {
                                if (pageKnownEmpty && !pageAllGames) FavoritesHint.NoFavouriteGames else null
                            }

                            null -> {
                                null
                            }
                        }
                    val pageEmptyDark =
                        offSeason != null &&
                            pageKnownEmpty &&
                            pageDate != offSeason.lastGameDate &&
                            pageDate != offSeason.openingNight?.date &&
                            pageFavoritesHint != FavoritesHint.NoFavouriteGames
                    val pageEmptyDate = pageKnownEmpty && pageFavoritesHint != FavoritesHint.NoFavouriteGames
                    val pageDateLabel = pageDate?.let { LocalDate.parse(it).format(formatter) }.orEmpty()
                    // The indicator belongs to the page you are looking at, and only while that same day is being
                    // refreshed. A neighbour page loading in the background used to paint a spinner on whatever page
                    // happened to be on screen - that flash just after the settle is precisely this, not a layout jump.
                    val refreshingThisPage =
                        state.isRefreshing && pageDate == state.selectedDate && state.loadedDate == pageDate
                    PullToRefreshBox(
                        isRefreshing = refreshingThisPage,
                        onRefresh = onRefresh,
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .testTag("scores.refresh")
                                .reachTarget("scores.pullToRefresh"),
                    ) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            // The reference queries .listwrap before the list's 12 dp side padding.
                            val narrow = maxWidth <= 380.dp
                            // The card is the list's width less its own side padding, and the rail's
                            // share of the card is measured against it.
                            val cardWidth = maxWidth - CARD_SIDE_PADDING * 2
                            // Only a page with nothing to draw says so.
                            val pageMissing = missing && pageRows.isEmpty()
                            val pageLoading = pageMissing && state.isRefreshing && state.error == null
                            LazyColumn(
                                modifier = Modifier.fillMaxSize().testTag("scores.list"),
                                verticalArrangement = Arrangement.spacedBy(Reach.MIN_TARGET_GAP_DP.dp),
                            ) {
                                if (pageMissing) {
                                    item {
                                        Column(Modifier.padding(Reach.EDGE_INSET_DP.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                stringResource(if (pageLoading) R.string.scores_loading else R.string.scores_load_error),
                                                modifier = Modifier.testTag(if (pageLoading) "scores.loading" else "scores.error"),
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            state.error?.let { Text(errorMessage(it), style = MaterialTheme.typography.bodyLarge) }
                                        }
                                    }
                                } else {
                                    pageOffSeason?.let { season ->
                                        item { OffSeasonCard(season, formatter) }
                                    }
                                    pageFavoritesHint?.let { hint ->
                                        item {
                                            Text(
                                                stringResource(
                                                    when (hint) {
                                                        FavoritesHint.PickTeams -> R.string.scores_pick_teams
                                                        FavoritesHint.NoFavouriteGames -> R.string.scores_no_favourite_games
                                                    },
                                                ),
                                                modifier = Modifier.padding(Reach.EDGE_INSET_DP.dp),
                                                style = MaterialTheme.typography.bodyLarge,
                                            )
                                        }
                                    }
                                    if (pageEmptyDark) {
                                        item {
                                            Text(
                                                offSeasonNextLabel?.let {
                                                    stringResource(R.string.scores_offseason_no_games, it)
                                                } ?: stringResource(R.string.scores_empty_date, pageDateLabel),
                                                modifier =
                                                    Modifier
                                                        .padding(Reach.EDGE_INSET_DP.dp)
                                                        .testTag("scores.offseason.empty"),
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                        }
                                    } else if (pageEmptyDate) {
                                        item {
                                            Text(
                                                stringResource(R.string.scores_empty_date, pageDateLabel),
                                                modifier = Modifier.padding(Reach.EDGE_INSET_DP.dp),
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                        }
                                    }
                                    items(pageRows, key = { it.id.value }) { game ->
                                        val rowModifier =
                                            Modifier
                                                .padding(horizontal = CARD_SIDE_PADDING)
                                                .testTag("scores.game.${game.id.value}")
                                        GameRow(
                                            game,
                                            narrow = narrow,
                                            cardWidth = cardWidth,
                                            // The accent follows the favourite teams themselves, not the
                                            // row's place in the list: the order also depends on whether a
                                            // game is live or finished, so position says nothing.
                                            favourite = game.isFavourite(state.favouriteTeams),
                                            // Every row opens its own league's game page: the route carries the
                                            // league, so a football row can no longer land on hockey's page.
                                            modifier = rowModifier.clickable { onGameClick(game) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = Reach.EDGE_INSET_DP.dp),
                    verticalArrangement = Arrangement.spacedBy(Reach.MIN_TARGET_GAP_DP.dp),
                ) {
                    val stale = state.freshness as? Freshness.Stale
                    when {
                        stale != null -> {
                            StaleBanner(
                                since = stale.since,
                                onRetry = onRefresh,
                                isRefreshing = state.isRefreshing,
                                supportingText = if (state.error != null) stringResource(R.string.scores_refresh_error) else null,
                            )
                        }

                        // Missing and not already trying: the old `!loading`, spelled out now that the loading
                        // copy is decided per page and no longer exists as a screen-level flag.
                        missing && (state.error != null || !state.isRefreshing) -> {
                            RetryButton(onRefresh, state.isRefreshing)
                        }

                        state.error != null && state.rows.isNotEmpty() -> {
                            Text(stringResource(R.string.scores_refresh_error), style = MaterialTheme.typography.bodyMedium)
                            RetryButton(onRefresh, state.isRefreshing)
                        }
                    }
                    // Recovery takes priority over date navigation so a dead screen has one clear exit.
                    val lastGameDate = offSeason?.lastGameDate
                    val showLastGames = lastGameDate != null && state.selectedDate != lastGameDate
                    if (showLastGames && stale == null && state.error == null) {
                        Button(
                            onClick = { onSelectDate(lastGameDate) },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .primaryControl("scores.showLastGames"),
                        ) {
                            Text(stringResource(R.string.scores_show_last_games))
                        }
                    } else if (nextDate != null && stale == null && state.error == null) {
                        Button(
                            onClick = { onSelectDate(nextDate) },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = Reach.PRIMARY_MIN_HEIGHT_DP.dp)
                                    .primaryControl("scores.nextGames"),
                        ) {
                            Text(stringResource(R.string.scores_next_games, LocalDate.parse(nextDate).format(formatter)))
                        }
                    }
                }

                // The shell lifts the modal over its tabs; a standalone screen keeps the same overlay here.
                DateShelf(
                    dates,
                    state.selectedDate,
                    state.today,
                    onSelectDate,
                    onOpenCalendar ?: { calendarOpen = true },
                    week = state.week,
                )
            }
        }
        if (calendarOpen) {
            CalendarMonthSheet(state.selectedDate, state.today, state.dateIndex, onSelectDate, { calendarOpen = false })
        }
    }
}

@Composable
private fun OffSeasonCard(
    season: OffSeasonUi,
    formatter: DateTimeFormatter,
) {
    val nextGameLabel = season.nextGameDate?.let { LocalDate.parse(it).format(formatter) }
    val opening = season.openingNight
    val openingLabel = opening?.date?.let { LocalDate.parse(it).format(formatter) }
    Column(
        Modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(14.dp)
            .testTag("scores.offseason"),
    ) {
        Text(
            when {
                opening != null && openingLabel != null -> {
                    stringResource(R.string.scores_offseason_opening, opening.seasonLabel, openingLabel)
                }

                nextGameLabel != null -> {
                    stringResource(R.string.scores_offseason_card, season.seasonLabel, nextGameLabel)
                }

                else -> {
                    stringResource(R.string.scores_offseason_card_no_next, season.seasonLabel)
                }
            },
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun errorMessage(error: LoadError): String =
    stringResource(
        when (error) {
            LoadError.Network -> R.string.scores_network_error
            is LoadError.Http -> R.string.scores_http_error
            LoadError.Parse -> R.string.scores_parse_error
            is LoadError.MismatchedDay -> R.string.scores_wrong_day_error
            LoadError.Local -> R.string.scores_local_error
            is LoadError.Blocked -> R.string.scores_blocked_error
        },
    )
