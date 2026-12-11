package net.montycasa.roux.data.repo

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.repo.ScoresRepository
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        responder: suspend MockRequestHandleScope.(requestNumber: Int) -> HttpResponseData,
    ): Harness {
        val requests = AtomicInteger()
        // Ktor executes the engine on the engine config's dispatcher (real IO by default),
        // bypassing any test scheduler the repository was handed. Pointing it at the same
        // dispatcher as the repository is what makes advanceUntilIdle drive the handler
        // itself, so callers are provably parked in the gated engine when the gate opens.
        val engine =
            MockEngine {
                responder.invoke(this, requests.incrementAndGet())
            }.also { it.config.dispatcher = ioDispatcher }
        val cache = ResponseCache(FileSystem.SYSTEM, temporaryFolder.root.absolutePath.toPath(), clock)
        val api = EspnApi(EspnHttpClientFactory.create(engine, "test-version"))
        return Harness(nflScoresRepository(api, cache, clock, ioDispatcher), requests)
    }

    private fun MockRequestHandleScope.ok(body: ByteArray): HttpResponseData =
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun parse(
        bytes: ByteArray,
        date: String,
    ): ScoreDay = (NflScoreboardAdapter.parseScoreboard(bytes.decodeToString(), date) as ParseResult.Success).value

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun concurrentLoadsOfTheSameDayShareOneScoreboardRequest() =
        runTest {
            // Callers and the repository's flight scope run on one test dispatcher, so nothing
            // runs except when this test pumps the scheduler: there is no wall clock in the
            // interleaving for a loaded suite to stretch. Advancing until idle runs the first
            // caller onto its gated request and every later caller onto the flight serving it,
            // parked there past its cache check, before the gate opens and the flight is
            // forgotten. Entry counted at the repository boundary plus a 500ms sleep (the old
            // awaitLoads) never proved that: a caller still before sharedFetch when the gate
            // opened would legitimately start its own flight.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl(ioDispatcher = dispatcher) {
                    gate.await()
                    ok(liveBytes)
                }
            val runs = (1..WATCHES).map { async(dispatcher) { harness.repository.loadDay(DAY, DAY) } }

            advanceUntilIdle()
            gate.complete(Unit)
            advanceUntilIdle()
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
    @OptIn(ExperimentalCoroutinesApi::class)
    fun concurrentLoadsOfDifferentDaysDoNotShare() =
        runTest {
            // As above: advanceUntilIdle parks each day's flight on its own gated request
            // before the gate opens, so the two flights provably overlap rather than merely
            // both having entered loadDay within a 500ms sleep of each other.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl(ioDispatcher = dispatcher) {
                    gate.await()
                    ok(liveBytes)
                }
            val first = async(dispatcher) { harness.repository.loadDay(DAY, DAY) }
            val second = async(dispatcher) { harness.repository.loadDay(NEXT_DAY, DAY) }

            advanceUntilIdle()
            assertEquals("both days are in their gated requests before either answers", 2, harness.requests.get())
            gate.complete(Unit)
            advanceUntilIdle()
            first.await()
            second.await()

            assertEquals("a flight is per day, not per repository", 2, harness.requests.get())
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aFailureReachesEveryWaiterAndIsNotRemembered() =
        runTest {
            // As in concurrentLoadsOfTheSameDayShareOneScoreboardRequest: advancing until
            // idle parks every waiter on the one flight before the gate opens, so the shared
            // failure provably reaches waiters who were actually waiting on it.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl(ioDispatcher = dispatcher) {
                    gate.await()
                    respond("down", HttpStatusCode.InternalServerError)
                }
            val runs = (1..WATCHES).map { async(dispatcher) { harness.repository.loadDay(DAY, DAY) } }

            advanceUntilIdle()
            gate.complete(Unit)
            advanceUntilIdle()
            val answers = runs.map { it.await() }

            assertEquals("the failure was one shared request", 1, harness.requests.get())
            answers.forEach { answer ->
                assertNull(answer.data)
                assertEquals(LoadError.Http(status = 500), answer.error)
                assertEquals(Freshness.Missing, answer.freshness)
            }

            // Nothing was cached and nothing was remembered: the very next load asks the feed again.
            val retriedRun = async(dispatcher) { harness.repository.loadDay(DAY, DAY) }
            advanceUntilIdle()
            val retried = retriedRun.await()
            assertEquals(LoadError.Http(status = 500), retried.error)
            assertEquals("a failure must not be shared beyond the waiters it happened to", 2, harness.requests.get())
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aCancelledWaiterDoesNotCancelTheSharedLoadForEveryoneElse() =
        runTest {
            // The flight runs on the repository's own scope, here the same test dispatcher,
            // so cancelling one caller leaves the flight scheduled and gated. Advancing
            // until idle after the cancel runs the cancelled caller to completion while the
            // flight is still parked in the engine; advancing again after the survivor
            // arrives parks the survivor on that same flight, past its cache check, before
            // the gate opens. The old entry-count-plus-sleep only hoped the survivor had
            // joined before the flight could be forgotten.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl(ioDispatcher = dispatcher) {
                    gate.await()
                    ok(liveBytes)
                }

            // The first watch starts the shared load, then is cancelled while its request is in flight.
            val cancelled = launch(dispatcher) { harness.repository.loadDay(DAY, DAY) }
            advanceUntilIdle()
            assertEquals("the cancelled watch did start the load", 1, harness.requests.get())
            cancelled.cancel()
            advanceUntilIdle()
            assertTrue("the cancelled watch finished while the shared load is still in flight", cancelled.isCompleted)

            // A second watch arrives and joins the load the first one left behind.
            val survivor = async(dispatcher) { harness.repository.loadDay(DAY, DAY) }
            advanceUntilIdle()
            gate.complete(Unit)
            advanceUntilIdle()

            val answer = survivor.await()
            assertEquals("the shared request was not restarted for the survivor", 1, harness.requests.get())
            assertNull(answer.error)
            assertEquals(DAY, answer.data?.date)
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aForcedRefreshDoesNotWaitBehindASharedLoad() =
        runTest {
            // Advancing until idle parks the watch's flight on its gated request, then runs
            // the refresh to completion while that gate is still closed: completion before
            // the gate opens is the deterministic form of the old withTimeoutOrNull(5.seconds)
            // on a real dispatcher, with no wall clock for a loaded suite to stretch.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val harness =
                nfl(ioDispatcher = dispatcher) { number ->
                    when (number) {
                        1 -> {
                            gate.await()
                            ok(liveBytes)
                        }

                        else -> {
                            ok(laterBytes)
                        }
                    }
                }

            // A watch's load is in flight, holding the first (7-3) scoreboard.
            val watch = async(dispatcher) { harness.repository.loadDay(DAY, DAY) }
            advanceUntilIdle()

            // The user pulls to refresh: it must see the second (17-3) scoreboard, not wait for the watch's request.
            val refreshedRun = async(dispatcher) { harness.repository.refreshDay(DAY, DAY) }
            advanceUntilIdle()
            assertTrue(
                "a forced refresh must not be swallowed by an in-flight non-forced load",
                refreshedRun.isCompleted,
            )
            val refreshed = refreshedRun.await()
            gate.complete(Unit)
            advanceUntilIdle()
            watch.await()

            assertNotNull("a forced refresh must not be swallowed by an in-flight non-forced load", refreshed)
            assertNull(refreshed.error)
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
    @OptIn(ExperimentalCoroutinesApi::class)
    fun concurrentHockeyLoadsAreNotCoalescedByFootballsChange() =
        runTest {
            // Hockey has no flight to join, so the overlap proof is the engine count itself:
            // advancing until idle runs both callers into the gated engine, and asserting two
            // requests before the gate opens proves they were in flight at the same time and
            // still made separate requests. The old entry count plus 500ms sleep could pass
            // with merely sequential loads.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val requests = AtomicInteger()
            // As in nfl(): the engine runs on its config dispatcher, so point that at the
            // test dispatcher or the handler bypasses the scheduler advanceUntilIdle pumps.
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
                }.also { it.config.dispatcher = dispatcher }
            val clock = FixedClock(NOW)
            val cache = ResponseCache(FileSystem.SYSTEM, temporaryFolder.root.absolutePath.toPath(), clock)
            val api = NhlApi(NhlHttpClientFactory.create(engine, "test-version"))
            val repository = ScoresRepositoryImpl(api, NhlAdapter, cache, clock, dispatcher)

            val runs = (1..2).map { async(dispatcher) { repository.loadDay(NHL_DATE, NHL_DATE) } }
            advanceUntilIdle()
            assertEquals("both hockey loads are in the engine before either answers", 2, requests.get())
            gate.complete(Unit)
            advanceUntilIdle()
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
