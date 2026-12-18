package net.montycasa.roux.ui.standings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.NflBracket
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.policy.LeagueCalendar
import net.montycasa.roux.domain.repo.NflStandingsRepository
import net.montycasa.roux.domain.repo.ScoresRepository
import kotlin.time.Clock

/**
 * The questions the football standings page answers. The conference switcher applies to the first two; the
 * Bracket shows both conferences at once, and the League table has no conference at all.
 */
enum class NflStandingsTab {
    Division,
    Conference,
    League,
    Bracket,
}

/** One read of the feed, kept with the freshness and error that came with it so a tab can show its own. */
data class NflStandingsLoad(
    val tables: List<NflStandingTable>,
    val stale: Freshness.Stale? = null,
    val error: LoadError? = null,
)

data class NflStandingsUiState(
    /** What the selected tab draws: four divisions, one conference, or all thirty-two clubs under one blank title. */
    val tables: List<NflStandingTable> = emptyList(),
    val tab: NflStandingsTab = NflStandingsTab.Division,
    val conference: NflConference = NflConference.AFC,
    /** True from the first request until the selected tab has either rows or an answer. */
    val loading: Boolean = true,
    val error: LoadError? = null,
    val stale: Freshness.Stale? = null,
    val isRefreshing: Boolean = false,
    // What has been read so far. Switching tab or conference reads from here, so it never costs a request: the
    // conference tables arrive once, and each conference's divisions the first time that conference is looked at.
    val conferenceLoad: NflStandingsLoad? = null,
    val divisionLoads: Map<NflConference, NflStandingsLoad> = emptyMap(),
    // The Bracket tab's own read, kept apart from the tables: it is assembled from the same standings read plus
    // this calendar's postseason weeks. Null until the tab is first opened, so no other tab pays for it.
    val bracket: NflBracket? = null,
    val bracketLoading: Boolean = false,
    val bracketError: LoadError? = null,
)

/**
 * The football standings page's state.
 *
 * Shaped like the hockey [StandingsViewModel] where the two overlap (`loading`, `error`, `stale`, a table list and the
 * selection), and different where football is: the feed publishes the conference level and the division level as
 * separate payloads, so the divisions are read lazily per conference rather than all at once.
 *
 * Whether a game is live is not known here, for the same reason it is not in the hockey model: no live-game signal
 * reaches the standings page, so every read passes `anyGameLive = false` and the repository applies its idle window.
 */
