@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.standings

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.montycasa.roux.R
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflBracket
import net.montycasa.roux.domain.model.NflBracketConference
import net.montycasa.roux.domain.model.NflBracketMatchup
import net.montycasa.roux.domain.model.NflBracketRound
import net.montycasa.roux.domain.model.NflBracketRoundSection
import net.montycasa.roux.domain.model.NflBracketSeed
import net.montycasa.roux.domain.model.NflBracketSlot
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.ui.common.clockLabel
import net.montycasa.roux.ui.scores.TeamLogo
import net.montycasa.roux.ui.theme.Roux
import java.time.ZoneId
import java.time.format.TextStyle
import kotlin.time.Instant

private val SEED_WIDTH = 20.dp
private val SEED_GAP = 6.dp

// The standings table's own 34 dp (NflStandingsScreen.kt): at 24 dp TeamLogo's abbreviation fallback
// clips on wide glyphs ("HOU" drew as "HO"), and the bracket's crests should match the table anyway.
private val CREST_SIZE = 34.dp
private val CREST_GAP = 8.dp
private val SCORE_WIDTH = 40.dp

/**
 * The Bracket tab: both conferences' seeds and rounds, then the Super Bowl.
 *
 * It draws the bracket the repository assembled - no request is made here - and follows the standings
 * page's own loading and failure grammar: the loading line, the error line and the retry button below
 * the list are the same ones every tab uses, and an unavailable round is a line inside its section
 * rather than a blank page.
 */
@Composable
internal fun NflBracketContent(
    state: NflStandingsUiState,
    onGameClick: (Game) -> Unit,
) {
    when {
        state.loading -> {
            Text(stringResource(R.string.nfl_bracket_loading))
        }

        state.bracket == null -> {
            val text =
                when {
                    state.bracketError != null -> R.string.nfl_bracket_error
                    state.error != null -> R.string.standings_error
                    else -> R.string.nfl_bracket_empty
                }
            Text(stringResource(text))
        }

        else -> {
            NflBracketView(state.bracket, onGameClick)
        }
    }
}

@Composable
private fun NflBracketView(
    bracket: NflBracket,
    onGameClick: (Game) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (bracket.projected) {
            Text(
                stringResource(R.string.nfl_bracket_projected_note),
                Modifier.testTag("nfl.bracket.projected"),
                style = MaterialTheme.typography.labelMedium,
                color = Roux.accents.signature,
            )
        }
        bracket.conferences.forEach { conference ->
            ConferenceBracket(conference, bracket.projected, onGameClick)
        }
        SuperBowlBracket(bracket.superBowl, onGameClick)
    }
}

@Composable
private fun ConferenceBracket(
    conference: NflBracketConference,
    projected: Boolean,
    onGameClick: (Game) -> Unit,
) {
    BracketHeading(
        stringResource(conferenceName(conference.conference)),
        Modifier.testTag("nfl.bracket.conference.${conference.conference}"),
    )
    if (conference.seeds.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().testTag("nfl.bracket.seeds.${conference.conference}")) {
            conference.seeds.forEach { seed -> SeedRow(conference.conference, seed) }
        }
        // The 1 seed plays no Wild Card game: before the playoffs the bye is the bracket's first fact, so the
        // projection states it rather than leaving its absence to be inferred.
        if (projected) {
            val one = conference.seeds.firstOrNull { it.seed == 1 }
            if (one != null) ByeRow(conference.conference, one)
        }
    }
    conference.rounds.forEach { section ->
        RoundSection(section, conference.conference, projected, onGameClick)
    }
}

@Composable
private fun SuperBowlBracket(
    section: NflBracketRoundSection,
    onGameClick: (Game) -> Unit,
) {
    BracketHeading(
        stringResource(R.string.nfl_bracket_round_super_bowl),
        Modifier.testTag("nfl.bracket.round.SUPER_BOWL"),
    )
    if (!section.isAvailable) {
        UnavailableRound("nfl.bracket.unavailable.SUPER_BOWL")
        return
    }
    section.games.forEachIndexed { index, matchup ->
        MatchupRow(matchup, Modifier.testTag(matchup.tag(index)), onGameClick)
    }
}

