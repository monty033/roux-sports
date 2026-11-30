package net.montycasa.roux.data.repo

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import net.montycasa.roux.data.cache.CacheKey
import net.montycasa.roux.data.cache.CacheKind
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Instant

/** What the statistics loader asks for, where it files the answer, and what the caller is told when a request fails. */
class NflClubStatisticsRepositoryImplTest {
    private val buffaloBytes = fixture("buf")
    private val sanFranciscoBytes = fixture("sf")

    private class Harness(
        val repository: NflClubStatisticsRepositoryImpl,
        /** The club path each request named, in order. */
        val requests: List<String>,
        val cache: ResponseCache,
        val clock: MutableClock,
    )

    private fun fixture(club: String): ByteArray =
        NflClubStatisticsRepositoryImplTest::class.java
            .getResourceAsStream("/fx-nfl/2026-11-29/nfl-team-stats-$club.json")
            ?.use { it.readBytes() }
            ?: error("Fixture resource not found: nfl-team-stats-$club.json")

    private fun harness(
        responder: (
            suspend io.ktor.client.engine.mock.MockRequestHandleScope.(
                io.ktor.client.request.HttpRequestData,
            ) -> io.ktor.client.request.HttpResponseData
        )? = null,
    ): Harness {
        val requests = mutableListOf<String>()
        val engine =
            MockEngine { request ->
                requests += request.url.encodedPath
                responder?.invoke(this, request)
                    ?: respond(
                        buffaloBytes,
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
            }
        val clock = MutableClock()
        val cache = ResponseCache(FakeFileSystem(clock), DIRECTORY.toPath(), clock)
        val api = EspnApi(client = EspnHttpClientFactory.create(engine, "test-version"))
        val repository =
            NflClubStatisticsRepositoryImpl(
                api = api,
                cache = cache,
                clock = clock,
                ioDispatcher = Dispatchers.IO,
                zone = TimeZone.UTC,
            )
        return Harness(repository, requests, cache, clock)
    }

    private val bills = TeamKey(League.NFL, "BUF")

    @Test
    fun aClubStatisticsPayloadIsFetchedOnceAndThenServedFromTheCache() =
        runBlocking {
            val harness = harness()

            val first = harness.repository.statistics(bills)
            val second = harness.repository.statistics(bills)

            assertEquals("the second read must not reach the network", 1, harness.requests.size)
            assertEquals("/apis/site/v2/sports/football/nfl/teams/buf/statistics", harness.requests.single())
            assertEquals(11, first.data?.categories?.size)
            assertEquals(167, first.data?.categories?.sumOf { it.stats.size })
            assertEquals(Freshness.Fresh, second.freshness)
        }

    @Test
    fun aFailedFetchSurfacesTheMappedErrorWithNoStatistics() =
        runBlocking {
            val harness = harness { respond("nope", HttpStatusCode.InternalServerError) }

            val loadable = harness.repository.statistics(bills)

            assertEquals(LoadError.Http(500), loadable.error)
            assertEquals(Freshness.Missing, loadable.freshness)
            assertNull(loadable.data)
        }

    @Test
    fun theCacheKeyCarriesLeagueClubAndSeasonSoASecondClubDoesNotReadTheFirst() =
        runBlocking {
            val harness =
                harness { request ->
                    respond(
                        if ("/sf/" in request.url.encodedPath) sanFranciscoBytes else buffaloBytes,
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }

            val buffalo = harness.repository.statistics(bills)
            val sanFrancisco = harness.repository.statistics(TeamKey(League.NFL, "SF"))

            assertEquals(
                listOf(
                    "/apis/site/v2/sports/football/nfl/teams/buf/statistics",
                    "/apis/site/v2/sports/football/nfl/teams/sf/statistics",
                ),
                harness.requests,
            )
            assertEquals(
                "BUF",
                buffalo.data
                    ?.team
                    ?.key
                    ?.abbrev,
            )
            assertEquals(
                "SF",
                sanFrancisco.data
                    ?.team
                    ?.key
                    ?.abbrev,
            )
            assertTrue(harness.cache.get(CacheKey(CacheKind.ClubStatistics, "NFL-BUF-20262027")) != null)
            assertTrue(harness.cache.get(CacheKey(CacheKind.ClubStatistics, "NFL-SF-20262027")) != null)
        }

    private class MutableClock : Clock {
        private val instant: Instant = Instant.parse("2026-11-29T12:00:00Z")

        override fun now(): Instant = instant
    }

    private companion object {
        const val DIRECTORY = "/cache"
    }
}
