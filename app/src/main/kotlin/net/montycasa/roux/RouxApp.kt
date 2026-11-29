package net.montycasa.roux

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.serviceLoaderEnabled
import coil3.svg.SvgDecoder
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.data.net.NhlApi
import net.montycasa.roux.data.net.NhlHttpClientFactory
import net.montycasa.roux.data.prefs.DataStorePreferencesRepository
import net.montycasa.roux.data.repo.clubRosterRepository
import net.montycasa.roux.data.repo.clubScheduleRepository
import net.montycasa.roux.data.repo.clubStatsRepository
import net.montycasa.roux.data.repo.gameDetailRepository
import net.montycasa.roux.data.repo.leagueStatsRepository
import net.montycasa.roux.data.repo.nflClubRosterRepository
import net.montycasa.roux.data.repo.nflClubScheduleRepository
import net.montycasa.roux.data.repo.nflClubStatisticsRepository
import net.montycasa.roux.data.repo.nflGameDetailRepository
import net.montycasa.roux.data.repo.nflPlayerRepository
import net.montycasa.roux.data.repo.nflScoresRepository
import net.montycasa.roux.data.repo.nflStandingsRepository
import net.montycasa.roux.data.repo.nflTeamsRepository
import net.montycasa.roux.data.repo.playerProfileRepository
import net.montycasa.roux.data.repo.scoresRepository
import net.montycasa.roux.data.repo.standingsRepository
import net.montycasa.roux.domain.repo.ClubRosterRepository
import net.montycasa.roux.domain.repo.ClubScheduleRepository
import net.montycasa.roux.domain.repo.ClubStatsRepository
import net.montycasa.roux.domain.repo.GameDetailRepository
import net.montycasa.roux.domain.repo.LeagueStatsRepository
import net.montycasa.roux.domain.repo.NflClubRosterRepository
import net.montycasa.roux.domain.repo.NflClubScheduleRepository
import net.montycasa.roux.domain.repo.NflClubStatisticsRepository
import net.montycasa.roux.domain.repo.NflGameDetailRepository
import net.montycasa.roux.domain.repo.NflPlayerRepository
import net.montycasa.roux.domain.repo.NflStandingsRepository
import net.montycasa.roux.domain.repo.NflTeamsRepository
import net.montycasa.roux.domain.repo.PlayerProfileRepository
import net.montycasa.roux.domain.repo.PreferencesRepository
import net.montycasa.roux.domain.repo.ScoresRepository
import net.montycasa.roux.domain.repo.StandingsRepository
import net.montycasa.roux.notify.RouxWorkerFactory
import net.montycasa.roux.notify.gameWatchReconciler
import okio.Path
import okio.Path.Companion.toPath
import kotlin.time.Clock

/**
 * Application entry point. Owns exactly one [AppContainer] for the process.
 *
 * The container is `by lazy` on purpose: DataStore permits one live instance per file per process and
 * refuses a second one at first use, so construction has to happen once and be shared. Building it eagerly in
 * `onCreate` would also be correct; lazily, a process that never touches prefs or the cache never opens them.
 */
open class RouxApp :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {
    /** Overridable so integration tests replace the engine while exercising the production wiring. */
    open val container: AppContainer by lazy {
        AppContainer(
            filesDir = filesDir.absolutePath.toPath(),
            engine = OkHttp.create(),
            version = versionName(),
        )
    }

    /**
     * Runs the background bookkeeping this process owns, on a scope that dies with it.
     *
     * Nothing here holds the process open: a pass interrupted by the user leaving is work the periodic worker
     * does again, so there is no reason to make the app wait for it.
     */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * How many start-up passes this process has begun.
     *
     * Read by `NotificationsIntegrationTest`: "the app reconciles when it opens" is otherwise observable only
     * by waiting on a network call, which is the kind of assertion that passes because of what it misses.
     */
    internal var startUpPasses = 0
        private set

    override fun onCreate() {
        super.onCreate()
        startWatchMaintenance()
    }

    /**
     * Puts the scheduled watches back in step with what the user follows, as soon as the app opens.
     *
     * The periodic worker gets there eventually - twelve hours is its interval - and until it does, a game
     * that started while the app was closed goes unwatched even though the user has just opened the app and
     * can see it on Scores. Reconciliation is idempotent by contract, so the second path costs one comparison
     * per followed game rather than a duplicate notification.
     *
     * `open` so an integration test can drive this without a network, and `suspend` so the test awaits the
     * same call the app makes rather than racing it.
     */
    internal open suspend fun reconcileWatches() {
        gameWatchReconciler(this, container).reconcile()
    }

