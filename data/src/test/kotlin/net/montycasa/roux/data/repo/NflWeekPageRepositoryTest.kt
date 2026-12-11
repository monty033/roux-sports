package net.montycasa.roux.data.repo

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.NflWeekId
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The week page's reads: one cache entry per week serves the window, the game-day index and the page, a
 * live week refetches at the live pace with exactly one week request and no dated one, and a finished week
 * lives out its day. The bodies are the real captures where games are under test; the weeks no capture
 * exists for answer with an empty event list, which reads as a known empty week.
 */
class NflWeekPageRepositoryTest {
    private class Harness(
        val repository: NflScoresRepositoryImpl,
        val requests: List<String>,
        val clock: MutableClock,
    )

    private class MutableClock(
        var instant: Instant,
    ) : Clock {
        override fun now(): Instant = instant

        fun advance(by: Duration) {
            instant += by
        }
    }

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fx-nfl/2026-11-18/$name")) { "missing fixture $name" }
            .use { it.readBytes() }

    private fun labelOf(request: HttpRequestData): String {
        val params = request.url.parameters
        val dates = params["dates"]
        if (dates != null) return "dates=$dates"
        val seasonType = params["seasontype"]
        val week = params["week"]
        if (seasonType != null && week != null) return "$seasonType:$week"
        return "bare"
    }

