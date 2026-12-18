package net.montycasa.roux.ui.scores

import android.content.Context
import coil3.ImageLoader
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.montycasa.roux.AppContainer
import net.montycasa.roux.RouxApp
import net.montycasa.roux.data.net.EspnHttpClientFactory
import net.montycasa.roux.ui.networkFreeImageLoader
import okio.Path.Companion.toPath
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Instant

/** Replaces only the container inputs; the real application's singleton factory still builds Coil. */
class ScoresIntegrationApp : RouxApp() {
    /**
     * Each test must observe its own requests, including URLs another test answered with a 404.
     *
     * Unless a test asks for logos, the loader has no fetchers at all. Every crest and team badge is a network URL,
     * so a capture or an assertion that reaches the network records whatever the machine could reach that minute: a
     * logo where the host answered, an abbreviation where it did not. The references were recorded without artwork,
     * and this keeps a test honest to them. `components()` replaces Coil's default registry; `components { }` adds to
     * it and leaves all eleven fetchers in place.
     */
    override fun newImageLoader(context: Context): ImageLoader {
        if (!serveLogos) return networkFreeImageLoader(context)
        return super
            .newImageLoader(context)
            .newBuilder()
            .diskCache(null)
            .build()
    }

    var offline = false
    var serveLogos = false

    /**
     * Where the mock engine runs its handler.
     *
     * The engine is built with the container, and the app's start-up pass may build that container
     * before a test can say otherwise, so the engine holds this delegating dispatcher and a test
     * retargets it before mounting the shell. The default is the real IO dispatcher the engine would
     * have used anyway; `NflScoresRowsTest` points it at its Compose rule's test dispatcher so the
     * summary fetch is driven by the scheduler the rule already advances instead of racing real IO
     * threads against a wall-clock timeout.
     */
    val engineDispatcher = DelegatingDispatcher()

    /**
     * Badges fetch artwork only when a test asks for logos. The references were recorded without artwork, so a
     * capture must not depend on whether a host answered.
     */
    override val teamArtworkEnabled: Boolean
        get() = serveLogos

    /**
     * What the day endpoint answers with, when a test needs a slate the capture cannot supply.
     *
     * The capture is one finished evening: every game in it is Final, and a finished game is never watched. A
     * test about a watch that has not fired yet needs a game that has not started, so it hands one over here
     * rather than a test-only capture being written and kept in step with the real one.
     */
    var scoreDay: ByteArray? = null
    val requests = CopyOnWriteArrayList<Url>()

    private var activeContainer: AppContainer? = null

    override val container: AppContainer
        @Synchronized get() = activeContainer ?: newContainer().also { activeContainer = it }

    /** A restart keeps only disk state; callers dispose the old host before using the new container. */
    suspend fun restart(scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
        container.close()
        activeContainer = openAfterClose(scope)
    }

    /**
     * Opens a store over the files the closed container was using.
     *
     * `close()` waits for the old store's coroutines; it cannot wait for DataStore to drop its claim on the
     * file, and the refusal is raised at first use rather than at construction - `AppContainer`'s own KDoc and
     * `aSecondContainerOverTheSameFilesDirIsRefused` both pin that. So the claim is made here, explicitly, and
     * retried across the window. Production opens one container per process and never reopens, so only tests
     * meet this; if the window ever outlasts the retries, that is a failure, not something to paper over.
     */
    private suspend fun openAfterClose(scope: CoroutineScope): AppContainer {
        repeat(50) {
            val candidate = newContainer(scope)
            try {
                candidate.preferences.getFavourites()
                return candidate
            } catch (refusal: IllegalStateException) {
                if (!refusal.isClaimRefusal()) throw refusal
                runCatching { candidate.close() }
                delay(10)
            }
        }
        error("the previous container still claimed the preference store after 500 ms")
    }

    /** DataStore's wording for one live instance per file, so an unrelated failure is never retried. */
    private fun IllegalStateException.isClaimRefusal(): Boolean = message?.contains("multiple DataStores active", ignoreCase = true) == true