@Composable
private fun RoundSection(
    section: NflBracketRoundSection,
    conference: NflConference,
    projected: Boolean,
    onGameClick: (Game) -> Unit,
) {
    RoundHeading(section, conference, projected)
    if (!section.isAvailable) {
        UnavailableRound("nfl.bracket.unavailable.$conference.${section.round}")
        return
    }
    section.games.forEachIndexed { index, matchup ->
        MatchupRow(matchup, Modifier.testTag(matchup.tag(index)), onGameClick)
    }
}

/**
 * One round's heading, with a quiet "Projected" caption on the Wild Card before the playoffs: the seeds
 * made those pairings, and the heading is where that is said once rather than on every row.
 */
@Composable
private fun RoundHeading(
    section: NflBracketRoundSection,
    conference: NflConference,
    projected: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(roundName(section.round)),
            Modifier.testTag("nfl.bracket.round.$conference.${section.round}"),
            style = MaterialTheme.typography.labelMedium,
            color = Roux.accents.muted,
        )
        if (projected && section.round == NflBracketRound.WILD_CARD) {
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.nfl_bracket_projected),
                Modifier.testTag("nfl.bracket.projected.round.$conference"),
                style = MaterialTheme.typography.labelSmall,
                color = Roux.accents.muted,
            )
        }
    }
}

@Composable
private fun UnavailableRound(tag: String) {
    Text(
        stringResource(R.string.nfl_bracket_unavailable_round),
        Modifier.testTag(tag),
        style = MaterialTheme.typography.bodySmall,
        color = Roux.accents.muted,
    )
}