class NflStandingsViewModel(
    private val standings: NflStandingsRepository,
    /** The NFL scores repository the Bracket tab assembles its postseason weeks through. */
    private val scores: ScoresRepository,
    /** The app clock and zone: the bracket is asked for by the viewer's civil day, as Scores asks. */
    private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(NflStandingsUiState())
    val uiState: StateFlow<NflStandingsUiState> = mutableState.asStateFlow()

    // Declared before the init block that starts the first read: a dispatcher that runs the launch inline would
    // otherwise reach this map before it exists. A value is the answer a read in flight will give: a second caller
    // of the same source waits on it instead of making a second request.
    private val inFlight = mutableMapOf<Source, CompletableDeferred<NflStandingsLoad>>()

    // A bracket read is running. Set at the top of the read, before it first suspends, so two quick selections
    // cannot start two.
    private var bracketInFlight = false

    init {
        refresh()
    }

    /**
     * What a tab would draw from the tables already read, without selecting it.
     *
     * The page slides its neighbours sideways, so the pages it is not showing still have to draw while the gesture is in
     * flight - and the conference is part of what a page is. Answering with the selected conference's rows is what made
     * the incoming page draw the outgoing one's table for a moment and then repaint: the page was correct, its data was
     * the neighbour's. Reading a page is free once it has arrived - the same cache [selectTab] switches from - so this
     * answers from that cache and asks for nothing.
     */
    fun tablesFor(
        tab: NflStandingsTab,
        conference: NflConference,
    ): List<NflStandingTable> = shown(mutableState.value.copy(tab = tab, conference = conference)).tables

    fun selectTab(tab: NflStandingsTab) {
        mutableState.update { shown(it.copy(tab = tab)) }
        loadMissing()
    }

    fun selectConference(conference: NflConference) {
        mutableState.update { shown(it.copy(conference = conference)) }
        loadMissing()
    }

    /**
     * Reads the conference tables and, when the tab needs them, the selected conference's divisions. A repeat reads
     * every table this page already holds again - the repository answers from its cache while that is fresh - so a
     * retry cannot leave one tab newer than another. On the Bracket tab it refreshes the join's two halves: the
     * standings tables again, and the bracket itself forced, so the weeks are refetched even when fresh.
     */
    fun refresh() {
        if (mutableState.value.isRefreshing) return
        mutableState.update { it.copy(isRefreshing = true) }
        viewModelScope.launch {
            val held = mutableState.value
            try {
                if (held.tab == NflStandingsTab.Bracket) {
                    read(Source.Conferences)
                    readBracket(force = true)
                } else {
                    // The source the page is showing goes first, so what is on screen is the first thing to arrive.
                    val sources =
                        buildList {
                            add(if (held.tab == NflStandingsTab.Division) Source.Divisions(held.conference) else Source.Conferences)
                            add(Source.Conferences)
                            held.divisionLoads.keys.forEach { add(Source.Divisions(it)) }
                        }.distinct()
                    sources.forEach { read(it) }
                }
            } finally {
                mutableState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    /** A tab or conference the page has not read yet: ask for exactly that one source, once. */
    private fun loadMissing() {
        val state = mutableState.value
        when (state.tab) {
            NflStandingsTab.Division -> {
                Source
                    .Divisions(state.conference)
                    .takeIf { it.conference !in state.divisionLoads }
                    ?.let(::readInBackground)
            }

            NflStandingsTab.Conference, NflStandingsTab.League -> {
                Source
                    .Conferences
                    .takeIf { state.conferenceLoad == null }
                    ?.let(::readInBackground)
            }

            NflStandingsTab.Bracket -> {
                // Nothing is fetched for the bracket until this tab is selected: the other tabs never reach here.
                if (state.bracket != null || bracketInFlight) return
                // Marked loading before the coroutine starts, so the tab never flashes its empty message first.
                mutableState.update { shown(it.copy(bracketLoading = true, bracketError = null)) }
                viewModelScope.launch { readBracket(force = false) }
            }
        }
    }

    private fun readInBackground(source: Source) {
        if (source in inFlight) return
        viewModelScope.launch { read(source) }
    }

    /**
     * One source's tables, stored in the state. A read already in flight for the same source is joined rather
     * than repeated, and its answer returned: the Bracket tab needs the conference tables the moment they land,
     * whichever tab asked for them.
     */
    private suspend fun read(source: Source): NflStandingsLoad {
        inFlight[source]?.let { return it.await() }
        val answer = CompletableDeferred<NflStandingsLoad>()
        inFlight[source] = answer
        try {
            val load =
                try {
                    when (source) {
                        Source.Conferences -> standings.conferences(anyGameLive = false)
                        is Source.Divisions -> standings.divisions(source.conference, anyGameLive = false)
                    }.toLoad()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A cache that cannot be written is not a network failure, and it must not escape the scope and
                    // take the app down. Whatever was already on screen stays: the table did not stop being the
                    // table because this read failed.
                    val previous = loadOf(mutableState.value, source)
                    NflStandingsLoad(previous?.tables.orEmpty(), previous?.stale, LoadError.Local)
                }
            mutableState.update { state -> shown(store(state, source, load)) }
            answer.complete(load)
            return load
        } finally {
            inFlight.remove(source)
        }
    }

    /**
     * The Bracket tab's read: the conference tables first (the same read every tab makes, so opening the bracket
     * after them costs no extra request), then the bracket assembled from those tables and this calendar's
     * postseason weeks.
     *
     * [force] is a pull: the weeks are refetched even when fresh. The tables are re-read by the repository's own
     * freshness rules, as on every tab. A week that cannot be read is an unavailable round inside the bracket,
     * not an error here; only a thrown read (a local failure) becomes [NflStandingsUiState.bracketError].
     */
    private suspend fun readBracket(force: Boolean) {
        if (bracketInFlight) return
        bracketInFlight = true
        mutableState.update { shown(it.copy(bracketLoading = true, bracketError = null)) }
        try {
            val held = mutableState.value.conferenceLoad
            val tables = held?.tables ?: read(Source.Conferences).tables
            if (tables.isEmpty()) {
                mutableState.update { state ->
                    shown(state.copy(bracketLoading = false, bracketError = state.conferenceLoad?.error))
                }
                return
            }
            val bracket = scores.loadNflBracket(today(), tables, forceRefresh = force)
            mutableState.update { state -> shown(state.copy(bracket = bracket, bracketLoading = false)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutableState.update { state -> shown(state.copy(bracketLoading = false, bracketError = LoadError.Local)) }
        } finally {
            bracketInFlight = false
        }
    }

    private fun today(): String = LeagueCalendar.leagueDay(clock.now(), zone)

    private fun Loadable<List<NflStandingTable>>.toLoad() = NflStandingsLoad(data.orEmpty(), freshness as? Freshness.Stale, error)

    private fun loadOf(
        state: NflStandingsUiState,
        source: Source,
    ): NflStandingsLoad? =
        when (source) {
            Source.Conferences -> state.conferenceLoad
            is Source.Divisions -> state.divisionLoads[source.conference]
        }

    private fun store(
        state: NflStandingsUiState,
        source: Source,
        load: NflStandingsLoad,
    ): NflStandingsUiState =
        when (source) {
            Source.Conferences -> state.copy(conferenceLoad = load)
            is Source.Divisions -> state.copy(divisionLoads = state.divisionLoads + (source.conference to load))
        }

    /** Derives what the selected tab draws from what has been read. */
    private fun shown(state: NflStandingsUiState): NflStandingsUiState {
        val load =
            when (state.tab) {
                NflStandingsTab.Division -> state.divisionLoads[state.conference]
                else -> state.conferenceLoad
            }
        val tables =
            when (state.tab) {
                NflStandingsTab.Division -> {
                    load?.tables.orEmpty()
                }

                NflStandingsTab.Conference -> {
                    load
                        ?.tables
                        ?.let { conferenceTable(it, state.conference) }
                        ?.let { listOf(it.copy(rows = seedOrder(it.rows))) }
                        .orEmpty()
                }

                NflStandingsTab.League -> {
                    load
                        ?.tables
                        ?.flatMap { it.rows }
                        ?.let { listOf(NflStandingTable("", leagueOrder(it))) }
                        .orEmpty()
                }

                NflStandingsTab.Bracket -> {
                    // The bracket page draws no table: its content is the bracket, and the freshness it reports is
                    // the standings read's, because the bracket is a join of that read and the postseason weeks.
                    emptyList()
                }
            }
        val bracketPage = state.tab == NflStandingsTab.Bracket
        return state.copy(
            tables = tables,
            loading = if (bracketPage) state.bracketLoading && state.bracket == null else load == null,
            error = if (bracketPage) state.bracketError ?: state.conferenceLoad?.error else load?.error,
            stale = if (bracketPage) state.conferenceLoad?.stale else load?.stale,
        )
    }

    private sealed interface Source {
        data object Conferences : Source

        data class Divisions(
            val conference: NflConference,
        ) : Source
    }
}

/**
 * The table the feed published for [conference].
 *
 * The conference payload names its two tables ("American Football Conference") but carries no conference id the domain
 * keeps, so the name is the only statement of which is which. The match is on the name's own words; when the feed words
 * it differently, the feed's order (AFC first) is used rather than showing nothing.
 */
internal fun conferenceTable(
    tables: List<NflStandingTable>,
    conference: NflConference,
): NflStandingTable? =
    tables.firstOrNull { table -> conferenceWords(conference).any { it in table.name.lowercase() } }
        ?: tables.getOrNull(conference.ordinal)

/**
 * The conference whose table states [teamKey], decided the same way [conferenceTable] decides which table is which, so
 * a club page and the standings tab can never disagree about the club's conference.
 *
 * The fallback is the table's own place in the payload, which is how the feed orders them (AFC first). Null when no
 * table states the club at all.
 */
internal fun conferenceOf(
    tables: List<NflStandingTable>,
    teamKey: TeamKey,
): NflConference? {
    val table = tables.firstOrNull { candidate -> candidate.rows.any { it.team.key == teamKey } } ?: return null
    val name = table.name.lowercase()
    return NflConference.entries.firstOrNull { conference -> conferenceWords(conference).any { it in name } }
        ?: NflConference.entries.getOrNull(tables.indexOf(table))
}

/** The words a conference's table name is written with; the feed spells it out ("American Football Conference"). */
private fun conferenceWords(conference: NflConference): List<String> =
    when (conference) {
        NflConference.AFC -> listOf("american", "afc")
        NflConference.NFC -> listOf("national", "nfc")
    }

/**
 * Orders one conference by playoff seed: the seeded clubs 1, 2, 3 ... in order, then any club the feed gave no seed,
 * in the feed's own order.
 *
 * The feed's conference table is ranked by record, not by seed, and the two disagree whenever a division leader has a
 * worse record than a wild card: in the captured NFC table the third and fourth seeds sit below the eighth and ninth.
 * The playoff line is drawn after the seventh seed, so a table in record order would put two playoff clubs below it.
 * The seeds are the feed's own figures, so ordering by them states nothing the feed did not.
 */
internal fun seedOrder(rows: List<NflStandingRow>): List<NflStandingRow> = rows.sortedWith(compareBy(nullsLast()) { it.playoffSeed })

/**
 * The league page's order: win percentage, then point differential, then points for, then abbreviation.
 *
 * The app sorts here although the feed's own tables are already ranked, because they are ranked *within* a conference:
 * combining the two conferences into one list needs a rule, and this is football's. Win percentage is read as a number
 * from the feed's display string (".889"), higher first, so the order does not depend on how the text compares. A club
 * with a missing figure sorts after every club that has one, and the abbreviation settles whatever is still level, so
 * the same feed always produces the same page.
 */
internal fun leagueOrder(rows: List<NflStandingRow>): List<NflStandingRow> =
    rows.sortedWith(
        compareByDescending<NflStandingRow, Double?>(nullsFirst()) { it.winPercent?.toDoubleOrNull() }
            .thenByDescending(nullsFirst()) { it.differential }
            .thenByDescending(nullsFirst()) { it.pointsFor }
            .thenBy { it.team.abbrev },
    )
