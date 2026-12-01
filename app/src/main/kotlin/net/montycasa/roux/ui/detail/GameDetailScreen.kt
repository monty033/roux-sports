@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.PlayerMugshot
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.policy.PlayoffSeries
import net.montycasa.roux.domain.policy.PreGameFormat
import net.montycasa.roux.ui.common.TeamNames
import net.montycasa.roux.ui.reach.reachTarget
import net.montycasa.roux.ui.theme.LocalRouxAccents
import java.time.ZoneId

/**
 * One game's page: a hero, then game details or one club's roster, with the destinations in a strip at the bottom.
 *
 * Each card is bound to the endpoint that carries it, never to a combined verdict: a failed boxscore leaves the scoring
 * card intact and says so in the card that actually failed.
 */
@Composable
fun GameDetailScreen(
    game: Game,
    state: DetailUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    /** A tap on either club in the hero opens that club's page. */
    onTeamClick: (TeamRef) -> Unit = {},
    /** A tap on a player in either club's player table opens that player's page. */
    onPlayerClick: (Long) -> Unit = {},
    zone: ZoneId = ZoneId.systemDefault(),
) {
    // 0 is Game; 1 and 2 are the away and home clubs, in that order. The three are pages, so a swipe moves
    // between them the same way the pills do.
    val detailPager = rememberPagerState(initialPage = 0) { 3 }
    val scope = rememberCoroutineScope()
    val detail = state.detail
    val staleSince = detail.staleSince()
    val landing = detail.landing.data
    val heroGame =
        game.copy(
            state = landing?.state ?: game.state,
            period = landing?.period ?: game.period,
            finalKind = landing?.finalKind ?: game.finalKind,
        )
    val series =
        PlayoffSeries.forGame(
            heroGame,
            detail.rightRail.data
                ?.seasonSeries
                .orEmpty(),
        )
    // The pre-game cards and the hero's records exist only before puck drop. A started game keeps its existing page.
    val preGame = heroGame.state == GameState.Scheduled || heroGame.state == GameState.Pre
    val awayRecord = if (preGame) landing?.awayRecord?.let { PreGameFormat.clubRecordText(game.away.abbrev, it) } else null
    val homeRecord = if (preGame) landing?.homeRecord?.let { PreGameFormat.clubRecordText(game.home.abbrev, it) } else null

    Column(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        DetailHeader(game = game, onBack = onBack)

        HorizontalPager(
            state = detailPager,
            modifier = Modifier.weight(1f).testTag("detail.pager"),
        ) { page ->
            // Each page keeps its own scroll offset, and carries its own copy of the hero so the top of the page
            // reads the same whichever club you land on.
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                GameHero(
                    game = heroGame,
                    zone = zone,
                    onTeamClick = onTeamClick,
                    series = series,
                    awayRecord = awayRecord,
                    homeRecord = homeRecord,
                    showPlace = page == 0,
                )

                when (page) {
                    0 -> {
                        GameDestination(
                            game = game,
                            detail = detail,
                            staleSince = staleSince,
                            onRetry = onRetry,
                            preGame = preGame,
                            seasonStartYear = PlayerMugshot.seasonStartYear(game),
                            onPlayerClick = onPlayerClick,
                        )
                    }

                    else -> {
                        TeamDestination(
                            detail = detail,
                            team = if (page == 1) game.away else game.home,
                            onPlayerClick = onPlayerClick,
                            seasonStartYear = PlayerMugshot.seasonStartYear(game),
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }

        DetailTabStrip(
            away = game.away,
            home = game.home,
            selected = detailPager.currentPage,
            onSelect = { index -> scope.launch { detailPager.animateScrollToPage(index) } },
        )
    }
}

/**
 * Three destinations as tabs: neutral fill, an orange edge around the selected one, no underline.
 *
 * A rounded rectangle rather than a folder tab, so it cannot be read as part of the app's own navigation bar sitting
 * directly beneath it. The three pills are equal width and fill the strip; each centres its crest and label as one pair.
 * A label is 14 sp, and when it cannot fit its pill it shrinks in half-point steps, but never below 12 sp. A club whose
 * nickname still does not fit at 12 sp shows its three-letter abbreviation instead; the test sweep checks that every
 * league club's label is drawn whole. The strip does not scroll sideways.
 */
@Composable
internal fun DetailTabStrip(
    away: TeamRef,
    home: TeamRef,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val accents = LocalRouxAccents.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            // The top inset is the R4 clearance between a control clipped at the page's bottom edge and the tabs.
            // The bottom inset alone places the tabs, so this shrinks the viewport rather than moving them.
            .padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 6.dp)
            .testTag("detail.tab.strip"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The club pills carry the real crest and the club's nickname. The abbreviation replaces the nickname only when
        // the nickname cannot fit even at the 12 sp floor, and a screen reader always hears the full club name.
        listOf<TeamRef?>(null, away, home).forEachIndexed { index, team ->
            val tag = team?.abbrev ?: "Game"
            val fullName =
                team?.let {
                    TeamNames.cityAndName(it).let { (city, nickname) ->
                        listOfNotNull(city, nickname).joinToString(" ")
                    }
                }
            val isSelected = index == selected
            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    // 48 dp: this is a reach target, and the audit's R4 floor applies to targets, not paint.
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .then(
                        if (isSelected) {
                            Modifier.border(1.5.dp, accents.fill, RoundedCornerShape(10.dp))
                        } else {
                            Modifier
                        },
                    ).selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(index) })
                    .then(if (fullName != null) Modifier.semantics { contentDescription = fullName } else Modifier)
                    .testTag("detail.tab.$tag")
                    .reachTarget("detail.tab.$tag"),
                contentAlignment = Alignment.Center,
            ) {
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                val weight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                val style = MaterialTheme.typography.bodyMedium.copy(fontWeight = weight)
                // What the label may take: the pill less its side padding, and less the crest and its gap when there is one.
                val crestAndGap = if (team != null) PILL_CREST + TAB_CREST_GAP else 0.dp
                val roomPx = with(density) { (maxWidth - TAB_PADDING * 2 - crestAndGap).toPx() }
                val label = tabLabel(measurer, team, style, roomPx)
                Row(
                    Modifier.padding(horizontal = TAB_PADDING),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (team != null) {
                        Box(Modifier.testTag("detail.tab.$tag.crest")) {
                            TeamLogo(team = team, crestSize = PILL_CREST, imageTag = "detail.logo.tab.$tag")
                        }
                        Spacer(Modifier.width(TAB_CREST_GAP))
                    }
                    Text(
                        label.text,
                        modifier = Modifier.testTag("detail.tab.$tag.label"),
                        style = style.copy(fontSize = label.sp.sp),
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else accents.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/** What a pill shows: its text and the size it is drawn at. */
private data class TabLabel(
    val text: String,
    val sp: Float,
)

/**
 * The label for a pill. The "Game" pill keeps its word. A club shows its nickname at the largest size that fits; when
 * the nickname cannot fit even at the 12 sp floor, the club shows its abbreviation instead, at the largest size that
 * fits it. The ellipsis on the Text is only a backstop for a label that cannot fit at all; no league club reaches it.
 */
private fun tabLabel(
    measurer: TextMeasurer,
    team: TeamRef?,
    style: TextStyle,
    roomPx: Float,
): TabLabel {
    if (team == null) return TabLabel("Game", fitSize(measurer, "Game", style, roomPx) ?: TAB_LABEL_MIN_SP)
    val nickname = TeamNames.cityAndName(team).second
    fitSize(measurer, nickname, style, roomPx)?.let { return TabLabel(nickname, it) }
    return TabLabel(team.abbrev, fitSize(measurer, team.abbrev, style, roomPx) ?: TAB_LABEL_MIN_SP)
}

/**
 * The largest size, from 14 sp down by half a point, at which [text] fits in [roomPx]. Null when it does not fit even at
 * the 12 sp floor.
 */
private fun fitSize(
    measurer: TextMeasurer,
    text: String,
    style: TextStyle,
    roomPx: Float,
): Float? {
    var size = TAB_LABEL_SP
    while (size >= TAB_LABEL_MIN_SP) {
        if (measurer.measure(text, style.copy(fontSize = size.sp)).size.width <= roomPx) return size
        size -= 0.5f
    }
    return null
}

private val PILL_CREST = 32.dp
private val TAB_PADDING = 6.dp
private val TAB_CREST_GAP = 6.dp
private const val TAB_LABEL_SP = 14f
private const val TAB_LABEL_MIN_SP = 12f
