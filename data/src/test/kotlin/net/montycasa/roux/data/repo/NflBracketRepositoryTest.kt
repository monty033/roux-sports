package net.montycasa.roux.data.repo

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.data.net.NhlApi
import net.montycasa.roux.data.net.NhlHttpClientFactory
import net.montycasa.roux.data.nhl.NhlAdapter
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflBracketRound
import net.montycasa.roux.domain.model.NflBracketSlot
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.NflWeekId
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * The bracket's read side: this calendar's postseason weeks, by label, over the week pages' own machinery.
 *
 * One cache entry per week serves the window, the week page and this read, so a cold bracket load costs one
 * request per postseason week (plus the bare calendar request a cold cache needs, which is itself the Wild
 * Card week in January and is filed there), a week already cached for a week page costs nothing, and a
 * concurrent week page and bracket read share the week's one in-flight request. The Pro Bowl week of the
 * 2025 calendar shape is never asked for. Bodies are the committed Wild Card capture where it exists and
 * invented minimal payloads for the other rounds - the feed's shape, with invented ids and dates.
 */
class NflBracketRepositoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private class MutableClock(
        var instant: Instant,
    ) : Clock {
        override fun now(): Instant = instant

        fun advance(by: Duration) {
            instant += by
        }
    }

    private class Harness(
        val repository: NflScoresRepositoryImpl,
        val requests: List<String>,
        val clock: MutableClock,
        val failures: MutableSet<String>,
    )

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fx-nfl/2026-11-18/$name")) { "missing fixture $name" }
            .use { it.readBytes() }

    private fun labelOf(request: HttpRequestData): String {
        val params = request.url.parameters
        val seasonType = params["seasontype"]
        val week = params["week"]
        if (seasonType != null && week != null) return "$seasonType:$week"
        return "bare"
    }

    private fun calendarEntry(
        label: String,
        value: Int,
        start: String,
        end: String,
    ): String = """{"label":"$label","value":"$value","startDate":"$start","endDate":"$end"}"""

    private fun calendar(entries: List<String>): String =
        """[{"label":"Postseason","value":"3","entries":[${entries.joinToString(",")}]}]"""

    private val calendar2026 =
        calendar(
            listOf(
                calendarEntry("Wild Card", 1, "2027-01-13T08:00Z", "2027-01-20T07:59Z"),
                calendarEntry("Divisional Round", 2, "2027-01-20T08:00Z", "2027-01-27T07:59Z"),
                calendarEntry("Conference Championships", 3, "2027-01-27T08:00Z", "2027-02-03T07:59Z"),
                calendarEntry("Super Bowl", 4, "2027-02-03T08:00Z", "2027-02-16T07:59Z"),
            ),
        )

    private val calendar2025 =
        calendar(
            listOf(
                calendarEntry("Wild Card", 1, "2026-01-10T08:00Z", "2026-01-17T07:59Z"),
                calendarEntry("Divisional Round", 2, "2026-01-17T08:00Z", "2026-01-24T07:59Z"),
                calendarEntry("Conference Championships", 3, "2026-01-24T08:00Z", "2026-01-31T07:59Z"),
                calendarEntry("Pro Bowl", 4, "2026-01-31T08:00Z", "2026-02-03T07:59Z"),
                calendarEntry("Super Bowl", 5, "2026-02-03T08:00Z", "2026-02-16T07:59Z"),
            ),
        )

    private fun event(
        id: String,
        date: String,
        home: String,
        away: String,
        homeScore: String = "0",
        awayScore: String = "0",
        status: String = "STATUS_SCHEDULED",
    ): String {
        fun competitor(
            competitorId: String,
            homeAway: String,
            abbrev: String,
            score: String,
        ): String =
            """{"id":"$competitorId","homeAway":"$homeAway","score":"$score","team":{"id":"$competitorId","abbreviation":"$abbrev","displayName":"$abbrev"}}"""
        return """{"id":"$id","date":"$date","competitions":[{"id":"$id","competitors":[""" +
            competitor("-1", "home", home, homeScore) + "," + competitor("-2", "away", away, awayScore) +
            """],"status":{"type":{"name":"$status"}}}]}"""
    }

    private fun payload(
        seasonType: Int,
        week: Int,
        calendarJson: String,
        events: List<String>,
    ): ByteArray =
        (
            """{"season":{"year":2026,"type":$seasonType},"week":{"number":$week},""" +
                """"leagues":[{"calendar":$calendarJson}],"events":[${events.joinToString(",")}]}"""
        ).toByteArray()

    private fun tbdPayload(
        seasonType: Int,
        week: Int,
        calendarJson: String,
        events: List<String>,
    ): ByteArray = payload(seasonType, week, calendarJson, events)

    /** The 2026-shape bodies: the committed Wild Card capture, invented minimal payloads after it. */
    private fun bodies2026(): MutableMap<String, ByteArray> {
        val wildCard = fixture("nfl-scoreboard-postseason-week-1.json")
        return mutableMapOf(
            "bare" to wildCard,
            "3:1" to wildCard,
            "3:2" to
                tbdPayload(
                    3,
                    2,
                    calendar2026,
                    listOf(
                        event("dv1", "2027-01-23T05:00Z", "TBD", "TBD"),
                        event("dv2", "2027-01-24T05:00Z", "TBD", "TBD"),
                    ),
                ),
            "3:3" to
                tbdPayload(
                    3,
                    3,
                    calendar2026,
                    listOf(
                        event("cc1", "2027-01-31T05:00Z", "TBD", "TBD"),
                        event("cc2", "2027-01-31T05:00Z", "TBD", "TBD"),
                    ),
                ),
            "3:4" to
                tbdPayload(
                    3,
                    4,
                    calendar2026,
                    listOf(event("sb1", "2027-02-14T23:30Z", "TBD", "TBD")),
                ),
        )
    }

    private fun harness(
        now: Instant,
        bodies: MutableMap<String, ByteArray>,
        failures: MutableSet<String> = mutableSetOf(),
        gate: CompletableDeferred<Unit>? = null,
        /** Which requests wait on [gate]; the rest answer at once, so a test can hold week requests only. */
        gated: (String) -> Boolean = { true },
        dispatcher: CoroutineContext = Dispatchers.IO,
    ): Harness {
        val requests = CopyOnWriteArrayList<String>()
        val engine =
            MockEngine { request ->
                val label = labelOf(request)
                requests += label
                if (gated(label)) gate?.await()
                if (label in failures) {
                    respond("down", HttpStatusCode.InternalServerError)
                } else {
                    val body = bodies[label] ?: payload(2, 18, calendar2026, emptyList())
                    respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }.also { if (dispatcher is CoroutineDispatcher) it.config.dispatcher = dispatcher }
        val clock = MutableClock(now)
        val cache = ResponseCache(FileSystem.SYSTEM, temporaryFolder.root.absolutePath.toPath(), clock)
        val api = EspnApi(client = EspnHttpClientFactory.create(engine, "test-version"))
        return Harness(NflScoresRepositoryImpl(api, cache, clock, dispatcher), requests, clock, failures)
    }

    private fun team(abbrev: String): TeamRef = TeamRef(TeamKey(League.NFL, abbrev), name = abbrev)

    private val standings =
        listOf(
            NflStandingTable(
                "American Football Conference",
                listOf("BUF", "KC", "CIN", "JAX", "HOU", "DEN", "PIT")
                    .mapIndexed { index, abbrev -> NflStandingRow(team(abbrev), playoffSeed = index + 1) },
            ),
            NflStandingTable(
                "National Football Conference",
                listOf("SF", "DET", "PHI", "DAL", "SEA", "GB", "ATL")
                    .mapIndexed { index, abbrev -> NflStandingRow(team(abbrev), playoffSeed = index + 1) },
            ),
        )

    @Test
    fun aColdLoadCostsOneRequestPerPostseasonWeek() =
        runBlocking {
            val harness = harness(Instant.parse("2027-01-13T12:00:00Z"), bodies2026())

            val weeks = harness.repository.loadNflPostseasonWeeks(today = "2027-01-13")

            assertEquals(
                listOf("Wild Card", "Divisional Round", "Conference Championships", "Super Bowl"),
                weeks.map { it.label },
            )
            assertEquals(listOf(1, 2, 3, 4), weeks.map { it.id.week })
            assertEquals(listOf(6, 2, 2, 1), weeks.map { it.games?.size })
            // The bare request is the Wild Card week itself in January: filed under 3-1, it serves that week.
            // Weeks load concurrently, so only the set is pinned, not the order they were asked in.
            assertEquals(listOf("3:2", "3:3", "3:4", "bare"), harness.requests.sorted())

            harness.repository.loadNflPostseasonWeeks(today = "2027-01-13")
            assertEquals("a fresh copy of every week costs nothing more", 4, harness.requests.size)

            val bracket = harness.repository.loadNflBracket(today = "2027-01-13", standings = standings)
            assertTrue("all-TBD placeholders project from the seeds", bracket.projected)
            assertEquals(4, harness.requests.size)
            assertEquals(
                "KC",
                (
                    bracket.conferences
                        .single {
                            it.conference == NflConference.AFC
                        }.rounds
                        .first()
                        .games
                        .first()
                        .home as? NflBracketSlot.Known
                )?.team?.abbrev,
            )
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aColdLoadHasEveryPostseasonWeekRequestInFlightAtOnce() =
        runTest {
            // A December day: the bare calendar request is a regular-season week, not one of the postseason
            // weeks, so all four postseason weeks are requests of their own to watch.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val bodies = bodies2026().apply { remove("bare") }
            val harness =
                harness(
                    Instant.parse("2026-12-18T12:00:00Z"),
                    bodies,
                    gate = gate,
                    gated = { label -> label != "bare" },
                    dispatcher = dispatcher,
                )

            val load = async(dispatcher) { harness.repository.loadNflPostseasonWeeks(today = "2026-12-18") }
            // Held at the gate: every week the calendar names has already been asked for, all at once.
            advanceUntilIdle()
            assertEquals(setOf("3:1", "3:2", "3:3", "3:4"), harness.requests.filter { it != "bare" }.toSet())
            assertEquals("one request per week while all are in flight", 4, harness.requests.count { it != "bare" })

            gate.complete(Unit)
            advanceUntilIdle()
            val weeks = load.await()

            // And still exactly one request per week: the concurrency shares nothing twice.
            assertEquals(listOf(6, 2, 2, 1), weeks.map { it.games?.size })
            assertEquals(1, harness.requests.count { it == "bare" })
            listOf("3:1", "3:2", "3:3", "3:4").forEach { week ->
                assertEquals("$week asked once", 1, harness.requests.count { it == week })
            }
        }

    @Test
    fun aWeekAlreadyCachedForTheWeekPagesCostsNoExtraRequest() =
        runBlocking {
            val harness = harness(Instant.parse("2027-01-13T12:00:00Z"), bodies2026())

            harness.repository.loadNflWeek(
                NflWeekId(3, 2),
                today = "2027-01-13",
                weekStart = "2027-01-20",
                weekEnd = "2027-01-27",
            )
            assertEquals(listOf("3:2"), harness.requests.toList())

            val weeks = harness.repository.loadNflPostseasonWeeks(today = "2027-01-13")

            assertEquals(2, weeks.single { it.label == "Divisional Round" }.games?.size)
            assertEquals(1, harness.requests.count { it == "3:2" })
            // The week page's Divisional fetch also filed the calendar, so the bracket read needs no bare
            // request for it either - only the weeks nobody has asked for yet. Order is not pinned: the
            // weeks load concurrently.
            assertEquals(listOf("3:1", "3:2", "3:3", "3:4"), harness.requests.sorted())
        }

    @Test
    fun the2025CalendarShapeNeverAsksForTheProBowlWeek() =
        runBlocking {
            val bodies =
                mutableMapOf(
                    "bare" to payload(2, 18, calendar2025, emptyList()),
                    "3:1" to
                        payload(
                            3,
                            1,
                            calendar2025,
                            listOf(event("wc1", "2026-01-11T18:00Z", "KC", "PIT", "27", "17", "STATUS_FINAL")),
                        ),
                    "3:2" to
                        payload(
                            3,
                            2,
                            calendar2025,
                            listOf(event("dv1", "2026-01-18T01:30Z", "BUF", "KC", "31", "24", "STATUS_FINAL")),
                        ),
                    "3:3" to
                        payload(
                            3,
                            3,
                            calendar2025,
                            listOf(event("cc1", "2026-01-25T23:30Z", "BUF", "CIN", "27", "20", "STATUS_FINAL")),
                        ),
                    "3:4" to
                        payload(
                            3,
                            4,
                            calendar2025,
                            listOf(event("pb1", "2026-02-01T20:00Z", "BUF", "SF", "7", "3", "STATUS_FINAL")),
                        ),
                    "3:5" to
                        payload(
                            3,
                            5,
                            calendar2025,
                            listOf(event("sb5", "2026-02-08T23:30Z", "BUF", "SF", "30", "24", "STATUS_FINAL")),
                        ),
                )
            val harness = harness(Instant.parse("2026-01-15T12:00:00Z"), bodies)

            val weeks = harness.repository.loadNflPostseasonWeeks(today = "2026-01-15")
            val bracket = harness.repository.loadNflBracket(today = "2026-01-15", standings = standings)

            assertEquals(
                listOf("Wild Card", "Divisional Round", "Conference Championships", "Super Bowl"),
                weeks.map { it.label },
            )
            assertEquals(listOf(1, 2, 3, 5), weeks.map { it.id.week })
            assertFalse("the Pro Bowl week is never asked for", "3:4" in harness.requests)
            assertEquals(listOf("3:1", "3:2", "3:3", "3:5", "bare"), harness.requests.sorted())
            assertEquals(
                "sb5",
                bracket.superBowl.games
                    .single()
                    .gameId
                    ?.value,
            )
            assertEquals(
                "BUF",
                bracket.superBowl.games
                    .single()
                    .winnerTeam
                    ?.abbrev,
            )
        }

    @Test
    fun aMissingWeekIsUnavailableAndTheRestStillAssemble() =
        runBlocking {
            val harness = harness(Instant.parse("2027-01-13T12:00:00Z"), bodies2026(), failures = mutableSetOf("3:2"))

            val weeks = harness.repository.loadNflPostseasonWeeks(today = "2027-01-13")
            val bracket = harness.repository.loadNflBracket(today = "2027-01-13", standings = standings)

            assertEquals(null, weeks.single { it.label == "Divisional Round" }.games)
            assertEquals(6, weeks.single { it.label == "Wild Card" }.games?.size)
            bracket.conferences.forEach { conference ->
                val divisional = conference.rounds.single { it.round == NflBracketRound.DIVISIONAL }
                assertFalse(divisional.isAvailable)
                assertTrue(divisional.games.isEmpty())
            }
            assertTrue(bracket.superBowl.isAvailable)
            assertTrue(bracket.conferences.all { it.seeds.size == 7 })
        }

    @Test
    fun forceRefreshRefetchesEveryPostseasonWeek() =
        runBlocking {
            val harness = harness(Instant.parse("2027-01-13T12:00:00Z"), bodies2026())
            harness.repository.loadNflPostseasonWeeks(today = "2027-01-13")
            val asked = harness.requests.size

            harness.repository.loadNflPostseasonWeeks(today = "2027-01-13", forceRefresh = true)

            assertEquals(
                listOf("3:1", "3:2", "3:3", "3:4"),
                harness.requests.drop(asked).sorted(),
            )
        }

    @Test
    fun offlineFallsBackToTheCachedWeek() =
        runBlocking {
            val harness = harness(Instant.parse("2027-01-13T12:00:00Z"), bodies2026())
            harness.repository.loadNflPostseasonWeeks(today = "2027-01-13")

            // Past the future week's six-hour lifetime the copy is stale; the feed then failing must still
            // answer with that copy, as a week page does, rather than blanking the round.
            harness.clock.advance(7.hours)
            harness.failures += "3:2"

            val weeks = harness.repository.loadNflPostseasonWeeks(today = "2027-01-13")

            assertEquals(2, weeks.single { it.label == "Divisional Round" }.games?.size)
            assertEquals(2, harness.requests.count { it == "3:2" })
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aConcurrentWeekPageAndBracketShareOneRequestPerWeek() =
        runTest {
            // Both callers and the repository's flight scope run on one test dispatcher: advancing until
            // idle parks the bracket on the bare calendar request and the week page on its own week's
            // gated request before the gate opens, so their overlap is proved, not hoped for with a sleep -
            // the #233/#234 pattern. After the gate they meet over 3:2: one joins the other's flight or
            // reads the copy it filed, and either way the week costs one request.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val gate = CompletableDeferred<Unit>()
            val harness =
                harness(
                    Instant.parse("2027-01-13T12:00:00Z"),
                    bodies2026(),
                    gate = gate,
                    dispatcher = dispatcher,
                )

            val bracketRun = async(dispatcher) { harness.repository.loadNflBracket("2027-01-13", standings) }
            val weekRun =
                async(dispatcher) {
                    harness.repository.loadNflWeek(
                        NflWeekId(3, 2),
                        today = "2027-01-13",
                        weekStart = "2027-01-20",
                        weekEnd = "2027-01-27",
                    )
                }

            advanceUntilIdle()
            assertEquals(1, harness.requests.count { it == "bare" })
            assertEquals(1, harness.requests.count { it == "3:2" })

            gate.complete(Unit)
            advanceUntilIdle()
            val bracket = bracketRun.await()
            val week = weekRun.await()

            assertEquals(2, week.data?.games?.size)
            assertTrue(bracket.projected)
            assertEquals(listOf("bare", "3:2", "3:3", "3:4"), harness.requests.toList())
        }

    @Test
    fun hockeyAnswersNoPostseasonWeeks() =
        runBlocking {
            // The defaulted reads leave the hockey repository exactly as it was: no weeks, no requests.
            val requests = CopyOnWriteArrayList<String>()
            val engine =
                MockEngine { request ->
                    requests += labelOf(request)
                    respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            val clock = MutableClock(Instant.parse("2027-01-13T12:00:00Z"))
            val cache = ResponseCache(FileSystem.SYSTEM, temporaryFolder.root.absolutePath.toPath(), clock)
            val api = NhlApi(NhlHttpClientFactory.create(engine, "test-version"))
            val repository = ScoresRepositoryImpl(api, NhlAdapter, cache, clock, Dispatchers.IO)

            assertTrue(repository.loadNflPostseasonWeeks(today = "2027-01-13").isEmpty())
            assertTrue(requests.isEmpty())
        }
}
