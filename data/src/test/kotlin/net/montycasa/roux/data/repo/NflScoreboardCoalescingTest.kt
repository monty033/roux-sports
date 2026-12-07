package net.montycasa.roux.data.repo

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.montycasa.roux.data.Fixtures
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.data.net.NhlApi
import net.montycasa.roux.data.net.NhlHttpClientFactory
import net.montycasa.roux.data.nfl.NflScoreboardAdapter
import net.montycasa.roux.data.nhl.NhlAdapter
import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.repo.ScoresRepository
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * One scoreboard for all followed football games, the measurement behind NFL plan §5.
 *
 * Sunday's 13:00 slate starts up to eleven watches in the same process. Each watch is a separate WorkManager chain,
 * but every one of them loads the same day through the container's one `NflScoresRepositoryImpl` instance. Before the
 * fix each concurrent load missed the cache together and made its own 153 KB request; these tests pin one request for
 * N waiters and the boundaries around it - a failure is not remembered, a forced refresh is not swallowed by the
 * shared load, and a cancelled waiter does not take the shared load down with it.
 *
 * The network is the real captured ESPN body through the real boundary and cache; only the engine is a mock. Hockey's
 * repository is built here too, unchanged, so a helper that accidentally reached both leagues is caught.
 */
class NflScoreboardCoalescingTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val liveBytes = nflFixture("live/scoreboard-2055.json")
    private val laterBytes = nflFixture("live/scoreboard-2205.json")

    /** A shared load and the number of requests that actually reached the engine. */
    private class Harness(
        val repository: ScoresRepository,
        val requests: AtomicInteger,
    )

    private class FixedClock(
        private val instant: Instant,
    ) : Clock {
        override fun now(): Instant = instant
    }

    /** A clock the staggered test can move between sequential loads. */
    private class MutableClock(
        private var instant: Instant,
    ) : Clock {
        override fun now(): Instant = instant

        fun advance(by: Duration) {
            instant += by
        }
    }

    /**
     * The load each watch makes, counted where the watch calls it.
     *
     * Counting at the repository boundary is what makes the concurrent tests deterministic: the test can wait until
     * every watch has entered `loadDay` before letting the first answer through, instead of hoping they overlap.
     */
    private class CountingRepository(
        private val delegate: ScoresRepository,
    ) : ScoresRepository {
        val loads = AtomicInteger()

        override suspend fun loadDay(
            date: String,
            today: String,
        ): Loadable<ScoreDay> {
            loads.incrementAndGet()
            return delegate.loadDay(date, today)
        }

        override suspend fun refreshDay(
            date: String,
            today: String,
        ): Loadable<ScoreDay> = delegate.refreshDay(date, today)

        override suspend fun cachedDay(
            date: String,
            today: String,
        ): ScoreDay? = delegate.cachedDay(date, today)

        override suspend fun prefetchAdjacent(
            date: String,
            today: String,
        ) = delegate.prefetchAdjacent(date, today)

        override suspend fun openingNight(startDate: String): String? = delegate.openingNight(startDate)
    }

    private fun nflFixture(name: String): ByteArray {
        val path = "/fx-nfl/$CAPTURE/$name"
        return NflScoreboardCoalescingTest::class.java
            .getResourceAsStream(path)
            ?.use { it.readBytes() }
            ?: error("Fixture resource not found: $path")
    }

    /**
     * A real NFL repository behind a counting mock engine.
     *
     * [responder] receives the 1-based number of the request, so a test can answer the first one differently from a
     * forced refresh without reaching into the engine.
     */
    private fun nfl(
        clock: Clock = FixedClock(NOW),
        responder: suspend MockRequestHandleScope.(requestNumber: Int) -> HttpResponseData,
    ): Harness {
        val requests = AtomicInteger()
        val engine =
            MockEngine {
                responder.invoke(this, requests.incrementAndGet())
            }
        val cache = ResponseCache(FileSystem.SYSTEM, temporaryFolder.root.absolutePath.toPath(), clock)
        val api = EspnApi(EspnHttpClientFactory.create(engine, "test-version"))
        return Harness(nflScoresRepository(api, cache, clock, Dispatchers.IO), requests)
    }

    private fun MockRequestHandleScope.ok(body: ByteArray): HttpResponseData =
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))

    private suspend fun awaitLoads(
        counting: CountingRepository,
        expected: Int,
    ) {
        withTimeout(10.seconds) {
            while (counting.loads.get() < expected) delay(10)
        }
        // All watches have entered the load; a moment lets each pass its cache read and reach the gated request.
        // Generous on purpose: a loader that arrives after the first answer starts its own flight, which is correct
        // for a request that was not waiting, but would make this a test of scheduling rather than of coalescing.
        delay(500)
    }

    private fun parse(
        bytes: ByteArray,
        date: String,
    ): ScoreDay = (NflScoreboardAdapter.parseScoreboard(bytes.decodeToString(), date) as ParseResult.Success).value

    @Test
    fun concurrentLoadsOfTheSameDayShareOneScoreboardRequest() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl {
                    gate.await()
                    ok(liveBytes)
                }
            val counting = CountingRepository(harness.repository)
            val runs = (1..WATCHES).map { async(Dispatchers.IO) { counting.loadDay(DAY, DAY) } }

            awaitLoads(counting, WATCHES)
            gate.complete(Unit)
            val answers = runs.map { it.await() }

            assertEquals("N concurrent watch loads must cost one scoreboard request", 1, harness.requests.get())
            answers.forEach { answer ->
                assertEquals(Freshness.Fresh, answer.freshness)
                assertNull(answer.error)
                assertEquals(DAY, answer.data?.date)
            }
        }

    @Test
    fun staggeredLoadsInsideTheLiveCacheWindowAreServedFromTheCache() =
        runBlocking {
            val clock = MutableClock(NOW)
            val harness =
                nfl(clock) {
                    ok(liveBytes)
                }
            val repository = harness.repository

            repository.loadDay(DAY, DAY)
            assertEquals("the first load fetches", 1, harness.requests.get())

            // Three watches a few seconds apart, all inside football's 30-second live score age.
            repeat(3) {
                clock.advance(5.seconds)
                val staggered = repository.loadDay(DAY, DAY)
                assertEquals(Freshness.Fresh, staggered.freshness)
                assertEquals(DAY, staggered.data?.date)
            }
            assertEquals("staggered watches inside 30 seconds are cache hits, not requests", 1, harness.requests.get())

            // One second past the live window the copy is stale, so the boundary still exists.
            clock.advance(16.seconds)
            repository.loadDay(DAY, DAY)
            assertEquals("past 30 seconds the next watch refetches", 2, harness.requests.get())
        }

    @Test
    fun concurrentLoadsOfDifferentDaysDoNotShare() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl {
                    gate.await()
                    ok(liveBytes)
                }
            val counting = CountingRepository(harness.repository)
            val first = async(Dispatchers.IO) { counting.loadDay(DAY, DAY) }
            val second = async(Dispatchers.IO) { counting.loadDay(NEXT_DAY, DAY) }

            awaitLoads(counting, 2)
            gate.complete(Unit)
            first.await()
            second.await()

            assertEquals("a flight is per day, not per repository", 2, harness.requests.get())
        }

    @Test
    fun aFailureReachesEveryWaiterAndIsNotRemembered() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl {
                    gate.await()
                    respond("down", HttpStatusCode.InternalServerError)
                }
            val counting = CountingRepository(harness.repository)
            val runs = (1..WATCHES).map { async(Dispatchers.IO) { counting.loadDay(DAY, DAY) } }

            awaitLoads(counting, WATCHES)
            gate.complete(Unit)
            val answers = runs.map { it.await() }

            assertEquals("the failure was one shared request", 1, harness.requests.get())
            answers.forEach { answer ->
                assertNull(answer.data)
                assertEquals(LoadError.Http(status = 500), answer.error)
                assertEquals(Freshness.Missing, answer.freshness)
            }

            // Nothing was cached and nothing was remembered: the very next load asks the feed again.
            val retried = harness.repository.loadDay(DAY, DAY)
            assertEquals(LoadError.Http(status = 500), retried.error)
            assertEquals("a failure must not be shared beyond the waiters it happened to", 2, harness.requests.get())
        }

    @Test
    fun aCancelledWaiterDoesNotCancelTheSharedLoadForEveryoneElse() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val harness =
                nfl { number ->
                    if (number == 1) started.complete(Unit)
                    gate.await()
                    ok(liveBytes)
                }
            val counting = CountingRepository(harness.repository)

            // The first watch starts the shared load, then is cancelled while its request is in flight.
            val cancelled = launch(Dispatchers.IO) { counting.loadDay(DAY, DAY) }
            withTimeout(10.seconds) { started.await() }
            cancelled.cancelAndJoin()
            assertEquals("the cancelled watch did start the load", 1, counting.loads.get())

            // A second watch arrives and joins the load the first one left behind.
            val survivor = async(Dispatchers.IO) { counting.loadDay(DAY, DAY) }
            awaitLoads(counting, 2)
            gate.complete(Unit)

            val answer = survivor.await()
            assertEquals("the shared request was not restarted for the survivor", 1, harness.requests.get())
            assertNull(answer.error)
            assertEquals(DAY, answer.data?.date)
        }

    @Test
    fun aForcedRefreshDoesNotWaitBehindASharedLoad() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val harness =
                nfl { number ->
                    when (number) {
                        1 -> {
                            started.complete(Unit)
                            gate.await()
                            ok(liveBytes)
                        }

                        else -> {
                            ok(laterBytes)
                        }
                    }
                }
            val counting = CountingRepository(harness.repository)

            // A watch's load is in flight, holding the first (7-3) scoreboard.
            val watch = async(Dispatchers.IO) { counting.loadDay(DAY, DAY) }
            withTimeout(10.seconds) { started.await() }

            // The user pulls to refresh: it must see the second (17-3) scoreboard, not wait for the watch's request.
            val refreshed = withTimeoutOrNull(5.seconds) { counting.refreshDay(DAY, DAY) }
            gate.complete(Unit)
            watch.await()

            assertNotNull("a forced refresh must not be swallowed by an in-flight non-forced load", refreshed)
            assertNull(refreshed!!.error)
            assertEquals(
                "the refresh carries the answer fetched for it, not the one already in flight",
                parse(laterBytes, DAY),
                refreshed.data,
            )
            assertEquals("the refresh made its own request", 2, harness.requests.get())
        }

    /**
     * Hockey's path is untouched: two concurrent hockey loads still make two requests. This pins the scope of the
     * football change, not an endorsement of duplicate hockey requests - if hockey is ever coalesced it is a separate
     * decision with its own measurement, and this test is the reminder that it did not happen by accident.
     */
    @Test
    fun concurrentHockeyLoadsAreNotCoalescedByFootballsChange() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val requests = AtomicInteger()
            val engine =
                MockEngine {
                    val requested = it.url.encodedPath.substringAfterLast('/')
                    requests.incrementAndGet()
                    gate.await()
                    respond(
                        nhlSlateFor(requested),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val clock = FixedClock(NOW)
            val cache = ResponseCache(FileSystem.SYSTEM, temporaryFolder.root.absolutePath.toPath(), clock)
            val api = NhlApi(NhlHttpClientFactory.create(engine, "test-version"))
            val repository = ScoresRepositoryImpl(api, NhlAdapter, cache, clock, Dispatchers.IO)
            val counting = CountingRepository(repository)

            val runs = (1..2).map { async(Dispatchers.IO) { counting.loadDay(NHL_DATE, NHL_DATE) } }
            awaitLoads(counting, 2)
            gate.complete(Unit)
            val answers = runs.map { it.await() }

            assertEquals("hockey keeps its own request per load until it is deliberately changed", 2, requests.get())
            answers.forEach { answer ->
                assertNull(answer.error)
                assertEquals(NHL_DATE, answer.data?.date)
            }
        }

    private companion object {
        const val CAPTURE = "2026-11-18"
        const val DAY = "2026-11-18"
        const val NEXT_DAY = "2026-11-19"
        const val WATCHES = 4
        val NOW: Instant = Instant.parse("2026-11-18T20:55:00Z")

        /** The NHL fixture's own date, read from the body rather than assumed. */
        val NHL_TEXT: String = Fixtures.text("score-gameday.json")
        val NHL_DATE: String =
            requireNotNull(Regex("\"currentDate\":\"([0-9]{4}-[0-9]{2}-[0-9]{2})\"").find(NHL_TEXT)) {
                "the fixture must carry currentDate"
            }.groupValues[1]

        fun nhlSlateFor(requested: String): ByteArray =
            NHL_TEXT.replace(Regex("\"currentDate\":\"[0-9-]+\""), "\"currentDate\":\"$requested\"").toByteArray()
    }
}