    private fun startWatchMaintenance() {
        startUpPasses++
        appScope.launch {
            try {
                // Not gated on favourites: an alert can be on for any team. But with no alert on anywhere nothing
                // can be wanted, and reading the slate (the network, on a cold device) would only say so.
                if (!container.preferences.anyTeamAlertsOn()) return@launch
                reconcileWatches()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A slate that will not load, or a WorkManager that is not ready yet, leaves the existing
                // watches exactly as they are - which is what the user asked for. The periodic pass retries.
            }
        }
    }

    /**
     * WorkManager's configuration, supplied on demand rather than by its content provider.
     *
     * The provider initialises WorkManager before `Application.onCreate` finishes and without this app's
     * factory, so every worker would be built by reflection - and a worker that opened its own store would
     * be refused by DataStore. The manifest removes that initializer; this is what replaces it.
     */
    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setWorkerFactory(RouxWorkerFactory(container))
                .build()

    /**
     * Whether badges and crests may fetch artwork.
     *
     * The shipped app does. A test that records screenshots overrides this to false, because the references were
     * recorded without artwork: a capture that can reach a host records whatever that host answered that minute.
     */
    open val teamArtworkEnabled: Boolean
        get() = true

    /**
     * Coil shares the data client's engine and NHL host boundary. Supplying the fetcher explicitly
     * prevents Coil from choosing a client of its own for team logos.
     */
    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: Context): ImageLoader =
        ImageLoader
            .Builder(context)
            .serviceLoaderEnabled(false)
            .components {
                add(
                    LogoFetcherRouter(
                        nhl = KtorNetworkFetcherFactory(httpClient = container.httpClient),
                        espn = KtorNetworkFetcherFactory(httpClient = container.espnHttpClient),
                    ),
                )
                add(SvgDecoder.Factory())
            }.build()

    /**
     * The User-Agent carries the app version so an NHL-side complaint can be traced to a build.
     * `getPackageInfo(String, Int)` is deprecated on API 33 in favour of the `PackageInfoFlags`
     * overload, which needs API 33 while minSdk is 31 - so the old call is the correct one here.
     */
    @Suppress("DEPRECATION")
    private fun versionName(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: UNKNOWN_VERSION

    private companion object {
        const val UNKNOWN_VERSION = "dev"
    }
}

/**
 * Manual dependency injection for the whole app: one place where the network engine, the clock, the cache
 * and the preference store are chosen, so every other type can take them as parameters.
 *
 * The engine and the clock are constructor parameters rather than defaults read from the platform, because
 * a test that cannot substitute them cannot observe anything except the real NHL and the real time.
 *
 * [preferences] is deliberately a `val`, so this container cannot hand two different stores to two callers:
 * one instance per container is what keeps the single-DataStore rule true in practice. The rule itself is
 * DataStore's - it refuses a second live instance over one file at first use, not at construction, which is
 * what `aSecondContainerOverTheSameFilesDirIsRefused` pins.
 */