    private fun newContainer(scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)): AppContainer = buildContainer(scope)

    private fun buildContainer(scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)): AppContainer =
        AppContainer(
            scope = scope,
            filesDir = filesDir.absolutePath.toPath(),
            clock =
                object : Clock {
                    override fun now(): Instant = Instant.parse("${ScoreFixture.date}T20:00:00Z")
                },
            // Ktor executes the engine handler on the engine config's dispatcher (real IO by
            // default), bypassing any test scheduler; see `engineDispatcher` above.
            engine =
                MockEngine { request ->
                    requests += request.url
                    if (offline) throw IOException("offline cold start")
                    when (request.url.host) {
                        "api-web.nhle.com" -> {
                            respond(
                                when {
                                    // A notification naming a game is looked up in today's slate and then
                                    // yesterday's - a game can run past midnight - so a neighbour day has to
                                    // answer as well as the captured one. Only the date line is rewritten;
                                    // the games stay the ones that were really captured.
                                    request.url.encodedPath.startsWith("/v1/score/") -> {
                                        dayFor(request.url.encodedPath.removePrefix("/v1/score/"))
                                    }

                                    request.url.encodedPath == "/v1/standings/${ScoreFixture.date}" -> {
                                        ScoreFixture.bytes("standings.json")
                                    }

                                    request.url.encodedPath == "/v1/standings-season" -> {
                                        ScoreFixture.bytes("standings-season.json")
                                    }

                                    request.url.encodedPath == "/v1/roster/ANA/current" -> {
                                        ScoreFixture.capture("roster-ana-current.json")
                                    }

                                    request.url.encodedPath == "/v1/club-stats/ANA/20262027/2" -> {
                                        ScoreFixture.capture("club-stats-ana-20262027.json")
                                    }

                                    request.url.encodedPath == "/v1/player/8476316/landing" -> {
                                        ScoreFixture.capture("player-8476316-landing.json")
                                    }

                                    else -> {
                                        error("Unexpected API path: ${request.url.encodedPath}")
                                    }
                                },
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }

                        "api.nhle.com" -> {
                            // The league table answers the same for any season here: the fixture is the one captured season.
                            respond(
                                when (request.url.encodedPath) {
                                    "/stats/rest/en/team/summary" -> ScoreFixture.leagueSummary()
                                    "/stats/rest/en/team/penalties" -> ScoreFixture.leaguePenalties()
                                    else -> error("Unexpected stats path: ${request.url.encodedPath}")
                                },
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }

                        // Football: the standings the page reads, and an empty slate for the scores page the shell opens
                        // on once football is chosen. Nothing else of ESPN's is part of what these tests exercise.
                        EspnHttpClientFactory.DATA_HOST -> {
                            respond(
                                when {
                                    request.url.encodedPath == "/apis/v2/sports/football/nfl/standings" -> {
                                        when (request.url.parameters["group"]) {
                                            null -> ScoreFixture.nfl("2026-11-18", "nfl-standings.json")
                                            "8" -> ScoreFixture.nfl("2026-11-24", "nfl-standings-divisions-afc.json")
                                            "7" -> ScoreFixture.nfl("2026-11-24", "nfl-standings-divisions-nfc.json")
                                            else -> error("Unexpected standings group: ${request.url}")
                                        }
                                    }

                                    request.url.encodedPath == "/apis/site/v2/sports/football/nfl/teams" -> {
                                        ScoreFixture.nfl("2026-11-18", "nfl-teams.json")
                                    }

                                    // A whole week, which the football scores page reads one week at a time.
                                    // The captures that exist answer their own weeks; any other week answers
                                    // with the container date's capture, whose one game is the row the
                                    // dated slates drew before football paged by the week.
                                    request.url.encodedPath == "/apis/site/v2/sports/football/nfl/scoreboard" &&
                                        request.url.parameters["seasontype"] != null -> {
                                        val weekKey =
                                            "${request.url.parameters["seasontype"]}:${request.url.parameters["week"]}"
                                        when (weekKey) {
                                            "2:11" -> ScoreFixture.nfl("2026-11-18", "nfl-scoreboard-week-11.json")
                                            "2:12" -> ScoreFixture.nfl("2026-11-18", "nfl-scoreboard-week-12.json")
                                            "2:1" -> ScoreFixture.nfl("2026-11-18", "nfl-scoreboard-week-1.json")
                                            "1:2" -> ScoreFixture.nfl("2026-11-18", "nfl-scoreboard-preseason-week-2.json")
                                            "3:1" -> ScoreFixture.nfl("2026-11-18", "nfl-scoreboard-postseason-week-1.json")
                                            else -> ScoreFixture.nfl("2026-10-24", "nfl-scoreboard-2026-10-24.json")
                                        }
                                    }

                                    // A day the feed has no games for. A dated request is served from its own capture,
                                    // because serving every date an empty day is how a screen with no rows passed the
                                    // suite: the harness could not tell an empty league from a broken one.
                                    request.url.encodedPath == "/apis/site/v2/sports/football/nfl/scoreboard" &&
                                        request.url.parameters["dates"].isNullOrBlank() -> {
                                        ScoreFixture.nfl("2026-11-18", "nfl-scoreboard-emptyday.json")
                                    }

                                    request.url.encodedPath == "/apis/site/v2/sports/football/nfl/scoreboard" -> {
                                        val day =
                                            request.url.parameters["dates"]!!.let {
                                                "${it.take(4)}-${it.substring(4, 6)}-${it.takeLast(2)}"
                                            }
                                        // A date without its own capture is the empty day, so a test asking for some
                                        // other day reads as "no games" rather than failing to answer at all.
                                        val name = "nfl-scoreboard-$day.json"
                                        if (ScoreFixture.hasNfl(day, name)) {
                                            ScoreFixture.nfl(day, name)
                                        } else {
                                            ScoreFixture.nfl("2026-11-18", "nfl-scoreboard-emptyday.json")
                                        }
                                    }

                                    // One game's summary, which football's game page reads. The event id is the
                                    // fixture suffix, so a route naming a real capture loads that capture.
                                    request.url.encodedPath == "/apis/site/v2/sports/football/nfl/summary" -> {
                                        val event =
                                            request.url.parameters["event"]?.takeIf { it.isNotBlank() }
                                                ?: error("Summary without an event: ${request.url}")
                                        ScoreFixture.nfl("2026-11-25", "nfl-game-$event.json")
                                    }

                                    // One club's season, which the football club page reads.
                                    request.url.encodedPath.startsWith("/apis/site/v2/sports/football/nfl/teams/") &&
                                        request.url.encodedPath.endsWith("/schedule") -> {
                                        ScoreFixture.nfl(
                                            "2026-11-25",
                                            "nfl-schedule-${request.url.encodedPath.substringAfter(
                                                "/teams/",
                                            ).substringBefore("/schedule")}.json",
                                        )
                                    }

                                    // One club's statistics, the third tab on that page. The capture is the 29 November
                                    // corpus the Team Stats stage was measured against.
                                    request.url.encodedPath.startsWith("/apis/site/v2/sports/football/nfl/teams/") &&
                                        request.url.encodedPath.endsWith("/statistics") -> {
                                        val club =
                                            request.url.encodedPath
                                                .substringAfter("/teams/")
                                                .substringBefore("/statistics")
                                        val name = "nfl-team-stats-$club.json"
                                        if (ScoreFixture.hasNfl("2026-11-29", name)) {
                                            ScoreFixture.nfl("2026-11-29", name)
                                        } else {
                                            // Only Buffalo, San Francisco and Kansas City were captured. A club without
                                            // a capture answers with no categories, which the loader reports as a parse
                                            // failure without disturbing the page's header or schedule.
                                            """
                                            {"team":{"abbreviation":"${club.uppercase()}"},
                                            "results":{"stats":{"categories":[]}}}
                                            """.trimIndent().toByteArray()
                                        }
                                    }

                                    // One club's roster, the second tab on that page. It is the club's own path with
                                    // `enable=roster`, not `/roster` — the endpoint that answers 200 with six players.
                                    request.url.encodedPath.startsWith("/apis/site/v2/sports/football/nfl/teams/") &&
                                        request.url.encodedPath
                                            .endsWith("/roster")
                                            .not() &&
                                        request.url.encodedPath
                                            .endsWith("/schedule")
                                            .not() &&
                                        request.url.parameters["enable"] == "roster" -> {
                                        ScoreFixture.nfl(
                                            "2026-11-25",
                                            "nfl-roster-${request.url.encodedPath.substringAfter("/teams/")
                                                .trimEnd('/')}.json",
                                        )
                                    }

                                    else -> {
                                        error("Unexpected ESPN path: ${request.url}")
                                    }
                                },
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }

                        "assets.nhle.com" -> {
                            respond(
                                """<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32"><path fill="red" d="M0 0h32v32H0z"/></svg>""",
                                if (serveLogos) HttpStatusCode.OK else HttpStatusCode.NotFound,
                                headersOf(HttpHeaders.ContentType, "image/svg+xml"),
                            )
                        }

                        else -> {
                            error("Unexpected host: ${request.url.host}")
                        }
                    }
                }.also { it.config.dispatcher = engineDispatcher },
        )

    /**
     * The slate for [date], which is the captured one unless a test supplied its own through [scoreDay].
     *
     * The capture carries the day it was taken, and the repository refuses a body that claims to be a
     * different day - correctly, since a feed answering yesterday's slate under today's date is the bug it is
     * guarding against. So the date line is rewritten to the day that was asked for and nothing else is
     * touched: same teams, same ids, same start times.
     */
    private fun dayFor(date: String): ByteArray {
        val body = Json.parseToJsonElement((scoreDay ?: ScoreFixture.bytes).decodeToString()).jsonObject
        val amended = JsonObject(body.toMutableMap().apply { put("currentDate", JsonPrimitive(date)) })
        return Json.encodeToString(JsonElement.serializer(), amended).encodeToByteArray()
    }
}

