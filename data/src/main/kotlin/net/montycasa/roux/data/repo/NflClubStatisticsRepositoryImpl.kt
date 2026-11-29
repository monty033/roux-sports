package net.montycasa.roux.data.repo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import net.montycasa.roux.data.cache.CacheKey
import net.montycasa.roux.data.cache.CacheKind
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.ApiResult
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHostNotAllowedException
import net.montycasa.roux.data.net.RateLimited
import net.montycasa.roux.data.nfl.NflTeamStatisticsAdapter
import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.policy.FreshnessPolicy
import net.montycasa.roux.domain.policy.LeagueCalendar
import net.montycasa.roux.domain.repo.NflClubStatisticsRepository
import okio.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Cache-first loader for one football club's season statistics.
 *
 * The order is the same one every loader here uses: a fresh cache answers without a request, a stale one is refreshed
 * and kept as the fallback, and only a failure with nothing cached surfaces as an error with no statistics. The entry is
 * keyed by league, club and season, so two clubs' numbers - or the same abbreviation in the other league - can never be
 * read as each other.
 *
 * The lifetime is the schedule's six hours: statistics move after a game, and a tab switch must not spend a request
 * learning that nothing has changed.
 */
internal class NflClubStatisticsRepositoryImpl(
    private val api: EspnApi,
    private val cache: ResponseCache,
    private val clock: Clock = Clock.System,
    private val ioDispatcher: CoroutineContext = Dispatchers.IO,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) : NflClubStatisticsRepository {
    override suspend fun statistics(club: TeamKey): Loadable<NflTeamStatistics?> =
        withContext(ioDispatcher) {
            val key = cacheKey(club)
            val cached = readCached(key)
            val maxAge = FreshnessPolicy.nflTeamStatsMaxAge()
            if (cached != null && !isStale(cached.fetchedAt, maxAge)) {
                return@withContext Loadable(cached.statistics, Freshness.Fresh, null)
            }

            val result =
                try {
                    api.teamStatistics(club.abbrev)
                } catch (limited: RateLimited) {
                    return@withContext fallBack(cached, LoadError.Http(status = 429, retryAfter = limited.retryAfter))
                } catch (blocked: EspnHostNotAllowedException) {
                    return@withContext fallBack(cached, LoadError.Blocked(blocked.host))
                }

            when (result) {
                is ApiResult.Success -> {
                    when (val parsed = NflTeamStatisticsAdapter.parse(result.bytes.decodeToString())) {
                        is ParseResult.Success -> {
                            try {
                                // The bytes the server sent, so a later reader parses exactly what arrived.
                                cache.put(CacheKey(CacheKind.ClubStatistics, key), result.bytes, clock.now())
                                Loadable(parsed.value, Freshness.Fresh, null)
                            } catch (_: IOException) {
                                // The answer is good; the disk is what failed.
                                Loadable(parsed.value, Freshness.Fresh, LoadError.Local)
                            }
                        }

                        is ParseResult.Failure -> {
                            fallBack(cached, LoadError.Parse)
                        }
                    }
                }

                is ApiResult.HttpError -> {
                    fallBack(cached, LoadError.Http(result.status))
                }

                is ApiResult.NetworkError -> {
                    fallBack(cached, LoadError.Network)
                }
            }
        }

    /** The league is part of the key: ten NFL abbreviations also name an NHL club. */
    private fun cacheKey(club: TeamKey): String {
        val season = LeagueCalendar.seasonId(clock.now(), zone)
        return "${club.league.id.uppercase()}-${club.abbrev.uppercase()}-$season"
    }

    /** A cached body that no longer parses counts as absent: it is not evidence that the feed failed. */
    private suspend fun readCached(key: String): CachedStatistics? {
        val entry =
            try {
                cache.get(CacheKey(CacheKind.ClubStatistics, key))
            } catch (_: IOException) {
                null
            } ?: return null
        val parsed = NflTeamStatisticsAdapter.parse(entry.bytes.decodeToString())
        if (parsed !is ParseResult.Success) return null
        return CachedStatistics(parsed.value, entry.fetchedAt)
    }

    private fun isStale(
        fetchedAt: Instant,
        maxAge: Duration,
    ): Boolean = clock.now() - fetchedAt > maxAge

    private fun fallBack(
        cached: CachedStatistics?,
        error: LoadError,
    ): Loadable<NflTeamStatistics?> =
        if (cached != null) {
            Loadable(cached.statistics, Freshness.Stale(cached.fetchedAt), error)
        } else {
            Loadable(null, Freshness.Missing, error)
        }

    private data class CachedStatistics(
        val statistics: NflTeamStatistics,
        val fetchedAt: Instant,
    )
}

/**
 * Builds the football club statistics loader.
 *
 * The implementation stays internal so the wire shape never becomes part of what `:data` publishes.
 */
fun nflClubStatisticsRepository(
    api: EspnApi,
    cache: ResponseCache,
    clock: Clock = Clock.System,
    ioDispatcher: CoroutineContext = Dispatchers.IO,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): NflClubStatisticsRepository = NflClubStatisticsRepositoryImpl(api, cache, clock, ioDispatcher, zone)