    private fun harness(
        now: Instant,
        week11: ByteArray = fixture("nfl-scoreboard-week-11.json"),
    ): Harness {
        val requests = CopyOnWriteArrayList<String>()
        val emptyWeek = """{"events":[]}""".toByteArray()
        val week12 = fixture("nfl-scoreboard-week-12.json")
        val week1 = fixture("nfl-scoreboard-week-1.json")
        val engine =
            MockEngine { request ->
                val label = labelOf(request)
                requests += label
                val body =
                    when (label) {
                        "bare" -> fixture("nfl-scoreboard-week-11.json")
                        "2:11" -> week11
                        "2:12" -> week12
                        "2:1" -> week1
                        "3:1" -> fixture("nfl-scoreboard-postseason-week-1.json")
                        else -> emptyWeek
                    }
                respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        val clock = MutableClock(now)
        val cache = ResponseCache(FakeFileSystem(clock), "/cache".toPath(), clock)
        val api = EspnApi(client = EspnHttpClientFactory.create(engine, "test-version"))
        return Harness(NflScoresRepositoryImpl(api, cache, clock, Dispatchers.IO), requests, clock)
    }

    @Test
    fun theWindowServesWeeksLabelsAndGamesFromOneEntryPerWeek() =
        runBlocking {
            val harness = harness(Instant.parse("2026-11-21T12:00:00Z"))

            val window = harness.repository.nflWeekWindow("2026-11-21", weeksBefore = 1, weeksAfter = 1)
            val again = harness.repository.nflWeekWindow("2026-11-21", weeksBefore = 1, weeksAfter = 1)

            assertEquals(listOf("bare", "2:10", "2:12"), harness.requests)
            assertEquals(listOf("Week 10", "Week 11", "Week 12"), window.weeks.map { it.label })
            assertEquals(NflWeekId(2, 11), window.currentWeekId)
            assertEquals(
                listOf(DateIndexEntry("2026-11-19", 1), DateIndexEntry("2026-11-22", 11), DateIndexEntry("2026-11-23", 1)),
                window.weeks.single { it.id == NflWeekId(2, 11) }.gameDays,
            )
            assertEquals(13, window.gamesByWeekId.getValue("2-11").size)
            assertEquals(16, window.gamesByWeekId.getValue("2-12").size)
            assertEquals(window.weeks.map { it.id }, again.weeks.map { it.id })
            assertEquals("served from the week cache", 3, harness.requests.size)
        }

    @Test
    fun tuesdayNamesTheWeekJustPlayedAndWednesdayTheComingOne() =
        runBlocking {
            val tuesday = harness(Instant.parse("2026-12-08T17:00:00Z"))
            val tuesdayWindow = tuesday.repository.nflWeekWindow("2026-12-08", weeksBefore = 0, weeksAfter = 0)
            assertEquals(NflWeekId(2, 13), tuesdayWindow.currentWeekId)

            val wednesday = harness(Instant.parse("2026-12-09T17:00:00Z"))
            val wednesdayWindow = wednesday.repository.nflWeekWindow("2026-12-09", weeksBefore = 0, weeksAfter = 0)
            assertEquals(NflWeekId(2, 14), wednesdayWindow.currentWeekId)

            // The minute between the ranges (Week 13 ends 07:59Z, Week 14 starts 08:00Z) is between weeks:
            // the next week is current there too.
            val between = harness(Instant.parse("2026-12-09T07:59:30Z"))
            val betweenWindow = between.repository.nflWeekWindow("2026-12-09", weeksBefore = 0, weeksAfter = 0)
            assertEquals(NflWeekId(2, 14), betweenWindow.currentWeekId)
        }

    @Test
    fun aLiveWeekRefetchesOncePerCheckWithNoDatedRequest() =
        runBlocking {
            val live = fixture("nfl-scoreboard-live.json")
            val harness = harness(Instant.parse("2026-11-20T02:00:00Z"), week11 = live)
            val week = NflWeekId(2, 11)

            val first =
                harness.repository.loadNflWeek(week, today = "2026-11-20", weekStart = "2026-11-18", weekEnd = "2026-11-25")
            assertTrue("the captured game is live", first.data?.games?.any { it.isLive } == true)
            assertEquals(listOf("2:11"), harness.requests)

            harness.repository.loadNflWeek(week, today = "2026-11-20", weekStart = "2026-11-18", weekEnd = "2026-11-25")
            assertEquals("a fresh live copy is served without asking", listOf("2:11"), harness.requests)

            harness.clock.advance(31.seconds)
            harness.repository.loadNflWeek(week, today = "2026-11-20", weekStart = "2026-11-18", weekEnd = "2026-11-25")
            assertEquals("one week request per check, and no dated one", listOf("2:11", "2:11"), harness.requests)

            harness.clock.advance(31.seconds)
            harness.repository.loadNflWeek(week, today = "2026-11-20", weekStart = "2026-11-18", weekEnd = "2026-11-25")
            assertEquals(listOf("2:11", "2:11", "2:11"), harness.requests)
        }

    @Test
    fun aFinishedWeekServesItsFreshCacheAndAPullForcesTheWeek() =
        runBlocking {
            val harness = harness(Instant.parse("2026-09-21T12:00:00Z"))
            val week = NflWeekId(2, 1)

            val first =
                harness.repository.loadNflWeek(week, today = "2026-09-21", weekStart = "2026-09-06", weekEnd = "2026-09-16")
            assertEquals(16, first.data?.games?.size)

            harness.clock.advance(1.hours)
            harness.repository.loadNflWeek(week, today = "2026-09-21", weekStart = "2026-09-06", weekEnd = "2026-09-16")
            assertEquals(listOf("2:1"), harness.requests)

            harness.repository.loadNflWeek(
                week,
                today = "2026-09-21",
                weekStart = "2026-09-06",
                weekEnd = "2026-09-16",
                forceRefresh = true,
            )
            assertEquals("a pull forces exactly that week", listOf("2:1", "2:1"), harness.requests)
        }

    @Test
    fun aKickoffComingUpBoundsTheWeekAtTheKickoffPace() =
        runBlocking {
            val harness = harness(Instant.parse("2026-11-29T17:00:00Z"))
            val week = NflWeekId(2, 12)

            harness.repository.loadNflWeek(week, today = "2026-11-29", weekStart = "2026-11-25", weekEnd = "2026-12-02")
            assertEquals(listOf("2:12"), harness.requests)

            harness.clock.advance(6.minutes)
            harness.repository.loadNflWeek(week, today = "2026-11-29", weekStart = "2026-11-25", weekEnd = "2026-12-02")
            assertEquals("past the idle bound a week with a kickoff coming is asked again", listOf("2:12", "2:12"), harness.requests)
        }

    /** The postseason's placeholder slate reads as six scheduled TBD games, exactly as a dated day reads it. */
    @Test
    fun thePostseasonPlaceholdersReadAsTbdGames() =
        runBlocking {
            val harness = harness(Instant.parse("2027-01-13T12:00:00Z"))

            val page =
                harness.repository.loadNflWeek(
                    NflWeekId(3, 1),
                    today = "2027-01-13",
                    weekStart = "2027-01-13",
                    weekEnd = "2027-01-20",
                )

            assertEquals(6, page.data?.games?.size)
            assertTrue(
                page.data?.games?.all { it.home.key.abbrev == "TBD" && it.away.key.abbrev == "TBD" } == true,
            )
        }

    @Test
    fun aCachedWeekReadsFromDiskWithoutARequest() =
        runBlocking {
            val harness = harness(Instant.parse("2026-11-21T12:00:00Z"))
            harness.repository.nflWeekWindow("2026-11-21", weeksBefore = 1, weeksAfter = 1)
            val asked = harness.requests.size

            val cached = harness.repository.cachedNflWeek(NflWeekId(2, 11))

            assertEquals(13, cached?.size)
            assertEquals("reading the cache asks for nothing", asked, harness.requests.size)
            assertNull(harness.repository.cachedNflWeek(NflWeekId(2, 13)))
        }
}
