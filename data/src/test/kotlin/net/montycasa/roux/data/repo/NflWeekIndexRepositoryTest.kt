package net.montycasa.roux.data.repo

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.data.net.NhlApi
import net.montycasa.roux.data.net.NhlHttpClientFactory
import net.montycasa.roux.data.nhl.NhlAdapter
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.repo.ScoresRepository
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The week index's cache and request decisions: a window around the current week costs three week requests
 * once and nothing while those copies are young, a copy older than a day is downloaded again, concurrent
 * callers share one request per week, and none of it ever rides on a day poll - a poll is still exactly one
 * dated request. The bodies are the real captures where a calendar or a full week is under test; the weeks
 * no capture exists for (10, 9, 13 here) are answered with synthetic kickoff lists, clearly synthetic, whose
 * Eastern days are part of each assertion.
 */
class NflWeekIndexRepositoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val week11Bytes = nflFixture("nfl-scoreboard-week-11.json")
    private val week12Bytes = nflFixture("nfl-scoreboard-week-12.json")

    private class Harness(
        val repository: NflScoresRepositoryImpl,
        /** One label per request in arrival order: `bare`, `2:10` for seasontype 2 week 10, `dates=20261122`. */
        val requests: List<String>,
        val clock: MutableClock,
    )

    /** Counts week-index calls at the repository boundary, so a concurrency test can wait for both callers. */
    private class CountingWeeks(
        private val delegate: ScoresRepository,
    ) : ScoresRepository {
        val loads = AtomicInteger()

        override suspend fun loadDay(
            date: String,
            today: String,
        ): Loadable<ScoreDay> = delegate.loadDay(date, today)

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

        override suspend fun gameDaysAroundWeekOf(
            date: String,
            weeksBefore: Int,
            weeksAfter: Int,
            forceRefresh: Boolean,
        ): List<DateIndexEntry> {
            loads.incrementAndGet()
            return delegate.gameDaysAroundWeekOf(date, weeksBefore, weeksAfter, forceRefresh)
        }
    }

    private fun labelOf(request: HttpRequestData): String {
        val params = request.url.parameters
        val dates = params["dates"]
        if (dates != null) return "dates=$dates"
        val seasonType = params["seasontype"]
        val week = params["week"]
        if (seasonType != null && week != null) return "$seasonType:$week"
        return "bare"
    }

    /**
     * A synthetic week body holding only kickoffs: ids and dates, like the real payloads' events reduced to
     * the two fields the week index reads. The timestamps are chosen so each lands on a known Eastern day.
     */
    private fun weekBody(vararg kickoffs: String): ByteArray {
        val events =
            kickoffs.mapIndexed { index, kickoff -> """{"id":"synthetic-$index","date":"$kickoff"}""" }
        return """{"events":[${events.joinToString(",")}]}""".toByteArray()
    }

    private fun nflFixture(name: String): ByteArray {
        val path = "/fx-nfl/$CAPTURE/$name"
        return NflWeekIndexRepositoryTest::class.java
            .getResourceAsStream(path)
            ?.use { it.readBytes() }
            ?: error("Fixture resource not found: $path")
    }

    private fun harness(
        failLabel: String? = null,
        gate: CompletableDeferred<Unit>? = null,
        realFiles: Boolean = false,
    ): Harness {
        val requests = CopyOnWriteArrayList<String>()
        val engine =
            MockEngine { request ->
                val label = labelOf(request)
                requests += label
                gate?.await()
                if (label == failLabel) {
                    respond("down", HttpStatusCode.InternalServerError)
                } else {
                    respond(
                        bodyFor(label),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            }
        val clock = MutableClock()
        // The fake file system is not safe for the concurrent reads one test makes (the coalescing suite
        // found the same), so that test runs on a real temporary directory instead.
        val cache =
            if (realFiles) {
                ResponseCache(FileSystem.SYSTEM, temporaryFolder.root.absolutePath.toPath(), clock)
            } else {
                ResponseCache(FakeFileSystem(clock), DIRECTORY.toPath(), clock)
            }
        val api = EspnApi(client = EspnHttpClientFactory.create(engine, "test-version"))
        return Harness(
            NflScoresRepositoryImpl(api, cache, clock, Dispatchers.IO),
            requests,
            clock,
        )
    }

    private fun bodyFor(label: String): ByteArray =
        when (label) {
            // A bare request wears week 11's body, which is the current week on the test clock; week 11
            // asked for parametrically gets the same capture.
            "bare" -> week11Bytes

            "2:10" -> syntheticWeek10()

            "2:11" -> week11Bytes

            "2:12" -> week12Bytes

            "2:13" -> weekBody("2026-12-03T01:15Z", "2026-12-06T18:00Z", "2026-12-08T01:15Z")

            "2:9" -> weekBody("2026-11-05T01:15Z")

            else -> if (label.startsWith("dates=")) week11Bytes else weekBody()
        }

    /** Thursday night, Sunday twice over (one at 01:20Z Monday) and Monday night: Nov 12, 15 and 16 Eastern. */
    private fun syntheticWeek10(): ByteArray =
        weekBody(
            "2026-11-13T01:15Z",
            "2026-11-15T18:00Z",
            "2026-11-16T01:20Z",
            "2026-11-17T01:15Z",
        )

    private fun entry(
        date: String,
        count: Int,
    ): DateIndexEntry = DateIndexEntry(date, count)

    /** Weeks 10, 11 and 12 merged: the synthetic week 10, the captured weeks 11 and 12. */
    private val expectedWindow =
        listOf(
            entry("2026-11-12", 1),
            entry("2026-11-15", 2),
            entry("2026-11-16", 1),
            entry("2026-11-19", 1),
            entry("2026-11-22", 11),
            entry("2026-11-23", 1),
            entry("2026-11-25", 1),
            entry("2026-11-26", 3),
            entry("2026-11-27", 1),
            entry("2026-11-29", 10),
            entry("2026-11-30", 1),
        )

    @Test
    fun theCurrentWeekPlusAndMinusOneFetchesThreeWeeksThenServesThemFromCache() =
        runBlocking {
            val harness = harness()

            val first = harness.repository.gameDaysAroundWeekOf(SATURDAY)
            val second = harness.repository.gameDaysAroundWeekOf(SATURDAY)

            // The bare current-week payload is week 11 itself, so the window costs three requests in all -
            // not four - and carries week 11's days with it. Week 11 is never asked for parametrically.
            assertEquals(listOf("bare", "2:10", "2:12"), harness.requests)
            assertEquals(expectedWindow, first)
            assertEquals("the second call is served from the week cache", first, second)
            assertEquals("and cost no further request", 3, harness.requests.size)
        }

    @Test
    fun aWeekOlderThanTwentyFourHoursIsRefetched() =
        runBlocking {
            val harness = harness()
            harness.repository.gameDaysAroundWeekOf(SATURDAY)

            harness.clock.advance(24.hours + 1.seconds)
            val refreshed = harness.repository.gameDaysAroundWeekOf(SATURDAY)

            // The calendar still rides on the cached payloads, so only the three weeks are downloaded again -
            // this time each one parametrically, the current week included.
            assertEquals(listOf("2:10", "2:11", "2:12"), harness.requests.drop(3))
            assertEquals(expectedWindow, refreshed)
        }

    @Test
    fun aForcedRefreshRefetchesEveryWeekInTheWindow() =
        runBlocking {
            val harness = harness()
            harness.repository.gameDaysAroundWeekOf(SATURDAY)
            assertEquals(3, harness.requests.size)

            harness.repository.gameDaysAroundWeekOf(SATURDAY, forceRefresh = true)

            assertEquals(listOf("2:10", "2:11", "2:12"), harness.requests.drop(3))
        }

    @Test
    fun concurrentRequestsForOneWeekMakeOneRequestPerWeek() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val harness = harness(gate = gate, realFiles = true)
            val counting = CountingWeeks(harness.repository)
            val runs =
                (1..2).map {
                    async(Dispatchers.IO) { counting.gameDaysAroundWeekOf(SATURDAY) }
                }

            withTimeout(10.seconds) {
                while (counting.loads.get() < 2) delay(10)
            }
            // Both callers are in; a moment lets each reach its first flight before the gate opens.
            delay(500)
            gate.complete(Unit)
            val answers = runs.map { it.await() }

            assertEquals(listOf("bare", "2:10", "2:12"), harness.requests)
            answers.forEach { answer -> assertEquals(expectedWindow, answer) }
        }

    @Test
    fun aDayPollStillMakesExactlyOneDatedRequestAndNoWeekRequest() =
        runBlocking {
            val harness = harness()

            val loadable = harness.repository.loadDay(SUNDAY, SUNDAY)

            assertEquals("a poll is one dated request and nothing else", listOf("dates=20261122"), harness.requests)
            assertNull(loadable.error)
            assertEquals(SUNDAY, loadable.data?.date)
        }

    @Test
    fun extendingByOneWeekFetchesExactlyThatWeek() =
        runBlocking {
            val harness = harness()
            harness.repository.gameDaysAroundWeekOf(SATURDAY)
            assertEquals(3, harness.requests.size)

            // Swiping past week 12's last game day asks for the week after the week that day sits in.
            val after =
                harness.repository.gameDaysAroundWeekOf(
                    date = "2026-11-29",
                    weeksBefore = 0,
                    weeksAfter = 1,
                )

            assertEquals(listOf("2:13"), harness.requests.drop(3))
            assertEquals(
                listOf(
                    entry("2026-11-25", 1),
                    entry("2026-11-26", 3),
                    entry("2026-11-27", 1),
                    entry("2026-11-29", 10),
                    entry("2026-11-30", 1),
                    entry("2026-12-02", 1),
                    entry("2026-12-06", 1),
                    entry("2026-12-07", 1),
                ),
                after,
            )

            // And before week 10, one week only: week 9, with week 10 itself served from the cache.
            val before =
                harness.repository.gameDaysAroundWeekOf(
                    date = "2026-11-15",
                    weeksBefore = 1,
                    weeksAfter = 0,
                )

            assertEquals(listOf("2:13", "2:9"), harness.requests.drop(3))
            assertEquals(
                listOf(
                    entry("2026-11-04", 1),
                    entry("2026-11-12", 1),
                    entry("2026-11-15", 2),
                    entry("2026-11-16", 1),
                ),
                before,
            )
        }

    @Test
    fun aWeekThatCannotBeFetchedContributesNothingAndFailsNoWindow() =
        runBlocking {
            val harness = harness(failLabel = "2:12")

            val days = harness.repository.gameDaysAroundWeekOf(SATURDAY)

            assertEquals(listOf("bare", "2:10", "2:12"), harness.requests)
            assertEquals(
                "weeks 10 and 11 still answer; week 12 simply is not there",
                expectedWindow.take(6),
                days,
            )
        }

    @Test
    fun aDateNoIndexedWeekContainsAnswersEmpty() =
        runBlocking {
            val harness = harness()
            harness.repository.gameDaysAroundWeekOf(SATURDAY)

            // March 2027 is the off season in the only calendar this season publishes.
            val days = harness.repository.gameDaysAroundWeekOf("2027-03-01")

            assertTrue("the off season has no game days to index", days.isEmpty())
        }

    /** Hockey keeps the interface default: no week days, and no request made to find out. */
    @Test
    fun hockeyAnswersNoWeekGameDays() =
        runBlocking {
            val requests = AtomicInteger()
            val engine =
                MockEngine {
                    requests.incrementAndGet()
                    respond("{}", HttpStatusCode.OK)
                }
            val clock = MutableClock()
            val cache = ResponseCache(FakeFileSystem(clock), DIRECTORY.toPath(), clock)
            val api = NhlApi(NhlHttpClientFactory.create(engine, "test-version"))
            val repository = ScoresRepositoryImpl(api, NhlAdapter, cache, clock, Dispatchers.IO)

            val days = repository.gameDaysAroundWeekOf(SATURDAY)

            assertTrue(days.isEmpty())
            assertEquals("hockey must not be asked for weeks", 0, requests.get())
        }

    private class MutableClock : Clock {
        private var instant: Instant = Instant.parse("2026-11-21T12:00:00Z")

        override fun now(): Instant = instant

        fun advance(by: Duration) {
            instant += by
        }
    }

    private companion object {
        const val CAPTURE = "2026-11-18"
        const val DIRECTORY = "/cache"

        /** A Saturday inside regular-season week 11 on the test clock. */
        const val SATURDAY = "2026-11-21"
        const val SUNDAY = "2026-11-22"
    }
}