/** The existing data corpus is a test resource in :app too; no duplicate capture or rewritten date. */
internal object ScoreFixture {
    fun bytes(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fx/2026-10-26/$name")) {
            "Missing captured fixture: $name"
        }.use { it.readBytes() }

    /** A club-page or player capture, which the data module's test corpus shares with :app. */
    fun capture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fx/2026-11-03/$name")) {
            "Missing captured fixture: $name"
        }.use { it.readBytes() }

    /** A football capture from the data module's corpus, which `:app` shares as a test resource. */
    fun nfl(
        day: String,
        name: String,
    ): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fx-nfl/$day/$name")) {
            "Missing captured football fixture: $day/$name"
        }.use { it.readBytes() }

    /** Whether a football capture exists, so a router can fall back rather than fail to answer. */
    fun hasNfl(
        day: String,
        name: String,
    ): Boolean = javaClass.getResourceAsStream("/fx-nfl/$day/$name") != null

    val bytes = bytes("score-gameday.json")
    private val body = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
    val date = body.getValue("currentDate").jsonPrimitive.content
    val games = body.getValue("games").jsonArray.map { it.jsonObject }

    /** The captured 32-club league table, from the 3 November 2026 capture that also carries the club stats. */
    fun leagueSummary(): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fx/2026-11-03/league-team-summary-20262027.json")) {
            "Missing captured league fixture"
        }.use { it.readBytes() }

    /** The captured 32-club penalties table, from the 4 November 2026 capture that the summary is joined onto. */
    fun leaguePenalties(): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fx/2026-11-04/league-team-penalties-20262027.json")) {
            "Missing captured league penalties fixture"
        }.use { it.readBytes() }
}

/** Forwards to [target], which a test may retarget after the engine has been built with it. */
class DelegatingDispatcher : CoroutineDispatcher() {
    @Volatile var target: CoroutineDispatcher = Dispatchers.IO

    override fun dispatch(
        context: kotlin.coroutines.CoroutineContext,
        block: Runnable,
    ) {
        target.dispatch(context, block)
    }

    override fun isDispatchNeeded(context: kotlin.coroutines.CoroutineContext): Boolean = target.isDispatchNeeded(context)
}