@Composable
private fun BracketHeading(
    text: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** One playoff seed: its number, crest and club, the same three things a standings row shows. */
@Composable
private fun SeedRow(
    conference: NflConference,
    seed: NflBracketSeed,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .testTag("nfl.bracket.seed.$conference.${seed.seed}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            seed.seed.toString(),
            Modifier.width(SEED_WIDTH),
            textAlign = TextAlign.End,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            color = Roux.accents.muted,
        )
        Spacer(Modifier.width(SEED_GAP))
        TeamLogo(seed.team, CREST_SIZE)
        Spacer(Modifier.width(CREST_GAP))
        Text(
            clubName(seed.team),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "1 · KC — bye": the top seed's Wild Card absence, stated. */
@Composable
private fun ByeRow(
    conference: NflConference,
    seed: NflBracketSeed,
) {
    Text(
        stringResource(R.string.nfl_bracket_bye, seed.seed, seed.team.abbrev),
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("nfl.bracket.bye.$conference"),
        style = MaterialTheme.typography.bodyMedium,
        color = Roux.accents.muted,
    )
}

/**
 * One matchup: each side, the scores, and the state line, drawn as one reachable row.
 *
 * The whole row is one screen-reader node with one sentence ([matchupDescription]); a matchup with a
 * feed game behind it and both clubs named carries the button role and opens that game, and one without -
 * projected, still TBD, or a placeholder naming nobody - has no click action at all.
 */
@Composable
private fun MatchupRow(
    matchup: NflBracketMatchup,
    modifier: Modifier = Modifier,
    onGameClick: (Game) -> Unit,
) {
    val game = matchup.asGame()
    val description = matchupDescription(matchup)
    val scoreShown = matchup.state is GameState.Final || matchup.state is GameState.Live
    val winnerKey = matchup.winnerTeam?.key
    Column(
        modifier
            .fillMaxWidth()
            .then(if (game != null) Modifier.clickable(role = Role.Button) { onGameClick(game) } else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SlotLine(matchup.home, matchup.homeScore.takeIf { scoreShown }, winnerKey)
        SlotLine(matchup.away, matchup.awayScore.takeIf { scoreShown }, winnerKey)
        MatchupStateLine(matchup)
    }
}

@Composable
private fun SlotLine(
    slot: NflBracketSlot,
    score: Int?,
    winnerKey: TeamKey?,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        when (slot) {
            is NflBracketSlot.Tbd -> {
                Text(
                    stringResource(R.string.nfl_bracket_tbd),
                    Modifier.weight(1f).padding(start = SEED_WIDTH + SEED_GAP + CREST_SIZE + CREST_GAP),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Roux.accents.muted,
                )
            }

            is NflBracketSlot.Known -> {
                Text(
                    slot.seed?.toString().orEmpty(),
                    Modifier.width(SEED_WIDTH),
                    textAlign = TextAlign.End,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = Roux.accents.muted,
                )
                Spacer(Modifier.width(SEED_GAP))
                TeamLogo(slot.team, CREST_SIZE)
                Spacer(Modifier.width(CREST_GAP))
                val won = winnerKey != null && winnerKey == slot.team.key
                Text(
                    clubName(slot.team),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (won) FontWeight.Bold else FontWeight.Normal,
                    color = if (winnerKey != null && !won) Roux.accents.muted else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (score != null) {
            Text(
                score.toString(),
                Modifier.width(SCORE_WIDTH),
                textAlign = TextAlign.End,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * The line under a matchup's sides: the final or live state when there is one, the kickoff when the
 * feed states a real one, and a TBD date only for a real game whose time is not announced. A
 * placeholder kickoff is never printed as a time - midnight Eastern is the feed's stamp for "none".
 *
 * Drawn at the row's end, under the score column, so it reads as this game's caption rather than as a
 * heading for the next one.
 */
@Composable
private fun MatchupStateLine(matchup: NflBracketMatchup) {
    val kickoff = matchup.kickoff
    val text =
        when {
            matchup.state is GameState.Final -> stringResource(R.string.nfl_bracket_final)
            matchup.state is GameState.Live -> stringResource(R.string.nfl_bracket_live)
            kickoff != null && !matchup.kickoffIsPlaceholder -> kickoffLabel(kickoff)
            matchup.gameId != null -> stringResource(R.string.nfl_bracket_tbd)
            else -> return
        }
    val live = matchup.state is GameState.Live
    Text(
        text,
        Modifier.fillMaxWidth(),
        textAlign = TextAlign.End,
        style = MaterialTheme.typography.labelSmall,
        color = if (live) Roux.accents.signature else Roux.accents.muted,
    )
}

@Composable
private fun kickoffLabel(instant: Instant): String {
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    return remember(instant, locale, is24Hour) {
        val zone = ZoneId.systemDefault()
        val day =
            java.time.Instant
                .ofEpochMilli(instant.toEpochMilliseconds())
                .atZone(zone)
                .dayOfWeek
                .getDisplayName(TextStyle.FULL, locale)
        "$day ${clockLabel(instant, zone, is24Hour, locale)}"
    }
}

// ----- The row as a sentence ----------------------------------------------------------------------------------------

/**
 * What a screen reader says for one matchup, as one sentence: the round and conference, then the
 * matchup - or, once the game has a result, the result itself, and "To be decided" for a pairing
 * nobody has been named for yet.
 */
@Composable
private fun matchupDescription(matchup: NflBracketMatchup): String {
    val round = stringResource(roundName(matchup.round))
    val conference = matchup.conference?.let { stringResource(conferenceName(it)) }
    val home = matchup.home
    val away = matchup.away
    val homeScore = matchup.homeScore
    val awayScore = matchup.awayScore
    return when {
        matchup.state is GameState.Final && homeScore != null && awayScore != null -> {
            val winner = matchup.winnerTeam?.let { spokenClubName(it) }
            if (winner != null) {
                stringResource(R.string.nfl_bracket_a11y_final, spokenClub(home), homeScore, spokenClub(away), awayScore, winner)
            } else {
                stringResource(R.string.nfl_bracket_a11y_final_tied, spokenClub(home), homeScore, spokenClub(away), awayScore)
            }
        }

        matchup.state is GameState.Live && homeScore != null && awayScore != null -> {
            stringResource(R.string.nfl_bracket_a11y_live, spokenClub(home), homeScore, spokenClub(away), awayScore)
        }

        home is NflBracketSlot.Tbd && away is NflBracketSlot.Tbd -> {
            stringResource(R.string.nfl_bracket_a11y_tbd)
        }

        else -> {
            val kickoff = matchup.kickoff.takeIf { !matchup.kickoffIsPlaceholder }?.let { kickoffLabel(it) }
            when {
                conference != null && kickoff != null -> {
                    stringResource(R.string.nfl_bracket_a11y_scheduled, round, conference, spokenSlot(away), spokenSlot(home), kickoff)
                }

                conference != null -> {
                    stringResource(R.string.nfl_bracket_a11y_scheduled_tbd, round, conference, spokenSlot(away), spokenSlot(home))
                }

                kickoff != null -> {
                    stringResource(R.string.nfl_bracket_a11y_scheduled_neutral, round, spokenSlot(away), spokenSlot(home), kickoff)
                }

                else -> {
                    stringResource(R.string.nfl_bracket_a11y_scheduled_neutral_tbd, round, spokenSlot(away), spokenSlot(home))
                }
            }
        }
    }
}

@Composable
private fun spokenSlot(slot: NflBracketSlot): String =
    when (slot) {
        is NflBracketSlot.Tbd -> {
            stringResource(R.string.nfl_bracket_tbd)
        }

        is NflBracketSlot.Known -> {
            val name = spokenClubName(slot.team)
            slot.seed?.let { stringResource(R.string.nfl_bracket_a11y_seeded, it, name) } ?: name
        }
    }

/** A side's club alone, for a result sentence that already carries the score: no seed in the middle of it. */
@Composable
private fun spokenClub(slot: NflBracketSlot): String =
    when (slot) {
        is NflBracketSlot.Tbd -> stringResource(R.string.nfl_bracket_tbd)
        is NflBracketSlot.Known -> spokenClubName(slot.team)
    }

/** A club as a sentence names it: the feed's full name, its short one, or the abbreviation it stated. */
private fun spokenClubName(team: TeamRef): String =
    team.name?.takeIf { it.isNotBlank() } ?: team.shortName?.takeIf { it.isNotBlank() } ?: team.abbrev

/** A club as a row names it: short where the feed has one, so a row fits a phone. */
private fun clubName(team: TeamRef): String =
    team.shortName?.takeIf { it.isNotBlank() } ?: team.name?.takeIf { it.isNotBlank() } ?: team.abbrev

// ----- The matchup as a game ------------------------------------------------------------------------------------------

/**
 * The page a matchup opens, or null when it has none.
 *
 * Only a matchup with a feed game behind it whose clubs are both named is tappable: a projected pairing
 * has no game, and a feed placeholder with TBD sides names nobody - its summary may not even exist - so it
 * stays a read-only row. The game ids of placeholders still draw their date line; they just open nothing.
 */
private fun NflBracketMatchup.asGame(): Game? {
    val id = gameId ?: return null
    val homeTeam = (home as? NflBracketSlot.Known)?.team ?: return null
    val awayTeam = (away as? NflBracketSlot.Known)?.team ?: return null
    return Game(
        id = id,
        date = "",
        state = state ?: GameState.Scheduled,
        home = homeTeam,
        away = awayTeam,
        homeScore = homeScore,
        awayScore = awayScore,
        startTimeUtc = kickoff,
    )
}

private fun NflBracketMatchup.tag(index: Int): String =
    gameId?.let { "nfl.bracket.game.${it.value}" }
        ?: "nfl.bracket.matchup.${round.name}.${conference?.name ?: "SB"}.$index"

private fun roundName(round: NflBracketRound): Int =
    when (round) {
        NflBracketRound.WILD_CARD -> R.string.nfl_bracket_round_wild_card
        NflBracketRound.DIVISIONAL -> R.string.nfl_bracket_round_divisional
        NflBracketRound.CONFERENCE_CHAMPIONSHIP -> R.string.nfl_bracket_round_conference
        NflBracketRound.SUPER_BOWL -> R.string.nfl_bracket_round_super_bowl
    }

private fun conferenceName(conference: NflConference): Int =
    when (conference) {
        NflConference.AFC -> R.string.nfl_standings_afc
        NflConference.NFC -> R.string.nfl_standings_nfc
    }