class AppContainer(
    filesDir: Path,
    engine: HttpClientEngine,
    val clock: Clock = Clock.System,
    /**
     * The version that reaches the User-Agent. A `val` because a test has to be able to compare the value the
     * container carries with the one the package manager reports: the fallback below only exists for the case
     * where the platform reports no version at all, and a release build must never ship that fallback.
     */
    val version: String = "dev",
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    val httpClient: HttpClient = NhlHttpClientFactory.create(engine, version)

    /** The ESPN boundary for NFL data and logos. Separate from [httpClient] so neither league reaches the other's hosts. */
    val espnHttpClient: HttpClient = EspnHttpClientFactory.create(engine, version)

    /** Undocumented NHL API behind the allowlist that [httpClient] enforces. */
    val api: NhlApi = NhlApi(httpClient)

    /** ESPN's NFL scoreboard behind the allowlist that [espnHttpClient] enforces. */
    val espnApi: EspnApi = EspnApi(espnHttpClient)

    val cacheDirectory: Path = filesDir / "nhl-cache"

    val cache: ResponseCache =
        ResponseCache(
            directory = cacheDirectory,
            clock = clock,
        )

    val preferences: PreferencesRepository =
        DataStorePreferencesRepository(
            directory = filesDir / "datastore",
            scope = scope,
        )

    val scores: ScoresRepository = scoresRepository(api = api, cache = cache, clock = clock)

    /** NFL scores, on their own cache kind so an NHL day and an NFL day cannot evict or be read as each other. */
    val nflScores: ScoresRepository = nflScoresRepository(api = espnApi, cache = cache, clock = clock)

    /** The NFL table, on its own cache kind so a hockey table and a football table can never be read as each other. */
    val nflStandings: NflStandingsRepository = nflStandingsRepository(api = espnApi, cache = cache, clock = clock)

    /**
     * The football clubs, grouped by the divisions [nflStandings] loads, so the grouping shares that cache rather than
     * asking the feed for the same tables a second time.
     */
    val nflTeams: NflTeamsRepository =
        nflTeamsRepository(api = espnApi, cache = cache, standings = nflStandings, clock = clock)

    /** One club's football season, cached per club. */
    val nflSchedule: NflClubScheduleRepository = nflClubScheduleRepository(api = espnApi, cache = cache, clock = clock)

    /** One club's football roster, on its own cache kind so a roster refresh cannot evict that club's season. */
    val nflRoster: NflClubRosterRepository = nflClubRosterRepository(api = espnApi, cache = cache, clock = clock)

    /** One club's football statistics, keyed by league, club and season for the Team Stats tab. */
    val nflTeamStatistics: NflClubStatisticsRepository =
        nflClubStatisticsRepository(api = espnApi, cache = cache, clock = clock)

    /** One football game's summary, keyed by ESPN event id on its own cache kind. */
    val nflGameDetail: NflGameDetailRepository = nflGameDetailRepository(api = espnApi, cache = cache, clock = clock)

    /** One football player's profile and game log, on NFL-qualified cache kinds. */
    val nflPlayer: NflPlayerRepository = nflPlayerRepository(api = espnApi, cache = cache, clock = clock)

    val standings: StandingsRepository = standingsRepository(api = api, cache = cache, clock = clock)

    /** A club's whole-season schedule, cached per club and season for six hours. */
    val clubSchedule: ClubScheduleRepository =
        clubScheduleRepository(api = api, cache = cache, clock = clock)

    /** Alias for [clubSchedule], for callers that read more naturally without the club prefix. */
    val schedule: ClubScheduleRepository get() = clubSchedule

    /** A club's current roster, with its own six-hour entry. */
    val clubRoster: ClubRosterRepository =
        clubRosterRepository(api = api, cache = cache, clock = clock)

    /** A club's season skater and goalie statistics, with its own six-hour entry. */
    val clubStats: ClubStatsRepository =
        clubStatsRepository(api = api, cache = cache, clock = clock)

    /** Alias for [clubStats], for callers that read more naturally without the club prefix. */
    val stats: ClubStatsRepository get() = clubStats

    /** Every club's season totals in one league table, with its own six-hour entry and cache kind. */
    val leagueStats: LeagueStatsRepository =
        leagueStatsRepository(api = api, cache = cache, clock = clock)

    /** One player's landing page, cached per player for six hours. */
    val playerProfile: PlayerProfileRepository =
        playerProfileRepository(api = api, cache = cache, clock = clock)

    /** The game page's three endpoints, each cached on its own so a landing-page burst cannot evict them. */
    val gameDetail: GameDetailRepository =
        gameDetailRepository(api = api, cache = cache, clock = clock)

    /**
     * Closes both HTTP clients and cancels this container's scope, waiting for the preference store's
     * coroutines to finish. A closed container's repositories and clients must not be used again, and the
     * [scope] belongs to this container, so it must not be shared with another one.
     *
     * This waits for the scope, not for DataStore to drop its claim on the file: that happens just after
     * the coroutines complete, so a same-process reopen can still be refused for a moment. The app opens
     * one container per process and never reopens, so only tests meet that window - and they retry, as
     * `DataStorePreferencesRepositoryTest.openWhenReleased` documents.
     *
     * The clients are closed in a `finally` because a caller cancelled while the join is suspended would
     * otherwise leave them open, and the ESPN client is closed in an inner one so that it is still closed when
     * closing the NHL client throws.
     */
    suspend fun close() {
        try {
            scope.coroutineContext.job.cancelAndJoin()
        } finally {
            try {
                httpClient.close()
            } finally {
                espnHttpClient.close()
            }
        }
    }
}
