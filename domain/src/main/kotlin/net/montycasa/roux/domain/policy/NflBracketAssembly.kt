package net.montycasa.roux.domain.policy

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.NflBracket
import net.montycasa.roux.domain.model.NflBracketConference
import net.montycasa.roux.domain.model.NflBracketMatchup
import net.montycasa.roux.domain.model.NflBracketRound
import net.montycasa.roux.domain.model.NflBracketRoundSection
import net.montycasa.roux.domain.model.NflBracketSeed
import net.montycasa.roux.domain.model.NflBracketSlot
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflPostseasonWeek
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.TeamRef
import kotlin.time.Instant

/**
 * Assembles the playoff bracket from a calendar's postseason weeks and the conference standings.
 *
 * There is no bracket endpoint on the authorized host, and no seed or conference on a scoreboard game, so the
 * bracket is a join: the weeks give rounds, games, scores and winners; standings give each club its conference
 * and its playoff seed, joined by abbreviation. The scoreboard also ignores `season=`, so this covers the
 * current season only - the weeks it is handed are this calendar's, whichever season that is.
 *
 * The round comes from the calendar label, never the week number: "Wild Card" is week 1 in both calendar
 * shapes the feed has published, but the Super Bowl is week 4 in 2026's shape and week 5 in 2025's, where a
 * Pro Bowl week sits at 4. Labeling by week number would call that Pro Bowl the Super Bowl. Pro Bowl weeks
 * are excluded here as well as by the repository read that builds the week list, so neither layer can let an
 * exhibition into the bracket.
 *
 * A week whose [NflPostseasonWeek.games] is null - the week could not be read, fresh or cached - makes its
 * round unavailable, and the rest of the bracket assembles around it. A game whose clubs standings does not
 * name still shows, without a seed, filed under its opponent's conference when it has one; a game no club of
 * which standings names, outside the Super Bowl, has no conference to file under and is left out rather than
 * guessed into one. Both sides `TBD` is the feed's undecided placeholder: later rounds waiting on their
 * winners show as such placeholders per conference, with no feed game claimed for them, because the feed
 * states no conference for an unnamed game and splitting its placeholders between conferences would invent
 * the very linkage the bracket must not invent.
 *
 * The Super Bowl's sides are a home/away designation for a neutral site, not a conference assignment: its
 * matchup's conference is null however the feed designates them, and its clubs' conferences never pull it
 * into a conference round.
 */
object NflBracketAssembly {
    /** Where a kickoff's Eastern day and wall time are taken, the same zone the week index files games by. */
    private val EASTERN = TimeZone.of("America/New_York")

    /**
     * The bracket for [weeks] joined with [standings]: seeds 1-7 per conference, each conference's rounds in
     * played order, then the Super Bowl.
     *
     * When no available postseason game names a club yet, the bracket is [NflBracket.projected]: the Wild
     * Card pairings are the ones the current seeds would make (2v7, 3v6, 4v5, the 1 seed on a bye), derived
     * from standings, so they render even if the Wild Card week itself could not be read. Later rounds show
     * as TBD placeholders. Once any club is named, the projection clears and matchups are feed games.
     */
    fun assemble(
        weeks: List<NflPostseasonWeek>,
        standings: List<NflStandingTable>,
    ): NflBracket {
        val joined = JoinedStandings(standings)
        val byRound = weeksByRound(weeks)
        val projected =
            byRound.values.flatten().none { week ->
                week.games.orEmpty().any { game -> game.hasNamedClub() }
            }

        val conferences =
            NflConference.entries.map { conference ->
                val pairings =
                    if (projected) {
                        projectedPairings(conference, joined.seedsByConference[conference].orEmpty())
                    } else {
                        emptyList()
                    }
                NflBracketConference(
                    conference = conference,
                    seeds = joined.seedsByConference[conference].orEmpty(),
                    rounds =
                        listOf(
                            NflBracketRound.WILD_CARD,
                            NflBracketRound.DIVISIONAL,
                            NflBracketRound.CONFERENCE_CHAMPIONSHIP,
                        ).map { round ->
                            conferenceSection(
                                round = round,
                                conference = conference,
                                weeks = byRound[round].orEmpty(),
                                joined = joined,
                                projectedPairings = pairings.takeIf { round == NflBracketRound.WILD_CARD },
                            )
                        },
                )
            }

        return NflBracket(
            projected = projected,
            conferences = conferences,
            superBowl = superBowlSection(byRound[NflBracketRound.SUPER_BOWL].orEmpty(), joined),
        )
    }

    /** One conference round: its assigned feed games in feed order, filled out to the round's shape. */
    private fun conferenceSection(
        round: NflBracketRound,
        conference: NflConference,
        weeks: List<NflPostseasonWeek>,
        joined: JoinedStandings,
        projectedPairings: List<NflBracketMatchup>?,
    ): NflBracketRoundSection {
        val available = weeks.any { it.games != null }
        if (!projectedPairings.isNullOrEmpty()) {
            // The pairings are standings' statement, not the Wild Card week's, so they stand whether or not
            // that week could be read: December's bracket is the seeds and what they would make.
            return NflBracketRoundSection(round, projectedPairings, isAvailable = true)
        }
        if (!available) return NflBracketRoundSection(round, emptyList(), isAvailable = false)

        val assigned =
            weeks
                .flatMap { it.games.orEmpty() }
                .mapNotNull { game ->
                    val matchup = game.toMatchup(round, joined) ?: return@mapNotNull null
                    matchup.takeIf { it.conference == conference }
                }
        val fillers =
            List((expectedGames(round) - assigned.size).coerceAtLeast(0)) {
                synthetic(round, conference, NflBracketSlot.Tbd, NflBracketSlot.Tbd)
            }
        return NflBracketRoundSection(round, assigned + fillers, isAvailable = true)
    }

    /** The Super Bowl round: its feed game when the week was read, unavailable when it was not. */
    private fun superBowlSection(
        weeks: List<NflPostseasonWeek>,
        joined: JoinedStandings,
    ): NflBracketRoundSection {
        val round = NflBracketRound.SUPER_BOWL
        if (weeks.none { it.games != null }) return NflBracketRoundSection(round, emptyList(), isAvailable = false)

        val games =
            weeks
                .flatMap { it.games.orEmpty() }
                .mapNotNull { game -> game.toMatchup(round, joined) }
        val filled =
            if (games.isEmpty()) {
                games + synthetic(round, null, NflBracketSlot.Tbd, NflBracketSlot.Tbd)
            } else {
                games
            }
        return NflBracketRoundSection(round, filled, isAvailable = true)
    }

    /**
     * The Wild Card pairings the seeds in [seeds] would make, higher seed hosting: 2v7, 3v6, 4v5, with the
     * 1 seed's bye shown by its absence. A pairing with a missing seed is left out rather than inventing the
     * club standings did not state.
     */
    private fun projectedPairings(
        conference: NflConference,
        seeds: List<NflBracketSeed>,
    ): List<NflBracketMatchup> {
        val bySeed = seeds.associateBy { it.seed }
        return listOf(2 to 7, 3 to 6, 4 to 5).mapNotNull { (higher, lower) ->
            val home = bySeed[higher] ?: return@mapNotNull null
            val away = bySeed[lower] ?: return@mapNotNull null
            synthetic(
                NflBracketRound.WILD_CARD,
                conference,
                NflBracketSlot.Known(home.team, higher),
                NflBracketSlot.Known(away.team, lower),
            )
        }
    }

    /** A matchup no feed game stands behind: no game to tap to, no score, and no kickoff worth showing. */
    private fun synthetic(
        round: NflBracketRound,
        conference: NflConference?,
        home: NflBracketSlot,
        away: NflBracketSlot,
    ): NflBracketMatchup =
        NflBracketMatchup(
            round = round,
            conference = conference,
            home = home,
            away = away,
            gameId = null,
            state = null,
            homeScore = null,
            awayScore = null,
            winnerTeam = null,
            kickoff = null,
            kickoffIsPlaceholder = true,
        )

    /** A feed game as a bracket matchup, or null when it cannot be filed in the conference the round expects. */
    private fun Game.toMatchup(
        round: NflBracketRound,
        joined: JoinedStandings,
    ): NflBracketMatchup? {
        val homeSlot = slotFor(home, joined)
        val awaySlot = slotFor(away, joined)
        // The Super Bowl is neutral: its home/away designation must never be read as a conference.
        val conference =
            if (round == NflBracketRound.SUPER_BOWL) {
                null
            } else {
                joined.conferenceFor(home, homeSlot) ?: joined.conferenceFor(away, awaySlot) ?: return null
            }
        val kickoff = startTimeUtc
        return NflBracketMatchup(
            round = round,
            conference = conference,
            home = homeSlot,
            away = awaySlot,
            gameId = id,
            state = state,
            homeScore = homeScore,
            awayScore = awayScore,
            winnerTeam = winnerTeam(homeSlot, awaySlot),
            kickoff = kickoff,
            kickoffIsPlaceholder =
                kickoff == null ||
                    homeSlot is NflBracketSlot.Tbd ||
                    awaySlot is NflBracketSlot.Tbd ||
                    kickoff.isMidnightEastern(),
        )
    }

    /** The winner of a final game, by score; null unless the game is final and one side outscored the other. */
    private fun Game.winnerTeam(
        homeSlot: NflBracketSlot,
        awaySlot: NflBracketSlot,
    ): TeamRef? {
        if (state !is GameState.Final) return null
        val homeTotal = homeScore ?: return null
        val awayTotal = awayScore ?: return null
        return when {
            homeTotal > awayTotal -> (homeSlot as? NflBracketSlot.Known)?.team
            awayTotal > homeTotal -> (awaySlot as? NflBracketSlot.Known)?.team
            else -> null
        }
    }

    /** One side of a feed game: TBD when the feed names nobody there, else the club with standings' seed, if any. */
    private fun slotFor(
        team: TeamRef,
        joined: JoinedStandings,
    ): NflBracketSlot {
        if (team.isUnnamed()) return NflBracketSlot.Tbd
        return NflBracketSlot.Known(team, joined.seedFor(team.abbrev))
    }

    private fun JoinedStandings.conferenceFor(
        team: TeamRef,
        slot: NflBracketSlot,
    ): NflConference? {
        if (slot !is NflBracketSlot.Known) return null
        return conferenceFor(team.abbrev)
    }

    private fun Game.hasNamedClub(): Boolean = !home.isUnnamed() || !away.isUnnamed()

    /** The unnamed side: the feed's `TBD` placeholder, or a side the feed left with no abbreviation at all. */
    private fun TeamRef.isUnnamed(): Boolean {
        val abbrev = abbrev.trim()
        return abbrev.isEmpty() || abbrev.equals(TBD_ABBREV, ignoreCase = true)
    }

    /** A placeholder kickoff is stamped at midnight Eastern - `05:00Z` while January is on standard time. */
    private fun Instant.isMidnightEastern(): Boolean {
        val local = toLocalDateTime(EASTERN).time
        return local.hour == 0 && local.minute == 0 && local.second == 0 && local.nanosecond == 0
    }

    /** How many games a conference plays in [round]: seven clubs seeded, the 1 seed on a bye, single elimination. */
    private fun expectedGames(round: NflBracketRound): Int =
        when (round) {
            NflBracketRound.WILD_CARD -> 3
            NflBracketRound.DIVISIONAL -> 2
            NflBracketRound.CONFERENCE_CHAMPIONSHIP -> 1
            NflBracketRound.SUPER_BOWL -> 0
        }

    /** The postseason weeks grouped by the round their label names; Pro Bowl and unrecognized weeks drop out. */
    private fun weeksByRound(weeks: List<NflPostseasonWeek>): Map<NflBracketRound, List<NflPostseasonWeek>> =
        weeks
            .mapNotNull { week ->
                roundForLabel(week.label)?.let { round -> week to round }
            }.groupBy({ it.second }, { it.first })

    /**
     * The round a calendar [label] names, or null when it names none of the bracket's rounds.
     *
     * The Pro Bowl is excluded by name rather than by falling through: it is a postseason week in 2025's
     * calendar, between the Conference Championships and the Super Bowl, and any rule that treated every
     * postseason week as a bracket round would hand its game to whichever round its week number happened to
     * land on. "Conference Championships" (the 2026 calendar's plural) and "Conference Championship" (the
     * singular the docs table uses) name the same round.
     */
    private fun roundForLabel(label: String?): NflBracketRound? {
        val normalized = label?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            normalized.startsWith(PRO_BOWL_LABEL) -> null
            normalized.startsWith("wild card") -> NflBracketRound.WILD_CARD
            normalized.startsWith("divisional") -> NflBracketRound.DIVISIONAL
            normalized.startsWith("conference championship") -> NflBracketRound.CONFERENCE_CHAMPIONSHIP
            normalized.startsWith("super bowl") -> NflBracketRound.SUPER_BOWL
            else -> null
        }
    }

    /**
     * Standings as the bracket joins them: each club's conference and seed by abbreviation, and each
     * conference's seeds 1-7 in seed order.
     *
     * Which table is which conference is decided the way the standings screen decides it - by the words in
     * the table's own name ("American Football Conference"), falling back to the payload's order (AFC first)
     * when the feed words it differently - so the bracket and the table can never disagree about a club's
     * conference. A table the fallback cannot place contributes no seeds and no join.
     */
    private class JoinedStandings(
        tables: List<NflStandingTable>,
    ) {
        private val conferenceByAbbrev = mutableMapOf<String, NflConference>()
        private val seedByAbbrev = mutableMapOf<String, Int?>()

        val seedsByConference: Map<NflConference, List<NflBracketSeed>>

        init {
            val seeds = mutableMapOf<NflConference, MutableList<NflBracketSeed>>()
            tables.forEachIndexed { index, table ->
                val conference = conferenceOf(table.name) ?: NflConference.entries.getOrNull(index) ?: return@forEachIndexed
                table.rows.forEach { row ->
                    val key =
                        row.team.abbrev
                            .trim()
                            .uppercase()
                    if (key.isNotEmpty()) {
                        // The first table to state a club wins the join; a later restatement changes nothing.
                        if (key !in conferenceByAbbrev) {
                            conferenceByAbbrev[key] = conference
                            seedByAbbrev[key] = row.playoffSeed
                        }
                    }
                    val seed = row.playoffSeed
                    if (seed != null && seed in PLAYOFF_SEEDS) {
                        seeds.getOrPut(conference) { mutableListOf() } += NflBracketSeed(seed, row.team)
                    }
                }
            }
            seedsByConference =
                seeds.mapValues { (_, conferenceSeeds) ->
                    conferenceSeeds.sortedBy { it.seed }.distinctBy { it.seed }
                }
        }

        fun conferenceFor(abbrev: String): NflConference? = conferenceByAbbrev[abbrev.trim().uppercase()]

        fun seedFor(abbrev: String): Int? = seedByAbbrev[abbrev.trim().uppercase()]

        private fun conferenceOf(tableName: String): NflConference? {
            val name = tableName.lowercase()
            return NflConference.entries.firstOrNull { conference ->
                conferenceWords(conference).any { it in name }
            }
        }

        private fun conferenceWords(conference: NflConference): List<String> =
            when (conference) {
                NflConference.AFC -> listOf("american", "afc")
                NflConference.NFC -> listOf("national", "nfc")
            }
    }

    private const val TBD_ABBREV = "TBD"
    private const val PRO_BOWL_LABEL = "pro bowl"

    /** The seeds that make a conference's playoffs; the table states more for clubs already out of it. */
    private val PLAYOFF_SEEDS = 1..7
}
